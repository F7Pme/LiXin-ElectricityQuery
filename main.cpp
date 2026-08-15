//-----1.系统库头文件-----
#include <Windows.h>
#include <winhttp.h>

#include <charconv>
#include <chrono>
#include <cmath>
#include <iomanip>
#include <iostream>
#include <stdexcept>
#include <string>
#include <string_view>
#include <system_error>
#include <thread>

namespace {

//-----2.常量定义-----
constexpr wchar_t kServerName[] = L"yktepay.lixin.edu.cn";
constexpr wchar_t kRequestPath[] = L"/ykt/h5/eleresult?sysid=4&roomid=1-518&areaid=0&buildid=11";
constexpr wchar_t kConsoleTitle[] = L"立信寝室电量查询 by GJJ";
constexpr std::string_view kRawRequest =
    "GET /ykt/h5/eleresult?sysid=4&roomid=1-518&areaid=0&buildid=11 HTTP/1.1\r\n"
    "Host: yktepay.lixin.edu.cn\r\n\r\n";
constexpr std::string_view kRoomName = "1-518";
constexpr std::string_view kElectricityLabel = "剩余电量";
constexpr std::string_view kElectricityUnit = "度";
constexpr std::string_view kRedText = "\x1B[31m";
constexpr std::string_view kYellowText = "\x1B[33m";
constexpr std::string_view kGreenText = "\x1B[32m";
constexpr std::string_view kResetText = "\x1B[0m";
constexpr std::chrono::seconds kPollingInterval{3};
constexpr std::size_t kInitialResponseCapacity = 8 * 1024;
constexpr std::size_t kMaximumResponseSize = 1024 * 1024;

//-----3.WinHTTP资源管理-----
[[noreturn]] void ThrowLastError(const char* operation) {
    const DWORD errorCode = GetLastError();
    throw std::system_error(static_cast<int>(errorCode), std::system_category(), operation);
}

class WinHttpHandle final {
public:
    explicit WinHttpHandle(HINTERNET handle) noexcept
        : handle_(handle) {}

    ~WinHttpHandle() {
        WinHttpCloseHandle(handle_);
    }

    WinHttpHandle(const WinHttpHandle&) = delete;
    WinHttpHandle& operator=(const WinHttpHandle&) = delete;
    WinHttpHandle(WinHttpHandle&&) = delete;
    WinHttpHandle& operator=(WinHttpHandle&&) = delete;

    [[nodiscard]] HINTERNET Get() const noexcept {
        return handle_;
    }

private:
    HINTERNET handle_;
};

[[nodiscard]] WinHttpHandle RequireHandle(HINTERNET handle, const char* operation) {
    if (handle == nullptr) {
        ThrowLastError(operation);
    }
    return WinHttpHandle(handle);
}

//-----4.电量查询-----
class ElectricityClient final {
public:
    ElectricityClient()
        : session_(RequireHandle(
            WinHttpOpen(nullptr, WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
                WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0),
            "WinHttpOpen")),
          connection_(RequireHandle(
            WinHttpConnect(session_.Get(), kServerName, INTERNET_DEFAULT_HTTPS_PORT, 0),
            "WinHttpConnect")) {
        if (!WinHttpSetTimeouts(session_.Get(), 5'000, 5'000, 5'000, 10'000)) {
            ThrowLastError("WinHttpSetTimeouts");
        }
    }

