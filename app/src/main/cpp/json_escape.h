#pragma once

#include <cstddef>
#include <cstdio>
#include <string>

namespace lumina {

// 把字符串转义为 JSON 字符串内容（不含首尾引号）。
// 4 字节 UTF-8（非 BMP）转为 UTF-16 代理对的 \uXXXX 转义，Modified UTF-8
// 的三字节代理项（例如 Kotlin/Java 通过 JNI GetStringUTFChars 传入的 emoji）
// 与 C0 80（NUL）也转为 \uXXXX。这样输出既符合 JSON，又能安全通过
// JNI NewStringUTF 返回给 JVM（NewStringUTF 只接受 Modified UTF-8）。
inline void appendJsonUnicodeEscape(std::string& out, unsigned codeUnit) {
    char buf[8];
    std::snprintf(buf, sizeof(buf), "\\u%04x", codeUnit & 0xFFFFu);
    out += buf;
}

inline std::string jsonEscapeContent(const std::string& in) {
    std::string out;
    out.reserve(in.size() + 16);
    size_t i = 0;
    while (i < in.size()) {
        unsigned char c = (unsigned char)in[i];
        switch (c) {
            case '"': out += "\\\""; ++i; continue;
            case '\\': out += "\\\\"; ++i; continue;
            case '\b': out += "\\b"; ++i; continue;
            case '\f': out += "\\f"; ++i; continue;
            case '\n': out += "\\n"; ++i; continue;
            case '\r': out += "\\r"; ++i; continue;
            case '\t': out += "\\t"; ++i; continue;
            default: break;
        }
        if (c < 0x20) {
            appendJsonUnicodeEscape(out, c);
            ++i;
            continue;
        }
        if (c < 0x80) {
            out.push_back((char)c);
            ++i;
            continue;
        }
        // Modified UTF-8 的 NUL：C0 80
        if (c == 0xC0 && i + 1 < in.size() && (unsigned char)in[i + 1] == 0x80) {
            out += "\\u0000";
            i += 2;
            continue;
        }
        size_t len = 0;
        unsigned cp = 0;
        if ((c & 0xE0) == 0xC0) {
            len = 2;
            cp = c & 0x1Fu;
        } else if ((c & 0xF0) == 0xE0) {
            len = 3;
            cp = c & 0x0Fu;
        } else if ((c & 0xF8) == 0xF0) {
            len = 4;
            cp = c & 0x07u;
        } else {
            out += "\\ufffd";
            ++i;
            continue;
        }
        if (i + len > in.size()) {
            out += "\\ufffd";
            ++i;
            continue;
        }
        bool valid = true;
        for (size_t k = 1; k < len; ++k) {
            unsigned char cc = (unsigned char)in[i + k];
            if ((cc & 0xC0) != 0x80) {
                valid = false;
                break;
            }
            cp = (cp << 6) | (cc & 0x3Fu);
        }
        if (!valid || (len == 2 && cp < 0x80) || (len == 3 && cp < 0x800) ||
            (len == 4 && (cp < 0x10000 || cp > 0x10FFFF))) {
            out += "\\ufffd";
            ++i;
            continue;
        }
        if (len == 2) {
            out.append(in, i, len);
            i += len;
            continue;
        }
        if (len == 3) {
            // 三字节代理项来自 Modified UTF-8（Java/Kotlin 字符串），转成 \uXXXX。
            if (cp >= 0xD800 && cp <= 0xDFFF) appendJsonUnicodeEscape(out, cp);
            else out.append(in, i, len);
            i += len;
            continue;
        }
        unsigned v = cp - 0x10000u;
        appendJsonUnicodeEscape(out, 0xD800u + (v >> 10));
        appendJsonUnicodeEscape(out, 0xDC00u + (v & 0x3FFu));
        i += len;
    }
    return out;
}

} // namespace lumina
