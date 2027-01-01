#include "fallback_engine.h"
#include "plugin_engine.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace lumina {
namespace {

// ---------------------------------------------------------------------------
// 轻量 JSON（仅服务本模块：解析请求/Provider JSON、JS 回调返回值；输出统一走 jsonString）
// ---------------------------------------------------------------------------

struct JVal {
    enum class Type { Null, Bool, Num, Str, Arr, Obj };
    Type type = Type::Null;
    bool boolean = false;
    double num = 0;
    std::string str;
    std::vector<JVal> arr;
    std::vector<std::pair<std::string, JVal>> obj;

    const JVal* get(const char* key) const {
        if (type != Type::Obj || key == nullptr) return nullptr;
        for (const auto& kv : obj) {
            if (kv.first == key) return &kv.second;
        }
        return nullptr;
    }
};

static void appendUtf8CodeUnit(std::string& out, unsigned cp) {
    if (cp == 0) {
        // 与 JNI Modified UTF-8 保持一致：NUL 编码为 C0 80。
        out.push_back((char)0xC0);
        out.push_back((char)0x80);
    } else if (cp < 0x80) {
        out.push_back((char)cp);
    } else if (cp < 0x800) {
        out.push_back((char)(0xC0 | (cp >> 6)));
        out.push_back((char)(0x80 | (cp & 0x3F)));
    } else {
        out.push_back((char)(0xE0 | (cp >> 12)));
        out.push_back((char)(0x80 | ((cp >> 6) & 0x3F)));
        out.push_back((char)(0x80 | (cp & 0x3F)));
    }
}

class JsonParser {
public:
    explicit JsonParser(const std::string& text) : s_(text) {}

    bool parse(JVal& out) {
        if (!parseValue(out, 0)) return false;
        skipWs();
        return pos_ == s_.size();
    }

private:
    const std::string& s_;
    size_t pos_ = 0;
    static constexpr int kMaxDepth = 64;

    void skipWs() {
        while (pos_ < s_.size()) {
            char c = s_[pos_];
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') ++pos_;
            else break;
        }
    }

    bool parseValue(JVal& out, int depth) {
        if (depth > kMaxDepth) return false;
        skipWs();
        if (pos_ >= s_.size()) return false;
        char c = s_[pos_];
        switch (c) {
            case 'n': return parseLiteral("null", JVal::Type::Null, out);
            case 't': out.type = JVal::Type::Bool; out.boolean = true; return parseLiteral("true", JVal::Type::Bool, out);
            case 'f': out.type = JVal::Type::Bool; out.boolean = false; return parseLiteral("false", JVal::Type::Bool, out);
            case '"': {
                out.type = JVal::Type::Str;
                return parseString(out.str);
            }
            case '[': return parseArray(out, depth + 1);
            case '{': return parseObject(out, depth + 1);
            default:
                if (c == '-' || (c >= '0' && c <= '9')) return parseNumber(out);
                return false;
        }
    }

    bool parseLiteral(const char* lit, JVal::Type t, JVal& out) {
        size_t len = std::strlen(lit);
        if (s_.compare(pos_, len, lit) != 0) return false;
        pos_ += len;
        out.type = t;
        return true;
    }

