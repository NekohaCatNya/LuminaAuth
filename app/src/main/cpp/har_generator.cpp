#include "har_generator.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cstdint>
#include <map>
#include <optional>
#include <regex>
#include <set>
#include <sstream>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>

#include "json_escape.h"

namespace lumina {
namespace {

// ---------------------------------------------------------------------------
// 轻量 JSON（HAR 和 JNI 边界共用）
// ---------------------------------------------------------------------------

struct JsonValue {
    enum class Type { Null, Str, Num, Bool, Obj, Arr };
    Type type = Type::Null;
    std::string str;
    double num = 0;
    bool boolean = false;
    std::map<std::string, JsonValue> obj;
    std::vector<JsonValue> arr;

    const JsonValue* get(const std::string& key) const {
        if (type != Type::Obj) return nullptr;
        auto it = obj.find(key);
        return it == obj.end() ? nullptr : &it->second;
    }
    bool isObj() const { return type == Type::Obj; }
    bool isArr() const { return type == Type::Arr; }
    bool isStr() const { return type == Type::Str; }
    bool isNum() const { return type == Type::Num; }
};

struct JsonDepthScope {
    int& depth;
    explicit JsonDepthScope(int& d) : depth(d) { ++depth; }
    ~JsonDepthScope() { --depth; }
};

struct JsonParser {
    const std::string& s;
    size_t i = 0;
    int depth = 0;
    static constexpr int kMaxDepth = 64;
    explicit JsonParser(const std::string& text) : s(text) {}

    void ws() { while (i < s.size() && std::isspace((unsigned char)s[i])) ++i; }

    JsonValue parse() {
        ws();
        JsonValue v = value();
        ws();
        if (i != s.size()) throw std::runtime_error("invalid json trailing data");
        return v;
    }

    JsonValue value() {
        ws();
        if (i >= s.size()) throw std::runtime_error("invalid json value");
        char c = s[i];
        if (c == '"') return stringValue();
        if (c == '{') return object();
        if (c == '[') return array();
        if (c == 't' || c == 'f') return boolValue();
        if (c == 'n') {
            if (s.compare(i, 4, "null") != 0) throw std::runtime_error("invalid json null");
            i += 4;
            return JsonValue{};
        }
        if (c == '-' || (c >= '0' && c <= '9')) return numberValue();
        throw std::runtime_error("invalid json value");
    }

    JsonValue stringValue() {
        JsonValue v; v.type = JsonValue::Type::Str;
        if (i >= s.size() || s[i] != '"') throw std::runtime_error("invalid json string");
        ++i;
        bool closed = false;
        while (i < s.size()) {
            char c = s[i++];
            if (c == '"') { closed = true; break; }
            if (c == '\\' && i < s.size()) {
                char n = s[i++];
                switch (n) {
                    case '"': v.str.push_back('"'); break;
                    case '\\': v.str.push_back('\\'); break;
                    case '/': v.str.push_back('/'); break;
                    case 'b': v.str.push_back('\b'); break;
                    case 'f': v.str.push_back('\f'); break;
                    case 'n': v.str.push_back('\n'); break;
                    case 'r': v.str.push_back('\r'); break;
                    case 't': v.str.push_back('\t'); break;
                    case 'u': {
                        if (i + 4 > s.size()) throw std::runtime_error("invalid json unicode escape");
                        unsigned code = 0;
                        for (int k = 0; k < 4; ++k) {
                            char h = s[i++];
                            code <<= 4;
                            if (h >= '0' && h <= '9') code |= (unsigned)(h - '0');
                            else if (h >= 'a' && h <= 'f') code |= (unsigned)(h - 'a' + 10);
                            else if (h >= 'A' && h <= 'F') code |= (unsigned)(h - 'A' + 10);
                            else throw std::runtime_error("invalid json unicode escape");
                        }
                        if (code < 0x80) v.str.push_back((char)code);
                        else if (code < 0x800) {
                            v.str.push_back((char)(0xC0 | (code >> 6)));
                            v.str.push_back((char)(0x80 | (code & 0x3F)));
                        } else {
                            v.str.push_back((char)(0xE0 | (code >> 12)));
                            v.str.push_back((char)(0x80 | ((code >> 6) & 0x3F)));
                            v.str.push_back((char)(0x80 | (code & 0x3F)));
                        }
                        break;
                    }
                    default: throw std::runtime_error("invalid json escape");
                }
            } else v.str.push_back(c);
        }
        if (!closed) throw std::runtime_error("unterminated json string");
        return v;
    }

    JsonValue numberValue() {
        JsonValue v; v.type = JsonValue::Type::Num;
        const size_t start = i;
        if (i < s.size() && s[i] == '-') ++i;
        if (i >= s.size() || !std::isdigit((unsigned char)s[i])) throw std::runtime_error("invalid json number");
        while (i < s.size() && std::isdigit((unsigned char)s[i])) ++i;
        if (i < s.size() && s[i] == '.') {
            ++i;
            if (i >= s.size() || !std::isdigit((unsigned char)s[i])) throw std::runtime_error("invalid json number");
            while (i < s.size() && std::isdigit((unsigned char)s[i])) ++i;
        }
        if (i < s.size() && (s[i] == 'e' || s[i] == 'E')) {
            ++i;
            if (i < s.size() && (s[i] == '+' || s[i] == '-')) ++i;
            if (i >= s.size() || !std::isdigit((unsigned char)s[i])) throw std::runtime_error("invalid json number");
            while (i < s.size() && std::isdigit((unsigned char)s[i])) ++i;
        }
        const std::string n = s.substr(start, i - start);
        v.num = std::atof(n.c_str());
        return v;
    }

    JsonValue boolValue() {
        JsonValue v; v.type = JsonValue::Type::Bool;
        if (s.compare(i, 4, "true") == 0) {
            v.boolean = true;
            i += 4;
            return v;
        }
        if (s.compare(i, 5, "false") == 0) {
            v.boolean = false;
            i += 5;
            return v;
        }
        throw std::runtime_error("invalid json bool");
    }

    JsonValue object() {
        if (depth >= kMaxDepth) throw std::runtime_error("json nesting too deep");
        JsonDepthScope depthGuard(depth);
        JsonValue v; v.type = JsonValue::Type::Obj;
        ++i; // {
        ws();
        if (i < s.size() && s[i] == '}') { ++i; return v; }
        while (i < s.size()) {
            ws();
            if (i >= s.size() || s[i] != '"') throw std::runtime_error("invalid json object key");
            JsonValue key = stringValue();
            ws();
            if (i >= s.size() || s[i] != ':') throw std::runtime_error("invalid json object colon");
            ++i;
            v.obj[key.str] = value();
            ws();
            if (i >= s.size()) throw std::runtime_error("unterminated json object");
            if (s[i] == '}') { ++i; return v; }
            if (s[i] != ',') throw std::runtime_error("invalid json object separator");
            ++i;
            ws();
            if (i >= s.size() || s[i] == '}') throw std::runtime_error("invalid json trailing comma");
        }
        throw std::runtime_error("unterminated json object");
    }

