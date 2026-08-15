//-----1.系统库头文件-----
#include <jni.h>

#include <cstddef>
#include <cstdint>
#include <iterator>
#include <string>

//-----2.项目头文件-----
#include "room_mapping.h"

namespace {

//-----3.常量定义-----
constexpr jchar kElectricityLabel[] = {0x5269, 0x4F59, 0x7535, 0x91CF};
constexpr jchar kElectricityUnit = 0x5EA6;
constexpr jchar kValueContainer[] = {'<', 'd', 'i', 'v'};
constexpr jchar kValueContainerEnd[] = {'<', '/', 'd', 'i', 'v', '>'};

enum class ParseError {
    None,
    MissingLabel,
    InvalidStructure,
    InvalidNumber,
    InvalidUnit
};

struct ParseResult {
    ParseError error;
    std::size_t valueBegin;
    std::size_t valueEnd;
};

//-----4.响应解析-----
[[nodiscard]] constexpr bool IsAsciiWhitespace(jchar character) noexcept {
    return character == ' ' || character == '\t' || character == '\r' || character == '\n';
}

[[nodiscard]] constexpr bool IsAsciiDigit(jchar character) noexcept {
    return character >= '0' && character <= '9';
}

template <std::size_t PatternSize>
[[nodiscard]] std::size_t FindSequence(
    const jchar* text,
    std::size_t textSize,
    const jchar (&pattern)[PatternSize],
    std::size_t beginPosition) noexcept {
    if (beginPosition > textSize || PatternSize > textSize - beginPosition) {
        return textSize;
    }

    const std::size_t lastPosition = textSize - PatternSize;
    for (std::size_t position = beginPosition; position <= lastPosition; ++position) {
        std::size_t patternPosition = 0;
        while (patternPosition < PatternSize
            && text[position + patternPosition] == pattern[patternPosition]) {
            ++patternPosition;
        }
        if (patternPosition == PatternSize) {
            return position;
        }
    }
    return textSize;
}

[[nodiscard]] std::size_t FindCharacter(
    const jchar* text,
    std::size_t textSize,
    jchar character,
    std::size_t beginPosition) noexcept {
    for (std::size_t position = beginPosition; position < textSize; ++position) {
        if (text[position] == character) {
            return position;
        }
    }
    return textSize;
}

[[nodiscard]] ParseResult ParseElectricity(const jchar* html, std::size_t htmlSize) noexcept {
    const std::size_t labelPosition = FindSequence(html, htmlSize, kElectricityLabel, 0);
    if (labelPosition == htmlSize) {
        return {ParseError::MissingLabel, 0, 0};
    }

    const std::size_t valueContainerPosition = FindSequence(
        html, htmlSize, kValueContainer, labelPosition + std::size(kElectricityLabel));
    if (valueContainerPosition == htmlSize) {
        return {ParseError::InvalidStructure, 0, 0};
    }

    const std::size_t contentBeginPosition = FindCharacter(
        html, htmlSize, '>', valueContainerPosition + std::size(kValueContainer));
    if (contentBeginPosition == htmlSize) {
        return {ParseError::InvalidStructure, 0, 0};
    }

    const std::size_t contentEndPosition = FindSequence(
        html, htmlSize, kValueContainerEnd, contentBeginPosition + 1);
    if (contentEndPosition == htmlSize) {
        return {ParseError::InvalidStructure, 0, 0};
    }

    std::size_t position = contentBeginPosition + 1;
    while (position < contentEndPosition && IsAsciiWhitespace(html[position])) {
        ++position;
    }

    const std::size_t valueBeginPosition = position;
    if (position < contentEndPosition && html[position] == '-') {
        ++position;
    }

    bool hasDigit = false;
    while (position < contentEndPosition && IsAsciiDigit(html[position])) {
        hasDigit = true;
        ++position;
    }

    if (position < contentEndPosition && html[position] == '.') {
        ++position;
        while (position < contentEndPosition && IsAsciiDigit(html[position])) {
            hasDigit = true;
            ++position;
        }
    }
    if (!hasDigit) {
        return {ParseError::InvalidNumber, 0, 0};
    }

    if (position < contentEndPosition && (html[position] == 'e' || html[position] == 'E')) {
        ++position;
        if (position < contentEndPosition && (html[position] == '-' || html[position] == '+')) {
            ++position;
        }
        if (position == contentEndPosition || !IsAsciiDigit(html[position])) {
            return {ParseError::InvalidNumber, 0, 0};
        }
        while (position < contentEndPosition && IsAsciiDigit(html[position])) {
            ++position;
        }
    }
    const std::size_t valueEndPosition = position;

    while (position < contentEndPosition && IsAsciiWhitespace(html[position])) {
        ++position;
    }
    if (position >= contentEndPosition || html[position] != kElectricityUnit) {
        return {ParseError::InvalidUnit, 0, 0};
    }
    ++position;
    while (position < contentEndPosition && IsAsciiWhitespace(html[position])) {
        ++position;
    }
    if (position != contentEndPosition) {
        return {ParseError::InvalidStructure, 0, 0};
    }

    return {ParseError::None, valueBeginPosition, valueEndPosition};
}

//-----5.异常处理-----
void ThrowIllegalArgument(JNIEnv* environment, const char* message) {
    jclass exceptionClass = environment->FindClass("java/lang/IllegalArgumentException");
    if (exceptionClass != nullptr) {
        environment->ThrowNew(exceptionClass, message);
    }
}

void ThrowParseError(JNIEnv* environment, ParseError error) {
    const char* message = nullptr;
    switch (error) {
    case ParseError::MissingLabel:
        message = "响应中没有剩余电量字段";
        break;
    case ParseError::InvalidStructure:
        message = "剩余电量字段结构无效";
        break;
    case ParseError::InvalidNumber:
        message = "剩余电量数值无效";
        break;
    case ParseError::InvalidUnit:
        message = "剩余电量单位无效";
        break;
    case ParseError::None:
        return;
    }
    ThrowIllegalArgument(environment, message);
}

void ThrowResolveError(JNIEnv* environment, RoomMapping::ResolveError error) {
    switch (error) {
    case RoomMapping::ResolveError::InvalidBuilding:
        ThrowIllegalArgument(environment, "新苑楼号必须是1至6");
        break;
    case RoomMapping::ResolveError::InvalidRoomNumber:
        ThrowIllegalArgument(environment, "房间号必须是不含前导零的正整数");
        break;
    case RoomMapping::ResolveError::RoomNotFound:
        ThrowIllegalArgument(environment, "该楼栋中不存在此房间");
        break;
    case RoomMapping::ResolveError::None:
        break;
    }
}

}

