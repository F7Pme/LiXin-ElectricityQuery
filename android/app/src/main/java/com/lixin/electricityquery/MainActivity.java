//-----1.系统库-----
package com.lixin.electricityquery;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

public final class MainActivity extends Activity {
    //-----2.常量定义-----
    private static final URI REQUEST_URI = URI.create(
        "https://yktepay.lixin.edu.cn/ykt/h5/eleresult?sysid=4&roomid=1-518&areaid=0&buildid=11");
    private static final String RAW_REQUEST =
        "GET /ykt/h5/eleresult?sysid=4&roomid=1-518&areaid=0&buildid=11 HTTP/1.1\r\n"
            + "Host: yktepay.lixin.edu.cn\r\n\r\n";
    private static final DateTimeFormatter TIMESTAMP_FORMAT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
    private static final int CONNECT_TIMEOUT_MILLISECONDS = 5_000;
    private static final int READ_TIMEOUT_MILLISECONDS = 10_000;
    private static final int POLLING_INTERVAL_MILLISECONDS = 3_000;
    private static final int INITIAL_RESPONSE_CAPACITY = 8 * 1024;
    private static final int MAXIMUM_RESPONSE_SIZE = 1024 * 1024;
    private static final int MAXIMUM_OUTPUT_LINES = 500;
    private static final int NEGATIVE_COLOR = Color.RED;
    private static final int ZERO_COLOR = Color.YELLOW;
    private static final int POSITIVE_COLOR = Color.GREEN;
    private static final String HEX_DIGITS = "0123456789ABCDEF";

    static {
        System.loadLibrary("lixin-electricity-query");
    }

    //-----3.运行状态-----
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AtomicInteger pollingGeneration = new AtomicInteger();
    private final StringBuilder responseBuffer = new StringBuilder(INITIAL_RESPONSE_CAPACITY);
    private final char[] responseReadBuffer = new char[4 * 1024];
    private final ExecutorService queryExecutor = Executors.newSingleThreadExecutor(
        runnable -> new Thread(runnable, "electricity-query"));
    private Future<?> pollingTask;
    private volatile HttpURLConnection activeConnection;
    private ScrollView outputScrollView;
    private Editable outputText;
    private int outputLineCount;