    JsonValue array() {
        if (depth >= kMaxDepth) throw std::runtime_error("json nesting too deep");
        JsonDepthScope depthGuard(depth);
        JsonValue v; v.type = JsonValue::Type::Arr;
        ++i; // [
        ws();
        if (i < s.size() && s[i] == ']') { ++i; return v; }
        while (i < s.size()) {
            ws();
            if (i >= s.size() || s[i] == ']') throw std::runtime_error("invalid json array value");
            v.arr.push_back(value());
            ws();
            if (i >= s.size()) throw std::runtime_error("unterminated json array");
            if (s[i] == ']') { ++i; return v; }
            if (s[i] != ',') throw std::runtime_error("invalid json array separator");
            ++i;
            ws();
            if (i >= s.size() || s[i] == ']') throw std::runtime_error("invalid json trailing comma");
        }
        throw std::runtime_error("unterminated json array");
    }
};

std::optional<JsonValue> parseJson(const std::string& body) {
    size_t start = body.find('{');
    size_t end = body.rfind('}');
    if (start == std::string::npos || end == std::string::npos || end <= start) return std::nullopt;
    try {
        std::string json = body.substr(start, end - start + 1);
        JsonParser parser(json);
        return parser.parse();
    } catch (...) {
        return std::nullopt;
    }
}

std::string jsonQuote(const std::string& in) {
    return "\"" + jsonEscapeContent(in) + "\"";
}

std::string jsonToString(const JsonValue& v) {
    switch (v.type) {
        case JsonValue::Type::Null: return "null";
        case JsonValue::Type::Str: return jsonQuote(v.str);
        case JsonValue::Type::Bool: return v.boolean ? "true" : "false";
        case JsonValue::Type::Num: {
            char buf[64];
            if (v.num == (long long)v.num) std::snprintf(buf, sizeof(buf), "%lld", (long long)v.num);
            else std::snprintf(buf, sizeof(buf), "%.15g", v.num);
            return buf;
        }
        case JsonValue::Type::Obj: {
            std::string out = "{";
            bool first = true;
            for (auto& kv : v.obj) {
                if (!first) out += ",";
                first = false;
                out += jsonQuote(kv.first);
                out += ":";
                out += jsonToString(kv.second);
            }
            out += "}";
            return out;
        }
        case JsonValue::Type::Arr: {
            std::string out = "[";
            for (size_t i = 0; i < v.arr.size(); ++i) {
                if (i) out += ",";
                out += jsonToString(v.arr[i]);
            }
            out += "]";
            return out;
        }
    }
    return "null";
}

std::string jsonScalar(const JsonValue* v, const std::string& def = "") {
    if (!v) return def;
    switch (v->type) {
        case JsonValue::Type::Str: return v->str;
        case JsonValue::Type::Num: {
            char buf[64];
            if (v->num == (long long)v->num) std::snprintf(buf, sizeof(buf), "%lld", (long long)v->num);
            else std::snprintf(buf, sizeof(buf), "%.15g", v->num);
            return buf;
        }
        case JsonValue::Type::Bool: return v->boolean ? "true" : "false";
        default: return def;
    }
}

int jsonInt(const JsonValue* v, int def = 0) {
    if (!v) return def;
    if (v->type == JsonValue::Type::Num) return (int)v->num;
    if (v->type == JsonValue::Type::Str) return std::atoi(v->str.c_str());
    if (v->type == JsonValue::Type::Bool) return v->boolean ? 1 : 0;
    return def;
}

// ---------------------------------------------------------------------------
// 字符串 / URL 工具
// ---------------------------------------------------------------------------

std::string lower(std::string s) {
    std::transform(s.begin(), s.end(), s.begin(), [](unsigned char c){ return (char)std::tolower(c); });
    return s;
}

std::string trim(const std::string& s) {
    size_t a = 0, b = s.size();
    while (a < b && std::isspace((unsigned char)s[a])) ++a;
    while (b > a && std::isspace((unsigned char)s[b - 1])) --b;
    return s.substr(a, b - a);
}

bool startsWith(const std::string& s, const std::string& p) {
    return s.size() >= p.size() && s.compare(0, p.size(), p) == 0;
}

bool containsIgnoreCase(const std::string& s, const std::string& needle) {
    if (needle.empty()) return true;
    std::string a = lower(s), b = lower(needle);
    return a.find(b) != std::string::npos;
}

std::string urlDecode(const std::string& in) {
    std::string out;
    out.reserve(in.size());
    for (size_t i = 0; i < in.size(); ++i) {
        char c = in[i];
        if (c == '+') {
            out.push_back(' ');
        } else if (c == '%' && i + 2 < in.size() &&
                   std::isxdigit((unsigned char)in[i + 1]) && std::isxdigit((unsigned char)in[i + 2])) {
            auto hex = [](char h) -> int {
                if (h >= '0' && h <= '9') return h - '0';
                if (h >= 'a' && h <= 'f') return h - 'a' + 10;
                if (h >= 'A' && h <= 'F') return h - 'A' + 10;
                return 0;
            };
            out.push_back((char)((hex(in[i + 1]) << 4) | hex(in[i + 2])));
            i += 2;
        } else {
            out.push_back(c);
        }
    }
    return out;
}

std::string urlEncode(const std::string& in) {
    static const char* hex = "0123456789ABCDEF";
    std::string out;
    for (unsigned char c : in) {
        if (std::isalnum(c) || c == '-' || c == '_' || c == '.' || c == '~') {
            out.push_back((char)c);
        } else if (c == ' ') {
            out.push_back('+');
        } else {
            out.push_back('%');
            out.push_back(hex[c >> 4]);
            out.push_back(hex[c & 15]);
        }
    }
    return out;
}

struct UriParts {
    std::string scheme, host, authority, path, query;
    int port = 0;
    bool ok = false;
};

bool isDigits(const std::string& s) {
    if (s.empty()) return false;
    for (char c : s) if (!std::isdigit((unsigned char)c)) return false;
    return true;
}

std::pair<std::string, int> splitAuthority(const std::string& raw) {
    std::string a = trim(raw);
    if (startsWith(a, "//")) a = a.substr(2);
    if (a.empty() || (!a.empty() && a[0] == '[')) return {"", -1};
    size_t colon = a.rfind(':');
    if (colon != std::string::npos && colon > 0) {
        std::string portText = a.substr(colon + 1);
        if (isDigits(portText)) {
            int port = std::atoi(portText.c_str());
            if (port < 1 || port > 65535) return {"", -1};
            std::string host = a.substr(0, colon);
            if (host.empty()) return {"", -1};
            return {host, port};
        }
    }
    if (a.find(':') != std::string::npos) return {"", -1};
    return {a, 0};
}

UriParts parseUri(const std::string& url) {
    UriParts p;
    size_t schemePos = url.find("://");
    if (schemePos == std::string::npos) return p;
    p.scheme = lower(url.substr(0, schemePos));
    if (p.scheme != "http" && p.scheme != "https") return p;
    std::string rest = url.substr(schemePos + 3);
    size_t slash = rest.find('/');
    size_t qmark = rest.find('?');
    size_t splitAt = std::min(slash == std::string::npos ? rest.size() : slash,
                              qmark == std::string::npos ? rest.size() : qmark);
    p.authority = rest.substr(0, splitAt);
    auto hp = splitAuthority(p.authority);
    if (hp.first.empty()) return p;
    p.host = hp.first;
    p.port = hp.second > 0 ? hp.second : (p.scheme == "https" ? 443 : 80);
    std::string pathQuery = splitAt < rest.size() ? rest.substr(splitAt) : "/";
    size_t q = pathQuery.find('?');
    p.path = q == std::string::npos ? pathQuery : pathQuery.substr(0, q);
    if (p.path.empty()) p.path = "/";
    p.query = q == std::string::npos ? "" : pathQuery.substr(q + 1);
    p.ok = !p.host.empty() && p.host.find(':') == std::string::npos;
    return p;
}

std::string buildUrl(const std::string& scheme, const std::string& host, int port,
                     const std::string& path, const std::string& query) {
    std::string out = scheme + "://" + host;
    int def = scheme == "https" ? 443 : 80;
    if (port != def) out += ":" + std::to_string(port);
    out += path.empty() ? "/" : path;
    if (!query.empty()) out += "?" + query;
    return out;
}

std::string authorityOf(const std::string& host, int port, const std::string& scheme) {
    int def = scheme == "https" ? 443 : 80;
    return port == def ? host : host + ":" + std::to_string(port);
}

// ---------------------------------------------------------------------------
// 数据模型
// ---------------------------------------------------------------------------

struct RawPair {
    std::string keyRaw;
    std::string valueRaw;
    int usernameScore = -1;
    int passwordScore = -1;
    std::string key() const { return urlDecode(keyRaw); }
    std::string value() const { return urlDecode(valueRaw); }
};

enum class BodyKind { None, Form, Json, Raw };

struct HarRequest {
    int index = 0;
    std::string method, url, scheme, host, authority, path;
    int port = 0;
    std::vector<RawPair> query;
    std::vector<std::pair<std::string, std::string>> headers;
    BodyKind bodyKind = BodyKind::None;
    std::vector<RawPair> formBody;
    JsonValue jsonBody;
    bool hasJsonBody = false;
    std::string rawBody;
    int status = 0;
    std::string responseMime;
    std::string responseText;
    bool hasResponseText = false;

    // 由 C++ 在解析后统一计算，Kotlin 只读。
    std::vector<RawPair> fieldPairs;
    std::string bestUsernameKey, bestPasswordKey;
    int loginScore = 0, checkScore = 0;
    std::string successKeyword, onlineKeyword, offlineKeyword;
    // 一键生成/自动探测用 HTTP 状态码判定在线状态；普通 HAR 插件为空。
    std::vector<int> onlineStatus, offlineStatus;
    std::string captchaValue;
    bool hasCaptcha = false;
    std::vector<std::string> loginConcerns;