//-----6.JNI接口-----
extern "C" JNIEXPORT jstring JNICALL
Java_com_lixin_electricityquery_MainActivity_createRequestPath(
    JNIEnv* environment,
    jclass,
    jint buildingNumber,
    jstring roomNumber) {
    if (roomNumber == nullptr) {
        ThrowResolveError(environment, RoomMapping::ResolveError::InvalidRoomNumber);
        return nullptr;
    }

    const char* roomNumberCharacters = environment->GetStringUTFChars(roomNumber, nullptr);
    if (roomNumberCharacters == nullptr) {
        return nullptr;
    }

    RoomMapping::RoomQuery roomQuery;
    const auto error = RoomMapping::ResolveRoom(
        static_cast<std::uint32_t>(buildingNumber), roomNumberCharacters, roomQuery);
    environment->ReleaseStringUTFChars(roomNumber, roomNumberCharacters);
    if (error != RoomMapping::ResolveError::None) {
        ThrowResolveError(environment, error);
        return nullptr;
    }

    const std::string requestPath = RoomMapping::BuildRequestPath(roomQuery);
    return environment->NewStringUTF(requestPath.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_lixin_electricityquery_MainActivity_extractElectricity(
    JNIEnv* environment,
    jclass,
    jstring response) {
    if (response == nullptr) {
        ThrowParseError(environment, ParseError::InvalidStructure);
        return nullptr;
    }

    const jsize responseSize = environment->GetStringLength(response);
    const jchar* responseCharacters = environment->GetStringChars(response, nullptr);
    if (responseCharacters == nullptr) {
        return nullptr;
    }

    const ParseResult result = ParseElectricity(
        responseCharacters, static_cast<std::size_t>(responseSize));
    jstring valueText = nullptr;
    if (result.error == ParseError::None) {
        valueText = environment->NewString(
            responseCharacters + result.valueBegin,
            static_cast<jsize>(result.valueEnd - result.valueBegin));
    }
    environment->ReleaseStringChars(response, responseCharacters);

    if (result.error != ParseError::None) {
        ThrowParseError(environment, result.error);
        return nullptr;
    }
    return valueText;
}
