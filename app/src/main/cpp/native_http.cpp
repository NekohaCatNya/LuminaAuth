#include "native_http.h"

#include <sys/socket.h>
#include <sys/select.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <arpa/inet.h>
#include <netdb.h>
#include <unistd.h>
#include <fcntl.h>
#include <errno.h>
#include <chrono>
#include <cstring>
#include <cstdlib>
#include <cstdio>
#include <mutex>
#include <sstream>
#include <zlib.h>

namespace lumina {

// 单次响应体上限，防止异常巨大的门户页面把内存打满（与 Java 侧 MAX_BODY_CHARS 对齐）
static const int kMaxBodyBytes = 512 * 1024;
static const char* kUserAgent =
    "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/153.0.0.0 Mobile Safari/537.36";

static std::mutex g_bindIfaceMutex;
static std::string g_bindIface;

void setBindInterface(const std::string& iface) {
    std::lock_guard<std::mutex> lock(g_bindIfaceMutex);
    g_bindIface = iface;
}

static int bindSocketToIface(int sock) {
    // 先在本线程复制一份快照再使用，避免另一线程重新赋值 std::string 时
    // c_str() 指向的旧缓冲区被释放，导致 setsockopt 读到悬空内存。
    std::string iface;
    {
        std::lock_guard<std::mutex> lock(g_bindIfaceMutex);
        iface = g_bindIface;
    }
    if (iface.empty()) return 0;
    return setsockopt(sock, SOL_SOCKET, SO_BINDTODEVICE,
                      iface.c_str(), iface.size());
}

struct UrlParts {
    std::string host;
    int port = 80;
    std::string path = "/";
    bool https = false;
    bool ok = false;
};

static std::string toLower(std::string s);

static UrlParts parseUrl(const std::string& url) {
    UrlParts p;
    std::string low = toLower(url);
    size_t prefix = 0;
    if (low.compare(0, 8, "https://") == 0) {
        p.https = true;
        p.port = 443;
        prefix = 8;
    } else if (low.compare(0, 7, "http://") == 0) {
        p.https = false;
        p.port = 80;
        prefix = 7;
    } else {
        return p;
    }
    std::string rest = url.substr(prefix);
    size_t slash = rest.find('/');
    std::string hostPort = (slash == std::string::npos) ? rest : rest.substr(0, slash);
    p.path = (slash == std::string::npos) ? "/" : rest.substr(slash);
    if (p.path.empty()) p.path = "/";
    size_t colon = hostPort.find(':');
    if (colon != std::string::npos) {
        p.host = hostPort.substr(0, colon);
        p.port = atoi(hostPort.substr(colon + 1).c_str());
    } else {
        p.host = hostPort;
    }
    p.ok = !p.host.empty() && p.port > 0;
    return p;
}

// 非阻塞 connect + select 超时；成功返回 socket，失败返回 -1 并写入 err
static bool isCancelled(const std::atomic<bool>* cancel) {
    return cancel != nullptr && cancel->load(std::memory_order_relaxed);
}

static int connectWithTimeout(const std::string& host, int port, int timeoutMs,
                              std::string& err, const std::atomic<bool>* cancel = nullptr) {
    if (isCancelled(cancel)) { err = "cancelled"; return -1; }
    struct addrinfo hints;
    memset(&hints, 0, sizeof(hints));
    hints.ai_family = AF_INET;
    hints.ai_socktype = SOCK_STREAM;
    struct addrinfo* res = nullptr;
    char portStr[16];
    snprintf(portStr, sizeof(portStr), "%d", port);
    if (getaddrinfo(host.c_str(), portStr, &hints, &res) != 0 || res == nullptr) {
        err = "dns_failed";
        return -1;
    }
    int sock = socket(AF_INET, SOCK_STREAM, 0);
    if (sock < 0) {
        freeaddrinfo(res);
        err = "socket_failed";
        return -1;
    }
    if (isCancelled(cancel)) {
        close(sock);
        freeaddrinfo(res);
        err = "cancelled";
        return -1;
    }
    bindSocketToIface(sock);

    fcntl(sock, F_SETFL, O_NONBLOCK);
    int rc = connect(sock, res->ai_addr, res->ai_addrlen);
    if (rc < 0 && errno != EINPROGRESS) {
        close(sock);
        freeaddrinfo(res);
        err = "connect_failed";
        return -1;
    }
    if (rc < 0) {
        const auto deadline = std::chrono::steady_clock::now() +
                              std::chrono::milliseconds(timeoutMs > 0 ? timeoutMs : 1);
        bool connected = false;
        while (true) {
            if (isCancelled(cancel)) {
                err = "cancelled";
                break;
            }
            auto now = std::chrono::steady_clock::now();
            if (now >= deadline) {
                err = "connect_timeout";
                break;
            }
            long long remainingMs =
                std::chrono::duration_cast<std::chrono::milliseconds>(deadline - now).count();
            long long sliceMs = std::min<long long>(remainingMs > 0 ? remainingMs : 1, 200);
            fd_set wfds;
            FD_ZERO(&wfds);
            FD_SET(sock, &wfds);
            struct timeval tv;
            tv.tv_sec = (time_t)(sliceMs / 1000);
            tv.tv_usec = (suseconds_t)((sliceMs % 1000) * 1000);
            rc = select(sock + 1, nullptr, &wfds, nullptr, &tv);
            if (rc < 0) {
                if (errno == EINTR) continue;
                err = "select_error";
                break;
            }
            if (rc == 0) continue;
            int soErr = 0;
            socklen_t len = sizeof(soErr);
            if (getsockopt(sock, SOL_SOCKET, SO_ERROR, &soErr, &len) < 0 || soErr != 0) {
                err = "connect_refused";
                break;
            }
            connected = true;
            break;
        }
        if (!connected) {
            close(sock);
            freeaddrinfo(res);
            return -1;
        }
    }
    freeaddrinfo(res);
    fcntl(sock, F_SETFL, 0);
    int one = 1;
    setsockopt(sock, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
    return sock;
}

static bool sendAll(int sock, const std::string& data, const std::atomic<bool>* cancel = nullptr) {
    size_t sent = 0;
    while (sent < data.size()) {
        if (isCancelled(cancel)) return false;
        ssize_t n = send(sock, data.c_str() + sent, data.size() - sent, 0);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return false;
        sent += (size_t)n;
    }
    return true;
}

// 解析响应头里的 Content-Length（传入已转小写的完整响应头文本）。
static long long headerContentLength(const std::string& headLower) {
    const std::string key = "content-length:";
    size_t pos = 0;
    while (pos < headLower.size()) {
        size_t eol = headLower.find("\r\n", pos);
        size_t end = (eol == std::string::npos) ? headLower.size() : eol;
        if (end >= pos + key.size() && headLower.compare(pos, key.size(), key) == 0) {
            std::string v = headLower.substr(pos + key.size(), end - pos - key.size());
            size_t a = 0;
            while (a < v.size() && (v[a] == ' ' || v[a] == '\t')) ++a;
            char* ep = nullptr;
            long long n = std::strtoll(v.c_str() + a, &ep, 10);
            if (ep != v.c_str() + a && n >= 0) return n;
        }
        if (eol == std::string::npos) break;
        pos = eol + 2;
    }
    return -1;
}

// 检查 chunked 正文是否已经收到终止块（含 0\r\n 与结尾空行/可选 trailer），
// 收到即结束读取，不必等服务端主动断开。
static bool chunkedBodyComplete(const std::string& raw, size_t bodyStart) {
    size_t pos = bodyStart;
    while (true) {
        size_t eol = raw.find("\r\n", pos);
        if (eol == std::string::npos) return false;
        std::string line = raw.substr(pos, eol - pos);
        size_t semi = line.find(';');
        if (semi != std::string::npos) line.resize(semi);
        size_t a = 0, b = line.size();
        while (a < b && (line[a] == ' ' || line[a] == '\t')) ++a;
        while (b > a && (line[b - 1] == ' ' || line[b - 1] == '\t')) --b;
        if (a == b) return false;
        std::string sizeText = line.substr(a, b - a);
        char* ep = nullptr;
        unsigned long long chunk = std::strtoull(sizeText.c_str(), &ep, 16);
        if (ep == sizeText.c_str() || *ep != '\0') return false;
        pos = eol + 2;
        if (chunk == 0ULL) {
            while (true) {
                size_t te = raw.find("\r\n", pos);
                if (te == std::string::npos) return false;
                if (te == pos) return true;
                pos = te + 2;
            }
        }
        if (chunk > (unsigned long long)(raw.size() - pos)) return false;
        pos += (size_t)chunk;
        if (pos + 2 > raw.size()) return false;
        if (raw[pos] != '\r' || raw[pos + 1] != '\n') return false;
        pos += 2;
    }
}

// 读响应：真正的总截止时间 + 达到 Content-Length / chunked 终止块即提前结束。
static std::string readAll(int sock, int timeoutMs, const std::atomic<bool>* cancel = nullptr) {
    std::string out;
    out.reserve(8192);
    const auto deadline = std::chrono::steady_clock::now() +
                          std::chrono::milliseconds(timeoutMs > 0 ? timeoutMs : 1);
    size_t headerEnd = std::string::npos;
    long long contentLength = -1;
    bool chunked = false;
    while (true) {
        if (isCancelled(cancel)) break;
        auto now = std::chrono::steady_clock::now();
        if (now >= deadline) break;
        long long remainingMs =
            std::chrono::duration_cast<std::chrono::milliseconds>(deadline - now).count();
        if (remainingMs <= 0) break;
        // 分片 select，保证取消标志能及时生效。
        long long sliceMs = std::min<long long>(remainingMs, 200);
        fd_set rfds;
        FD_ZERO(&rfds);
        FD_SET(sock, &rfds);
        struct timeval tv;
        tv.tv_sec = (time_t)(sliceMs / 1000);
        tv.tv_usec = (suseconds_t)((sliceMs % 1000) * 1000);
        int rc = select(sock + 1, &rfds, nullptr, nullptr, &tv);
        if (rc < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (rc == 0) continue;
        if (isCancelled(cancel)) break;
        char buf[4096];
        ssize_t n = recv(sock, buf, sizeof(buf), 0);
        if (n < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (n == 0) break;
        out.append(buf, (size_t)n);
        if (headerEnd == std::string::npos) {
            headerEnd = out.find("\r\n\r\n");
            if (headerEnd != std::string::npos) {
                std::string headLower = toLower(out.substr(0, headerEnd));
                contentLength = headerContentLength(headLower);
                size_t te = headLower.find("transfer-encoding:");
                if (te != std::string::npos) {
                    size_t teEnd = headLower.find("\r\n", te);
                    std::string teLine = headLower.substr(te, teEnd == std::string::npos
                                                               ? std::string::npos : teEnd - te);
                    chunked = teLine.find("chunked") != std::string::npos;
                }
            }
        }
        if (headerEnd != std::string::npos) {
            size_t bodyStart = headerEnd + 4;
            if (chunked) {
                if (chunkedBodyComplete(out, bodyStart)) break;
            } else if (contentLength >= 0 &&
                       (long long)(out.size() - bodyStart) >= contentLength) {
                break;
            }
        }
        if ((int)out.size() >= kMaxBodyBytes) break;
    }
    return out;
}

// 解析 Transfer-Encoding: chunked 的响应体
static std::string decodeChunked(const std::string& raw) {
    std::string out;
    size_t pos = 0;
    while (pos < raw.size()) {
        size_t lineEnd = raw.find("\r\n", pos);
        if (lineEnd == std::string::npos) break;
        std::string sizeLine = raw.substr(pos, lineEnd - pos);
        size_t semi = sizeLine.find(';');
        if (semi != std::string::npos) sizeLine = sizeLine.substr(0, semi);
        long chunk = strtol(sizeLine.c_str(), nullptr, 16);
        pos = lineEnd + 2;
        if (chunk <= 0) break;
        if ((size_t)chunk > raw.size() - pos) {
            out.append(raw, pos, raw.size() - pos);
            break;
        }
        out.append(raw, pos, (size_t)chunk);
        pos += (size_t)chunk;
        if (raw.compare(pos, 2, "\r\n") == 0) pos += 2;
        if ((int)out.size() >= kMaxBodyBytes) break;
    }
    return out;
}

static std::string toLower(std::string s) {
    for (size_t i = 0; i < s.size(); ++i) {
        if (s[i] >= 'A' && s[i] <= 'Z') s[i] = (char)(s[i] - 'A' + 'a');
    }
    return s;
}

static bool inflateBody(const std::string& input, int windowBits, std::string& output) {
    if (input.empty()) return false;
    z_stream zs;
    memset(&zs, 0, sizeof(zs));
    if (inflateInit2(&zs, windowBits) != Z_OK) return false;
    zs.next_in = (Bytef*) input.data();
    zs.avail_in = (uInt) input.size();
    char buf[16384];
    int ret = Z_OK;
    while (ret != Z_STREAM_END) {
        zs.next_out = (Bytef*) buf;
        zs.avail_out = sizeof(buf);
        ret = inflate(&zs, Z_NO_FLUSH);
        if (ret != Z_OK && ret != Z_STREAM_END) {
            inflateEnd(&zs);
            return false;
        }
        size_t produced = sizeof(buf) - zs.avail_out;
        if (produced > 0) output.append(buf, produced);
        if ((int) output.size() > kMaxBodyBytes) break;
        if (ret == Z_OK && zs.avail_in == 0 && zs.avail_out != 0) break;
    }
    inflateEnd(&zs);
    return ret == Z_STREAM_END || !output.empty();
}

static void parseResponse(const std::string& raw, HttpResult& r) {
    size_t headEnd = raw.find("\r\n\r\n");
    std::string head = (headEnd == std::string::npos) ? raw : raw.substr(0, headEnd);
    std::string bodyRaw = (headEnd == std::string::npos) ? std::string() : raw.substr(headEnd + 4);

    // 状态码："HTTP/1.1 200 OK"
    size_t sp = head.find(' ');
    if (sp != std::string::npos) {
        r.code = atoi(head.c_str() + sp + 1);
    }
    if (r.code == 0) {
        r.error = "bad_response";
        return;
    }

    const std::string lowerHead = toLower(head);
    bool chunked = lowerHead.find("transfer-encoding: chunked") != std::string::npos;
    r.body = chunked ? decodeChunked(bodyRaw) : bodyRaw;
    // 浏览器会带 Accept-Encoding: gzip, deflate；服务端可能真的压缩。
    // 这里做解压，避免把 gzip 字节丢给 success_when 匹配。
    if (lowerHead.find("content-encoding: gzip") != std::string::npos) {
        std::string decoded;
        if (!inflateBody(r.body, 15 + 16, decoded)) {
            r.error = "gzip_decode_failed";
            return;
        }
        r.body.swap(decoded);
    } else if (lowerHead.find("content-encoding: deflate") != std::string::npos) {
        std::string decoded;
        if (!inflateBody(r.body, 15, decoded) && !inflateBody(r.body, -15, decoded)) {
            r.error = "deflate_decode_failed";
            return;
        }
        r.body.swap(decoded);
    }
    if ((int)r.body.size() > kMaxBodyBytes) r.body.resize(kMaxBodyBytes);
}

// 过滤单个头部字段值中的 CR/LF/NUL，避免头注入。
static std::string sanitizeHeaderValue(const std::string& value) {
    std::string out;
    out.reserve(value.size());
    for (char c : value) {
        if (c == '\r' || c == '\n' || c == '\0') continue;
        out.push_back(c);
    }
    return out;
}

// 把 extraHeaders 归一化为逐行 CRLF 结尾的合法头块。
// 调用方可能用 "\n" 拼接且不带结尾换行（例如 PortalLoginValidator），
// 直接拼接会导致最后一个自定义头与后续默认头粘连。
static std::string normalizeHeaderBlock(const std::string& raw) {
    std::string out;
    out.reserve(raw.size() + 16);
    size_t i = 0;
    while (i < raw.size()) {
        size_t start = i;
        while (i < raw.size() && raw[i] != '\r' && raw[i] != '\n') ++i;
        std::string line = raw.substr(start, i - start);
        // 去掉 NUL 等控制字节，避免把原始控制字符写进请求头。
        std::string cleaned;
        cleaned.reserve(line.size());
        for (char ch : line) {
            if (ch != '\0') cleaned.push_back(ch);
        }
        line.swap(cleaned);
        while (!line.empty() && (line.back() == ' ' || line.back() == '\t')) line.pop_back();
        size_t first = 0;
        while (first < line.size() && (line[first] == ' ' || line[first] == '\t')) ++first;
        if (first > 0) line.erase(0, first);
        if (!line.empty()) {
            size_t colon = line.find(':');
            bool valid = colon != std::string::npos && colon > 0;
            if (valid) {
                for (size_t k = 0; k < colon; ++k) {
                    unsigned char ch = (unsigned char)line[k];
                    if (ch <= 0x20 || ch >= 0x7F || ch == ':') { valid = false; break; }
                }
            }
            if (valid) {
                out += line;
                out += "\r\n";
            }
        }
        while (i < raw.size() && (raw[i] == '\r' || raw[i] == '\n')) ++i;
    }
    return out;
}

// 插件声明之外的兜底头：保证老插件不带 headers 时行为不变。
static bool headerPresent(const std::string& block, const std::string& name) {
    std::string lowerBlock = block;
    for (auto& c : lowerBlock) c = (char)tolower((unsigned char)c);
    std::string lowerName = name;
    for (auto& c : lowerName) c = (char)tolower((unsigned char)c);
    return lowerBlock.find("\n" + lowerName + ":") != std::string::npos ||
           lowerBlock.rfind(lowerName + ":", 0) == 0;
}

HttpResult httpRequest(const std::string& method,
                       const std::string& url,
                       const std::string& body,
                       const std::string& referer,
                       const std::string& extraHeaders,
                       int timeoutMs,
                       const std::atomic<bool>* cancel) {
    HttpResult r;
    if (isCancelled(cancel)) {
        r.error = "cancelled";
        return r;
    }
    UrlParts p = parseUrl(url);
    if (!p.ok) {
        r.error = "unsupported_url";
        return r;
    }
    if (timeoutMs <= 0) timeoutMs = 8000;
    const std::string safeReferer = sanitizeHeaderValue(referer);
    const std::string normalizedHeaders = normalizeHeaderBlock(extraHeaders);
    if (p.https) {
        HttpResult hr = httpsRequestViaJava(method, url, body, safeReferer, normalizedHeaders, timeoutMs);
        if (isCancelled(cancel)) {
            HttpResult cancelled;
            cancelled.error = "cancelled";
            return cancelled;
        }
        return hr;
    }

    std::string err;
    int sock = connectWithTimeout(p.host, p.port, timeoutMs, err, cancel);
    if (sock < 0) {
        r.error = err;
        return r;
    }

    std::ostringstream req;
    req << method << " " << p.path << " HTTP/1.1\r\n";
    // Host 必须带非默认端口；抓包是 Host: 218.6.130.195:801，
    // 旧代码发成 Host: 218.6.130.195，网关/风控会直接看出不是浏览器请求。
    req << "Host: " << p.host;
    if (p.port != 80) req << ":" << p.port;
    req << "\r\n";
    // 插件 headers 已逐行清洗、统一为 CRLF 结尾，且剔除头名非法的行。
    if (!normalizedHeaders.empty()) req << normalizedHeaders;
    if (!headerPresent(normalizedHeaders, "User-Agent")) req << "User-Agent: " << kUserAgent << "\r\n";
    if (!headerPresent(normalizedHeaders, "Accept")) req << "Accept: */*\r\n";
    if (!safeReferer.empty() && !headerPresent(normalizedHeaders, "Referer")) {
        req << "Referer: " << safeReferer << "\r\n";
    }
    if (method == "POST" && !headerPresent(normalizedHeaders, "Content-Type")) {
        req << "Content-Type: application/x-www-form-urlencoded\r\n";
    }
    if (method == "POST") req << "Content-Length: " << body.size() << "\r\n";
    req << "Connection: close\r\n\r\n";
    if (method == "POST") req << body;

    if (!sendAll(sock, req.str(), cancel)) {
        close(sock);
        r.error = isCancelled(cancel) ? "cancelled" : "send_failed";
        return r;
    }
    std::string raw = readAll(sock, timeoutMs, cancel);
    close(sock);
    if (isCancelled(cancel)) {
        r.error = "cancelled";
        return r;
    }
    if (raw.empty()) {
        r.error = "read_timeout";
        return r;
    }
    parseResponse(raw, r);
    return r;
}
bool tcpPing(const std::string& host, int port, int timeoutMs) {
    std::string err;
    int sock = connectWithTimeout(host, port, timeoutMs, err);
    if (sock < 0) return false;
    close(sock);
    return true;
}

std::string resolveHost(const std::string& host) {
    struct addrinfo hints;
    memset(&hints, 0, sizeof(hints));
    hints.ai_family = AF_INET;
    hints.ai_socktype = SOCK_STREAM;
    struct addrinfo* res = nullptr;
    if (getaddrinfo(host.c_str(), nullptr, &hints, &res) != 0 || res == nullptr) return "";
    char buf[INET_ADDRSTRLEN];
    if (res->ai_addr == nullptr || res->ai_family != AF_INET) {
        freeaddrinfo(res);
        return "";
    }
    struct sockaddr_in* sa = (struct sockaddr_in*)res->ai_addr;
    if (inet_ntop(AF_INET, &sa->sin_addr, buf, sizeof(buf)) == nullptr) {
        freeaddrinfo(res);
        return "";
    }
    freeaddrinfo(res);
    return std::string(buf);
}

} // namespace lumina