    static int hexVal(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    bool parseHex4(unsigned& out) {
        if (pos_ + 4 > s_.size()) return false;
        unsigned v = 0;
        for (int i = 0; i < 4; ++i) {
            int h = hexVal(s_[pos_ + i]);
            if (h < 0) return false;
            v = (v << 4) | (unsigned)h;
        }
        pos_ += 4;
        out = v;
        return true;
    }

    bool parseString(std::string& out) {
        if (pos_ >= s_.size() || s_[pos_] != '"') return false;
        ++pos_;
        out.clear();
        while (pos_ < s_.size()) {
            unsigned char c = (unsigned char)s_[pos_++];
            if (c == '"') return true;
            if (c < 0x20) return false;
            if (c != '\\') {
                out.push_back((char)c);
                continue;
            }
            if (pos_ >= s_.size()) return false;
            char e = s_[pos_++];
            switch (e) {
                case '"': out.push_back('"'); break;
                case '\\': out.push_back('\\'); break;
                case '/': out.push_back('/'); break;
                case 'b': out.push_back('\b'); break;
                case 'f': out.push_back('\f'); break;
                case 'n': out.push_back('\n'); break;
                case 'r': out.push_back('\r'); break;
                case 't': out.push_back('\t'); break;
                case 'u': {
                    unsigned cp = 0;
                    if (!parseHex4(cp)) return false;
                    appendUtf8CodeUnit(out, cp);
                    break;
                }
                default: return false;
            }
        }
        return false;
    }

    bool parseNumber(JVal& out) {
        size_t start = pos_;
        if (pos_ < s_.size() && s_[pos_] == '-') ++pos_;
        if (pos_ >= s_.size() || s_[pos_] < '0' || s_[pos_] > '9') return false;
        while (pos_ < s_.size() && s_[pos_] >= '0' && s_[pos_] <= '9') ++pos_;
        if (pos_ < s_.size() && s_[pos_] == '.') {
            ++pos_;
            if (pos_ >= s_.size() || s_[pos_] < '0' || s_[pos_] > '9') return false;
            while (pos_ < s_.size() && s_[pos_] >= '0' && s_[pos_] <= '9') ++pos_;
        }
        if (pos_ < s_.size() && (s_[pos_] == 'e' || s_[pos_] == 'E')) {
            ++pos_;
            if (pos_ < s_.size() && (s_[pos_] == '+' || s_[pos_] == '-')) ++pos_;
            if (pos_ >= s_.size() || s_[pos_] < '0' || s_[pos_] > '9') return false;
            while (pos_ < s_.size() && s_[pos_] >= '0' && s_[pos_] <= '9') ++pos_;
        }
        std::string num = s_.substr(start, pos_ - start);
        char* end = nullptr;
        double v = std::strtod(num.c_str(), &end);
        if (end == num.c_str() || !std::isfinite(v)) return false;
        out.type = JVal::Type::Num;
        out.num = v;
        return true;
    }

    bool parseArray(JVal& out, int depth) {
        out.type = JVal::Type::Arr;
        out.arr.clear();
        ++pos_; // [
        skipWs();
        if (pos_ < s_.size() && s_[pos_] == ']') { ++pos_; return true; }
        while (true) {
            JVal item;
            if (!parseValue(item, depth)) return false;
            out.arr.push_back(std::move(item));
            skipWs();
            if (pos_ >= s_.size()) return false;
            if (s_[pos_] == ',') { ++pos_; continue; }
            if (s_[pos_] == ']') { ++pos_; return true; }
            return false;
        }
    }

    bool parseObject(JVal& out, int depth) {
        out.type = JVal::Type::Obj;
        out.obj.clear();
        ++pos_; // {
        skipWs();
        if (pos_ < s_.size() && s_[pos_] == '}') { ++pos_; return true; }
        while (true) {
            skipWs();
            std::string key;
            if (!parseString(key)) return false;
            skipWs();
            if (pos_ >= s_.size() || s_[pos_] != ':') return false;
            ++pos_;
            JVal val;
            if (!parseValue(val, depth)) return false;
            out.obj.emplace_back(std::move(key), std::move(val));
            skipWs();
            if (pos_ >= s_.size()) return false;
            if (s_[pos_] == ',') { ++pos_; continue; }
            if (s_[pos_] == '}') { ++pos_; return true; }
            return false;
        }
    }
};

static bool parseJson(const std::string& text, JVal& out) {
    JsonParser parser(text);
    return parser.parse(out);
}

// 输出 JSON 字符串：转义控制字符/引号/反斜杠；合法 BMP UTF-8 原样保留；
// 3 字节 Modified UTF-8 代理码元与 4 字节 UTF-8 一律转成 \uXXXX，确保 NewStringUTF 安全。
static void appendUnicodeEscape(std::string& out, unsigned cp) {
    static const char* hex = "0123456789abcdef";
    out += "\\u";
    out.push_back(hex[(cp >> 12) & 0xF]);
    out.push_back(hex[(cp >> 8) & 0xF]);
    out.push_back(hex[(cp >> 4) & 0xF]);
    out.push_back(hex[cp & 0xF]);
}

static bool isCont(unsigned char c) { return (c & 0xC0) == 0x80; }

static std::string jsonString(const std::string& in) {
    std::string out;
    out.reserve(in.size() + 16);
    out.push_back('"');
    size_t i = 0;
    while (i < in.size()) {
        unsigned char c = (unsigned char)in[i];
        if (c < 0x80) {
            switch (c) {
                case '"': out += "\\\""; break;
                case '\\': out += "\\\\"; break;
                case '\n': out += "\\n"; break;
                case '\r': out += "\\r"; break;
                case '\t': out += "\\t"; break;
                case '\b': out += "\\b"; break;
                case '\f': out += "\\f"; break;
                default:
                    if (c < 0x20) appendUnicodeEscape(out, c);
                    else out.push_back((char)c);
            }
            ++i;
            continue;
        }
        if (c == 0xC0 && i + 1 < in.size() && (unsigned char)in[i + 1] == 0x80) {
            appendUnicodeEscape(out, 0);
            i += 2;
            continue;
        }
        if (c >= 0xC2 && c <= 0xDF && i + 1 < in.size() && isCont((unsigned char)in[i + 1])) {
            out.append(in, i, 2);
            i += 2;
            continue;
        }
        if (c >= 0xE0 && c <= 0xEF && i + 2 < in.size() &&
            isCont((unsigned char)in[i + 1]) && isCont((unsigned char)in[i + 2])) {
            unsigned char c1 = (unsigned char)in[i + 1];
            unsigned char c2 = (unsigned char)in[i + 2];
            bool valid = true;
            if (c == 0xE0 && c1 < 0xA0) valid = false;
            if (c == 0xED && c1 >= 0xA0) {
                // 代理码元（Modified UTF-8 三字节）：转义成 \uXXXX。
                unsigned cp = ((unsigned)(c & 0x0F) << 12) | ((unsigned)(c1 & 0x3F) << 6) | (unsigned)(c2 & 0x3F);
                appendUnicodeEscape(out, cp);
                i += 3;
                continue;
            }
            if (valid) {
                out.append(in, i, 3);
                i += 3;
                continue;
            }
        }
        if (c >= 0xF0 && c <= 0xF4 && i + 3 < in.size() &&
            isCont((unsigned char)in[i + 1]) && isCont((unsigned char)in[i + 2]) &&
            isCont((unsigned char)in[i + 3])) {
            unsigned cp = ((unsigned)(c & 0x07) << 18) |
                          ((unsigned)((unsigned char)in[i + 1] & 0x3F) << 12) |
                          ((unsigned)((unsigned char)in[i + 2] & 0x3F) << 6) |
                          (unsigned)((unsigned char)in[i + 3] & 0x3F);
            if (cp >= 0x10000 && cp <= 0x10FFFF) {
                unsigned v = cp - 0x10000;
                appendUnicodeEscape(out, 0xD800 + (v >> 10));
                appendUnicodeEscape(out, 0xDC00 + (v & 0x3FF));
                i += 4;
                continue;
            }
        }
        out += "\\ufffd";
        ++i;
    }
    out.push_back('"');
    return out;
}

static std::string jStr(const JVal* obj, const char* key, const std::string& def = "") {
    if (obj == nullptr) return def;
    const JVal* v = obj->get(key);
    if (v == nullptr || v->type != JVal::Type::Str) return def;
    return v->str;
}

static bool jBool(const JVal* obj, const char* key, bool def = false) {
    if (obj == nullptr) return def;
    const JVal* v = obj->get(key);
    if (v == nullptr || v->type != JVal::Type::Bool) return def;
    return v->boolean;
}

static long long jLong(const JVal* obj, const char* key, long long def) {
    if (obj == nullptr) return def;
    const JVal* v = obj->get(key);
    if (v == nullptr || v->type != JVal::Type::Num) return def;
    return (long long)v->num;
}

static std::vector<std::string> jStrArray(const JVal* obj, const char* key) {
    std::vector<std::string> out;
    if (obj == nullptr) return out;
    const JVal* v = obj->get(key);
    if (v == nullptr || v->type != JVal::Type::Arr) return out;
    for (const JVal& item : v->arr) {
        if (item.type == JVal::Type::Str) out.push_back(item.str);
    }
    return out;
}

static std::string jsonStringList(const std::vector<std::string>& list) {
    std::string out = "[";
    for (size_t i = 0; i < list.size(); ++i) {
        if (i) out += ",";
        out += jsonString(list[i]);
    }
    out += "]";
    return out;
}

// ---------------------------------------------------------------------------
// 基础字符串 / URL 工具
// ---------------------------------------------------------------------------

static std::string trimCopy(const std::string& s) {
    size_t a = 0, b = s.size();
    while (a < b) {
        unsigned char c = (unsigned char)s[a];
        if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f' || c == '\v') ++a;
        else break;
    }
    while (b > a) {
        unsigned char c = (unsigned char)s[b - 1];
        if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f' || c == '\v') --b;
        else break;
    }
    return s.substr(a, b - a);
}

static std::string lowerAscii(std::string s) {
    for (char& c : s) {
        if (c >= 'A' && c <= 'Z') c = (char)(c - 'A' + 'a');
    }
    return s;
}

static bool containsIgnoreCase(const std::string& haystack, const std::string& needle) {
    if (needle.empty()) return true;
    std::string h = lowerAscii(haystack);
    std::string n = lowerAscii(needle);
    return h.find(n) != std::string::npos;
}

static long long clampLL(long long v, long long lo, long long hi) {
    if (v < lo) return lo;
    if (v > hi) return hi;
    return v;
}

struct ParsedUrl {
    bool hasScheme = false;
    bool hasHost = false;
    std::string scheme;
    std::string host;
    int port = -1;
};

static ParsedUrl parseUrl(const std::string& raw) {
    ParsedUrl out;
    size_t schemePos = raw.find("://");
    if (schemePos == std::string::npos || schemePos == 0) return out;
    out.hasScheme = true;
    out.scheme = lowerAscii(raw.substr(0, schemePos));
    size_t start = schemePos + 3;
    size_t end = raw.find_first_of("/?#", start);
    std::string authority = raw.substr(start, end == std::string::npos ? std::string::npos : end - start);
    size_t at = authority.rfind('@');
    if (at != std::string::npos) authority = authority.substr(at + 1);
    if (authority.empty()) return out;
    std::string host;
    int port = -1;
    if (authority[0] == '[') {
        size_t close = authority.find(']');
        if (close == std::string::npos) return out;
        host = authority.substr(1, close - 1);
        if (close + 1 < authority.size() && authority[close + 1] == ':') {
            const std::string p = authority.substr(close + 2);
            if (!p.empty()) {
                char* ep = nullptr;
                long v = std::strtol(p.c_str(), &ep, 10);
                if (ep != p.c_str() && *ep == '\0' && v >= 0 && v <= 65535) port = (int)v;
            }
        }
    } else {
        size_t colon = authority.rfind(':');
        if (colon != std::string::npos && authority.find(':') == colon) {
            host = authority.substr(0, colon);
            const std::string p = authority.substr(colon + 1);
            if (!p.empty()) {
                char* ep = nullptr;
                long v = std::strtol(p.c_str(), &ep, 10);
                if (ep != p.c_str() && *ep == '\0' && v >= 0 && v <= 65535) port = (int)v;
            }
        } else {
            host = authority;
        }
    }
    host = lowerAscii(host);
    if (host.empty()) return out;
    out.hasHost = true;
    out.host = host;
    out.port = port;
    return out;
}

static int defaultPort(const std::string& scheme) {
    return scheme == "https" ? 443 : 80;
}

static bool hostAllowed(const std::string& url, const std::vector<std::string>& hosts) {
    ParsedUrl u = parseUrl(url);
    if (!u.hasScheme || !u.hasHost) return false;
    if (u.scheme != "http" && u.scheme != "https") return false;
    const int effectivePort = u.port >= 0 ? u.port : defaultPort(u.scheme);
    const std::string& host = u.host;
    for (const auto& entry : hosts) {
        if (entry.empty()) continue;
        if (entry == host) return true;
        const size_t colon = entry.rfind(':');
        if (colon != std::string::npos && colon > 0 && entry.find(':') == colon) {
            const std::string eHost = entry.substr(0, colon);
            const std::string ePortStr = entry.substr(colon + 1);
            if (eHost != host) continue;
            char* ep = nullptr;
            long ePort = std::strtol(ePortStr.c_str(), &ep, 10);
            if (ep != ePortStr.c_str() && *ep == '\0' && ePort == effectivePort) return true;
        } else {
            if (entry == "[" + host + "]" || entry == "[" + host + "]:" + std::to_string(effectivePort)) return true;
        }
    }
    return false;
}

static std::string urlHost(const std::string& url) {
    ParsedUrl u = parseUrl(url);
    return u.hasHost ? u.host : "";
}

// ---------------------------------------------------------------------------
// 请求 / WebView 配置模型（与 Kotlin FallbackRequest.toJson 完全对应）
// ---------------------------------------------------------------------------

namespace Code {
static const char* PAGE_SUCCESS = "PAGE_SUCCESS";
static const char* SUCCESS = "SUCCESS";
static const char* TIMEOUT_LOAD = "TIMEOUT_LOAD";
static const char* TIMEOUT_DOM = "TIMEOUT_DOM";
static const char* TIMEOUT_TOTAL = "TIMEOUT_TOTAL";
static const char* JS_BLOCKED = "JS_BLOCKED";
static const char* PAGE_ERROR = "PAGE_ERROR";
static const char* RENDER_GONE = "RENDER_GONE";
static const char* NO_FORM = "NO_FORM";
static const char* INJECT_FAILED = "INJECT_FAILED";
static const char* TIMEOUT_VERIFY = "TIMEOUT_VERIFY";
static const char* HTTP_TIMEOUT = "HTTP_TIMEOUT";
static const char* HTTP_NETWORK_ERROR = "HTTP_NETWORK_ERROR";
static const char* HTTP_UNEXPECTED_STATUS = "HTTP_UNEXPECTED_STATUS";
static const char* PASSWORD_WRONG = "PASSWORD_WRONG";
static const char* CAPTCHA = "CAPTCHA";
static const char* HOST_NOT_ALLOWED = "HOST_NOT_ALLOWED";
static const char* NO_WEBVIEW = "NO_WEBVIEW";
static const char* SSL_ERROR = "SSL_ERROR";
static const char* ACCOUNT_LOCKED = "ACCOUNT_LOCKED";
static const char* NOTIFICATION_DENIED = "NOTIFICATION_DENIED";
static const char* USER_CANCEL = "USER_CANCEL";
} // namespace Code

struct ExtraFieldDef {
    std::string selector;
    std::string value;
    std::string event = "change";
};

struct WebviewSuccessRule {
    bool present = false;
    std::vector<std::string> urlContains;
    std::vector<std::string> textContains;
};

struct WebviewFailRule {
    bool present = false;
    std::vector<std::string> textContains;
    std::string selectorExists;
};

struct WebviewConfig {
    bool enabled = false;
    std::string loginPageUrl;
    std::vector<std::string> allowedHosts;
    std::string usernameSelector;
    std::string passwordSelector;
    std::string submitSelector;
    std::string waitForSelector;
    std::string iframeSelector;
    std::vector<ExtraFieldDef> extraFields;
    WebviewSuccessRule success;
    WebviewFailRule fail;
    long long timeoutMs = 30000;
    int retry = 1;
};

struct RequestData {
    std::string requestId;
    std::string pluginId;
    std::string loginUrl;
    std::string username;
    std::string password;
    std::string isp;
    long long headlessTotalMs = 15000;
    long long activityTotalMs = 30000;
    std::string stage = "webview_headless";
    std::vector<std::string> allowedHosts;
    bool manualRequired = false;
    WebviewConfig cfg;
};

static WebviewConfig parseWebviewConfig(const JVal* o) {
    WebviewConfig c;
    if (o == nullptr || o->type != JVal::Type::Obj) return c;
    c.enabled = jBool(o, "enabled", false);
    c.loginPageUrl = jStr(o, "login_page_url");
    c.allowedHosts = jStrArray(o, "allowed_hosts");
    c.usernameSelector = jStr(o, "username_selector");
    c.passwordSelector = jStr(o, "password_selector");
    c.submitSelector = jStr(o, "submit_selector");
    c.waitForSelector = jStr(o, "wait_for_selector");
    c.iframeSelector = jStr(o, "iframe_selector");
    if (const JVal* extras = o->get("extra_fields"); extras && extras->type == JVal::Type::Arr) {
        for (const JVal& item : extras->arr) {
            if (item.type != JVal::Type::Obj) continue;
            ExtraFieldDef f;
            f.selector = jStr(&item, "selector");
            f.value = jStr(&item, "value");
            std::string ev = jStr(&item, "event", "change");
            f.event = trimCopy(ev).empty() ? "change" : ev;
            c.extraFields.push_back(std::move(f));
        }
    }
    if (const JVal* s = o->get("success"); s && s->type == JVal::Type::Obj) {
        c.success.present = jBool(s, "present", false);
        c.success.urlContains = jStrArray(s, "url_contains");
        c.success.textContains = jStrArray(s, "text_contains");
    }
    if (const JVal* f = o->get("fail"); f && f->type == JVal::Type::Obj) {
        c.fail.present = jBool(f, "present", false);
        c.fail.textContains = jStrArray(f, "text_contains");
        c.fail.selectorExists = jStr(f, "selector_exists");
    }
    c.timeoutMs = jLong(o, "timeout_ms", 30000);
    c.retry = (int)jLong(o, "retry", 1);
    return c;
}

static std::string webviewConfigToJson(const WebviewConfig& c) {
    std::string out = "{";
    out += "\"enabled\":" + std::string(c.enabled ? "true" : "false");
    out += ",\"login_page_url\":" + jsonString(c.loginPageUrl);
    out += ",\"allowed_hosts\":" + jsonStringList(c.allowedHosts);
    out += ",\"username_selector\":" + jsonString(c.usernameSelector);
    out += ",\"password_selector\":" + jsonString(c.passwordSelector);
    out += ",\"submit_selector\":" + jsonString(c.submitSelector);
    out += ",\"wait_for_selector\":" + jsonString(c.waitForSelector);
    out += ",\"iframe_selector\":" + jsonString(c.iframeSelector);
    out += ",\"extra_fields\":[";
    for (size_t i = 0; i < c.extraFields.size(); ++i) {
        if (i) out += ",";
        const auto& f = c.extraFields[i];
        out += "{\"selector\":" + jsonString(f.selector) +
               ",\"value\":" + jsonString(f.value) +
               ",\"event\":" + jsonString(f.event) + "}";
    }
    out += "],\"success\":{\"present\":" + std::string(c.success.present ? "true" : "false") +
           ",\"url_contains\":" + jsonStringList(c.success.urlContains) +
           ",\"text_contains\":" + jsonStringList(c.success.textContains) + "}";
    out += ",\"fail\":{\"present\":" + std::string(c.fail.present ? "true" : "false") +
           ",\"text_contains\":" + jsonStringList(c.fail.textContains) +
           ",\"selector_exists\":" + jsonString(c.fail.selectorExists) + "}";
    out += ",\"timeout_ms\":" + std::to_string(c.timeoutMs);
    out += ",\"retry\":" + std::to_string(c.retry) + "}";
    return out;
}

static RequestData parseRequest(const std::string& requestJson) {
    RequestData r;
    JVal root;
    if (!parseJson(requestJson, root) || root.type != JVal::Type::Obj) return r;
    r.requestId = jStr(&root, "requestId");
    r.pluginId = jStr(&root, "pluginId");
    r.loginUrl = jStr(&root, "loginUrl");
    r.username = jStr(&root, "username");
    r.password = jStr(&root, "password");
    r.isp = jStr(&root, "isp");
    r.headlessTotalMs = jLong(&root, "headlessTotalMs", 15000);
    r.activityTotalMs = jLong(&root, "activityTotalMs", 30000);
    std::string stage = jStr(&root, "stage", "webview_headless");
    r.stage = stage.empty() ? "webview_headless" : stage;
    r.allowedHosts = jStrArray(&root, "allowedHosts");
    r.manualRequired = jBool(&root, "manualRequired", false);
    const JVal* cfg = root.get("config");
    if (cfg == nullptr || cfg->type != JVal::Type::Obj) {
        JVal empty;
        empty.type = JVal::Type::Obj;
        r.cfg = parseWebviewConfig(&empty);
    } else {
        r.cfg = parseWebviewConfig(cfg);
    }
    return r;
}

struct Timeouts {
    long long totalMs = 15000;
    long long loadMs = 8000;
    long long domMs = 4000;
    long long verifyMs = 8000;
};

static Timeouts timeoutsFor(const RequestData& req, bool headless) {
    Timeouts t;
    const WebviewConfig& cfg = req.cfg;
    if (headless) {
        t.totalMs = clampLL(req.headlessTotalMs, 3000, 60000);
    } else if (req.manualRequired) {
        t.totalMs = clampLL(req.activityTotalMs, 10000, 180000);
    } else {
        const long long a = clampLL(req.activityTotalMs, 5000, 120000);
        const long long b = cfg.timeoutMs > 0 ? cfg.timeoutMs : a;
        t.totalMs = clampLL(std::min(a, b), 5000, 120000);
    }
    t.loadMs = std::min(headless ? 8000LL : 15000LL, t.totalMs);
    t.domMs = std::min(headless ? 4000LL : 8000LL, t.totalMs);
    t.verifyMs = std::min(headless ? 8000LL : 15000LL, t.totalMs);
    return t;
}

static std::vector<std::string> effectiveHosts(const RequestData& req) {
    std::vector<std::string> out;
    auto add = [&out](const std::string& raw) {
        std::string h = lowerAscii(trimCopy(raw));
        if (h.empty()) return;
        for (const auto& existing : out) {
            if (existing == h) return;
        }
        out.push_back(std::move(h));
    };
    for (const auto& h : req.allowedHosts) add(h);
    for (const auto& h : req.cfg.allowedHosts) add(h);
    if (out.empty()) {
        std::string h = urlHost(req.loginUrl);
        if (!h.empty()) add(h);
    }
    return out;
}

// ---------------------------------------------------------------------------
// Runner：页面执行器状态机
// ---------------------------------------------------------------------------

static const char* kDefaultCaptchaSelector =
    ".captcha, .slider-verify, .geetest_panel, .geetest_holder, .nc_wrapper, .nc-container, #nc_1_wrapper, [class*='captcha']";
static const long long kPollMs = 300;

static bool parseJsObject(const std::string& rawInput, JVal& out) {
    std::string trimmed = trimCopy(rawInput);
    if (trimmed.empty() || trimmed == "null" || trimmed == "\"\"") return false;
    std::string unwrapped = trimmed;
    if (!trimmed.empty() && trimmed[0] == '"') {
        JVal str;
        if (parseJson(trimmed, str) && str.type == JVal::Type::Str) {
            unwrapped = trimCopy(str.str);
        }
    }
    if (unwrapped.empty() || unwrapped == "null" || unwrapped == "\"\"") return false;
    JVal obj;
    if (!parseJson(unwrapped, obj) || obj.type != JVal::Type::Obj) return false;
    out = std::move(obj);
    return true;
}

class Runner {
public:
    explicit Runner(const std::string& requestJson)
        : req_(parseRequest(requestJson)),
          hosts_(effectiveHosts(req_)),
          timeouts_(timeoutsFor(req_, req_.stage == "webview_headless")),
          manualMode_(req_.manualRequired),
          retriesLeft_(std::max(0, std::min(5, req_.cfg.retry))),
          startedAt_(std::chrono::steady_clock::now()) {}