    void Query(std::string& response) const {
        response.clear();

        WinHttpHandle request = RequireHandle(
            WinHttpOpenRequest(connection_.Get(), L"GET", kRequestPath, nullptr,
                WINHTTP_NO_REFERER, WINHTTP_DEFAULT_ACCEPT_TYPES, WINHTTP_FLAG_SECURE),
            "WinHttpOpenRequest");

        if (!WinHttpSendRequest(request.Get(), WINHTTP_NO_ADDITIONAL_HEADERS, 0,
            WINHTTP_NO_REQUEST_DATA, 0, 0, 0)) {
            ThrowLastError("WinHttpSendRequest");
        }
        if (!WinHttpReceiveResponse(request.Get(), nullptr)) {
            ThrowLastError("WinHttpReceiveResponse");
        }

        DWORD statusCode = 0;
        DWORD statusCodeSize = sizeof(statusCode);
        if (!WinHttpQueryHeaders(request.Get(),
            WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER,
            WINHTTP_HEADER_NAME_BY_INDEX, &statusCode, &statusCodeSize,
            WINHTTP_NO_HEADER_INDEX)) {
            ThrowLastError("WinHttpQueryHeaders");
        }

        while (true) {
            DWORD availableBytes = 0;
            if (!WinHttpQueryDataAvailable(request.Get(), &availableBytes)) {
                ThrowLastError("WinHttpQueryDataAvailable");
            }
            if (availableBytes == 0) {
                break;
            }
            if (availableBytes > kMaximumResponseSize - response.size()) {
                throw std::runtime_error("服务器响应超过大小限制");
            }

            const std::size_t writeOffset = response.size();
            response.resize(writeOffset + availableBytes);

            DWORD totalRead = 0;
            while (totalRead < availableBytes) {
                DWORD bytesRead = 0;
                if (!WinHttpReadData(request.Get(), response.data() + writeOffset + totalRead,
                    availableBytes - totalRead, &bytesRead)) {
                    response.resize(writeOffset + totalRead);
                    ThrowLastError("WinHttpReadData");
                }
                if (bytesRead == 0) {
                    response.resize(writeOffset + totalRead);
                    throw std::runtime_error("服务器响应读取提前结束");
                }
                totalRead += bytesRead;
            }
        }

        if (statusCode != HTTP_STATUS_OK) {
            throw std::runtime_error("服务器返回 HTTP 状态码 " + std::to_string(statusCode));
        }
        if (response.empty()) {
            throw std::runtime_error("服务器返回了空响应");
        }
    }

private:
    WinHttpHandle session_;
    WinHttpHandle connection_;
};

[[nodiscard]] constexpr bool IsAsciiWhitespace(char character) noexcept {
    return character == ' ' || character == '\t' || character == '\r' || character == '\n';
}

struct ElectricityReading {
    std::string_view text;
    double value;
};

[[nodiscard]] ElectricityReading ExtractElectricity(std::string_view html) {
    const std::size_t labelPosition = html.find(kElectricityLabel);
    if (labelPosition == std::string_view::npos) {
        throw std::runtime_error("响应中没有剩余电量字段");
    }

    const std::size_t valueContainerPosition = html.find("<div", labelPosition + kElectricityLabel.size());
    if (valueContainerPosition == std::string_view::npos) {
        throw std::runtime_error("剩余电量字段结构无效");
    }

    const std::size_t contentBeginPosition = html.find('>', valueContainerPosition);
    if (contentBeginPosition == std::string_view::npos) {
        throw std::runtime_error("剩余电量字段结构无效");
    }

    const std::size_t contentEndPosition = html.find("</div>", contentBeginPosition + 1);
    if (contentEndPosition == std::string_view::npos) {
        throw std::runtime_error("剩余电量字段结构无效");
    }

    std::size_t valueBeginPosition = contentBeginPosition + 1;
    while (valueBeginPosition < contentEndPosition && IsAsciiWhitespace(html[valueBeginPosition])) {
        ++valueBeginPosition;
    }

    double value = 0.0;
    const char* const valueBegin = html.data() + valueBeginPosition;
    const char* const contentEnd = html.data() + contentEndPosition;
    const auto [valueEnd, errorCode] = std::from_chars(valueBegin, contentEnd, value);
    if (errorCode != std::errc{} || valueEnd == valueBegin || !std::isfinite(value)) {
        throw std::runtime_error("剩余电量数值无效");
    }

    std::size_t unitPosition = static_cast<std::size_t>(valueEnd - html.data());
    while (unitPosition < contentEndPosition && IsAsciiWhitespace(html[unitPosition])) {
        ++unitPosition;
    }
    if (html.substr(unitPosition, kElectricityUnit.size()) != kElectricityUnit) {
        throw std::runtime_error("剩余电量单位无效");
    }
    unitPosition += kElectricityUnit.size();
    while (unitPosition < contentEndPosition && IsAsciiWhitespace(html[unitPosition])) {
        ++unitPosition;
    }
    if (unitPosition != contentEndPosition) {
        throw std::runtime_error("剩余电量字段结构无效");
    }

    return {
        html.substr(valueBeginPosition, static_cast<std::size_t>(valueEnd - valueBegin)),
        value
    };
}

//-----5.控制台输出-----
[[nodiscard]] bool EnableConsoleColors() noexcept {
    const HANDLE outputHandle = GetStdHandle(STD_OUTPUT_HANDLE);
    DWORD consoleMode = 0;
    return outputHandle != nullptr
        && outputHandle != INVALID_HANDLE_VALUE
        && GetConsoleMode(outputHandle, &consoleMode)
        && SetConsoleMode(outputHandle, consoleMode | ENABLE_VIRTUAL_TERMINAL_PROCESSING);
}

[[nodiscard]] std::string_view GetElectricityColor(double electricity) noexcept {
    if (electricity < 0.0) {
        return kRedText;
    }
    if (electricity == 0.0) {
        return kYellowText;
    }
    return kGreenText;
}

void PrintLinePrefix(const SYSTEMTIME& timestamp, std::string_view status) {
    std::cout << std::setfill('0')
              << '[' << std::setw(4) << timestamp.wYear
              << '-' << std::setw(2) << timestamp.wMonth
              << '-' << std::setw(2) << timestamp.wDay
              << ' ' << std::setw(2) << timestamp.wHour
              << ':' << std::setw(2) << timestamp.wMinute
              << ':' << std::setw(2) << timestamp.wSecond
              << "] [" << status << "] | ";
}

void PrintSingleLine(std::string_view content) {
    constexpr char kHexDigits[] = "0123456789ABCDEF";

    for (const unsigned char character : content) {
        switch (character) {
        case '\r':
            std::cout << "\\r";
            break;
        case '\n':
            std::cout << "\\n";
            break;
        case '\t':
            std::cout << "\\t";
            break;
        default:
            if (character < 0x20 || character == 0x7F) {
                std::cout << "\\x"
                          << kHexDigits[character >> 4]
                          << kHexDigits[character & 0x0F];
            }
            else {
                std::cout.put(static_cast<char>(character));
            }
            break;
        }
    }
}

void PrintQuerySuccess(const ElectricityReading& electricity, bool colorsEnabled) {
    SYSTEMTIME timestamp;
    GetLocalTime(&timestamp);

    PrintLinePrefix(timestamp, "查询成功");
    std::cout << "寝室: " << kRoomName << " | 剩余电量: [";
    if (colorsEnabled) {
        std::cout << GetElectricityColor(electricity.value);
    }
    std::cout << electricity.text;
    if (colorsEnabled) {
        std::cout << kResetText;
    }
    std::cout << ' ' << kElectricityUnit << "]\n";
    std::cout.flush();
}

void PrintQueryFailure(const std::exception& error, std::string_view response) {
    SYSTEMTIME timestamp;
    GetLocalTime(&timestamp);

    PrintLinePrefix(timestamp, "查询失败");
    PrintSingleLine(error.what());
    std::cout.put('\n');

    PrintLinePrefix(timestamp, "原始请求");
    PrintSingleLine(kRawRequest);
    std::cout.put('\n');

    PrintLinePrefix(timestamp, "原始响应");
    if (response.empty()) {
        std::cout << "未收到响应";
    }
    else {
        PrintSingleLine(response);
    }
    std::cout.put('\n');
    std::cout.flush();
}

}

//-----6.程序入口-----
int main() {
    SetConsoleTitleW(kConsoleTitle);
    SetConsoleOutputCP(CP_UTF8);
    const bool colorsEnabled = EnableConsoleColors();

    std::string response;
    response.reserve(kInitialResponseCapacity);

    try {
        ElectricityClient client;

        while (true) {
            try {
                client.Query(response);
                PrintQuerySuccess(ExtractElectricity(response), colorsEnabled);
            }
            catch (const std::exception& error) {
                PrintQueryFailure(error, response);
            }

            std::this_thread::sleep_for(kPollingInterval);
        }
    }
    catch (const std::exception& error) {
        PrintQueryFailure(error, response);
        return 1;
    }
}