    std::string hostPort() const {
        int def = scheme == "https" ? 443 : 80;
        return port == def ? host : host + ":" + std::to_string(port);
    }
    std::string target() const {
        std::string out = path;
        if (!query.empty()) {
            out += "?";
            for (size_t i = 0; i < query.size(); ++i) {
                if (i) out += "&";
                out += query[i].keyRaw + "=" + query[i].valueRaw;
            }
        }
        return out;
    }
};

struct ScoredRequest {
    int index = 0;
    int score = 0;
    std::vector<std::string> reasons;
};

struct Analysis {
    int entries = 0;
    int usable = 0;
    bool rawSession = false;
    std::vector<HarRequest> requests;
    std::vector<ScoredRequest> loginCandidates;
    std::vector<ScoredRequest> checkCandidates;
    std::vector<int> allIndexes;
};

constexpr int MAX_ENTRIES = 4000;
constexpr int MAX_RESPONSE_TEXT = 16 * 1024;
constexpr int MAX_REQUEST_BODY = 1024 * 1024;
constexpr int LOGIN_THRESHOLD = 50;
constexpr int CHECK_THRESHOLD = 35;

// ---------------------------------------------------------------------------
// 基础解析
// ---------------------------------------------------------------------------

std::string base64Decode(const std::string& in) {
    static const std::string chars =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    std::string out;
    uint32_t val = 0;
    int valb = -8;
    for (unsigned char c : in) {
        if (c == '=') break;
        size_t p = chars.find((char)c);
        if (p == std::string::npos) continue;
        val = (val << 6) + (uint32_t)p;
        valb += 6;
        if (valb >= 0) {
            out.push_back((char)((val >> valb) & 0xFF));
            valb -= 8;
        }
    }
    return out;
}

std::vector<RawPair> parsePairs(const std::string& text) {
    std::vector<RawPair> out;
    if (trim(text).empty()) return out;
    size_t start = 0;
    while (start <= text.size()) {
        size_t end = text.find('&', start);
        std::string part = text.substr(start, end == std::string::npos ? std::string::npos : end - start);
        if (!part.empty()) {
            size_t eq = part.find('=');
            RawPair p;
            if (eq == std::string::npos) {
                p.keyRaw = part;
                p.valueRaw = "";
            } else {
                p.keyRaw = part.substr(0, eq);
                p.valueRaw = part.substr(eq + 1);
            }
            out.push_back(p);
        }
        if (end == std::string::npos) break;
        start = end + 1;
    }
    return out;
}

std::string headerValue(const std::vector<std::pair<std::string, std::string>>& headers,
                        const std::string& name) {
    for (auto& h : headers) {
        if (lower(h.first) == lower(name)) return h.second;
    }
    return "";
}

std::vector<std::pair<std::string, std::string>> parseRawHeaders(const std::vector<std::string>& lines) {
    std::vector<std::pair<std::string, std::string>> out;
    std::string lastName;
    for (const std::string& rawLine : lines) {
        std::string line = rawLine;
        if (line.empty()) break;
        if ((line[0] == ' ' || line[0] == '\t') && !lastName.empty()) {
            for (auto it = out.rbegin(); it != out.rend(); ++it) {
                if (it->first == lastName) {
                    it->second += " " + trim(line);
                    break;
                }
            }
            continue;
        }
        size_t colon = line[0] == ':' ? line.find(':', 1) : line.find(':');
        if (colon == std::string::npos || colon == 0) continue;
        std::string name = trim(line.substr(0, colon));
        std::string value = trim(line.substr(colon + 1));
        if (name.empty() || value.empty()) continue;
        out.emplace_back(name, value);
        lastName = name;
    }
    return out;
}

std::string inferRawScheme(const std::vector<std::pair<std::string, std::string>>& headers) {
    std::string s = lower(headerValue(headers, ":scheme"));
    if (s == "https" || s == "http") return s;
    // 小黄鸟原始会话没有 :scheme 时，Host 的 443/80 端口是最可靠的信号。
    // 之前一律默认 http，会把 HTTPS 网关的登录/检测请求生成成明文 http。
    std::string host = trim(headerValue(headers, "Host"));
    if (!host.empty()) {
        size_t colon = host.rfind(':');
        if (colon != std::string::npos && colon + 1 < host.size()) {
            int port = atoi(host.substr(colon + 1).c_str());
            if (port == 443) return "https";
            if (port == 80) return "http";
        }
    }
    for (const std::string& key : {"Origin", "Referer", "X-Forwarded-Proto"}) {
        std::string v = lower(trim(headerValue(headers, key)));
        if (startsWith(v, "https://")) return "https";
        if (startsWith(v, "http://")) return "http";
    }
    return "http";
}

struct BodyInfo {
    BodyKind kind = BodyKind::None;
    std::vector<RawPair> form;
    JsonValue json;
    bool hasJson = false;
};

BodyInfo classifyBody(const std::string& mimeRaw, const std::string& text, bool hasText) {
    BodyInfo out;
    std::string mime = lower(mimeRaw);
    if (!hasText || trim(text).empty()) return out;
    if (mime.find("multipart") != std::string::npos) {
        out.kind = BodyKind::Raw;
        return out;
    }
    std::string head = trim(text);
    if (mime.find("json") != std::string::npos || (!head.empty() && head[0] == '{')) {
        auto j = parseJson(text);
        if (j && j->isObj()) {
            out.kind = BodyKind::Json;
            out.json = *j;
            out.hasJson = true;
            return out;
        }
        out.kind = BodyKind::Raw;
        return out;
    }
    bool looksForm = text.find('=') != std::string::npos &&
                     !(!head.empty() && head[0] == '<') &&
                     text.find("Content-Disposition") == std::string::npos;
    if (mime.find("x-www-form-urlencoded") != std::string::npos ||
        (mime.empty() && looksForm)) {
        out.kind = BodyKind::Form;
        out.form = parsePairs(text);
        return out;
    }
    out.kind = BodyKind::Raw;
    return out;
}

std::string bodyKindName(BodyKind kind) {
    switch (kind) {
        case BodyKind::None: return "NONE";
        case BodyKind::Form: return "FORM";
        case BodyKind::Json: return "JSON";
        case BodyKind::Raw: return "RAW";
    }
    return "NONE";
}

BodyKind bodyKindFromName(const std::string& s) {
    std::string v = lower(s);
    if (v == "form") return BodyKind::Form;
    if (v == "json") return BodyKind::Json;
    if (v == "raw") return BodyKind::Raw;
    return BodyKind::None;
}

std::string normalizeNewlines(const std::string& in) {
    std::string out;
    out.reserve(in.size());
    for (size_t i = 0; i < in.size(); ++i) {
        if (in[i] == '\r') {
            if (i + 1 < in.size() && in[i + 1] == '\n') continue;
            out.push_back('\n');
        } else {
            out.push_back(in[i]);
        }
    }
    return out;
}

HarRequest buildRequest(int index, const std::string& method, const std::string& url,
                        const std::string& scheme, const std::string& host, int port,
                        const std::string& path, const std::string& queryRaw,
                        const std::string& hostHeader,
                        const std::vector<std::pair<std::string, std::string>>& headers,
                        const BodyInfo& body, const std::string& rawBody,
                        int status, const std::string& responseMime,
                        const std::string& responseText, bool hasResponseText) {
    HarRequest r;
    r.index = index;
    r.method = method;
    r.url = url;
    r.scheme = scheme;
    r.host = host;
    r.port = port;
    r.authority = hostHeader.empty() ? authorityOf(host, port, scheme) : hostHeader;
    r.path = path.empty() ? "/" : path;
    r.query = parsePairs(queryRaw);
    r.headers = headers;
    r.bodyKind = body.kind;
    r.formBody = body.form;
    r.jsonBody = body.json;
    r.hasJsonBody = body.hasJson;
    r.rawBody = normalizeNewlines(rawBody).substr(0, MAX_REQUEST_BODY);
    r.status = status;
    r.responseMime = responseMime;
    r.responseText = responseText.substr(0, MAX_RESPONSE_TEXT);
    r.hasResponseText = hasResponseText;
    return r;
}

// ---------------------------------------------------------------------------
// 原始会话解析
// ---------------------------------------------------------------------------

struct ChunkedBody {
    std::string body;
    size_t consumed = 0;
};

ChunkedBody decodeChunked(const std::string& raw) {
    ChunkedBody out;
    size_t pos = 0;
    while (pos < raw.size()) {
        size_t eol = raw.find('\n', pos);
        if (eol == std::string::npos) break;
        std::string sizeText = raw.substr(pos, eol - pos);
        size_t semi = sizeText.find(';');
        if (semi != std::string::npos) sizeText = sizeText.substr(0, semi);
        sizeText = trim(sizeText);
        char* endp = nullptr;
        long size = std::strtol(sizeText.c_str(), &endp, 16);
        if (endp == sizeText.c_str() || size < 0) break;
        pos = eol + 1;
        if (size == 0) {
            while (pos < raw.size()) {
                size_t e = raw.find('\n', pos);
                if (e == std::string::npos) { pos = raw.size(); break; }
                std::string line = raw.substr(pos, e - pos);
                pos = e + 1;
                if (line.empty()) break;
            }
            break;
        }
        if ((size_t)size > raw.size() - pos) {
            out.body += raw.substr(pos);
            pos = raw.size();
            break;
        }
        out.body += raw.substr(pos, (size_t)size);
        pos += (size_t)size;
        if (pos < raw.size() && raw[pos] == '\r') ++pos;
        if (pos < raw.size() && raw[pos] == '\n') ++pos;
    }
    out.consumed = pos;
    return out;
}

bool findResponseLine(const std::string& text, size_t& lineStart, size_t& lineEnd, int& status) {
    static const std::regex re(R"((?:\[[^\]\n]*\]\s*)?HTTP/\d(?:\.\d)?\s+(\d{3})(?:\s+[^\n]*)?)",
                               std::regex::ECMAScript);
    size_t pos = 0;
    while (pos <= text.size()) {
        size_t e = text.find('\n', pos);
        std::string line = text.substr(pos, e == std::string::npos ? std::string::npos : e - pos);
        std::smatch m;
        if (std::regex_match(line, m, re)) {
            lineStart = pos;
            lineEnd = e == std::string::npos ? text.size() : e;
            status = std::atoi(m[1].str().c_str());
            return true;
        }
        if (e == std::string::npos) break;
        pos = e + 1;
    }
    return false;
}

struct RawResponse {
    bool ok = false;
    int status = 0;
    std::string mime;
    std::string text;
    bool hasText = false;
};

RawResponse parseRawResponse(const std::string& raw) {
    RawResponse out;
    if (trim(raw).empty()) return out;
    size_t start = 0, end = 0;
    int status = 0;
    if (!findResponseLine(raw, start, end, status)) return out;
    if (!trim(raw.substr(0, start)).empty()) return out;
    std::string block = raw.substr(start);
    size_t headerEnd = block.find("\n\n");
    std::string head = headerEnd == std::string::npos ? block : block.substr(0, headerEnd);
    std::string rest = headerEnd == std::string::npos ? "" : block.substr(headerEnd + 2);
    std::vector<std::string> lines;
    {
        std::stringstream ss(head);
        std::string line;
        while (std::getline(ss, line)) {
            if (!line.empty() && line.back() == '\r') line.pop_back();
            lines.push_back(line);
        }
    }
    if (lines.empty()) return out;
    auto headers = parseRawHeaders(std::vector<std::string>(lines.begin() + 1, lines.end()));
    std::string mime = headerValue(headers, "Content-Type");
    size_t semi = mime.find(';');
    if (semi != std::string::npos) mime = trim(mime.substr(0, semi));
    std::string encoding = lower(headerValue(headers, "Content-Encoding"));

    // 请求体/响应体的切分规则与 Kotlin 版一致：先找响应行，再 chunked，最后整段。
    std::string body;
    size_t respStart = 0, respEnd = 0;
    int dummy = 0;
    if (findResponseLine(rest, respStart, respEnd, dummy)) {
        body = trim(rest.substr(0, respStart));
    } else if (lower(headerValue(headers, "Transfer-Encoding")).find("chunked") != std::string::npos) {
        body = decodeChunked(rest).body;
    } else {
        body = rest;
    }

    std::string trimmed = trim(body);
    bool looksText = startsWith(trimmed, "{") || startsWith(trimmed, "[") ||
                     startsWith(trimmed, "<") || startsWith(trimmed, "result") ||
                     startsWith(trimmed, "success") || startsWith(trimmed, "online") ||
                     startsWith(trimmed, "offline");
    std::string lm = lower(mime);
    bool textual = (encoding.empty() || looksText) &&
                   (startsWith(lm, "text/") || lm.find("json") != std::string::npos ||
                    lm.find("xml") != std::string::npos || lm.find("javascript") != std::string::npos ||
                    lm.find("x-www-form-urlencoded") != std::string::npos ||
                    lm.empty() || looksText) &&
                   body.find('\0') == std::string::npos;
    out.ok = true;
    out.status = status;
    out.mime = mime;
    if (textual) {
        out.text = body.substr(0, MAX_RESPONSE_TEXT);
        out.hasText = true;
    }
    return out;
}

std::pair<std::string, std::string> extractRawBody(
    const std::string& rest,
    const std::vector<std::pair<std::string, std::string>>& headers,
    bool request) {
    size_t start = 0, end = 0;
    int status = 0;
    if (findResponseLine(rest, start, end, status)) {
        std::string before = rest.substr(0, start);
        if (request || !trim(before).empty()) {
            while (!before.empty() && before.back() == '\n') before.pop_back();
            return {before, rest.substr(start)};
        }
    }
    if (lower(headerValue(headers, "Transfer-Encoding")).find("chunked") != std::string::npos) {
        auto chunked = decodeChunked(rest);
        return {chunked.body, rest.substr(chunked.consumed)};
    }
    if (request) {
        std::string body = rest;
        while (!body.empty() && body.back() == '\n') body.pop_back();
        return {body, ""};
    }
    return {rest, ""};
}

std::vector<HarRequest> parseRawSessions(const std::string& raw, bool& ok) {
    std::string text = raw;
    if (startsWith(text, "\xEF\xBB\xBF")) text = text.substr(3);
    std::string normalized;
    normalized.reserve(text.size());
    for (size_t i = 0; i < text.size(); ++i) {
        if (text[i] == '\r') {
            if (i + 1 < text.size() && text[i + 1] == '\n') continue;
            normalized.push_back('\n');
        } else {
            normalized.push_back(text[i]);
        }
    }
    text.swap(normalized);

    static const std::regex reqRe(
        R"(^(\[[^\]\n]*\]\s*)?([A-Z]+)\s+(\S+)\s+HTTP/\d(?:\.\d)?\s*$)",
        std::regex::ECMAScript);
    struct LineMatch { size_t start; size_t end; std::string method; std::string target; };
    std::vector<LineMatch> matches;
    size_t pos = 0;
    while (pos <= text.size() && (int)matches.size() < MAX_ENTRIES) {
        size_t e = text.find('\n', pos);
        std::string line = text.substr(pos, e == std::string::npos ? std::string::npos : e - pos);
        std::smatch m;
        if (std::regex_match(line, m, reqRe)) {
            matches.push_back({pos, e == std::string::npos ? text.size() : e, m[2].str(), m[3].str()});
        }
        if (e == std::string::npos) break;
        pos = e + 1;
    }
    std::vector<HarRequest> out;
    for (size_t i = 0; i < matches.size(); ++i) {
        size_t blockEnd = i + 1 < matches.size() ? matches[i + 1].start : text.size();
        if (blockEnd <= matches[i].start) continue;
        std::string block = text.substr(matches[i].start, blockEnd - matches[i].start);
        std::string method = matches[i].method;
        std::string target = trim(matches[i].target);
        if ((method != "GET" && method != "POST") || target.empty()) continue;

        size_t headerEnd = block.find("\n\n");
        std::string head = headerEnd == std::string::npos ? block : block.substr(0, headerEnd);
        std::string rest = headerEnd == std::string::npos ? "" : block.substr(headerEnd + 2);
        std::vector<std::string> lines;
        {
            std::stringstream ss(head);
            std::string line;
            while (std::getline(ss, line)) {
                if (!line.empty() && line.back() == '\r') line.pop_back();
                lines.push_back(line);
            }
        }
        if (lines.empty()) continue;
        auto headers = parseRawHeaders(std::vector<std::string>(lines.begin() + 1, lines.end()));
        std::string hostHeader = trim(headerValue(headers, "Host"));
        if (hostHeader.empty()) hostHeader = trim(headerValue(headers, ":authority"));
        bool absolute = startsWith(lower(target), "http://") || startsWith(lower(target), "https://");
        if (hostHeader.empty() && !absolute) continue;

        std::string scheme, host, path, queryRaw, url;
        int port = 0;
        if (absolute) {
            auto u = parseUri(target);
            if (!u.ok) continue;
            scheme = u.scheme;
            host = u.host;
            port = u.port;
            path = u.path;
            queryRaw = u.query;
            url = target;
        } else {
            auto hp = splitAuthority(hostHeader);
            if (hp.first.empty()) continue;
            scheme = inferRawScheme(headers);
            host = hp.first;
            port = hp.second > 0 ? hp.second : (scheme == "https" ? 443 : 80);
            size_t q = target.find('?');
            path = q == std::string::npos ? target : target.substr(0, q);
            if (path.empty()) path = "/";
            queryRaw = q == std::string::npos ? "" : target.substr(q + 1);
            url = buildUrl(scheme, host, port, path, queryRaw);
        }
        if ((scheme != "http" && scheme != "https") || host.empty() ||
            host.find(':') != std::string::npos || port < 1 || port > 65535) continue;

        auto bodyPair = extractRawBody(rest, headers, true);
        RawResponse resp = parseRawResponse(bodyPair.second);
        BodyInfo body = classifyBody(headerValue(headers, "Content-Type"), bodyPair.first, !bodyPair.first.empty());
        out.push_back(buildRequest((int)i, method, url, scheme, host, port, path, queryRaw,
                                   hostHeader, headers, body, bodyPair.first,
                                   resp.status, resp.mime, resp.text, resp.hasText));
    }
    ok = !out.empty();
    return out;
}

// ---------------------------------------------------------------------------
// 打分与字段推断
// ---------------------------------------------------------------------------

std::string normalizeKey(const std::string& key) {
    std::string out;
    for (unsigned char c : lower(key)) {
        if (std::isalnum(c)) out.push_back((char)c);
    }
    return out;
}

int usernameScore(const std::string& key) {
    std::string n = normalizeKey(key);
    if (n.find("pass") != std::string::npos || n.find("pwd") != std::string::npos) return -1;
    if (n == "username" || n == "user" || n == "userid" || n == "useraccount" ||
        n == "account" || n == "loginname" || n == "uid") return 100;
    if (n.find("username") != std::string::npos) return 95;
    if (n.find("useraccount") != std::string::npos || n.find("account") != std::string::npos) return 90;
    if (n.find("userid") != std::string::npos) return 85;
    if (n == "studentid" || n == "studentno" || n == "stuno") return 70;
    if (n.find("login") != std::string::npos) return 60;
    if (n.find("user") != std::string::npos) return 55;
    if (n.find("student") != std::string::npos) return 50;
    if (n == "name") return 30;
    return -1;
}

int passwordScore(const std::string& key) {
    std::string n = normalizeKey(key);
    if (n.find("bypass") != std::string::npos || n.find("passport") != std::string::npos) return -1;
    if (n.find("password") != std::string::npos) return 100;
    if (n.find("passwd") != std::string::npos) return 95;
    if (n.find("pwd") != std::string::npos) return 90;
    if (n == "pass") return 85;
    if (n.find("pass") != std::string::npos) return 70;
    return -1;
}

bool isStaticRequest(const HarRequest& req) {
    static const std::regex ext(
        R"(\.(png|jpe?g|gif|webp|bmp|svg|ico|css|js|mjs|woff2?|ttf|otf|eot|mp4|mp3|m4a|webm|map)(\?|$))",
        std::regex::ECMAScript | std::regex::icase);
    std::string mime = lower(req.responseMime);
    return std::regex_search(req.url, ext) || startsWith(mime, "image/") ||
           startsWith(mime, "font/") || startsWith(mime, "text/css");
}

std::vector<RawPair> buildFieldPairs(const HarRequest& req) {
    std::vector<RawPair> out;
    std::set<std::string> seen;
    auto add = [&](const RawPair& p) {
        std::string k = p.key();
        if (seen.insert(k).second) {
            RawPair q = p;
            q.usernameScore = usernameScore(k);
            q.passwordScore = passwordScore(k);
            out.push_back(q);
        }
    };
    for (const auto& p : req.query) add(p);
    for (const auto& p : req.formBody) add(p);
    if (req.hasJsonBody && req.jsonBody.isObj()) {
        for (const auto& kv : req.jsonBody.obj) {
            if (seen.insert(kv.first).second) {
                RawPair p;
                p.keyRaw = kv.first;
                p.valueRaw = jsonScalar(&kv.second);
                p.usernameScore = usernameScore(kv.first);
                p.passwordScore = passwordScore(kv.first);
                out.push_back(p);
            }
        }
    }
    return out;
}

std::string bestKey(const std::vector<RawPair>& fields, bool password) {
    int best = 39;
    std::string key;
    for (const auto& p : fields) {
        int score = password ? p.passwordScore : p.usernameScore;
        if (score > best) {
            best = score;
            key = p.key();
        }
    }
    return key;
}

std::vector<std::pair<std::string, int>> loginReasons(const HarRequest& req) {
    if (isStaticRequest(req)) return {{"静态资源", -200}};
    std::vector<std::pair<std::string, int>> out;
    std::string user = req.bestUsernameKey;
    std::string pass = req.bestPasswordKey;
    if (!pass.empty()) out.push_back({"疑似密码字段 " + pass, 45});
    if (!user.empty()) out.push_back({"疑似账号字段 " + user, 30});
    if (!user.empty() && !pass.empty()) out.push_back({"账号+密码同请求", 12});
    if (req.method == "POST") out.push_back({"POST 提交", 15});
    if (req.bodyKind == BodyKind::Form) out.push_back({"表单请求体", 8});
    if (req.bodyKind == BodyKind::Json) out.push_back({"JSON 请求体", 6});
    if (containsIgnoreCase(req.url, "login") || containsIgnoreCase(req.url, "logon") ||
        containsIgnoreCase(req.url, "auth") || containsIgnoreCase(req.url, "portal") ||
        containsIgnoreCase(req.url, "eportal") || containsIgnoreCase(req.url, "signin") ||
        containsIgnoreCase(req.url, "sign_in") || containsIgnoreCase(req.url, "connect") ||
        containsIgnoreCase(req.url, "drcom") || containsIgnoreCase(req.url, "srun")) {
        out.push_back({"URL 含登录关键字", 15});
    }
    if (containsIgnoreCase(req.url, "logout")) out.push_back({"登出请求", -60});
    if (req.query.empty() && req.bodyKind == BodyKind::None) out.push_back({"没有任何参数", -30});
    if (lower(req.responseMime).find("json") != std::string::npos) out.push_back({"响应是 JSON", 5});
    if (req.status >= 200 && req.status <= 399) out.push_back({"请求成功", 3});
    return out;
}

std::vector<std::pair<std::string, int>> checkReasons(const HarRequest& req) {
    if (isStaticRequest(req)) return {{"静态资源", -200}};
    std::vector<std::pair<std::string, int>> out;
    std::string pass = req.bestPasswordKey;
    if (req.method != "GET" && !(req.method == "POST" && pass.empty())) {
        out.push_back({"提交型请求，不像状态检测", -80});
    }
    if (containsIgnoreCase(req.url, "chkstatus") || containsIgnoreCase(req.url, "check") ||
        containsIgnoreCase(req.url, "online") || containsIgnoreCase(req.url, "status") ||
        containsIgnoreCase(req.url, "heartbeat") || containsIgnoreCase(req.url, "keepalive") ||
        containsIgnoreCase(req.url, "keep_alive") || containsIgnoreCase(req.url, "probe") ||
        containsIgnoreCase(req.url, "detect") || containsIgnoreCase(req.url, "dr1002")) {
        out.push_back({"URL 含检测关键字", 30});
    }
    std::string body = req.hasResponseText ? req.responseText : "";
    if (body.find("\"result\"") != std::string::npos || body.find("\"online\"") != std::string::npos ||
        body.find("\"status\"") != std::string::npos || body.find("dr1002") != std::string::npos) {
        out.push_back({"响应含状态字段", 20});
    }
    if (req.query.size() <= 6) out.push_back({"参数较少", 8});
    if (req.bodyKind == BodyKind::None) out.push_back({"无请求体", 5});
    if (req.status >= 200 && req.status <= 399) out.push_back({"响应正常", 5});
    if (req.method == "POST") out.push_back({"POST 探测", 5});
    if (containsIgnoreCase(req.url, "login") || containsIgnoreCase(req.url, "logout")) {
        out.push_back({"登录类地址", -20});
    }
    return out;
}

int scoreOf(const std::vector<std::pair<std::string, int>>& reasons) {
    int sum = 0;
    for (auto& r : reasons) sum += r.second;
    return sum;
}

struct Marker {
    std::string key, raw, value;
    bool ok = false;
};

Marker findMarker(const std::string& body) {
    static const std::regex re(
        R"J("([A-Za-z_][A-Za-z0-9_]*)"\s*:\s*"?(1|0|true|false|success|fail|ok|error|online|offline)(?![A-Za-z0-9])"?)J",
        std::regex::ECMAScript | std::regex::icase);
    Marker best;
    int bestScore = 0;
    for (auto it = std::sregex_iterator(body.begin(), body.end(), re); it != std::sregex_iterator(); ++it) {
        std::smatch m = *it;
        std::string key = m[1].str();
        int score = 0;
        std::string lk = lower(key);
        if (lk.find("online") != std::string::npos) score = 10;
        else if (lk.find("result") != std::string::npos) score = 9;
        else if (lk.find("success") != std::string::npos) score = 8;
        else if (lk.find("logged") != std::string::npos) score = 7;
        else if (lk.find("state") != std::string::npos) score = 5;
        else if (lk.find("status") != std::string::npos) score = 3;
        if (score > bestScore) {
            bestScore = score;
            best.key = key;
            best.raw = m[0].str();
            best.value = m[2].str();
            best.ok = true;
        }
    }
    return best;
}

bool isTruthy(const std::string& value) {
    std::string v = lower(value);
    return v == "1" || v == "true" || v == "success" || v == "ok" || v == "online";
}

std::string flipMarker(const Marker& marker) {
    std::string v = lower(marker.value);
    std::string flipped = marker.value;
    if (v == "1") flipped = "0";
    else if (v == "0") flipped = "1";
    else if (v == "true") flipped = "false";
    else if (v == "false") flipped = "true";
    else if (v == "success") flipped = "fail";
    else if (v == "fail") flipped = "success";
    else if (v == "ok") flipped = "error";
    else if (v == "error") flipped = "ok";
    else if (v == "online") flipped = "offline";
    else if (v == "offline") flipped = "online";
    std::string raw = marker.raw;
    size_t end = (!raw.empty() && raw.back() == '"') ? raw.size() - 1 : raw.size();
    size_t start = end >= marker.value.size() ? end - marker.value.size() : 0;
    if (start <= end && end <= raw.size()) raw.replace(start, end - start, flipped);
    return raw;
}

std::pair<std::string, std::string> detectOnlineOffline(const std::string& body) {
    Marker m = findMarker(body);
    if (m.ok) {
        if (isTruthy(m.value)) return {m.raw, flipMarker(m)};
        return {flipMarker(m), m.raw};
    }
    std::string online, offline;
    if (body.find("已经在线") != std::string::npos) online = "已经在线";
    else if (body.find("已登录") != std::string::npos) online = "已登录";
    else if (body.find("\"online\":true") != std::string::npos) online = "\"online\":true";
    if (body.find("未登录") != std::string::npos) offline = "未登录";
    else if (body.find("离线") != std::string::npos) offline = "离线";
    else if (body.find("\"online\":false") != std::string::npos) offline = "\"online\":false";
    return {online, offline};
}

std::string detectSuccess(const std::string& body) {
    Marker m = findMarker(body);
    if (m.ok) return isTruthy(m.value) ? m.raw : "";
    if (body.find("登录成功") != std::string::npos) return "登录成功";
    if (body.find("认证成功") != std::string::npos) return "认证成功";
    if (body.find("\"success\":true") != std::string::npos) return "\"success\":true";
    return "";
}

std::string captchaValue(const HarRequest& req) {
    static const std::regex re("captcha|validcode|verifycode|checkcode|vcode",
                               std::regex::ECMAScript | std::regex::icase);
    for (const auto& p : req.fieldPairs) {
        if (std::regex_search(p.key(), re) && !trim(p.value()).empty()) return p.value();
    }
    return "";
}

std::vector<std::string> loginConcerns(const HarRequest& req) {
    std::vector<std::string> out;
    if (req.method == "GET" && !req.bestPasswordKey.empty()) {
        out.push_back("这是 GET 登录，密码会明文出现在 URL 里");
    }
    std::vector<std::string> risky;
    static const std::regex riskRe("token|csrf|nonce|captcha|verify",
                                   std::regex::ECMAScript | std::regex::icase);
    for (const auto& p : req.fieldPairs) {
        if (!trim(p.value()).empty() && std::regex_search(p.key(), riskRe)) risky.push_back(p.key());
    }
    if (!risky.empty()) {
        std::string joined;
        for (size_t i = 0; i < risky.size() && i < 3; ++i) {
            if (i) joined += "/";
            joined += risky[i];
        }
        out.push_back("请求带 " + joined + " 等一次性参数，过期后要重新抓包");
    }
    for (const auto& h : req.headers) {
        if (lower(h.first) == "authorization" && startsWith(lower(h.second), "basic ")) {
            out.push_back("请求头带 Basic Authorization，插件只能重放抓包账号，换人需要重新生成");
            break;
        }
    }
    std::vector<std::string> sign;
    static const std::regex signRe("(^|[-_])(sign|signature|digest)$|content-md5|x-ca-",
                                   std::regex::ECMAScript | std::regex::icase);
    for (const auto& h : req.headers) {
        if (std::regex_search(h.first, signRe)) sign.push_back(h.first);
    }
    if (!sign.empty()) {
        std::string joined;
        for (size_t i = 0; i < sign.size() && i < 2; ++i) {
            if (i) joined += "/";
            joined += sign[i];
        }
        out.push_back("请求头带 " + joined + " 签名，密码替换后签名可能对不上");
    }
    for (const auto& p : req.fieldPairs) {
        if (lower(p.key()) == lower(req.bestPasswordKey)) {
            std::string pw = p.value();
            static const std::regex b64("^[A-Za-z0-9+/=]+$");
            if (pw.size() >= 32 && std::regex_match(pw, b64)) {
                out.push_back("密码疑似 JS 加密后的密文，换设备或换密码后可能失败");
            }
            break;
        }
    }
    return out;
}

void enrichRequest(HarRequest& req) {
    req.fieldPairs = buildFieldPairs(req);
    req.bestUsernameKey = bestKey(req.fieldPairs, false);
    req.bestPasswordKey = bestKey(req.fieldPairs, true);
    req.loginScore = scoreOf(loginReasons(req));
    req.checkScore = scoreOf(checkReasons(req));
    req.successKeyword = detectSuccess(req.hasResponseText ? req.responseText : "");
    auto oo = detectOnlineOffline(req.hasResponseText ? req.responseText : "");
    req.onlineKeyword = oo.first;
    req.offlineKeyword = oo.second;
    req.captchaValue = captchaValue(req);
    req.hasCaptcha = !req.captchaValue.empty();
    req.loginConcerns = loginConcerns(req);
}

// ---------------------------------------------------------------------------
// HAR 解析
// ---------------------------------------------------------------------------

std::optional<HarRequest> parseHarRequest(int index, const JsonValue& req, const JsonValue* resp) {
    std::string urlRaw = trim(jsonScalar(req.get("url")));
    if (urlRaw.empty()) return std::nullopt;
    UriParts u = parseUri(urlRaw);
    if (!u.ok) return std::nullopt;
    std::string method = trim(jsonScalar(req.get("method"), "GET"));
    std::transform(method.begin(), method.end(), method.begin(), [](unsigned char c){ return (char)std::toupper(c); });
    if (method != "GET" && method != "POST") return std::nullopt;

    std::vector<std::pair<std::string, std::string>> headers;
    std::string hostHeader;
    const JsonValue* harr = req.get("headers");
    if (harr && harr->isArr()) {
        for (const auto& h : harr->arr) {
            if (!h.isObj()) continue;
            std::string n = trim(jsonScalar(h.get("name")));
            std::string v = jsonScalar(h.get("value"));
            v.erase(std::remove(v.begin(), v.end(), '\r'), v.end());
            v.erase(std::remove(v.begin(), v.end(), '\n'), v.end());
            if (lower(n) == "host" && !v.empty()) hostHeader = v;
            if (!n.empty() && !v.empty()) headers.emplace_back(n, v);
        }
    }

    const JsonValue* post = req.get("postData");
    std::string mime = post ? lower(jsonScalar(post->get("mimeType"))) : "";
    std::string text;
    bool hasText = false;
    if (post) {
        const JsonValue* t = post->get("text");
        if (t && t->isStr() && !trim(t->str).empty()) {
            text = t->str;
            hasText = true;
        }
    }
    std::vector<RawPair> params;
    if (post) {
        const JsonValue* pa = post->get("params");
        if (pa && pa->isArr()) {
            for (const auto& p : pa->arr) {
                if (!p.isObj()) continue;
                std::string k = jsonScalar(p.get("name"));
                if (k.empty()) continue;
                RawPair rp;
                rp.keyRaw = k;
                rp.valueRaw = jsonScalar(p.get("value"));
                params.push_back(rp);
            }
        }
    }

    BodyInfo body;
    if (method != "POST" || (!hasText && params.empty())) {
        body.kind = BodyKind::None;
    } else if (mime.find("multipart") != std::string::npos) {
        body.kind = BodyKind::Raw;
    } else if (mime.find("json") != std::string::npos) {
        auto j = hasText ? parseJson(text) : std::nullopt;
        if (j && j->isObj()) {
            body.kind = BodyKind::Json;
            body.json = *j;
            body.hasJson = true;
        } else if (!params.empty()) {
            body.kind = BodyKind::Json;
            body.json.type = JsonValue::Type::Obj;
            for (const auto& p : params) body.json.obj[p.key()] = JsonValue{};
            body.hasJson = true;
            // 用字符串值填回去
            for (const auto& p : params) {
                JsonValue v; v.type = JsonValue::Type::Str; v.str = p.value();
                body.json.obj[p.key()] = v;
            }
        } else {
            body.kind = BodyKind::Raw;
        }
    } else if (mime.find("x-www-form-urlencoded") != std::string::npos ||
               (mime.empty() && hasText && text.find('=') != std::string::npos &&
                text.find('&') != std::string::npos && !startsWith(trim(text), "{") &&
                !startsWith(trim(text), "<"))) {
        body.kind = BodyKind::Form;
        body.form = hasText ? parsePairs(text) : params;
    } else if (!params.empty()) {
        body.kind = BodyKind::Form;
        body.form = params;
    } else {
        body.kind = BodyKind::Raw;
    }

    int status = 0;
    std::string respMime, respText;
    bool hasRespText = false;
    if (resp && resp->isObj()) {
        status = jsonInt(resp->get("status"));
        const JsonValue* content = resp->get("content");
        if (content && content->isObj()) {
            respMime = jsonScalar(content->get("mimeType"));
            std::string encoding = jsonScalar(content->get("encoding"));
            std::string lm = lower(respMime);
            bool textual = (!respMime.empty() &&
                            (startsWith(lm, "text/") || lm.find("json") != std::string::npos ||
                             lm.find("xml") != std::string::npos || lm.find("javascript") != std::string::npos ||
                             lm.find("x-www-form-urlencoded") != std::string::npos)) ||
                           (respMime.empty() && lower(encoding) != "base64");
            if (textual) {
                std::string t = jsonScalar(content->get("text"));
                if (!trim(t).empty()) {
                    if (lower(encoding) == "base64") t = base64Decode(t);
                    respText = t.substr(0, MAX_RESPONSE_TEXT);
                    hasRespText = true;
                }
            }
        }
    }

    return buildRequest(index, method, urlRaw, u.scheme, u.host, u.port, u.path, u.query,
                        hostHeader, headers, body, hasText ? text : "", status, respMime,
                        respText, hasRespText);
}

Analysis scoreRequests(std::vector<HarRequest> requests, int entries, bool rawSession) {
    Analysis a;
    a.entries = entries;
    a.usable = (int)requests.size();
    a.rawSession = rawSession;
    a.requests = std::move(requests);
    for (int i = 0; i < (int)a.requests.size(); ++i) {
        HarRequest& req = a.requests[i];
        enrichRequest(req);
        auto lr = loginReasons(req);
        if (req.loginScore >= LOGIN_THRESHOLD) {
            ScoredRequest s;
            s.index = req.index;
            s.score = req.loginScore;
            for (auto& r : lr) {
                s.reasons.push_back(r.first + " " + (r.second > 0 ? "+" : "") + std::to_string(r.second));
            }
            a.loginCandidates.push_back(s);
        }
        auto cr = checkReasons(req);
        if (req.checkScore >= CHECK_THRESHOLD) {
            ScoredRequest s;
            s.index = req.index;
            s.score = req.checkScore;
            for (auto& r : cr) {
                s.reasons.push_back(r.first + " " + (r.second > 0 ? "+" : "") + std::to_string(r.second));
            }
            a.checkCandidates.push_back(s);
        }
        if (!isStaticRequest(req)) a.allIndexes.push_back(req.index);
    }
    auto sortCandidates = [](std::vector<ScoredRequest>& v) {
        std::sort(v.begin(), v.end(), [](const ScoredRequest& a, const ScoredRequest& b) {
            if (a.score != b.score) return a.score > b.score;
            return a.index < b.index;
        });
    };
    sortCandidates(a.loginCandidates);
    sortCandidates(a.checkCandidates);
    return a;
}

void appendPairsJson(std::string& out, const std::vector<RawPair>& pairs) {
    out += "[";
    for (size_t i = 0; i < pairs.size(); ++i) {
        if (i) out += ",";
        out += "{\"keyRaw\":" + jsonQuote(pairs[i].keyRaw) +
               ",\"valueRaw\":" + jsonQuote(pairs[i].valueRaw) +
               ",\"key\":" + jsonQuote(pairs[i].key()) +
               ",\"value\":" + jsonQuote(pairs[i].value()) +
               ",\"usernameScore\":" + std::to_string(pairs[i].usernameScore) +
               ",\"passwordScore\":" + std::to_string(pairs[i].passwordScore) + "}";
    }
    out += "]";
}

std::string requestToJson(const HarRequest& r) {
    std::string out = "{";
    out += "\"index\":" + std::to_string(r.index);
    out += ",\"method\":" + jsonQuote(r.method);
    out += ",\"url\":" + jsonQuote(r.url);
    out += ",\"scheme\":" + jsonQuote(r.scheme);
    out += ",\"host\":" + jsonQuote(r.host);
    out += ",\"port\":" + std::to_string(r.port);
    out += ",\"authority\":" + jsonQuote(r.authority);
    out += ",\"path\":" + jsonQuote(r.path);
    out += ",\"query\":";
    appendPairsJson(out, r.query);
    out += ",\"headers\":[";
    for (size_t i = 0; i < r.headers.size(); ++i) {
        if (i) out += ",";
        out += "[" + jsonQuote(r.headers[i].first) + "," + jsonQuote(r.headers[i].second) + "]";
    }
    out += "],\"bodyKind\":" + jsonQuote(bodyKindName(r.bodyKind));
    out += ",\"formBody\":";
    appendPairsJson(out, r.formBody);
    out += ",\"jsonBody\":";
    out += r.hasJsonBody ? jsonToString(r.jsonBody) : "null";
    out += ",\"rawBody\":" + jsonQuote(r.rawBody);
    out += ",\"status\":" + std::to_string(r.status);
    out += ",\"responseMime\":" + jsonQuote(r.responseMime);
    out += ",\"responseText\":";
    out += r.hasResponseText ? jsonQuote(r.responseText) : "null";
    out += ",\"fields\":";
    appendPairsJson(out, r.fieldPairs);
    out += ",\"bestUsernameKey\":" + jsonQuote(r.bestUsernameKey);
    out += ",\"bestPasswordKey\":" + jsonQuote(r.bestPasswordKey);
    out += ",\"loginScore\":" + std::to_string(r.loginScore);
    out += ",\"checkScore\":" + std::to_string(r.checkScore);
    out += ",\"successKeyword\":" + jsonQuote(r.successKeyword);
    out += ",\"onlineKeyword\":" + jsonQuote(r.onlineKeyword);
    out += ",\"offlineKeyword\":" + jsonQuote(r.offlineKeyword);
    auto statusArr = [](const std::vector<int>& v) {
        std::string a = "[";
        for (size_t i = 0; i < v.size(); ++i) { if (i) a += ","; a += std::to_string(v[i]); }
        return a + "]";
    };
    out += ",\"onlineStatus\":" + statusArr(r.onlineStatus);
    out += ",\"offlineStatus\":" + statusArr(r.offlineStatus);
    out += ",\"captchaValue\":" + jsonQuote(r.captchaValue);
    out += ",\"hasCaptcha\":" + std::string(r.hasCaptcha ? "true" : "false");
    out += ",\"loginConcerns\":[";
    for (size_t i = 0; i < r.loginConcerns.size(); ++i) {
        if (i) out += ",";
        out += jsonQuote(r.loginConcerns[i]);
    }
    out += "]}";
    return out;
}

std::string candidatesToJson(const Analysis& a, const std::vector<ScoredRequest>& list) {
    std::string out = "[";
    for (size_t i = 0; i < list.size(); ++i) {
        if (i) out += ",";
        const ScoredRequest& s = list[i];
        const HarRequest* req = nullptr;
        for (const auto& r : a.requests) if (r.index == s.index) { req = &r; break; }
        out += "{\"score\":" + std::to_string(s.score) + ",\"reasons\":[";
        for (size_t j = 0; j < s.reasons.size(); ++j) {
            if (j) out += ",";
            out += jsonQuote(s.reasons[j]);
        }
        out += "],\"request\":";
        out += req ? requestToJson(*req) : "null";
        out += "}";
    }
    out += "]";
    return out;
}

std::string analysisToJson(const Analysis& a) {
    std::string out = "{\"ok\":true,\"entries\":" + std::to_string(a.entries) +
                      ",\"usable\":" + std::to_string(a.usable) +
                      ",\"rawSession\":" + std::string(a.rawSession ? "true" : "false") +
                      ",\"loginCandidates\":" + candidatesToJson(a, a.loginCandidates) +
                      ",\"checkCandidates\":" + candidatesToJson(a, a.checkCandidates) +
                      ",\"all\":[";
    bool first = true;
    for (int idx : a.allIndexes) {
        const HarRequest* req = nullptr;
        for (const auto& r : a.requests) if (r.index == idx) { req = &r; break; }
        if (!req) continue;
        if (!first) out += ",";
        first = false;
        out += requestToJson(*req);
    }
    out += "]}";
    return out;
}

// ---------------------------------------------------------------------------
// 模板替换
// ---------------------------------------------------------------------------

bool isIpKey(const std::string& key) {
    std::string n = normalizeKey(key);
    if (n.find("ipv6") != std::string::npos || n.find("acip") != std::string::npos ||
        n.find("gateway") != std::string::npos || n.find("server") != std::string::npos ||
        n.find("dns") != std::string::npos || n.find("v6") != std::string::npos) return false;
    return n == "ip" || n == "userip" || n == "clientip" || n == "loginip" ||
           n == "localip" || n == "wlanuserip" ||
           (n.find("ip") != std::string::npos &&
            (n.find("user") != std::string::npos || n.find("client") != std::string::npos));
}

bool isMacKey(const std::string& key) {
    std::string n = normalizeKey(key);
    if (n.find("acmac") != std::string::npos || n.find("gateway") != std::string::npos ||
        n.find("server") != std::string::npos) return false;
    return n == "mac" || n == "usermac" || n == "clientmac" || n == "wlanusermac" ||
           (n.find("mac") != std::string::npos &&
            (n.find("user") != std::string::npos || n.find("client") != std::string::npos));
}

std::string replaceValue(const std::string& key, const std::string& userKey,
                         const std::string& passKey) {
    if (lower(key) == lower(userKey)) return "${username}";
    if (lower(key) == lower(passKey)) return "${password}";
    if (isIpKey(key)) return "${ip}";
    if (isMacKey(key)) return "${mac}";
    return "";
}

std::string usernameAffix(const std::string& value) {
    if (value.find(',') == std::string::npos) return "";
    std::vector<std::string> parts;
    size_t start = 0;
    while (start <= value.size()) {
        size_t end = value.find(',', start);
        parts.push_back(value.substr(start, end == std::string::npos ? std::string::npos : end - start));
        if (end == std::string::npos) break;
        start = end + 1;
    }
    if (parts.size() < 2) return "";
    if (parts.back().size() < 2) return "";
    for (size_t i = 0; i + 1 < parts.size(); ++i) {
        if (parts[i].size() > 3) return "";
    }
    size_t last = value.rfind(',');
    return last == std::string::npos ? "" : value.substr(0, last + 1);
}

std::string knownIspSuffix(const std::string& value) {
    const size_t at = value.rfind('@');
    if (at == std::string::npos || at + 1 >= value.size()) return "";
    const std::string suffix = lower(value.substr(at + 1));
    static const std::set<std::string> known = {
        "telecom", "mobile", "unicom", "cmcc", "ctcc", "cucc",
        "dx", "lt", "yd", "edu", "cernet", "after", "before", "staff", "student"
    };
    if (suffix == "${isp}" || known.count(suffix)) return "@${isp}";
    // 未知但确实存在的 @ 后缀原样保留，避免把 user@domain 这类账号截断。
    return value.substr(at);
}

std::string usernameTemplate(const RawPair& p) {
    const std::string value = p.value();
    const std::string ispSuffix = knownIspSuffix(value);
    const std::string affix = usernameAffix(value);
    std::string base = "${username}";
    if (!affix.empty()) {
        // 前缀在原文里可能是 %2C，按原文最后一个编码逗号切，编码保持原样。
        std::string raw = p.valueRaw;
        size_t best = std::string::npos;
        size_t bestLen = 0;
        for (size_t i = 0; i < raw.size(); ++i) {
            if (raw[i] == ',') {
                best = i; bestLen = 1;
            } else if (i + 2 < raw.size() && raw[i] == '%' &&
                       (raw[i + 1] == '2') &&
                       (raw[i + 2] == 'c' || raw[i + 2] == 'C')) {
                best = i; bestLen = 3;
            }
        }
        if (best != std::string::npos) base = raw.substr(0, best + bestLen) + "${username}";
    }
    return base + ispSuffix;
}

std::string nestedTemplate(const RawPair& p, const std::string& userKey,
                           const std::string& passKey) {
    if (p.value().size() < 8 || p.value().find('&') == std::string::npos ||
        p.value().find('=') == std::string::npos) return "";
    auto inner = parsePairs(p.value());
    if (inner.size() < 2) return "";
    bool hasTemplate = false;
    for (const auto& item : inner) {
        if (lower(item.key()) == lower(userKey) || lower(item.key()) == lower(passKey) ||
            isIpKey(item.key()) || isMacKey(item.key())) {
            hasTemplate = true;
            break;
        }
    }
    if (!hasTemplate) return "";
    std::string rebuilt;
    for (size_t i = 0; i < inner.size(); ++i) {
        const auto& item = inner[i];
        std::string repl;
        if (lower(item.key()) == lower(userKey)) repl = usernameTemplate(item);
        else if (lower(item.key()) == lower(passKey)) repl = "${password}";
        else if (isIpKey(item.key())) repl = "${ip}";
        else if (isMacKey(item.key())) repl = "${mac}";
        if (i) rebuilt += "&";
        rebuilt += item.keyRaw + "=" + (repl.empty() ? item.valueRaw : repl);
    }
    std::string encoded = urlEncode(rebuilt);
    auto replaceAll = [](std::string& s, const std::string& from, const std::string& to) {
        size_t pos = 0;
        while ((pos = s.find(from, pos)) != std::string::npos) {
            s.replace(pos, from.size(), to);
            pos += to.size();
        }
    };
    replaceAll(encoded, "%24%7Busername%7D", "${username}");
    replaceAll(encoded, "%24%7Bpassword%7D", "${password}");
    replaceAll(encoded, "%24%7Bip%7D", "${ip}");
    replaceAll(encoded, "%24%7Bmac%7D", "${mac}");
    return encoded;
}

std::string rebuildPairs(const std::vector<RawPair>& pairs, const std::string& userKey,
                         const std::string& passKey) {
    std::string out;
    for (size_t i = 0; i < pairs.size(); ++i) {
        const auto& p = pairs[i];
        std::string replaced;
        if (lower(p.key()) == lower(userKey)) replaced = usernameTemplate(p);
        else if (lower(p.key()) == lower(passKey)) replaced = "${password}";
        else if (isIpKey(p.key())) replaced = "${ip}";
        else if (isMacKey(p.key())) replaced = "${mac}";
        else replaced = nestedTemplate(p, userKey, passKey);
        if (i) out += "&";
        if (!replaced.empty()) out += p.keyRaw + "=" + replaced;
        else out += p.keyRaw + "=" + p.valueRaw;
    }
    return out;
}

std::string templateHeaderValue(const std::string& value, const HarRequest& req) {
    std::string out = value;
    std::vector<RawPair> refs = req.query;
    refs.insert(refs.end(), req.formBody.begin(), req.formBody.end());
    for (const auto& p : req.query) {
        auto nested = parsePairs(p.value());
        refs.insert(refs.end(), nested.begin(), nested.end());
    }
    for (const auto& p : req.formBody) {
        auto nested = parsePairs(p.value());
        refs.insert(refs.end(), nested.begin(), nested.end());
    }
    for (const auto& p : refs) {
        std::string ph;
        if (isIpKey(p.key())) ph = "${ip}";
        else if (isMacKey(p.key())) ph = "${mac}";
        if (ph.empty() || p.value().size() < 6) continue;
        size_t pos = 0;
        while ((pos = out.find(p.value(), pos)) != std::string::npos) {
            out.replace(pos, p.value().size(), ph);
            pos += ph.size();
        }
    }
    static const std::regex addrRe(
        R"(((?:wlan_?)?user_?ip|(?:wlan_?)?client_?ip|login_?ip|(?:wlan_?)?user_?mac|(?:wlan_?)?client_?mac|mac)=([^&;\s]+))",
        std::regex::ECMAScript | std::regex::icase);
    std::string rebuilt;
    size_t last = 0;
    for (auto it = std::sregex_iterator(out.begin(), out.end(), addrRe); it != std::sregex_iterator(); ++it) {
        std::smatch m = *it;
        size_t start = (size_t)m.position();
        bool boundary = start == 0 || !(std::isalnum((unsigned char)out[start - 1]) || out[start - 1] == '_');
        if (!boundary) continue;
        rebuilt += out.substr(last, start - last);
        std::string key = m[1].str();
        rebuilt += key + "=" + (containsIgnoreCase(key, "mac") ? "${mac}" : "${ip}");
        last = start + m.length();
    }
    rebuilt += out.substr(last);
    return rebuilt;
}

JsonValue replaceJson(const JsonValue& obj, const std::string& userKey, const std::string& passKey) {
    JsonValue out;
    if (!obj.isObj()) return obj;
    out.type = JsonValue::Type::Obj;
    for (const auto& kv : obj.obj) {
        const JsonValue& v = kv.second;
        if (v.isObj()) {
            out.obj[kv.first] = replaceJson(v, userKey, passKey);
        } else if (v.isArr()) {
            JsonValue arr; arr.type = JsonValue::Type::Arr;
            for (const auto& item : v.arr) {
                arr.arr.push_back(item.isObj() ? replaceJson(item, userKey, passKey) : item);
            }
            out.obj[kv.first] = arr;
        } else if (v.isStr()) {
            JsonValue nv; nv.type = JsonValue::Type::Str;
            if (lower(kv.first) == lower(userKey)) nv.str = usernameAffix(v.str) + "${username}";
            else if (lower(kv.first) == lower(passKey)) nv.str = "${password}";
            else {
                std::string r = replaceValue(kv.first, userKey, passKey);
                nv.str = r.empty() ? v.str : r;
            }
            out.obj[kv.first] = nv;
        } else {
            std::string r = replaceValue(kv.first, userKey, passKey);
            if (!r.empty()) {
                JsonValue nv; nv.type = JsonValue::Type::Str; nv.str = r;
                out.obj[kv.first] = nv;
            } else {
                out.obj[kv.first] = v;
            }
        }
    }
    return out;
}

std::string bodyText(const HarRequest& req, const std::string& userKey, const std::string& passKey) {
    switch (req.bodyKind) {
        case BodyKind::Form: return rebuildPairs(req.formBody, userKey, passKey);
        case BodyKind::Json: {
            if (req.hasJsonBody) return jsonToString(replaceJson(req.jsonBody, userKey, passKey));
            return req.rawBody;
        }
        case BodyKind::Raw: return req.rawBody;
        case BodyKind::None: return "";
    }
    return "";
}

std::vector<std::pair<std::string, std::string>> filteredHeaders(const HarRequest& req) {
    static const std::set<std::string> skip = {
        "host", "content-length", "connection", "proxy-connection", "keep-alive",
        "transfer-encoding", "upgrade", "http2-settings", "te", "trailer", "accept-encoding"
    };
    std::set<std::string> seen;
    std::vector<std::pair<std::string, std::string>> out;
    for (const auto& h : req.headers) {
        std::string name = h.first;
        if (!name.empty() && name[0] == ':') continue;
        std::string lname = lower(name);
        if (skip.count(lname)) continue;
        std::string clean = templateHeaderValue(h.second, req);
        clean.erase(std::remove(clean.begin(), clean.end(), '\r'), clean.end());
        clean.erase(std::remove(clean.begin(), clean.end(), '\n'), clean.end());
        clean = trim(clean);
        if (clean.empty()) continue;
        if (!seen.insert(lname).second) {
            for (auto& existing : out) {
                if (lower(existing.first) == lname) {
                    existing.second += (lname == "cookie" ? "; " : ", ") + clean;
                    break;
                }
            }
        } else {
            out.emplace_back(name, clean);
        }
    }
    return out;
}

std::string rawRequest(const HarRequest& req, const std::string& userKey, const std::string& passKey) {
    std::string out;
    std::string query = rebuildPairs(req.query, userKey, passKey);
    // 请求行用绝对地址：插件加载器只从绝对地址能拿到 scheme，
    // 相对路径 + Host 会被它默认成 http，HTTPS 网关就会被降级成明文。
    std::string scheme = req.scheme.empty() ? "http" : req.scheme;
    std::string authority = req.authority.empty()
        ? (req.port == (scheme == "https" ? 443 : 80)
               ? req.host : req.host + ":" + std::to_string(req.port))
        : req.authority;
    std::string target = req.path.empty() ? "/" : req.path;
    std::string absolute = scheme + "://" + authority + target;
    if (!query.empty()) absolute += "?" + query;
    out += req.method + " " + absolute + " HTTP/1.1\n";
    out += "Host: " + authority + "\n";
    auto headers = filteredHeaders(req);
    headers.emplace_back("Accept-Encoding", "gzip, deflate");
    bool hasContentType = false;
    for (const auto& h : headers) if (lower(h.first) == "content-type") hasContentType = true;
    if (req.method == "POST" && !hasContentType) {
        if (req.bodyKind == BodyKind::Form) headers.emplace_back("Content-Type", "application/x-www-form-urlencoded");
        else if (req.bodyKind == BodyKind::Json) headers.emplace_back("Content-Type", "application/json");
    }
    for (const auto& h : headers) out += h.first + ": " + h.second + "\n";
    if (req.method == "POST") {
        std::string body = bodyText(req, userKey, passKey);
        if (!body.empty()) out += "\n" + body;
    }
    while (!out.empty() && out.back() == '\n') out.pop_back();
    return out;
}

// ---------------------------------------------------------------------------
// YAML 拼装
// ---------------------------------------------------------------------------

std::string q(const std::string& s) {
    std::string out = "\"";
    for (char c : s) {
        switch (c) {
            case '\\': out += "\\\\"; break;
            case '"': out += "\\\""; break;
            case '\r': break;
            case '\n': out += "\\n"; break;
            case '\t': out += "\\t"; break;
            default: out.push_back(c);
        }
    }
    out += "\"";
    return out;
}

std::string block(const std::string& text, const std::string& indent) {
    std::string out;
    size_t start = 0;
    while (start <= text.size()) {
        size_t end = text.find('\n', start);
        std::string line = text.substr(start, end == std::string::npos ? std::string::npos : end - start);
        if (!line.empty()) out += indent + line;
        if (end == std::string::npos) break;
        out += "\n";
        start = end + 1;
    }
    return out;
}

std::vector<std::string> hostEntries(const std::vector<HarRequest>& reqs) {
    std::vector<std::string> out;
    std::set<std::string> seen;
    for (const auto& r : reqs) {
        std::string hp = lower(r.hostPort());
        if (seen.insert(hp).second) out.push_back(hp);
    }
    return out;
}

std::string normalizedPath(const std::string& p) {
    if (p.empty()) return "/";
    if (p.size() > 1 && p.back() == '/') {
        std::string v = p;
        while (v.size() > 1 && v.back() == '/') v.pop_back();
        return v.empty() ? "/" : v;
    }
    return p;
}

bool sameEndpoint(const HarRequest& a, const HarRequest& b) {
    return lower(a.host) == lower(b.host) && a.port == b.port &&
           normalizedPath(a.path) == normalizedPath(b.path);
}

bool sameExchange(const HarRequest& a, const HarRequest& b) {
    if (!sameEndpoint(a, b)) return false;
    if (a.method != b.method) return false;
    if (a.target() != b.target()) return false;
    if (a.bodyKind != b.bodyKind) return false;
    return bodyText(a, "", "") == bodyText(b, "", "");
}

bool hasCredentialTemplate(const std::string& raw) {
    return raw.find("${username}") != std::string::npos ||
           raw.find("${password}") != std::string::npos;
}

std::string buildYaml(const std::string& pluginId, const std::string& pluginName,
                      const std::string& description, const std::string& ssid,
                      const HarRequest& login, const HarRequest& check,
                      const std::string& userKey, const std::string& passKey,
                      const std::string& successKeyword,
                      const std::string& onlineKeyword, const std::string& offlineKeyword) {
    // check 必须是独立探测请求：完整请求被复制，或带账号密码模板，
    // 都会在每次探测时重复登录。同 path 但 query/method/body 不同是允许的。
    if (sameExchange(login, check)) {
        throw std::runtime_error("检测请求复制了登录请求，不能把登录包当检测请求");
    }
    const std::string loginRaw = rawRequest(login, userKey, passKey);
    const std::string checkRaw = rawRequest(check, userKey, passKey);
    if (!check.bestPasswordKey.empty() || hasCredentialTemplate(checkRaw)) {
        throw std::runtime_error("检测请求包含账号或密码参数，不能作为在线探测");
    }
    const bool hasOnline = !onlineKeyword.empty() || !check.onlineStatus.empty();
    const bool hasOffline = !offlineKeyword.empty() || !check.offlineStatus.empty();
    if (!hasOnline || !hasOffline) {
        throw std::runtime_error("检测请求缺少在线/离线判定（关键字或 HTTP 状态码）");
    }
    if (!onlineKeyword.empty() && onlineKeyword == offlineKeyword) {
        throw std::runtime_error("检测请求的在线/离线关键字不能相同");
    }
    if (!check.onlineStatus.empty() && !check.offlineStatus.empty()) {
        for (int c : check.onlineStatus) {
            if (std::find(check.offlineStatus.begin(), check.offlineStatus.end(), c) !=
                check.offlineStatus.end()) {
                throw std::runtime_error("检测请求的在线/离线状态码不能相同");
            }
        }
    }
    std::string out;
    out += "id: " + q(pluginId) + "\n";
    out += "name: " + q(pluginName) + "\n";
    out += "version: 1\n";
    out += "description: " + q(description) + "\n";
    out += "network:\n  ssid:\n";
    {
        size_t start = 0;
        while (start <= ssid.size()) {
            size_t end = ssid.find(',', start);
            std::string s = trim(ssid.substr(start, end == std::string::npos ? std::string::npos : end - start));
            if (!s.empty()) out += "    - " + q(s) + "\n";
            if (end == std::string::npos) break;
            start = end + 1;
        }
    }
    out += "  bind_process: true\n  promote_network: true\n  auth_over_wifi: true\n";
    out += "sandbox:\n  hosts:\n";
    for (const auto& h : hostEntries({login, check})) out += "    - " + q(h) + "\n";
    out += "fields:\n";
    out += "  - id: username\n    name: " + q("用户名") + "\n    type: text\n    required: true\n";
    out += "  - id: password\n    name: " + q("密码") + "\n    type: password\n    required: true\n";
    out += "check:\n  request: |\n";
    out += block(checkRaw, "    ") + "\n";
    auto statusLines = [](const std::vector<int>& v) {
        if (v.empty()) return std::string();
        if (v.size() == 1) return "    status: " + std::to_string(v.front()) + "\n";
        std::string o = "    status:\n";
        for (int c : v) o += "      - " + std::to_string(c) + "\n";
        return o;
    };
    if (!onlineKeyword.empty() || !check.onlineStatus.empty()) {
        out += "  online_when:\n";
        if (!onlineKeyword.empty()) out += "    contains: " + q(onlineKeyword) + "\n";
        out += statusLines(check.onlineStatus);
    }
    if (!offlineKeyword.empty() || !check.offlineStatus.empty()) {
        out += "  offline_when:\n";
        if (!offlineKeyword.empty()) out += "    contains: " + q(offlineKeyword) + "\n";
        out += statusLines(check.offlineStatus);
    }
    out += "login:\n  steps:\n    - name: auth\n      request: |\n";
    out += block(loginRaw, "        ") + "\n";
    if (!successKeyword.empty()) out += "      success_when:\n        contains: " + q(successKeyword) + "\n";
    return out;
}

// ---------------------------------------------------------------------------
// 从 JSON 还原文档
// ---------------------------------------------------------------------------

std::vector<RawPair> pairsFromJson(const JsonValue* arr) {
    std::vector<RawPair> out;
    if (!arr || !arr->isArr()) return out;
    for (const auto& v : arr->arr) {
        if (!v.isObj()) continue;
        RawPair p;
        p.keyRaw = jsonScalar(v.get("keyRaw"));
        p.valueRaw = jsonScalar(v.get("valueRaw"));
        out.push_back(p);
    }
    return out;
}

HarRequest requestFromJson(const JsonValue& j) {
    HarRequest r;
    r.index = jsonInt(j.get("index"));
    r.method = jsonScalar(j.get("method"));
    r.url = jsonScalar(j.get("url"));
    r.scheme = jsonScalar(j.get("scheme"));
    r.host = jsonScalar(j.get("host"));
    r.port = jsonInt(j.get("port"));
    r.authority = jsonScalar(j.get("authority"));
    r.path = jsonScalar(j.get("path"));
    r.query = pairsFromJson(j.get("query"));
    r.headers.clear();
    const JsonValue* h = j.get("headers");
    if (h && h->isArr()) {
        for (const auto& item : h->arr) {
            if (item.isArr() && item.arr.size() >= 2) {
                r.headers.emplace_back(jsonScalar(&item.arr[0]), jsonScalar(&item.arr[1]));
            } else if (item.isObj()) {
                r.headers.emplace_back(jsonScalar(item.get("name")), jsonScalar(item.get("value")));
            }
        }
    }
    r.bodyKind = bodyKindFromName(jsonScalar(j.get("bodyKind")));
    r.formBody = pairsFromJson(j.get("formBody"));
    const JsonValue* jb = j.get("jsonBody");
    if (jb && jb->isObj()) {
        r.jsonBody = *jb;
        r.hasJsonBody = true;
    }
    r.rawBody = normalizeNewlines(jsonScalar(j.get("rawBody")));
    r.status = jsonInt(j.get("status"));
    r.responseMime = jsonScalar(j.get("responseMime"));
    const JsonValue* rt = j.get("responseText");
    if (rt && rt->isStr()) {
        r.responseText = rt->str;
        r.hasResponseText = true;
    }
    auto readStatuses = [&](const char* key, std::vector<int>& dst) {
        const JsonValue* a = j.get(key);
        if (!a || !a->isArr()) return;
        for (const auto& v : a->arr) {
            int code = v.isNum() ? (int)v.num : (v.isStr() ? std::atoi(v.str.c_str()) : -1);
            if (code >= 100 && code <= 599) dst.push_back(code);
        }
    };
    readStatuses("onlineStatus", r.onlineStatus);
    readStatuses("offlineStatus", r.offlineStatus);
    enrichRequest(r);
    return r;
}

std::string errorJson(const std::string& msg) {
    return "{\"error\":" + jsonQuote(msg) + "}";
}

} // namespace

std::string harAnalyzeJson(const std::string& raw, bool rawOnly) {
    try {
        size_t start = 0;
        while (start < raw.size() &&
               (raw[start] == '\xEF' || raw[start] == '\xBB' || raw[start] == '\xBF' ||
                std::isspace((unsigned char)raw[start]))) {
            ++start;
        }
        bool isJson = start < raw.size() && raw[start] == '{';
        if (rawOnly || !isJson) {
            bool ok = false;
            auto requests = parseRawSessions(raw, ok);
            if (!ok || requests.empty()) {
                throw std::runtime_error(rawOnly
                    ? "不是原始 HTTP 会话：找不到 GET/POST 请求行"
                    : "既不是 HAR，也不像原始 HTTP 会话。原始会话应以 GET/POST 请求行开头。");
            }
            int usable = (int)requests.size();
            return analysisToJson(scoreRequests(std::move(requests), usable, true));
        }

        auto root = parseJson(raw);
        if (!root || !root->isObj()) throw std::runtime_error("不是合法 JSON，确认导出的是 HAR 文件");
        const JsonValue* log = root->get("log");
        if (!log || !log->isObj()) throw std::runtime_error("缺少 log 节点，不是 HAR 1.2 文件");
        const JsonValue* entries = log->get("entries");
        if (!entries || !entries->isArr()) throw std::runtime_error("HAR 里没有 entries");
        if (entries->arr.empty()) throw std::runtime_error("HAR 里没有任何请求");

        std::vector<HarRequest> requests;
        int limit = std::min((int)entries->arr.size(), MAX_ENTRIES);
        for (int i = 0; i < limit; ++i) {
            const JsonValue& entry = entries->arr[i];
            if (!entry.isObj()) continue;
            const JsonValue* req = entry.get("request");
            if (!req || !req->isObj()) continue;
            auto built = parseHarRequest(i, *req, entry.get("response"));
            if (built) requests.push_back(*built);
        }
        if (requests.empty()) {
            throw std::runtime_error("没有可用的 HTTP 请求（可能全是静态资源或格式异常）");
        }
        return analysisToJson(scoreRequests(std::move(requests), (int)entries->arr.size(), false));
    } catch (const std::exception& e) {
        return errorJson(e.what());
    } catch (...) {
        return errorJson("解析失败");
    }
}

std::string harCheckFromPluginJson(const std::string& checkJson,
                                   const std::string& globalHeadersJson) {
    try {
        auto check = parseJson(checkJson);
        auto global = parseJson(globalHeadersJson);
        if (!check || !check->isObj()) throw std::runtime_error("检测请求 JSON 无效");
        std::string url = trim(jsonScalar(check->get("url")));
        UriParts u = parseUri(url);
        if (!u.ok) throw std::runtime_error("检测地址不是 http/https");
        std::string method = trim(jsonScalar(check->get("method")));
        std::transform(method.begin(), method.end(), method.begin(), [](unsigned char c){ return (char)std::toupper(c); });
        if (method != "GET" && method != "POST") throw std::runtime_error("检测方法只支持 GET/POST");

        std::vector<std::pair<std::string, std::string>> merged;
        auto addHeader = [&](const std::string& k, const std::string& v) {
            if (k.empty() || v.empty()) return;
            for (auto& h : merged) {
                if (lower(h.first) == lower(k)) { h.second = v; return; }
            }
            merged.emplace_back(k, v);
        };
        if (global && global->isObj()) {
            for (const auto& kv : global->obj) addHeader(kv.first, jsonScalar(&kv.second));
        }
        const JsonValue* ch = check->get("headers");
        if (ch && ch->isObj()) {
            for (const auto& kv : ch->obj) addHeader(kv.first, jsonScalar(&kv.second));
        } else if (ch && ch->isArr()) {
            for (const auto& item : ch->arr) {
                if (item.isArr() && item.arr.size() >= 2) {
                    addHeader(jsonScalar(&item.arr[0]), jsonScalar(&item.arr[1]));
                } else if (item.isObj()) {
                    addHeader(jsonScalar(item.get("name")), jsonScalar(item.get("value")));
                }
            }
        }
        std::string host = u.port == 80 || u.port == 443 ? u.host : u.host + ":" + std::to_string(u.port);
        addHeader("Host", host);

        std::string body;
        const JsonValue* b = check->get("body");
        bool hasBody = false;
        if (b && b->isStr() && !b->str.empty()) {
            body = b->str;
            hasBody = true;
        }
        std::string mime;
        for (const auto& h : merged) if (lower(h.first) == "content-type") mime = h.second;
        BodyInfo bi = classifyBody(mime, body, hasBody);
        HarRequest req = buildRequest(0, method, url, u.scheme, u.host, u.port, u.path, u.query,
                                      host, merged, bi, body, 0, "", "", false);
        enrichRequest(req);
        return requestToJson(req);
    } catch (const std::exception& e) {
        return errorJson(e.what());
    } catch (...) {
        return errorJson("检测请求解析失败");
    }
}

std::string harBuildYamlJson(const std::string& specJson) {
    try {
        auto spec = parseJson(specJson);
        if (!spec || !spec->isObj()) throw std::runtime_error("BuildSpec 无效");
        const JsonValue* login = spec->get("login");
        const JsonValue* check = spec->get("check");
        if (!login || !login->isObj()) throw std::runtime_error("缺少登录请求");
        if (!check || !check->isObj()) throw std::runtime_error("缺少检测请求");
        HarRequest loginReq = requestFromJson(*login);
        HarRequest checkReq = requestFromJson(*check);
        std::string yaml = buildYaml(
            jsonScalar(spec->get("pluginId")),
            jsonScalar(spec->get("pluginName")),
            jsonScalar(spec->get("description")),
            jsonScalar(spec->get("ssid")),
            loginReq, checkReq,
            jsonScalar(spec->get("usernameKey")),
            jsonScalar(spec->get("passwordKey")),
            jsonScalar(spec->get("successKeyword")),
            jsonScalar(spec->get("onlineKeyword")),
            jsonScalar(spec->get("offlineKeyword")));
        return "{\"yaml\":" + jsonQuote(yaml) + "}";
    } catch (const std::exception& e) {
        return errorJson(e.what());
    } catch (...) {
        return errorJson("生成 YAML 失败");
    }
}

} // namespace lumina