    std::string onEvent(const std::string& eventJson) {
        JVal ev;
        if (!parseJson(eventJson, ev) || ev.type != JVal::Type::Obj) return noneJson();
        const std::string type = jStr(&ev, "type");
        if (type == "start") return onStart();
        if (type == "stop") return onStop();
        const long long gen = jLong(&ev, "gen", -1);
        if (type == "total_timeout") return onTotalTimeout();
        if (type == "load_timeout") return onLoadTimeout(gen, jBool(&ev, "cancelled", false));
        if (type == "dom_timeout") return onDomTimeout(gen, jBool(&ev, "cancelled", false));
        if (type == "verify_timeout") return onVerifyTimeout(gen);
        if (type == "page_finished") return onPageFinished(gen);
        if (type == "should_override") {
            return onShouldOverride(jStr(&ev, "url"), jBool(&ev, "isMainFrame", true));
        }
        if (type == "main_error") {
            return onMainError(jBool(&ev, "isMainFrame", false),
                               (int)jLong(&ev, "errorCode", -1),
                               jBool(&ev, "cancelled", false));
        }
        if (type == "ssl_error") return onSslError(jStr(&ev, "url"));
        if (type == "render_gone") return onRenderGone();
        if (type == "dom_result") return onDomResult(gen, rawStringValue(&ev));
        if (type == "inject_result") return onInjectResult(gen, rawStringValue(&ev));
        if (type == "verify_result") return onVerifyResult(gen, rawStringValue(&ev));
        if (type == "manual_confirm") return onManualConfirm();
        if (type == "cancel") return onCancel();
        return noneJson();
    }

private:
    enum class Phase { Idle, Load, Dom, Inject, Verify, Manual, Finished };

    RequestData req_;
    std::vector<std::string> hosts_;
    Timeouts timeouts_;
    bool manualMode_ = false;

    Phase phase_ = Phase::Idle;
    uint64_t generation_ = 0;
    bool finished_ = false;
    int retriesLeft_ = 1;
    bool iframeFollowed_ = false;
    std::chrono::steady_clock::time_point verifyStartedAt_ = std::chrono::steady_clock::time_point{};
    bool selectorHit_ = false;
    int domNullCount_ = 0;
    std::chrono::steady_clock::time_point startedAt_;

    static std::string noneJson() {
        return "{\"action\":\"none\"}";
    }

    long long elapsedMs() const {
        using namespace std::chrono;
        return duration_cast<milliseconds>(steady_clock::now() - startedAt_).count();
    }

    long long sinceVerifyMs() const {
        using namespace std::chrono;
        return duration_cast<milliseconds>(steady_clock::now() - verifyStartedAt_).count();
    }

    static std::string rawStringValue(const JVal* ev) {
        const JVal* raw = ev->get("raw");
        if (raw == nullptr || raw->type != JVal::Type::Str) return std::string();
        return raw->str;
    }

    std::string loginHost() const {
        return urlHost(req_.loginUrl);
    }

    std::string finishJson(const std::string& code,
                           const std::string& detail,
                           bool hit,
                           bool addBlock = false,
                           const char* ssl = nullptr) const {
        using namespace std::chrono;
        const long long elapsed = duration_cast<milliseconds>(steady_clock::now() - startedAt_).count();
        const std::string logLine = "rid=" + req_.requestId +
            " stage=" + req_.stage + " method=" + req_.stage +
            " host=" + loginHost() + " result=" + code + " reason=" + detail +
            " selector_hit=" + (hit ? "1" : "0") + " elapsed_ms=" + std::to_string(elapsed);
        std::string out = "{\"action\":\"finish\",\"code\":" + jsonString(code) +
            ",\"detail\":" + jsonString(detail) +
            ",\"selectorHit\":" + std::string(hit ? "true" : "false") +
            ",\"logLine\":" + jsonString(logLine);
        if (addBlock) out += ",\"block\":true";
        if (ssl != nullptr) out += std::string(",\"ssl\":") + jsonString(ssl);
        out += "}";
        return out;
    }

    std::string finish(const std::string& code,
                       const std::string& detail,
                       bool hit,
                       bool addBlock = false,
                       const char* ssl = nullptr) {
        if (finished_) return noneJson();
        finished_ = true;
        ++generation_;
        phase_ = Phase::Finished;
        return finishJson(code, detail, hit, addBlock, ssl);
    }

    std::string loadAction(const std::string& url, long long timeoutMs, bool includeTotal) const {
        std::string out = "{\"action\":\"load\",\"url\":" + jsonString(url) +
            ",\"gen\":" + std::to_string(generation_) +
            ",\"timeoutMs\":" + std::to_string(timeoutMs);
        if (includeTotal) out += ",\"totalMs\":" + std::to_string(timeouts_.totalMs);
        out += "}";
        return out;
    }

    std::string domAction() const {
        return "{\"action\":\"dom\",\"gen\":" + std::to_string(generation_) +
            ",\"timeoutMs\":" + std::to_string(timeouts_.domMs) +
            ",\"js\":" + jsonString(buildDomJs()) + "}";
    }

    std::string pollDomAction() const {
        return "{\"action\":\"poll_dom\",\"delayMs\":" + std::to_string(kPollMs) +
            ",\"gen\":" + std::to_string(generation_) +
            ",\"js\":" + jsonString(buildDomJs()) + "}";
    }

    std::string injectAction() const {
        return "{\"action\":\"inject\",\"gen\":" + std::to_string(generation_) +
            ",\"js\":" + jsonString(buildInjectJs()) + "}";
    }

    std::string verifyAction() const {
        return "{\"action\":\"verify\",\"gen\":" + std::to_string(generation_) +
            ",\"timeoutMs\":" + std::to_string(timeouts_.verifyMs) +
            ",\"js\":" + jsonString(buildVerifyJs()) + "}";
    }

    std::string pollVerifyAction() const {
        return "{\"action\":\"poll_verify\",\"delayMs\":" + std::to_string(kPollMs) +
            ",\"gen\":" + std::to_string(generation_) +
            ",\"js\":" + jsonString(buildVerifyJs()) + "}";
    }

    std::string manualAction() const {
        return "{\"action\":\"manual\"}";
    }

    static bool isRetryable(const std::string& code) {
        return code == Code::TIMEOUT_LOAD || code == Code::PAGE_ERROR || code == Code::TIMEOUT_DOM;
    }

    std::string fail(const std::string& code,
                     const std::string& detail,
                     bool hit,
                     bool cancelled = false,
                     bool addBlock = false) {
        if (finished_) return noneJson();
        if (isRetryable(code) && retriesLeft_ > 0 && !cancelled &&
            elapsedMs() < timeouts_.totalMs - 1500) {
            --retriesLeft_;
            iframeFollowed_ = false;
            selectorHit_ = false;
            ++generation_;
            phase_ = Phase::Load;
            return loadAction(req_.loginUrl, timeouts_.loadMs, false);
        }
        return finish(code, detail, hit, addBlock);
    }

    static std::string classifyFailText(const std::string& matched) {
        const std::string t = lowerAscii(matched);
        if (t.find("验证码") != std::string::npos || t.find("滑块") != std::string::npos ||
            t.find("captcha") != std::string::npos || t.find("slide") != std::string::npos) {
            return Code::CAPTCHA;
        }
        if (t.find("锁定") != std::string::npos || t.find("冻结") != std::string::npos ||
            t.find("停用") != std::string::npos || t.find("欠费") != std::string::npos) {
            return Code::ACCOUNT_LOCKED;
        }
        return Code::PASSWORD_WRONG;
    }

    std::string onStart() {
        if (finished_) return noneJson();
        ++generation_;
        phase_ = Phase::Load;
        if (!hostAllowed(req_.loginUrl, hosts_)) {
            return finish(Code::HOST_NOT_ALLOWED, "login_url_host", false);
        }
        return loadAction(req_.loginUrl, timeouts_.loadMs, true);
    }

    std::string onStop() {
        if (finished_) return noneJson();
        finished_ = true;
        ++generation_;
        phase_ = Phase::Finished;
        return noneJson();
    }

    std::string onPageFinished(long long gen) {
        if (finished_ || gen < 0 || (uint64_t)gen != generation_ || phase_ != Phase::Load) return noneJson();
        phase_ = Phase::Dom;
        domNullCount_ = 0;
        return domAction();
    }

    std::string onLoadTimeout(long long gen, bool cancelled) {
        if (finished_ || gen < 0 || (uint64_t)gen != generation_ || phase_ != Phase::Load) return noneJson();
        return fail(Code::TIMEOUT_LOAD, "load_timeout", selectorHit_, cancelled);
    }

    std::string onDomTimeout(long long gen, bool cancelled) {
        if (finished_ || gen < 0 || (uint64_t)gen != generation_ || phase_ != Phase::Dom) return noneJson();
        return fail(Code::TIMEOUT_DOM, "dom_timeout", selectorHit_, cancelled);
    }

    std::string onVerifyTimeout(long long gen) {
        if (finished_ || gen < 0 || (uint64_t)gen != generation_ || phase_ != Phase::Verify) return noneJson();
        return fail(Code::TIMEOUT_VERIFY, "verify_timeout", selectorHit_);
    }

    std::string onDomResult(long long gen, const std::string& raw) {
        if (finished_ || gen < 0 || (uint64_t)gen != generation_ || phase_ != Phase::Dom) return noneJson();
        JVal obj;
        if (!parseJsObject(raw, obj)) {
            ++domNullCount_;
            if (domNullCount_ >= 12) {
                return fail(Code::JS_BLOCKED, "readystate_null", selectorHit_);
            }
            return pollDomAction();
        }
        domNullCount_ = 0;
        if (jBool(&obj, "ok", false)) {
            return beginInject();
        }
        return pollDomAction();
    }

    std::string beginInject() {
        phase_ = Phase::Inject;
        return injectAction();
    }

    std::string onInjectResult(long long gen, const std::string& raw) {
        if (finished_ || gen < 0 || (uint64_t)gen != generation_ || phase_ != Phase::Inject) return noneJson();
        JVal obj;
        if (!parseJsObject(raw, obj)) {
            return fail(Code::JS_BLOCKED, "inject_null", selectorHit_);
        }
        const std::string err = jStr(&obj, "error");
        if (err == "CROSS_ORIGIN") {
            const std::string src = jStr(&obj, "src");
            if (!iframeFollowed_ && !trimCopy(src).empty()) {
                iframeFollowed_ = true;
                if (!hostAllowed(src, hosts_)) {
                    return finish(Code::HOST_NOT_ALLOWED, "iframe_host", selectorHit_);
                }
                ++generation_;
                phase_ = Phase::Load;
                return loadAction(src, std::max(1000LL, timeouts_.domMs), false);
            }
            return fail(Code::NO_FORM, "iframe_cross", selectorHit_);
        }
        if (!err.empty()) {
            const std::string code = err == "INJECT_FAILED" ? Code::INJECT_FAILED : Code::NO_FORM;
            return fail(code, lowerAscii(err), selectorHit_);
        }
        selectorHit_ = jBool(&obj, "selectorHit", false) || jBool(&obj, "submitHit", false);
        if (manualMode_) {
            phase_ = Phase::Manual;
            return manualAction();
        }
        phase_ = Phase::Verify;
        verifyStartedAt_ = std::chrono::steady_clock::now();
        return verifyAction();
    }

    std::string onVerifyResult(long long gen, const std::string& raw) {
        if (finished_ || gen < 0 || (uint64_t)gen != generation_ || phase_ != Phase::Verify) return noneJson();
        JVal obj;
        if (!parseJsObject(raw, obj)) {
            return pollVerifyAction();
        }
        const std::string href = jStr(&obj, "href");
        const std::string text = jStr(&obj, "text");
        const bool cap = jBool(&obj, "cap", false);
        for (const auto& t : req_.cfg.fail.textContains) {
            if (!t.empty() && containsIgnoreCase(text, t)) {
                return finish(classifyFailText(t), "fail_text", selectorHit_);
            }
        }
        if (cap) {
            return finish(Code::CAPTCHA, "captcha_selector", selectorHit_);
        }
        const bool successPresent = req_.cfg.success.present ||
            !req_.cfg.success.urlContains.empty() || !req_.cfg.success.textContains.empty();
        if (successPresent) {
            bool urlOk = false;
            for (const auto& u : req_.cfg.success.urlContains) {
                if (!u.empty() && containsIgnoreCase(href, u)) { urlOk = true; break; }
            }
            bool textOk = false;
            for (const auto& t : req_.cfg.success.textContains) {
                if (!t.empty() && containsIgnoreCase(text, t)) { textOk = true; break; }
            }
            if (urlOk || textOk) {
                return finish(Code::PAGE_SUCCESS, "success_rule", selectorHit_);
            }
        } else if (sinceVerifyMs() >= 1200) {
            return finish(Code::PAGE_SUCCESS, "no_success_rule", selectorHit_);
        }
        return pollVerifyAction();
    }

