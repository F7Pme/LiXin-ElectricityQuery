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
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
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
    private static final String SERVER_NAME = "yktepay.lixin.edu.cn";
    private static final String SERVER_ORIGIN = "https://" + SERVER_NAME;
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
    private QueryTarget activeTarget;
    private boolean activityStarted;
    private int outputLineCount;

    //-----4.界面生命周期-----
    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        TextView buildingPrompt = createPromptLabel("请输入新苑楼号(1/2/3/4/5/6)：");
        EditText buildingInput = createNumericInput();
        TextView roomPrompt = createPromptLabel("请输入房间号(例: 101)：");
        EditText roomInput = createNumericInput();

        Button queryButton = new Button(this);
        queryButton.setText("开始查询");
        queryButton.setOnClickListener(view -> configureQuery(buildingInput, roomInput));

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

        LinearLayout contentView = new LinearLayout(this);
        contentView.setOrientation(LinearLayout.VERTICAL);
        contentView.setBackgroundColor(Color.BLACK);
        contentView.addView(buildingPrompt, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        contentView.addView(buildingInput, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        contentView.addView(roomPrompt, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        contentView.addView(roomInput, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        contentView.addView(queryButton, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT));
        contentView.addView(outputScrollView, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1.0f));

        final int contentPadding = dpToPixels(16);
        contentView.setOnApplyWindowInsetsListener((view, windowInsets) -> {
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

        setContentView(contentView);
    }

    private TextView createPromptLabel(String text) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(Color.WHITE);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.0f);
        label.setTypeface(android.graphics.Typeface.MONOSPACE);
        return label;
    }

    private EditText createNumericInput() {
        EditText input = new EditText(this);
        input.setTextColor(Color.WHITE);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.0f);
        input.setTypeface(android.graphics.Typeface.MONOSPACE);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        return input;
    }

    private void configureQuery(EditText buildingInput, EditText roomInput) {
        String buildingText = buildingInput.getText().toString();
        if (buildingText.length() != 1
            || buildingText.charAt(0) < '1'
            || buildingText.charAt(0) > '6') {
            buildingInput.setError("新苑楼号必须是1至6");
            return;
        }

        String roomText = roomInput.getText().toString();
        String requestPath;
        try {
            requestPath = createRequestPath(buildingText.charAt(0) - '0', roomText);
        }
        catch (IllegalArgumentException error) {
            roomInput.setError(error.getMessage());
            return;
        }

        buildingInput.setError(null);
        roomInput.setError(null);
        QueryTarget target = new QueryTarget(
            URI.create(SERVER_ORIGIN + requestPath),
            "GET " + requestPath + " HTTP/1.1\r\nHost: " + SERVER_NAME + "\r\n\r\n",
            buildingText + '-' + roomText);
        activeTarget = target;
        outputText.clear();
        outputLineCount = 0;
        if (activityStarted) {
            startPolling(target);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        activityStarted = true;
        QueryTarget target = activeTarget;
        if (target != null) {
            startPolling(target);
        }
    }

    @Override
    protected void onStop() {
        activityStarted = false;
        stopPolling();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        queryExecutor.shutdownNow();
        super.onDestroy();
    }

    private void startPolling(QueryTarget target) {
        stopPolling();
        final int generation = pollingGeneration.incrementAndGet();
        pollingTask = queryExecutor.submit(() -> pollElectricity(generation, target));
    }

    private void stopPolling() {
        pollingGeneration.incrementAndGet();
        HttpURLConnection connection = activeConnection;
        if (connection != null) {
            connection.disconnect();
        }
        Future<?> task = pollingTask;
        if (task != null) {
            task.cancel(true);
            pollingTask = null;
        }
    }

    //-----5.串行轮询-----
    private void pollElectricity(int generation, QueryTarget target) {
        while (pollingGeneration.get() == generation && !Thread.currentThread().isInterrupted()) {
            String rawResponse = "";
            try {
                rawResponse = queryElectricity(target.requestUri);
                String electricityText = extractElectricity(rawResponse);
                double electricity = Double.parseDouble(electricityText);
                if (!Double.isFinite(electricity)) {
                    throw new IllegalArgumentException("剩余电量数值无效");
                }
                if (pollingGeneration.get() == generation) {
                    appendQuerySuccess(
                        target.roomName, electricityText, electricity, generation);
                }
            }
            catch (QueryException error) {
                if (pollingGeneration.get() == generation) {
                    appendQueryFailure(
                        error, target.rawRequest, error.rawResponse, generation);
                }
            }
            catch (Exception error) {
                if (pollingGeneration.get() == generation) {
                    appendQueryFailure(error, target.rawRequest, rawResponse, generation);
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

    private String queryElectricity(URI requestUri) throws QueryException {
        responseBuffer.setLength(0);
        try {
            HttpURLConnection connection =
                (HttpURLConnection) requestUri.toURL().openConnection();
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
    private void appendQuerySuccess(
        String roomName,
        String electricityText,
        double electricity,
        int generation) {
        SpannableStringBuilder line = new SpannableStringBuilder();
        line.append(createLinePrefix("查询成功"));
        line.append("寝室: ").append(roomName).append(" | 剩余电量: [");
        int valueBegin = line.length();
        line.append(electricityText);
        line.setSpan(
            new ForegroundColorSpan(getElectricityColor(electricity)),
            valueBegin,
            line.length(),
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        line.append(" 度]");
        appendOutput(line, 1, generation);
    }

    private void appendQueryFailure(
        Exception error,
        String rawRequest,
        String rawResponse,
        int generation) {
        String message = error.getMessage();
        if (message == null || message.isEmpty()) {
            message = error.getClass().getSimpleName();
        }
        String timestamp = LocalDateTime.now().format(TIMESTAMP_FORMAT);
        StringBuilder lines = new StringBuilder(
            rawRequest.length() + rawResponse.length() + message.length() + 192);
        lines.append(createLinePrefix(timestamp, "查询失败"));
        appendSingleLine(lines, message);
        lines.append('\n').append(createLinePrefix(timestamp, "原始请求"));
        appendSingleLine(lines, rawRequest);
        lines.append('\n').append(createLinePrefix(timestamp, "原始响应"));
        if (rawResponse.isEmpty()) {
            lines.append("未收到响应");
        }
        else {
            appendSingleLine(lines, rawResponse);
        }
        appendOutput(lines, 3, generation);
    }

    private void appendOutput(CharSequence lines, int lineCount, int generation) {
        mainHandler.post(() -> {
            if (pollingGeneration.get() != generation) {
                return;
            }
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
    private static final class QueryTarget {
        private final URI requestUri;
        private final String rawRequest;
        private final String roomName;

        private QueryTarget(URI requestUri, String rawRequest, String roomName) {
            this.requestUri = requestUri;
            this.rawRequest = rawRequest;
            this.roomName = roomName;
        }
    }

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

    private static native String createRequestPath(int buildingNumber, String roomNumber);
    private static native String extractElectricity(String response);
}