    //-----4.界面生命周期-----
    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        TextView outputView = new TextView(this);
        outputView.setTextColor(Color.WHITE);
        outputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.0f);
        outputView.setTypeface(android.graphics.Typeface.MONOSPACE);
        outputView.setGravity(Gravity.START);
        outputView.setTextIsSelectable(true);
        outputView.setText("", TextView.BufferType.EDITABLE);
        outputText = outputView.getEditableText();

        outputScrollView = new ScrollView(this);
        outputScrollView.setBackgroundColor(Color.BLACK);
        outputScrollView.setFillViewport(true);
        outputScrollView.addView(outputView, new ScrollView.LayoutParams(
            ScrollView.LayoutParams.MATCH_PARENT,
            ScrollView.LayoutParams.WRAP_CONTENT));

        final int contentPadding = dpToPixels(16);
        outputScrollView.setOnApplyWindowInsetsListener((view, windowInsets) -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Insets systemBars = windowInsets.getInsets(WindowInsets.Type.systemBars());
                view.setPadding(
                    contentPadding + systemBars.left,
                    contentPadding + systemBars.top,
                    contentPadding + systemBars.right,
                    contentPadding + systemBars.bottom);
            }
            else {
                view.setPadding(
                    contentPadding + windowInsets.getSystemWindowInsetLeft(),
                    contentPadding + windowInsets.getSystemWindowInsetTop(),
                    contentPadding + windowInsets.getSystemWindowInsetRight(),
                    contentPadding + windowInsets.getSystemWindowInsetBottom());
            }
            return windowInsets;
        });

        setContentView(outputScrollView);
    }

    @Override
    protected void onStart() {
        super.onStart();
        final int generation = pollingGeneration.incrementAndGet();
        pollingTask = queryExecutor.submit(() -> pollElectricity(generation));
    }

    @Override
    protected void onStop() {
        pollingGeneration.incrementAndGet();
        HttpURLConnection connection = activeConnection;
        if (connection != null) {
            connection.disconnect();
        }
        Future<?> task = pollingTask;
        if (task != null) {
            task.cancel(true);
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        queryExecutor.shutdownNow();
        super.onDestroy();
    }

    //-----5.串行轮询-----
    private void pollElectricity(int generation) {
        while (pollingGeneration.get() == generation && !Thread.currentThread().isInterrupted()) {
            String rawResponse = "";
            try {
                rawResponse = queryElectricity();
                String electricityText = extractElectricity(rawResponse);
                double electricity = Double.parseDouble(electricityText);
                if (!Double.isFinite(electricity)) {
                    throw new IllegalArgumentException("剩余电量数值无效");
                }
                if (pollingGeneration.get() == generation) {
                    appendQuerySuccess(electricityText, electricity);
                }
            }
            catch (QueryException error) {
                if (pollingGeneration.get() == generation) {
                    appendQueryFailure(error, error.rawResponse);
                }
            }
            catch (Exception error) {
                if (pollingGeneration.get() == generation) {
                    appendQueryFailure(error, rawResponse);
                }
            }

            if (pollingGeneration.get() != generation) {
                break;
            }
            try {
                Thread.sleep(POLLING_INTERVAL_MILLISECONDS);
            }
            catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private String queryElectricity() throws QueryException {
        responseBuffer.setLength(0);
        try {
            HttpURLConnection connection =
                (HttpURLConnection) REQUEST_URI.toURL().openConnection();
            activeConnection = connection;
            connection.setConnectTimeout(CONNECT_TIMEOUT_MILLISECONDS);
            connection.setReadTimeout(READ_TIMEOUT_MILLISECONDS);
            connection.setUseCaches(false);
            connection.setRequestMethod("GET");

            int statusCode = connection.getResponseCode();
            InputStream responseStream = statusCode >= HttpURLConnection.HTTP_BAD_REQUEST
                ? connection.getErrorStream()
                : connection.getInputStream();
            if (responseStream != null) {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    responseStream, StandardCharsets.UTF_8))) {
                    int readCharacters;
                    while ((readCharacters = reader.read(responseReadBuffer)) != -1) {
                        if (responseBuffer.length() > MAXIMUM_RESPONSE_SIZE - readCharacters) {
                            throw new QueryException(
                                "服务器响应超过大小限制",
                                responseBuffer.toString());
                        }
                        responseBuffer.append(responseReadBuffer, 0, readCharacters);
                    }
                }
            }

            String response = responseBuffer.toString();
            if (statusCode != HttpURLConnection.HTTP_OK) {
                throw new QueryException(
                    "服务器返回 HTTP 状态码 " + statusCode, response);
            }
            if (response.isEmpty()) {
                throw new QueryException("服务器返回了空响应", response);
            }
            return response;
        }
        catch (IOException error) {
            throw new QueryException(error.toString(), responseBuffer.toString(), error);
        }
        finally {
            activeConnection = null;
        }
    }

    //-----6.终端输出-----
    private void appendQuerySuccess(String electricityText, double electricity) {
        SpannableStringBuilder line = new SpannableStringBuilder();
        line.append(createLinePrefix("查询成功"));
        line.append("寝室: 1-518 | 剩余电量: [");
        int valueBegin = line.length();
        line.append(electricityText);
        line.setSpan(
            new ForegroundColorSpan(getElectricityColor(electricity)),
            valueBegin,
            line.length(),
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        line.append(" 度]");
        appendOutput(line, 1);
    }

    private void appendQueryFailure(Exception error, String rawResponse) {
        String message = error.getMessage();
        if (message == null || message.isEmpty()) {
            message = error.getClass().getSimpleName();
        }
        String timestamp = LocalDateTime.now().format(TIMESTAMP_FORMAT);
        StringBuilder lines = new StringBuilder(
            RAW_REQUEST.length() + rawResponse.length() + message.length() + 192);
        lines.append(createLinePrefix(timestamp, "查询失败"));
        appendSingleLine(lines, message);
        lines.append('\n').append(createLinePrefix(timestamp, "原始请求"));
        appendSingleLine(lines, RAW_REQUEST);
        lines.append('\n').append(createLinePrefix(timestamp, "原始响应"));
        if (rawResponse.isEmpty()) {
            lines.append("未收到响应");
        }
        else {
            appendSingleLine(lines, rawResponse);
        }
        appendOutput(lines, 3);
    }

    private void appendOutput(CharSequence lines, int lineCount) {
        mainHandler.post(() -> {
            int linesToRemove = outputLineCount + lineCount - MAXIMUM_OUTPUT_LINES;
            while (linesToRemove > 0) {
                int firstLineEnd = indexOf(outputText, '\n');
                if (firstLineEnd >= 0) {
                    outputText.delete(0, firstLineEnd + 1);
                    --outputLineCount;
                    --linesToRemove;
                }
                else {
                    outputText.clear();
                    outputLineCount = 0;
                    break;
                }
            }
            outputText.append(lines).append('\n');
            outputLineCount += lineCount;
            outputScrollView.post(() -> outputScrollView.fullScroll(View.FOCUS_DOWN));
        });
    }

    private static String createLinePrefix(String status) {
        return createLinePrefix(LocalDateTime.now().format(TIMESTAMP_FORMAT), status);
    }

    private static String createLinePrefix(String timestamp, String status) {
        return '[' + timestamp + "] [" + status + "] | ";
    }

    private static int getElectricityColor(double electricity) {
        if (electricity < 0.0) {
            return NEGATIVE_COLOR;
        }
        if (electricity == 0.0) {
            return ZERO_COLOR;
        }
        return POSITIVE_COLOR;
    }

    private static void appendSingleLine(StringBuilder destination, String content) {
        for (int index = 0; index < content.length(); ++index) {
            char character = content.charAt(index);
            switch (character) {
            case '\r':
                destination.append("\\r");
                break;
            case '\n':
                destination.append("\\n");
                break;
            case '\t':
                destination.append("\\t");
                break;
            default:
                if (character < 0x20 || character == 0x7F) {
                    destination.append("\\x")
                        .append(HEX_DIGITS.charAt(character >>> 4))
                        .append(HEX_DIGITS.charAt(character & 0x0F));
                }
                else {
                    destination.append(character);
                }
                break;
            }
        }
    }

    private static int indexOf(CharSequence text, char target) {
        for (int index = 0; index < text.length(); ++index) {
            if (text.charAt(index) == target) {
                return index;
            }
        }
        return -1;
    }

    private int dpToPixels(int dp) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, dp, getResources().getDisplayMetrics()));
    }

    //-----7.数据类型-----
    private static final class QueryException extends Exception {
        private final String rawResponse;

        private QueryException(String message, String rawResponse) {
            super(message);
            this.rawResponse = rawResponse;
        }

        private QueryException(String message, String rawResponse, Throwable cause) {
            super(message, cause);
            this.rawResponse = rawResponse;
        }
    }

    private static native String extractElectricity(String response);
}