    std::string onManualConfirm() {
        if (finished_) return noneJson();
        if (phase_ != Phase::Manual) return noneJson();
        return finish(Code::PAGE_SUCCESS, "manual_confirm", selectorHit_);
    }

    std::string onTotalTimeout() {
        if (finished_) return noneJson();
        return finish(Code::TIMEOUT_TOTAL, "total_timeout", selectorHit_);
    }

    std::string onCancel() {
        if (finished_) return noneJson();
        return finish(Code::USER_CANCEL, "cancelled", selectorHit_);
    }

    std::string onRenderGone() {
        if (finished_) return noneJson();
        return finish(Code::RENDER_GONE, "render_gone", selectorHit_);
    }

    std::string onMainError(bool isMainFrame, int errorCode, bool cancelled) {
        if (finished_ || !isMainFrame) return noneJson();
        if (errorCode == -3) return noneJson();
        if (phase_ == Phase::Verify || phase_ == Phase::Manual) return noneJson();
        return fail(Code::PAGE_ERROR, "main_frame_error", selectorHit_, cancelled);
    }

    std::string onShouldOverride(const std::string& url, bool isMainFrame) {
        if (finished_) return "{\"action\":\"none\",\"block\":true}";
        if (!isMainFrame) return "{\"action\":\"none\",\"block\":false}";
        ParsedUrl u = parseUrl(url);
        if (!u.hasScheme || (u.scheme != "http" && u.scheme != "https")) {
            return "{\"action\":\"none\",\"block\":true}";
        }
        if (hostAllowed(url, hosts_)) {
            return "{\"action\":\"none\",\"block\":false}";
        }
        if (phase_ == Phase::Inject || phase_ == Phase::Verify || phase_ == Phase::Manual) {
            return "{\"action\":\"none\",\"block\":false}";
        }
        return fail(Code::HOST_NOT_ALLOWED, "url_host_denied", selectorHit_, false, true);
    }

    std::string onSslError(const std::string& url) {
        // 证书错误一律不放行：即便在 allowed_hosts 白名单里也不自动 proceed，
        // 避免中间人证书被无条件信任。登录主页证书异常直接终止并返回 SSL_ERROR，
        // 其他子资源证书异常由 WebView cancel 掉。
        if (finished_) {
            return "{\"action\":\"none\",\"ssl\":\"cancel\"}";
        }
        const std::string uHost = urlHost(url);
        if (hostAllowed(url, hosts_) || (!uHost.empty() && uHost == loginHost())) {
            return finish(Code::SSL_ERROR, "ssl_error", selectorHit_, false, "cancel");
        }
        return "{\"action\":\"none\",\"ssl\":\"cancel\"}";
    }

    std::string capSelector() const {
        const std::string configured = trimCopy(req_.cfg.fail.selectorExists);
        return configured.empty() ? std::string(kDefaultCaptchaSelector) : configured;
    }

    std::string buildDomJs() const {
        const std::string waitSel = iframeFollowed_ ? "" : req_.cfg.waitForSelector;
        const std::string iframeSel = iframeFollowed_ ? "" : req_.cfg.iframeSelector;
        const std::string allowedHostsJson = jsonStringList(hosts_);
        std::string out = R"DOMJS((function(){
  try {
    var r = String(document.readyState || '');
    var waitSel = )DOMJS";
        out += jsonString(waitSel);
        out += R"DOMJS(;
    var iframeSel = )DOMJS";
        out += jsonString(iframeSel);
        out += R"DOMJS(;
    var userSel = )DOMJS";
        out += jsonString(req_.cfg.usernameSelector);
        out += R"DOMJS(;
    var passSel = )DOMJS";
        out += jsonString(req_.cfg.passwordSelector);
        out += R"DOMJS(;
    var allowedHosts = )DOMJS";
        out += allowedHostsJson;
        out += R"DOMJS(;
    function frameUrl(fr){
      var s = '';
      try {
        s = String(fr.src || '');
        if (!s || s === 'about:blank') {
          s = String(fr.getAttribute('data-src') || fr.getAttribute('data-url') || '');
        }
      } catch(e) {}
      if (s) { try { return new URL(s, location.href).href; } catch(e) {} }
      return s;
    }
    function hostOk(src){
      try {
        var u = new URL(src, location.href);
        if (u.protocol !== 'http:' && u.protocol !== 'https:') return false;
        var h = String(u.hostname || '').toLowerCase();
        var p = String(u.port || (u.protocol === 'https:' ? '443' : '80'));
        var hp = h + ':' + p;
        for (var i = 0; i < allowedHosts.length; i++) {
          var e = String(allowedHosts[i] || '').toLowerCase();
          if (e === h || e === hp || e === '[' + h + ']' || e === '[' + h + ']:' + p) return true;
        }
      } catch(e) {}
      return false;
    }
    function usable(el){
      if(!el) return false;
      var t = String(el.tagName || '').toLowerCase();
      if(t === 'input' && String(el.type || '').toLowerCase() === 'hidden') return false;
      if(el.disabled) return false;
      try {
        var w = (el.ownerDocument && el.ownerDocument.defaultView) || window;
        var p = el;
        while(p && p.nodeType === 1){
          var cs = w.getComputedStyle ? w.getComputedStyle(p) : null;
          if(cs && (cs.display === 'none' || cs.visibility === 'hidden' || cs.visibility === 'collapse')) return false;
          p = p.parentElement;
        }
      } catch(e) {}
      return true;
    }
    function pick(root, sel){
      if(!sel) return null;
      var list = null; try { list = root.querySelectorAll(sel); } catch(e) { return null; }
      for(var i = 0; i < list.length; i++){ if(usable(list[i])) return list[i]; }
      return null;
    }
    function hasForm(doc){
      var p = passSel ? pick(doc, passSel) : null;
      var u = userSel ? pick(doc, userSel) : null;
      if(passSel && userSel) return !!(p && u);
      if(passSel) return !!p;
      if(userSel) return !!u;
      return true;
    }
    var waitOk = true;
    if (waitSel) {
      try { waitOk = !!document.querySelector(waitSel); } catch(e) { waitOk = false; }
    } else {
      waitOk = (r === 'complete' || r === 'interactive');
    }
    if (!waitOk) return JSON.stringify({ready: r, ok: false});
    var doc = document;
    if (iframeSel) {
      var fr = null;
      try { fr = document.querySelector(iframeSel); } catch(e) {}
      if (fr) {
        var fd = null;
        var cross = false;
        try { fd = fr.contentDocument; if (!fd) cross = true; } catch(e) { cross = true; }
        var fu = frameUrl(fr);
        if (cross) {
          // 跨域 iframe：交给 inject 阶段读取 src/data-src 后顶层跳转（仍由 hostOk 决定是否允许）
          return JSON.stringify({ready: r, ok: true});
        }
        if (hasForm(fd)) return JSON.stringify({ready: r, ok: true});
        var rawSrc = '';
        try { rawSrc = String(fr.getAttribute('src') || ''); } catch(e) {}
        if ((!rawSrc || rawSrc === 'about:blank') && fu && fu !== 'about:blank' && hostOk(fu)) {
          // 懒加载 iframe：原生 src 为空，data-src 指向登录页，交给 inject 顶层跳转
          return JSON.stringify({ready: r, ok: true});
        }
        return JSON.stringify({ready: r, ok: false});
      }
    }
    if (hasForm(doc)) return JSON.stringify({ready: r, ok: true});
    // 未配置 iframe_selector 时也自动查找同源 iframe；跨域且主机在白名单内的 iframe 交给 inject 跟随。
    try {
      var frs = document.querySelectorAll('iframe,frame');
      for (var i = 0; i < frs.length; i++) {
        var cd = null;
        try { cd = frs[i].contentDocument; } catch(e) { cd = null; }
        if (cd) {
          if (hasForm(cd)) return JSON.stringify({ready: r, ok: true});
        } else {
          var u = frameUrl(frs[i]);
          if (u && u !== 'about:blank' && hostOk(u)) return JSON.stringify({ready: r, ok: true});
        }
      }
    } catch(e) {}
    return JSON.stringify({ready: r, ok: false});
  } catch(e) {
    return JSON.stringify({ready: '', ok: false});
  }
})())DOMJS";
        return out;
    }

    std::string buildInjectJs() const {
        std::string extraJson = "[";
        for (size_t i = 0; i < req_.cfg.extraFields.size(); ++i) {
            if (i) extraJson += ",";
            const auto& f = req_.cfg.extraFields[i];
            extraJson += "{\"selector\":" + jsonString(f.selector) +
                         ",\"value\":" + jsonString(f.value) +
                         ",\"event\":" + jsonString(f.event) + "}";
        }
        extraJson += "]";
        const std::string allowedHostsJson = jsonStringList(hosts_);
        const std::string iframeSel = iframeFollowed_ ? "" : req_.cfg.iframeSelector;
        std::string out = R"INJJS((function(){
  try {
    var extra = )INJJS";
        out += extraJson;
        out += R"INJJS(;
    var allowedHosts = )INJJS";
        out += allowedHostsJson;
        out += R"INJJS(;
    var userSel = )INJJS";
        out += jsonString(req_.cfg.usernameSelector);
        out += R"INJJS(;
    var passSel = )INJJS";
        out += jsonString(req_.cfg.passwordSelector);
        out += R"INJJS(;
    var submitSel = )INJJS";
        out += jsonString(req_.cfg.submitSelector);
        out += R"INJJS(;
    var manualMode = )INJJS";
        out += manualMode_ ? "true" : "false";
        out += R"INJJS(;
    var loginUser = )INJJS";
        out += jsonString(req_.username);
        out += R"INJJS(;
    var loginPass = )INJJS";
        out += jsonString(req_.password);
        out += R"INJJS(;
    var isp = )INJJS";
        out += jsonString(req_.isp);
        out += R"INJJS(;
    function expand(v){
      var s = String(v == null ? '' : v);
      s = s.split('${isp}').join(isp);
      s = s.split('${username}').join(loginUser);
      s = s.split('${password}').join(loginPass);
      return s;
    }
    function usable(el){
      if(!el) return false;
      var t = String(el.tagName || '').toLowerCase();
      if(t === 'input' && String(el.type || '').toLowerCase() === 'hidden') return false;
      if(el.disabled) return false;
      try {
        var w = (el.ownerDocument && el.ownerDocument.defaultView) || window;
        var p = el;
        while(p && p.nodeType === 1){
          var cs = w.getComputedStyle ? w.getComputedStyle(p) : null;
          if(cs && (cs.display === 'none' || cs.visibility === 'hidden' || cs.visibility === 'collapse')) return false;
          p = p.parentElement;
        }
      } catch(e) {}
      return true;
    }
    function scoreField(el, isUser){
      var attrs = ' ' + String((el.name || '') + ' ' + (el.id || '') + ' ' +
        (el.getAttribute ? (el.getAttribute('autocomplete') || '') : '') + ' ' +
        (el.getAttribute ? (el.getAttribute('placeholder') || '') : '') + ' ' +
        (el.getAttribute ? (el.getAttribute('aria-label') || '') : '') + ' ' +
        String(el.className || '')).toLowerCase() + ' ';
      var sc = 0;
      var tp = String(el.type || 'text').toLowerCase();
      if(isUser){
        if(/(username|user|account|login|uname|student|学号|账号|用户|手机|email|邮箱)/.test(attrs)) sc += 8;
        if((el.getAttribute && (el.getAttribute('autocomplete') || '').toLowerCase()) === 'username') sc += 6;
        if(/search|搜索|captcha|verify|验证码|code/.test(attrs)) sc -= 8;
        if(tp === 'password' || tp === 'hidden' || tp === 'checkbox' || tp === 'radio' || tp === 'submit' || tp === 'button' || tp === 'file' || tp === 'image') sc -= 20;
        else sc += 1;
      } else {
        if(tp === 'password') sc += 10;
        if(/password|passwd|pwd|密码/.test(attrs)) sc += 4;
        if(tp !== 'password') sc -= 10;
      }
      return sc;
    }
    function pick(root, sel, isUser, strict){
      if(!sel) return null;
      var list = null; try { list = root.querySelectorAll(sel); } catch(e) { return null; }
      var best = null, bestScore = -9999, fallback = null;
      for (var i = 0; i < list.length; i++) {
        var el = list[i];
        if (!fallback) fallback = el;
        if (!usable(el)) continue;
        var sc = scoreField(el, isUser);
        if (sc > bestScore) { best = el; bestScore = sc; }
      }
      if (best) return best;
      return strict ? null : fallback;
    }
    function hostOk(src){
      try {
        var u = new URL(src, location.href);
        if (u.protocol !== 'http:' && u.protocol !== 'https:') return false;
        var h = String(u.hostname || '').toLowerCase();
        var p = String(u.port || (u.protocol === 'https:' ? '443' : '80'));
        var hp = h + ':' + p;
        for (var i = 0; i < allowedHosts.length; i++) {
          var e = String(allowedHosts[i] || '').toLowerCase();
          if (e === h || e === hp || e === '[' + h + ']' || e === '[' + h + ']:' + p) return true;
        }
      } catch(e) {}
      return false;
    }
    function frameUrl(fr){
      var s = '';
      try {
        s = String(fr.src || '');
        if (!s || s === 'about:blank') {
          s = String(fr.getAttribute('data-src') || fr.getAttribute('data-url') || '');
        }
      } catch(e) {}
      if (s) { try { return new URL(s, location.href).href; } catch(e) {} }
      return s;
    }
    function docHasForm(doc){
      return !!(pick(doc, passSel, false, true) && pick(doc, userSel, true, true));
    }
    var d = document;
    var iframeSel = )INJJS";
        out += jsonString(iframeSel);
        out += R"INJJS(;
    var configuredFrame = false;
    if (iframeSel) {
      var fr = null; try { fr = document.querySelector(iframeSel); } catch(e) { fr = null; }
      if (fr) {
        configuredFrame = true;
        var cross = false;
        try { d = fr.contentDocument; if (!d) cross = true; }
        catch(e) { cross = true; }
        if (cross) {
          var cu = frameUrl(fr);
          if (cu && cu !== 'about:blank') return JSON.stringify({error:'CROSS_ORIGIN', src: cu});
          return JSON.stringify({error:'NO_FORM'});
        }
        if (!docHasForm(d)) {
          var fu = frameUrl(fr);
          var rawSrc = '';
          try { rawSrc = String(fr.getAttribute('src') || ''); } catch(e) {}
          // 懒加载/空白 iframe（src 为空或 about:blank，但 data-src 指向白名单登录页）改为顶层加载。
          if (fu && fu !== 'about:blank' && (!rawSrc || rawSrc === 'about:blank') && hostOk(fu)) {
            return JSON.stringify({error:'CROSS_ORIGIN', src: fu});
          }
        }
      }
    }
    if (!configuredFrame && !docHasForm(d)) {
      // 未配置 iframe_selector：先尝试同源 iframe；跨域时只在主机位于白名单时跳转。
      var frs = [];
      try { frs = document.querySelectorAll('iframe,frame'); } catch(e) {}
      var switched = false;
      for (var fi = 0; fi < frs.length; fi++) {
        var cd = null;
        try { cd = frs[fi].contentDocument; } catch(e) { cd = null; }
        if (cd) {
          if (docHasForm(cd)) { d = cd; switched = true; break; }
          continue;
        }
        var fsrc = frameUrl(frs[fi]);
        if (fsrc && fsrc !== 'about:blank' && hostOk(fsrc)) return JSON.stringify({error:'CROSS_ORIGIN', src:fsrc});
      }
      if (!switched && !docHasForm(d)) return JSON.stringify({error:'NO_FORM'});
    }
    function setVal(el, val){
      try { el.focus(); } catch(e) {}
      try {
        var tag = String(el.tagName || '').toLowerCase();
        var proto = tag === 'textarea' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
        var desc = Object.getOwnPropertyDescriptor(proto, 'value');
        if (desc && desc.set) desc.set.call(el, val); else el.value = val;
      } catch(e) { try { el.value = val; } catch(_) {} }
      try { el.dispatchEvent(new Event('input', {bubbles:true})); } catch(e) {}
      try { el.dispatchEvent(new Event('change', {bubbles:true})); } catch(e) {}
    }
    var p = pick(d, passSel, false, true);
    var u = null;
    if (p && p.form) u = pick(p.form, userSel, true, true);
    if (!u && p) {
      // React/Vue 表单常不使用 <form>：从密码框向上找最近同时包含账号框的容器。
      var box = p.parentElement;
      for (var depth = 0; depth < 4 && box && !u; depth++, box = box.parentElement) {
        u = pick(box, userSel, true, true);
      }
    }
    if (!u) u = pick(d, userSel, true, true);
    if (!p) p = pick(d, passSel, false, true);
    if (!u || !p) return JSON.stringify({error:'NO_FORM'});
    setVal(u, loginUser);
    setVal(p, loginPass);
    var selectorHit = true;
    for (var i = 0; i < extra.length; i++) {
      var ef = extra[i];
      var el = pick(d, ef.selector, false, false);
      if (!el) continue;
      var val = expand(ef.value);
      var tag = String(el.tagName || '').toLowerCase();
      var type = String(el.type || '').toLowerCase();
      var evName = ef.event || 'change';
      try {
        if (tag === 'select') {
          el.value = val;
          if (el.value !== val) {
            for (var k = 0; k < el.options.length; k++) {
              if (el.options[k].value === val || el.options[k].text === val) { el.selectedIndex = k; break; }
            }
          }
          el.dispatchEvent(new Event('input', {bubbles:true}));
          el.dispatchEvent(new Event(evName, {bubbles:true}));
          if (evName === 'click') el.click();
        } else if (type === 'radio') {
          if (!val || val === 'true' || el.value === val) {
            el.checked = true;
            el.dispatchEvent(new Event('change', {bubbles:true}));
            if (evName === 'click') { try { el.click(); } catch(e) {} }
          }
        } else if (type === 'checkbox') {
          var on = (val === '' || val === 'true' || val === '1' || val === el.value);
          if (on !== !!el.checked) {
            if (evName === 'click') { try { el.click(); } catch(e) { el.checked = on; el.dispatchEvent(new Event('change', {bubbles:true})); } }
            else { el.checked = on; el.dispatchEvent(new Event('change', {bubbles:true})); }
          }
        } else {
          setVal(el, val);
          if (evName === 'click') { try { el.click(); } catch(e) {} }
        }
      } catch(e) {}
    }
    var form = (p && p.form) || (u && u.form) || null;
    if (!form && p && p.closest) { try { form = p.closest('form'); } catch(e) {} }
    if (manualMode) {
      // 手动验证模式：只预填账号密码/额外字段，不自动提交，把页面交给用户完成验证码后手动登录。
      return JSON.stringify({ok:true, selectorHit:selectorHit, submitHit:false, manual:true});
    }
    function clickable(el){
      if(!el || el.disabled) return false;
      try {
        var w = (el.ownerDocument && el.ownerDocument.defaultView) || window;
        var cs = w.getComputedStyle ? w.getComputedStyle(el) : null;
        if(cs && (cs.display === 'none' || cs.visibility === 'hidden')) return false;
      } catch(e) {}
      if(el.getAttribute && el.getAttribute('aria-disabled') === 'true') return false;
      return true;
    }
    function submitText(el){
      return String((el.innerText || el.value || (el.getAttribute && (el.getAttribute('aria-label') || el.getAttribute('title'))) || '')).replace(/\s+/g, ' ').trim();
    }
    function submitScore(el){
      if(!clickable(el)) return -999;
      var tag = String(el.tagName || '').toLowerCase();
      var type = String(el.type || '').toLowerCase();
      var txt = submitText(el);
      var cls = String(el.className || '') + ' ' + String(el.id || '');
      var sc = 0;
      try { if (form && (el.form === form || (form.contains && form.contains(el)))) sc += 12; } catch(e) {}
      if (tag === 'button' || tag === 'input') sc += 4;
      if (type === 'submit' || type === 'image' || (tag === 'button' && !type)) sc += 4;
      if (txt.length > 0 && txt.length <= 24 && /(登\s*录|登\s*陆|认证|提交|确定|进入|继续|next|login|sign\s*in|sign-in|submit|continue)/i.test(txt)) sc += 8;
      if (txt.length > 32) sc -= 6;
      if (/(注册|找回|忘记|取消|返回|重置|register|forgot|reset|cancel|back|close|关闭)/i.test(txt)) sc -= 12;
      if (/(captcha|verify|send|获取|发送|验证码)/i.test(txt)) sc -= 10;
      if (/(btn|button|submit|login)/i.test(cls)) sc += 3;
      try { if (el.closest && el.closest('nav,header,footer')) sc -= 4; } catch(e) {}
      return sc;
    }
    var submitHit = false;
    var sub = null;
    var bestScore = -9999;
    var seenSubmit = [];
    function considerSubmit(el, minScore, preferTie){
      if (!el || seenSubmit.indexOf(el) >= 0) return;
      seenSubmit.push(el);
      var sc = submitScore(el);
      if (sc < minScore || sc <= -900) return;
      if (sc > bestScore || (preferTie && sc === bestScore)) { bestScore = sc; sub = el; }
    }
    if (submitSel) {
      var fixed = [];
      try { fixed = d.querySelectorAll(submitSel); } catch(e) {}
      for (var si = 0; si < fixed.length && si < 80; si++) considerSubmit(fixed[si], -899, false);
    }
    function addHeuristicSubmit(root){
      if (!root) return;
      var sel = "button, input[type='submit'], input[type='image'], input[type='button'], [role='button'], a[role='button'], a[class*='btn'], a[class*='login'], a[class*='submit'], div[class*='login-btn'], span[class*='login-btn'], div[class*='submit-btn'], span[class*='submit-btn'], [class*='btn-login'], [class*='signin-btn'], [class*='login-button']";
      try {
        var list = root.querySelectorAll(sel);
        for (var i = 0; i < list.length && i < 120; i++) {
          // 启发式候选至少要有登录按钮特征分（>=8），避免标题栏/搜索等无关按钮压过登录按钮。
          considerSubmit(list[i], 8, true);
        }
      } catch(e) {}
    }
    if (form) addHeuristicSubmit(form);
    addHeuristicSubmit(d);
    if (sub) {
      submitHit = true;
      try { sub.click(); } catch(e) { try { sub.dispatchEvent(new MouseEvent('click', {bubbles:true, cancelable:true})); } catch(_) {} }
    } else if (form) {
      try { if (form.requestSubmit) form.requestSubmit(); else HTMLFormElement.prototype.submit.call(form); } catch(e) { return JSON.stringify({error:'INJECT_FAILED'}); }
    } else {
      return JSON.stringify({error:'NO_FORM'});
    }
    return JSON.stringify({ok:true, selectorHit:selectorHit, submitHit:submitHit});
  } catch(e) {
    return JSON.stringify({error:'INJECT_FAILED'});
  }
})())INJJS";
        return out;
    }

    std::string buildVerifyJs() const {
        std::string out = R"VERJS((function(){
  try {
    function shown(el){
      if(!el) return false;
      try {
        var w = (el.ownerDocument && el.ownerDocument.defaultView) || window;
        var p = el;
        while(p && p.nodeType === 1){
          var cs = w.getComputedStyle ? w.getComputedStyle(p) : null;
          if(cs && (cs.display === 'none' || cs.visibility === 'hidden' || cs.visibility === 'collapse' || parseFloat(cs.opacity) === 0)) return false;
          p = p.parentElement;
        }
      } catch(e) {}
      try {
        if (el.getClientRects && el.getClientRects().length === 0 && el.offsetWidth === 0 && el.offsetHeight === 0) return false;
      } catch(e) {}
      return true;
    }
    var docs = [document];
    try {
      var frs = document.querySelectorAll('iframe,frame');
      for (var fi = 0; fi < frs.length && fi < 6; fi++) {
        try {
          var cd = frs[fi].contentDocument;
          if (cd && cd.body) docs.push(cd);
        } catch(e) {}
      }
    } catch(e) {}
    var hrefs = [];
    var texts = [];
    var cap = false;
    var sel = )VERJS";
        out += jsonString(capSelector());
        out += R"VERJS(;
    for (var di = 0; di < docs.length; di++) {
      var doc = docs[di];
      try { hrefs.push(String(doc.location ? doc.location.href : '')); } catch(e) {}
      try {
        var t = String(doc.body ? doc.body.innerText : '');
        if (t) texts.push(t.slice(0, 4000));
      } catch(e) {}
      if (!cap && sel) {
        try {
          var nodes = doc.querySelectorAll(sel);
          for (var i = 0; i < nodes.length; i++) { if (shown(nodes[i])) { cap = true; break; } }
        } catch(e) {}
      }
    }
    return JSON.stringify({
      href: hrefs.filter(function(h){ return !!h; }).join('\n'),
      text: texts.join('\n').slice(0, 8000),
      cap: cap
    });
  } catch(e) {
    return JSON.stringify({href: '', text: '', cap: false});
  }
})())VERJS";
        return out;
    }
};

std::mutex g_runnerMutex;
std::unordered_map<long long, std::unique_ptr<Runner>> g_runners;
std::atomic<long long> g_nextRunnerId{1};

// ---------------------------------------------------------------------------
// PendingFallbackStore（C++ 状态 + 条件变量等待）
// ---------------------------------------------------------------------------

struct Pending {
    std::string requestId;
    std::string requestJson;
    std::string state = "CREATED";
    bool cancelled = false;
    bool hasResult = false;
    std::string resultCode;
    std::string resultDetail;
    bool selectorHit = false;
    bool headlessDone = false;
    bool activityDone = false;
    bool cancelDone = false;
};

std::mutex g_pendingMutex;
std::condition_variable g_pendingCv;
std::shared_ptr<Pending> g_pending;

static std::shared_ptr<Pending> pendingLocked(const std::string& requestId) {
    if (!g_pending || g_pending->requestId != requestId) return nullptr;
    return g_pending;
}

static std::string codeResultJson(bool hasCode, const std::string& code) {
    return std::string("{\"code\":") + (hasCode ? jsonString(code) : std::string("null")) + "}";
}

} // namespace

// ---------------------------------------------------------------------------
// Runner 公共 API
// ---------------------------------------------------------------------------

long long fallbackRunnerCreate(const std::string& requestJson) {
    try {
        std::unique_ptr<Runner> runner(new Runner(requestJson));
        long long id = g_nextRunnerId.fetch_add(1);
        if (id <= 0) id = g_nextRunnerId.fetch_add(1);
        std::lock_guard<std::mutex> lock(g_runnerMutex);
        g_runners.emplace(id, std::move(runner));
        return id;
    } catch (...) {
        return 0;
    }
}

std::string fallbackRunnerEvent(long long handle, const std::string& eventJson) {
    std::lock_guard<std::mutex> lock(g_runnerMutex);
    auto it = g_runners.find(handle);
    if (it == g_runners.end() || !it->second) return "{\"action\":\"none\"}";
    try {
        return it->second->onEvent(eventJson);
    } catch (...) {
        return "{\"action\":\"none\"}";
    }
}

bool fallbackRunnerDestroy(long long handle) {
    std::lock_guard<std::mutex> lock(g_runnerMutex);
    return g_runners.erase(handle) > 0;
}

std::string fallbackTimeoutsJson(const std::string& requestJson, bool headless) {
    RequestData req = parseRequest(requestJson);
    Timeouts t = timeoutsFor(req, headless);
    return "{\"totalMs\":" + std::to_string(t.totalMs) +
           ",\"loadMs\":" + std::to_string(t.loadMs) +
           ",\"domMs\":" + std::to_string(t.domMs) +
           ",\"verifyMs\":" + std::to_string(t.verifyMs) + "}";
}

// ---------------------------------------------------------------------------
// Pending 公共 API
// ---------------------------------------------------------------------------

bool fallbackPendingBegin(const std::string& requestJson, const std::string& requestId) {
    if (requestId.empty()) return false;
    std::lock_guard<std::mutex> lock(g_pendingMutex);
    if (g_pending) {
        g_pending->cancelled = true;
        g_pending->state = "CANCELLED";
        g_pending->cancelDone = true;
        g_pending->headlessDone = true;
        g_pending->activityDone = true;
    }
    auto p = std::make_shared<Pending>();
    p->requestId = requestId;
    p->requestJson = requestJson;
    g_pending = p;
    g_pendingCv.notify_all();
    return true;
}

std::string fallbackPendingGetRequest(const std::string& requestId) {
    std::lock_guard<std::mutex> lock(g_pendingMutex);
    auto p = pendingLocked(requestId);
    return p ? p->requestJson : std::string();
}

void fallbackPendingClear(const std::string& requestId) {
    std::lock_guard<std::mutex> lock(g_pendingMutex);
    if (g_pending && g_pending->requestId == requestId) {
        g_pending.reset();
    }
    g_pendingCv.notify_all();
}

bool fallbackPendingMarkState(const std::string& requestId, const std::string& state) {
    std::lock_guard<std::mutex> lock(g_pendingMutex);
    auto p = pendingLocked(requestId);
    if (!p) return false;
    if (!p->cancelled) p->state = state;
    return true;
}

bool fallbackPendingMarkRunning(const std::string& requestId) {
    std::lock_guard<std::mutex> lock(g_pendingMutex);
    auto p = pendingLocked(requestId);
    if (!p || p->cancelled || p->state != "WAITING_USER") return false;
    p->state = "RUNNING_ACTIVITY";
    return true;
}

bool fallbackPendingCancel(const std::string& requestId, const std::string& reason) {
    std::lock_guard<std::mutex> lock(g_pendingMutex);
    auto p = pendingLocked(requestId);
    if (!p) return false;
    p->cancelled = true;
    p->state = "CANCELLED";
    if (!p->hasResult) {
        p->hasResult = true;
        p->resultCode = reason;
    }
    p->cancelDone = true;
    p->activityDone = true;
    p->headlessDone = true;
    g_pendingCv.notify_all();
    return true;
}

bool fallbackPendingReport(const std::string& requestId,
                           const std::string& stage,
                           const std::string& code,
                           const std::string& detail,
                           bool selectorHit) {
    std::lock_guard<std::mutex> lock(g_pendingMutex);
    auto p = pendingLocked(requestId);
    if (!p || p->cancelled) return false;
    p->hasResult = true;
    p->resultCode = code;
    p->resultDetail = detail;
    p->selectorHit = selectorHit;
    if (code == Code::PAGE_SUCCESS || code == Code::SUCCESS) p->state = "DONE";
    else if (code == Code::USER_CANCEL) p->state = "CANCELLED";
    else p->state = "FAILED";
    if (stage == "activity") p->activityDone = true;
    else p->headlessDone = true;
    g_pendingCv.notify_all();
    return true;
}

std::string fallbackPendingStateJson(const std::string& requestId) {
    std::lock_guard<std::mutex> lock(g_pendingMutex);
    auto p = pendingLocked(requestId);
    if (!p) {
        return "{\"found\":false,\"state\":\"NONE\",\"cancelled\":true,\"selectorHit\":false}";
    }
    return std::string("{\"found\":true,\"state\":") + jsonString(p->state) +
           ",\"cancelled\":" + (p->cancelled ? "true" : "false") +
           ",\"selectorHit\":" + (p->selectorHit ? "true" : "false") + "}";
}

std::string fallbackPendingCurrentId() {
    std::lock_guard<std::mutex> lock(g_pendingMutex);
    return g_pending ? g_pending->requestId : std::string();
}

bool fallbackPendingSelectorHit(const std::string& requestId) {
    std::lock_guard<std::mutex> lock(g_pendingMutex);
    auto p = pendingLocked(requestId);
    return p ? p->selectorHit : false;
}

bool fallbackPendingIsCancelled(const std::string& requestId) {
    std::lock_guard<std::mutex> lock(g_pendingMutex);
    auto p = pendingLocked(requestId);
    // 没有 active 请求（已被清理/被抢占）按已取消处理，与原 Kotlin 行为一致。
    return !p || p->cancelled;
}

static std::string awaitPending(const std::string& requestId,
                                const std::string& stage,
                                long long timeoutMs,
                                bool activityMode,
                                long long waitUserMs,
                                long long runningMs) {
    using namespace std::chrono;
    std::unique_lock<std::mutex> lock(g_pendingMutex);
    auto p = pendingLocked(requestId);
    if (!p) return codeResultJson(true, Code::USER_CANCEL);
    bool useActivityLatch = activityMode || stage == "activity";
    const auto waitDeadline = steady_clock::now() + milliseconds(std::max(0LL, waitUserMs));
    const auto simpleDeadline = steady_clock::now() + milliseconds(std::max(0LL, timeoutMs));
    bool hasRunningDeadline = false;
    steady_clock::time_point runningDeadline{};
    auto done = [&]() -> bool {
        if (useActivityLatch) return p->activityDone;
        return p->headlessDone;
    };
    while (true) {
        if (p->cancelled || p->cancelDone) return codeResultJson(true, Code::USER_CANCEL);
        if (done()) return codeResultJson(p->hasResult, p->hasResult ? p->resultCode : std::string(Code::USER_CANCEL));
        const auto now = steady_clock::now();
        steady_clock::time_point deadline;
        if (activityMode) {
            if (!hasRunningDeadline && p->state == "RUNNING_ACTIVITY") {
                hasRunningDeadline = true;
                runningDeadline = now + milliseconds(std::max(0LL, runningMs));
            }
            deadline = hasRunningDeadline ? runningDeadline : waitDeadline;
        } else {
            deadline = simpleDeadline;
        }
        if (now >= deadline) return codeResultJson(false, "");
        auto left = duration_cast<milliseconds>(deadline - now).count();
        if (left > 200) left = 200;
        if (left < 1) left = 1;
        g_pendingCv.wait_for(lock, milliseconds(left), [&]() {
            return p->cancelled || p->cancelDone || done();
        });
    }
}

std::string fallbackPendingAwait(const std::string& requestId,
                                 const std::string& stage,
                                 long long timeoutMs) {
    return awaitPending(requestId, stage, timeoutMs, false, 0, 0);
}

std::string fallbackPendingAwaitActivity(const std::string& requestId,
                                         long long waitUserMs,
                                         long long runningMs) {
    return awaitPending(requestId, "activity", 0, true, waitUserMs, runningMs);
}

// ---------------------------------------------------------------------------
// 认证编排纯逻辑
// ---------------------------------------------------------------------------

std::string fallbackEffectiveOrderJson(const std::string& orderJson, const std::string& remembered) {
    std::vector<std::string> base;
    JVal arr;
    if (parseJson(orderJson, arr) && arr.type == JVal::Type::Arr) {
        for (const JVal& item : arr.arr) {
            if (item.type != JVal::Type::Str) continue;
            if (item.str == "http" || item.str == "webview_headless" || item.str == "webview_activity") {
                base.push_back(item.str);
            }
        }
    }
    if (base.empty()) base.push_back("http");
    std::vector<std::string> effective;
    bool foundRemembered = false;
    if (!remembered.empty()) {
        for (const auto& m : base) {
            if (m == remembered) { foundRemembered = true; break; }
        }
    }
    if (foundRemembered) {
        effective.push_back(remembered);
        for (const auto& m : base) {
            if (m != remembered) effective.push_back(m);
        }
    } else {
        effective = base;
    }
    return jsonStringList(effective);
}

std::string fallbackMergeWebviewConfigJson(const std::string& configJson,
                                           const std::string& pluginHostsJson,
                                           const std::string& loginUrl) {
    JVal root;
    WebviewConfig cfg;
    if (parseJson(configJson, root) && root.type == JVal::Type::Obj) {
        cfg = parseWebviewConfig(&root);
    }
    std::vector<std::string> pluginHosts;
    JVal hostsVal;
    if (parseJson(pluginHostsJson, hostsVal) && hostsVal.type == JVal::Type::Arr) {
        for (const JVal& item : hostsVal.arr) {
            if (item.type == JVal::Type::Str) pluginHosts.push_back(item.str);
        }
    }
    const std::vector<std::string>& baseHosts = cfg.allowedHosts.empty() ? pluginHosts : cfg.allowedHosts;
    std::vector<std::string> merged;
    auto add = [&merged](const std::string& raw) {
        std::string h = lowerAscii(trimCopy(raw));
        if (h.empty()) return;
        for (const auto& e : merged) {
            if (e == h) return;
        }
        merged.push_back(std::move(h));
    };
    for (const auto& h : baseHosts) add(h);
    const std::string pageHost = urlHost(cfg.loginPageUrl);
    const std::string actionHost = urlHost(loginUrl);
    if (!actionHost.empty()) add(actionHost);
    if (!pageHost.empty()) add(pageHost);
    cfg.allowedHosts = merged;
    return webviewConfigToJson(cfg);
}

std::string fallbackCodeMessage(const std::string& code) {
    if (code == Code::PASSWORD_WRONG) return "账号或密码错误";
    if (code == Code::CAPTCHA) return "需要验证码/滑块验证，请在通知打开后手动完成";
    if (code == Code::HOST_NOT_ALLOWED) return "登录页所在域名不在允许列表内";
    if (code == Code::NO_WEBVIEW) return "系统 WebView 不可用";
    if (code == Code::SSL_ERROR) return "登录页证书校验失败";
    if (code == Code::ACCOUNT_LOCKED) return "账号已被锁定或限制";
    if (code == Code::TIMEOUT_TOTAL) return "页面认证超时";
    if (code == Code::TIMEOUT_LOAD) return "登录页加载超时";
    if (code == Code::TIMEOUT_DOM) return "登录表单加载超时";
    if (code == Code::TIMEOUT_VERIFY) return "等待认证结果超时";
    if (code == Code::JS_BLOCKED) return "页面脚本不可用";
    if (code == Code::NO_FORM) return "未找到登录表单";
    if (code == Code::INJECT_FAILED) return "表单填写失败";
    if (code == Code::PAGE_ERROR) return "页面加载失败";
    if (code == Code::RENDER_GONE) return "WebView 渲染进程退出";
    if (code == Code::NOTIFICATION_DENIED) return "通知权限未开启，无法打开认证页面";
    if (code == Code::USER_CANCEL) return "已取消后台认证";
    return "登录失败: " + code;
}

std::string fallbackClassifyFailText(const std::string& text) {
    const std::string t = lowerAscii(text);
    if (t.find("验证码") != std::string::npos || t.find("滑块") != std::string::npos ||
        t.find("captcha") != std::string::npos || t.find("slide") != std::string::npos) {
        return Code::CAPTCHA;
    }
    if (t.find("锁定") != std::string::npos || t.find("冻结") != std::string::npos ||
        t.find("停用") != std::string::npos || t.find("欠费") != std::string::npos) {
        return Code::ACCOUNT_LOCKED;
    }
    return Code::PASSWORD_WRONG;
}

std::string fallbackMapHttpFailure(const std::string& reason) {
    if (reason == Code::HTTP_TIMEOUT || reason == "timeout") return Code::HTTP_TIMEOUT;
    if (reason == "transport" || containsIgnoreCase(reason, "timeout")) return Code::HTTP_NETWORK_ERROR;
    return Code::HTTP_UNEXPECTED_STATUS;
}

std::string fallbackLastSuccessCheck(const std::string& recordJson,
                                     const std::string& pluginId,
                                     const std::string& hash,
                                     const std::string& ssid) {
    JVal o;
    if (!parseJson(recordJson, o) || o.type != JVal::Type::Obj) {
        return "{\"valid\":false,\"method\":\"\"}";
    }
    const std::string recPlugin = jStr(&o, "pluginId");
    const std::string recHash = jStr(&o, "hash");
    const std::string recSsid = jStr(&o, "ssid");
    const std::string recMethod = jStr(&o, "method");
    if (recPlugin != pluginId || recHash != hash || recSsid != ssid) {
        return "{\"valid\":false,\"method\":\"\"}";
    }
    return "{\"valid\":true,\"method\":" + jsonString(recMethod) + "}";
}

std::string fallbackLastSuccessBuild(const std::string& pluginId,
                                     const std::string& hash,
                                     const std::string& ssid,
                                     const std::string& method) {
    return "{\"pluginId\":" + jsonString(pluginId) +
           ",\"hash\":" + jsonString(hash) +
           ",\"ssid\":" + jsonString(ssid) +
           ",\"method\":" + jsonString(method) + "}";
}


// ---------------------------------------------------------------------------
// Coordinator：认证编排状态机（彻底迁入 C++，Kotlin 只执行平台事件）
// ---------------------------------------------------------------------------
namespace {

static bool isWebviewMethod(const std::string& m) {
    return m == "webview_headless" || m == "webview_activity";
}

static bool isHardCode(const std::string& code) {
    return code == Code::PASSWORD_WRONG || code == Code::CAPTCHA ||
           code == Code::HOST_NOT_ALLOWED || code == Code::NO_WEBVIEW ||
           code == Code::SSL_ERROR || code == Code::ACCOUNT_LOCKED ||
           code == Code::NOTIFICATION_DENIED || code == Code::USER_CANCEL;
}

static bool isBlankCpp(const std::string& s) {
    for (unsigned char c : s) {
        if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f' || c == '\v') continue;
        return false;
    }
    return true;
}

static std::string requestToJson(const RequestData& r) {
    std::string out = "{";
    out += "\"requestId\":" + jsonString(r.requestId);
    out += ",\"pluginId\":" + jsonString(r.pluginId);
    out += ",\"loginUrl\":" + jsonString(r.loginUrl);
    out += ",\"username\":" + jsonString(r.username);
    out += ",\"password\":" + jsonString(r.password);
    out += ",\"isp\":" + jsonString(r.isp);
    out += ",\"headlessTotalMs\":" + std::to_string(r.headlessTotalMs);
    out += ",\"activityTotalMs\":" + std::to_string(r.activityTotalMs);
    out += ",\"stage\":" + jsonString(r.stage);
    out += ",\"allowedHosts\":" + jsonStringList(r.allowedHosts);
    out += ",\"manualRequired\":" + std::string(r.manualRequired ? "true" : "false");
    out += ",\"config\":" + webviewConfigToJson(r.cfg);
    out += "}";
    return out;
}

static WebviewConfig mergeWebviewConfig(const WebviewConfig& base,
                                        const std::vector<std::string>& pluginHosts,
                                        const std::string& loginUrl) {
    WebviewConfig cfg = base;
    const std::vector<std::string>& baseHosts = cfg.allowedHosts.empty() ? pluginHosts : cfg.allowedHosts;
    std::vector<std::string> merged;
    auto add = [&merged](const std::string& raw) {
        std::string h = lowerAscii(trimCopy(raw));
        if (h.empty()) return;
        for (const auto& e : merged) {
            if (e == h) return;
        }
        merged.push_back(std::move(h));
    };
    for (const auto& h : baseHosts) add(h);
    const std::string pageHost = urlHost(cfg.loginPageUrl);
    const std::string actionHost = urlHost(loginUrl);
    if (!actionHost.empty()) add(actionHost);
    if (!pageHost.empty()) add(pageHost);
    cfg.allowedHosts = std::move(merged);
    return cfg;
}

struct CoordLogEntry {
    std::string channel;
    std::string text;
    bool detail = false;
};

class Coordinator {
public:
    explicit Coordinator(const std::string& inputJson) {
        JVal input;
        bool parsed = parseJson(inputJson, input) && input.type == JVal::Type::Obj;
        if (parsed) {
            pluginId_ = jStr(&input, "pluginId");
            username_ = jStr(&input, "username");
            password_ = jStr(&input, "password");
            isp_ = jStr(&input, "isp");
            ip_ = jStr(&input, "ip");
            mac_ = jStr(&input, "mac");
            ssid_ = jStr(&input, "ssid");
            remembered_ = jStr(&input, "remembered");
            ssidHash_ = jStr(&input, "ssidHash", "0");
            prefLoginUrl_ = jStr(&input, "prefLoginUrl");
            pluginLoginUrl_ = jStr(&input, "pluginLoginUrl");
            hasWebView_ = jBool(&input, "hasWebView", false);
        }
        if (pluginId_.empty()) {
            initError_ = "插件配置不可用";
            return;
        }
        std::string cfgText = pluginAuthConfigJson(pluginId_);
        JVal root;
        if (!parseJson(cfgText, root) || root.type != JVal::Type::Obj || !jBool(&root, "ok", false)) {
            initError_ = "插件配置不可用";
            return;
        }
        hash_ = jStr(&root, "hash");
        hosts_ = jStrArray(&root, "hosts");
        if (const JVal* auth = root.get("auth"); auth && auth->type == JVal::Type::Obj) {
            authPresent_ = jBool(auth, "present", false);
            manualRequired_ = jBool(auth, "manual_required", false);
            continueOnVerifyFailed_ = jBool(auth, "continue_on_verify_failed", false);
            rememberLastSuccess_ = jBool(auth, "remember_last_success", true);
            for (const auto& m : jStrArray(auth, "order")) {
                if (m == "http" || m == "webview_headless" || m == "webview_activity") {
                    baseOrder_.push_back(m);
                }
            }
            if (const JVal* t = auth->get("timeouts_ms"); t && t->type == JVal::Type::Obj) {
                httpMs_ = jLong(t, "http", 10000);
                headlessMs_ = jLong(t, "webview_headless", 15000);
                activityMs_ = jLong(t, "webview_activity", 30000);
            }
        }
        if (baseOrder_.empty()) baseOrder_.push_back("http");
        if (const JVal* fb = root.get("fallback"); fb && fb->type == JVal::Type::Obj) {
            const JVal* wv = fb->get("webview");
            if (wv && wv->type == JVal::Type::Obj) baseCfg_ = parseWebviewConfig(wv);
        }
    }

    ~Coordinator() {
        if (!currentRid_.empty()) {
            fallbackPendingClear(currentRid_);
            currentRid_.clear();
        }
    }

    std::string event(const std::string& eventJson) {
        std::lock_guard<std::mutex> lock(mu_);
        if (finished_) return respond("{\"action\":\"ignore\"}");
        JVal ev;
        if (!parseJson(eventJson, ev) || ev.type != JVal::Type::Obj) {
            return respond("{\"action\":\"ignore\"}");
        }
        const std::string type = jStr(&ev, "type");
        if (type == "start") {
            if (phase_ != Phase::Idle) return respond("{\"action\":\"ignore\"}");
            return start();
        }
        if (type == "http_result" && phase_ == Phase::AwaitHttp) return onHttpResult(ev);
        if (type == "verify_result" && phase_ == Phase::AwaitVerify) return onVerifyResult(ev);
        if (type == "headless_done" && phase_ == Phase::AwaitHeadless) return onHeadlessDone(ev);
        if (type == "activity_done" && phase_ == Phase::AwaitActivity) return onActivityDone(ev);
        return respond("{\"action\":\"ignore\"}");
    }

private:
    enum class Phase { Idle, AwaitHttp, AwaitVerify, AwaitHeadless, AwaitActivity, Done };

    std::mutex mu_;
    std::string pluginId_, username_, password_, isp_, ip_, mac_, ssid_;
    std::string remembered_, ssidHash_, prefLoginUrl_, pluginLoginUrl_;
    std::string hash_;
    std::string initError_;
    std::string flowId_, orderText_;
    std::vector<std::string> hosts_, baseOrder_, effective_;
    WebviewConfig baseCfg_;
    bool hasWebView_ = false;
    bool authPresent_ = false;
    bool manualRequired_ = false;
    bool continueOnVerifyFailed_ = false;
    bool rememberLastSuccess_ = true;
    long long httpMs_ = 10000;
    long long headlessMs_ = 15000;
    long long activityMs_ = 30000;

    Phase phase_ = Phase::Idle;
    size_t index_ = 0;
    bool webviewUnavailable_ = false;
    bool forceManualActivity_ = false;
    bool hasLastMethod_ = false;
    std::string lastMessage_ = "认证失败";
    std::string lastMethod_;
    std::string httpMessage_;
    std::string currentRid_;
    std::string rid_, method_, host_;
    int attemptIndex_ = 0;
    std::chrono::steady_clock::time_point started_{};
    bool finished_ = false;
    std::vector<CoordLogEntry> logs_;

    void log(const std::string& channel, const std::string& text, bool detail = false) {
        logs_.push_back({channel, text, detail});
    }

    void logAuth(const std::string& text) {
        log("AUTH_FLOW", text, false);
    }

    void setLastMethod(const std::string& m) {
        hasLastMethod_ = true;
        lastMethod_ = m;
    }

    long long elapsedMs() const {
        return std::chrono::duration_cast<std::chrono::milliseconds>(
                   std::chrono::steady_clock::now() - started_)
            .count();
    }

    std::string logsJsonLocked() const {
        std::string out = "[";
        for (size_t i = 0; i < logs_.size(); ++i) {
            if (i) out += ",";
            const auto& e = logs_[i];
            out += "{\"c\":" + jsonString(e.channel) +
                   ",\"t\":" + jsonString(e.text) +
                   ",\"d\":" + std::string(e.detail ? "true" : "false") + "}";
        }
        out += "]";
        return out;
    }

    std::string respond(const std::string& fields) {
        std::string out = fields;
        std::string logs = logsJsonLocked();
        logs_.clear();
        if (!out.empty() && out.back() == '}') {
            out.insert(out.size() - 1, ",\"logs\":" + logs);
        } else {
            out = "{\"logs\":" + logs + "}";
        }
        return out;
    }

    std::string responseWithAction(const std::string& action, const std::string& extra = "") {
        std::string out = "{\"action\":" + jsonString(action);
        if (!extra.empty()) out += extra;
        out += "}";
        return respond(out);
    }

    std::string finishResponse(bool success, const std::string& message,
                               const std::string& method, bool hasMethod,
                               bool cancelled, bool stopRetry, bool save) {
        phase_ = Phase::Done;
        finished_ = true;
        if (!currentRid_.empty()) {
            fallbackPendingClear(currentRid_);
            currentRid_.clear();
        }
        std::string out = "{";
        out += "\"action\":\"finish\"";
        out += ",\"success\":" + std::string(success ? "true" : "false");
        out += ",\"message\":" + jsonString(message);
        if (hasMethod) out += ",\"method\":" + jsonString(method);
        else out += ",\"method\":null";
        out += ",\"cancelled\":" + std::string(cancelled ? "true" : "false");
        out += ",\"stopRetry\":" + std::string(stopRetry ? "true" : "false");
        if (save) {
            out += ",\"saveLastSuccess\":{\"pluginId\":" + jsonString(pluginId_) +
                   ",\"hash\":" + jsonString(hash_) +
                   ",\"ssid\":" + jsonString(ssid_) +
                   ",\"method\":" + jsonString(method) + "}";
        }
        out += "}";
        return respond(out);
    }

    std::string finishResponse(bool success, const std::string& message,
                               const std::string& method, bool hasMethod,
                               bool cancelled, bool stopRetry) {
        return finishResponse(success, message, method, hasMethod, cancelled, stopRetry, false);
    }

    std::string resolveLoginUrl() const {
        if (!isBlankCpp(prefLoginUrl_)) return prefLoginUrl_;
        size_t q = pluginLoginUrl_.find('?');
        return q == std::string::npos ? pluginLoginUrl_ : pluginLoginUrl_.substr(0, q);
    }

    bool hasNonWebviewAfter(size_t idx) const {
        for (size_t i = idx + 1; i < effective_.size(); ++i) {
            if (!isWebviewMethod(effective_[i])) return true;
        }
        return false;
    }

    bool hasActivityAfter(size_t idx) const {
        for (size_t i = idx + 1; i < effective_.size(); ++i) {
            if (effective_[i] == "webview_activity") return true;
        }
        return false;
    }

    std::string start() {
        if (!initError_.empty()) {
            phase_ = Phase::Idle;
            return finishResponse(false, initError_, "", false, false, true);
        }
        effective_.clear();
        for (const auto& m : baseOrder_) effective_.push_back(m);
        bool foundRemembered = !remembered_.empty();
        if (foundRemembered) {
            bool inList = false;
            for (const auto& m : baseOrder_) {
                if (m == remembered_) { inList = true; break; }
            }
            foundRemembered = inList;
        }
        if (foundRemembered) {
            effective_.clear();
            effective_.push_back(remembered_);
            for (const auto& m : baseOrder_) {
                if (m != remembered_) effective_.push_back(m);
            }
        }
        orderText_.clear();
        for (size_t i = 0; i < effective_.size(); ++i) {
            if (i) orderText_ += ",";
            orderText_ += effective_[i];
        }
        static std::atomic<int> seq{0};
        long long nowMs = std::chrono::duration_cast<std::chrono::milliseconds>(
                              std::chrono::system_clock::now().time_since_epoch())
                              .count();
        flowId_ = "flow-" + std::to_string(nowMs) + "-" + std::to_string(seq.fetch_add(1) + 1);
        logAuth("rid=" + flowId_ + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                " remembered=" + (remembered_.empty() ? std::string("none") : remembered_) +
                " ssid_hash=" + ssidHash_);
        std::string hash8 = hash_.substr(0, std::min<size_t>(8, hash_.size()));
        log("AUTH", "order=" + orderText_ + " auth_present=" + (authPresent_ ? "1" : "0") +
                        " hash=" + hash8, true);
        index_ = 0;
        return nextAttempt();
    }

    std::string nextAttempt() {
        if (!currentRid_.empty()) {
            fallbackPendingClear(currentRid_);
            currentRid_.clear();
        }
        while (index_ < effective_.size()) {
            const std::string method = effective_[index_];
            if (webviewUnavailable_ && isWebviewMethod(method)) {
                index_++;
                continue;
            }
            attemptIndex_ = (int)index_ + 1;
            const std::string rid = flowId_ + "-a" + std::to_string(attemptIndex_);
            const auto started = std::chrono::steady_clock::now();
            started_ = started;
            rid_ = rid;
            method_ = method;
            const std::string loginUrl = resolveLoginUrl();
            host_ = urlHost(loginUrl);
            logAuth("rid=" + rid + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                    " attempt_index=" + std::to_string(attemptIndex_) + " method=" + method +
                    " stage=start host=" + host_);
            log("AUTH_FLOW", "attempt=" + std::to_string(attemptIndex_) + " method=" + method + " start");

            if (method == "http") {
                phase_ = Phase::AwaitHttp;
                return responseWithAction("http",
                    ",\"rid\":" + jsonString(rid) +
                    ",\"timeoutMs\":" + std::to_string(std::max(1000LL, std::min(120000LL, httpMs_))));
            }

            if (!isWebviewMethod(method)) {
                index_++;
                continue;
            }

            const bool headless = method == "webview_headless";
            const long long elapsed = elapsedMs();
            if (isBlankCpp(loginUrl)) {
                logAuth("rid=" + rid + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                        " attempt_index=" + std::to_string(attemptIndex_) + " method=" + method +
                        " stage=prepare result=FAIL_SOFT reason=" + Code::PAGE_ERROR +
                        " elapsed_ms=" + std::to_string(elapsed) + " host= selector_hit=0");
                lastMessage_ = "未配置登录页地址";
                setLastMethod(method);
                index_++;
                continue;
            }
            if (!hasWebView_) {
                logAuth("rid=" + rid + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                        " attempt_index=" + std::to_string(attemptIndex_) + " method=" + method +
                        " stage=prepare result=FAIL_HARD reason=" + Code::NO_WEBVIEW +
                        " elapsed_ms=" + std::to_string(elapsed) + " host=" + host_ + " selector_hit=0");
                lastMessage_ = fallbackCodeMessage(Code::NO_WEBVIEW);
                setLastMethod(method);
                webviewUnavailable_ = true;
                if (!hasNonWebviewAfter(index_)) {
                    log("AUTH_FLOW", "rid=" + rid + " pluginId=" + pluginId_ + " effective_order=" +
                                         orderText_ + " result=FAILED reason=NO_WEBVIEW");
                    return finishResponse(false, lastMessage_, method, true, false, true);
                }
                index_++;
                continue;
            }
            const WebviewConfig cfg = mergeWebviewConfig(baseCfg_, hosts_, loginUrl);
            const std::string pageTrim = trimCopy(cfg.loginPageUrl);
            const std::string webviewPageUrl = pageTrim.empty() ? loginUrl : pageTrim;
            long long cfgTimeout = cfg.timeoutMs > 0 ? cfg.timeoutMs : activityMs_;
            long long baseActivityMs = std::min(activityMs_, cfgTimeout);
            baseActivityMs = std::max(5000LL, std::min(120000LL, baseActivityMs));
            const bool needManualActivity = manualRequired_ || forceManualActivity_;
            const long long totalForActivity = needManualActivity ? 120000LL : baseActivityMs;

            RequestData req;
            req.requestId = rid;
            req.pluginId = pluginId_;
            req.loginUrl = webviewPageUrl;
            req.username = username_;
            req.password = password_;
            req.isp = isp_;
            req.cfg = cfg;
            req.headlessTotalMs = headlessMs_;
            req.activityTotalMs = (long long)totalForActivity;
            req.stage = method;
            req.allowedHosts = cfg.allowedHosts;
            req.manualRequired = needManualActivity && !headless;

            fallbackPendingBegin(requestToJson(req), rid);
            currentRid_ = rid;

            if (headless) {
                fallbackPendingMarkState(rid, "TRYING_HEADLESS");
                log("FALLBACK", "rid=" + rid + " stage=headless event=bind host=" + host_ +
                                    " timeout_ms=" + std::to_string(headlessMs_));
                phase_ = Phase::AwaitHeadless;
                return responseWithAction("webview_headless",
                    ",\"rid\":" + jsonString(rid) +
                    ",\"timeoutMs\":" + std::to_string(headlessMs_ + 2500LL));
            }
            fallbackPendingMarkState(rid, "WAITING_USER");
            log("FALLBACK", "rid=" + rid + " stage=wait_user event=notify host=" + host_);
            phase_ = Phase::AwaitActivity;
            return responseWithAction("webview_activity",
                ",\"rid\":" + jsonString(rid) +
                ",\"waitUserMs\":300000" +
                ",\"runningMs\":" + std::to_string(totalForActivity + 15000LL));
        }
        logAuth("rid=" + flowId_ + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                " result=FAILED reason=exhausted method=" +
                (hasLastMethod_ ? lastMethod_ : std::string("none")));
        return finishResponse(false, lastMessage_, lastMethod_, hasLastMethod_, false, false);
    }

    std::string onHttpResult(const JVal& ev) {
        const bool success = jBool(&ev, "success", false);
        const std::string message = jStr(&ev, "message");
        const std::string reason = jStr(&ev, "reason");
        const long long elapsed = elapsedMs();
        if (success) {
            logAuth("rid=" + rid_ + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                    " attempt_index=" + std::to_string(attemptIndex_) +
                    " method=http stage=submit result=SUCCESS reason=" + reason +
                    " elapsed_ms=" + std::to_string(elapsed) + " host=" + host_ + " selector_hit=0");
            httpMessage_ = message;
            phase_ = Phase::AwaitVerify;
            return responseWithAction("verify", ",\"rid\":" + jsonString(rid_));
        }
        const std::string softCode = fallbackMapHttpFailure(reason);
        logAuth("rid=" + rid_ + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                " attempt_index=" + std::to_string(attemptIndex_) +
                " method=http stage=submit result=FAIL_SOFT reason=" + softCode +
                " elapsed_ms=" + std::to_string(elapsed) + " host=" + host_ + " selector_hit=0");
        lastMessage_ = message;
        setLastMethod("http");
        index_++;
        return nextAttempt();
    }

    std::string onVerifyResult(const JVal& ev) {
        const bool online = jBool(&ev, "online", false);
        const long long elapsed = elapsedMs();
        if (online) {
            bool save = false;
            if (rememberLastSuccess_ && !hash_.empty()) {
                save = true;
                log("FALLBACK", "remember_last_success pluginId=" + pluginId_ + " method=" + method_);
            }
            logAuth("rid=" + rid_ + " pluginId=" + pluginId_ + " method=" + method_ +
                    " stage=verify result=DONE reason=check_online elapsed_ms=" + std::to_string(elapsed) +
                    " host=" + host_);
            const std::string msg = method_ == "http" ? httpMessage_ : std::string("认证成功");
            return finishResponse(true, msg, method_, true, false, false, save);
        }
        logAuth("rid=" + rid_ + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                " attempt_index=" + std::to_string(attemptIndex_) + " method=" + method_ +
                " stage=verify result=VERIFY_FAILED reason=check_not_online elapsed_ms=" +
                std::to_string(elapsed) + " host=" + host_);
        if (continueOnVerifyFailed_ && index_ + 1 < effective_.size()) {
            lastMessage_ = "认证后校验未通过";
            setLastMethod(method_);
            index_++;
            return nextAttempt();
        }
        return finishResponse(false, "认证后校验未通过", method_, true, false, true);
    }

    std::string onHeadlessDone(const JVal& ev) {
        std::string code = jStr(&ev, "code");
        if (code.empty()) code = Code::TIMEOUT_TOTAL;
        const bool hit = fallbackPendingSelectorHit(rid_);
        fallbackPendingClear(rid_);
        currentRid_.clear();
        return handleOutcome(code, hit, true);
    }

    std::string onActivityDone(const JVal& ev) {
        const JVal* codeVal = ev.get("code");
        const bool hasCode = codeVal != nullptr && codeVal->type == JVal::Type::Str && !codeVal->str.empty();
        if (!hasCode) {
            fallbackPendingCancel(rid_, Code::USER_CANCEL);
            fallbackPendingClear(rid_);
            currentRid_.clear();
            const long long elapsed = elapsedMs();
            logAuth("rid=" + rid_ + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                    " attempt_index=" + std::to_string(attemptIndex_) + " method=" + method_ +
                    " stage=wait_user result=CANCELLED reason=timeout_5min elapsed_ms=" +
                    std::to_string(elapsed) + " host=" + host_ + " selector_hit=0");
            lastMessage_ = "等待用户操作超时，已取消";
            setLastMethod(method_);
            return finishResponse(false, lastMessage_, method_, true, true, true);
        }
        const std::string code = jStr(&ev, "code");
        const bool hit = fallbackPendingSelectorHit(rid_);
        fallbackPendingClear(rid_);
        currentRid_.clear();
        return handleOutcome(code, hit, false);
    }

    std::string handleOutcome(const std::string& finalCode, bool hit, bool headless) {
        const long long elapsed = elapsedMs();
        const std::string rid = rid_;
        const std::string method = method_;
        const std::string host = host_;
        const std::string attemptIndex = std::to_string(attemptIndex_);
        const std::string hitText = hit ? "1" : "0";
        if (finalCode == Code::PAGE_SUCCESS || finalCode == Code::SUCCESS) {
            logAuth("rid=" + rid + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                    " attempt_index=" + attemptIndex + " method=" + method +
                    " stage=submit result=PAGE_SUCCESS reason=" + finalCode +
                    " elapsed_ms=" + std::to_string(elapsed) + " host=" + host +
                    " selector_hit=" + hitText);
            httpMessage_.clear();
            phase_ = Phase::AwaitVerify;
            return responseWithAction("verify", ",\"rid\":" + jsonString(rid));
        }
        if (finalCode == Code::USER_CANCEL) {
            logAuth("rid=" + rid + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                    " attempt_index=" + attemptIndex + " method=" + method + " stage=" +
                    (headless ? "headless" : "wait_user") + " result=FAIL_HARD reason=" + Code::USER_CANCEL +
                    " elapsed_ms=" + std::to_string(elapsed) + " host=" + host + " selector_hit=0");
            return finishResponse(false, "已取消后台认证", method, true, true, true);
        }
        if (finalCode == Code::NO_WEBVIEW) {
            logAuth("rid=" + rid + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                    " attempt_index=" + attemptIndex + " method=" + method +
                    " stage=prepare result=FAIL_HARD reason=" + Code::NO_WEBVIEW +
                    " elapsed_ms=" + std::to_string(elapsed) + " host=" + host + " selector_hit=0");
            lastMessage_ = fallbackCodeMessage(finalCode);
            setLastMethod(method);
            webviewUnavailable_ = true;
            if (!hasNonWebviewAfter(index_)) {
                return finishResponse(false, lastMessage_, method, true, false, true);
            }
            index_++;
            return nextAttempt();
        }
        if (finalCode == Code::CAPTCHA && hasActivityAfter(index_)) {
            forceManualActivity_ = true;
            logAuth("rid=" + rid + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                    " attempt_index=" + attemptIndex + " method=" + method +
                    " stage=submit result=FAIL_SOFT reason=CAPTCHA_MANUAL_ACTIVITY elapsed_ms=" +
                    std::to_string(elapsed) + " host=" + host + " selector_hit=" + hitText);
            lastMessage_ = fallbackCodeMessage(finalCode);
            setLastMethod(method);
            index_++;
            return nextAttempt();
        }
        if (isHardCode(finalCode)) {
            logAuth("rid=" + rid + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                    " attempt_index=" + attemptIndex + " method=" + method + " stage=submit result=FAIL_HARD reason=" +
                    finalCode + " elapsed_ms=" + std::to_string(elapsed) + " host=" + host +
                    " selector_hit=" + hitText);
            return finishResponse(false, fallbackCodeMessage(finalCode), method, true, false, true);
        }
        logAuth("rid=" + rid + " pluginId=" + pluginId_ + " effective_order=" + orderText_ +
                " attempt_index=" + attemptIndex + " method=" + method + " stage=submit result=FAIL_SOFT reason=" +
                finalCode + " elapsed_ms=" + std::to_string(elapsed) + " host=" + host +
                " selector_hit=" + hitText);
        lastMessage_ = fallbackCodeMessage(finalCode);
        setLastMethod(method);
        index_++;
        return nextAttempt();
    }
};

std::mutex g_coordMutex;
std::unordered_map<long long, std::shared_ptr<Coordinator>> g_coords;
std::atomic<long long> g_nextCoordId{1};

} // namespace

long long fallbackCoordinatorCreate(const std::string& inputJson) {
    std::shared_ptr<Coordinator> c;
    try {
        c = std::make_shared<Coordinator>(inputJson);
    } catch (...) {
        return 0;
    }
    long long id = g_nextCoordId.fetch_add(1);
    std::lock_guard<std::mutex> lock(g_coordMutex);
    g_coords.emplace(id, std::move(c));
    return id;
}

std::string fallbackCoordinatorEvent(long long handle, const std::string& eventJson) {
    std::shared_ptr<Coordinator> c;
    {
        std::lock_guard<std::mutex> lock(g_coordMutex);
        auto it = g_coords.find(handle);
        if (it == g_coords.end()) return std::string("{\"action\":\"ignore\"}");
        c = it->second;
    }
    if (!c) return std::string("{\"action\":\"ignore\"}");
    try {
        return c->event(eventJson);
    } catch (...) {
        return std::string("{\"action\":\"finish\",\"success\":false,\"message\":\"认证失败\","
                           "\"method\":null,\"cancelled\":false,\"stopRetry\":true,\"logs\":[]}");
    }
}

bool fallbackCoordinatorDestroy(long long handle) {
    std::shared_ptr<Coordinator> removed;
    {
        std::lock_guard<std::mutex> lock(g_coordMutex);
        auto it = g_coords.find(handle);
        if (it == g_coords.end()) return false;
        removed = std::move(it->second);
        g_coords.erase(it);
    }
    removed.reset();
    return true;
}

} // namespace lumina
