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
#include <cstring>
#include <cstdlib>
#include <cstdio>
#include <sstream>
#include <zlib.h>

namespace lumina {

// 单次响应体上限，防止异常巨大的门户页面把内存打满（与 Java 侧 MAX_BODY_CHARS 对齐）
static const int kMaxBodyBytes = 512 * 1024;
static const char* kUserAgent =
    "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/153.0.0.0 Mobile Safari/537.36";

static std::string g_bindIface;

void setBindInterface(const std::string& iface) {
    g_bindIface = iface;
}

static int bindSocketToIface(int sock) {
    if (g_bindIface.empty()) return 0;
    return setsockopt(sock, SOL_SOCKET, SO_BINDTODEVICE,
                      g_bindIface.c_str(), g_bindIface.size());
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
static int connectWithTimeout(const std::string& host, int port, int timeoutMs, std::string& err) {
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
        fd_set wfds;
        FD_ZERO(&wfds);
        FD_SET(sock, &wfds);
        struct timeval tv;
        tv.tv_sec = timeoutMs / 1000;
        tv.tv_usec = (timeoutMs % 1000) * 1000;
        rc = select(sock + 1, nullptr, &wfds, nullptr, &tv);
        if (rc <= 0) {
            close(sock);
            freeaddrinfo(res);
            err = (rc == 0) ? "connect_timeout" : "select_error";
            return -1;
        }
        int soErr = 0;
        socklen_t len = sizeof(soErr);
        if (getsockopt(sock, SOL_SOCKET, SO_ERROR, &soErr, &len) < 0 || soErr != 0) {
            close(sock);
            freeaddrinfo(res);
            err = "connect_refused";
            return -1;
        }
    }
    freeaddrinfo(res);
    fcntl(sock, F_SETFL, 0);
    int one = 1;
    setsockopt(sock, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
    return sock;
}

static bool sendAll(int sock, const std::string& data) {
    size_t sent = 0;
    while (sent < data.size()) {
        ssize_t n = send(sock, data.c_str() + sent, data.size() - sent, 0);
        if (n <= 0) return false;
        sent += (size_t)n;
    }
    return true;
}

// 读满整个响应（Connection: close）；带总超时保护
static std::string readAll(int sock, int timeoutMs) {
    std::string out;
    out.reserve(8192);
    fd_set rfds;
    struct timeval tv;
    int remaining = timeoutMs;
    while (remaining > 0) {
        FD_ZERO(&rfds);
        FD_SET(sock, &rfds);
        tv.tv_sec = remaining / 1000;
        tv.tv_usec = (remaining % 1000) * 1000;
        int rc = select(sock + 1, &rfds, nullptr, nullptr, &tv);
        if (rc <= 0) break;
        char buf[4096];
        ssize_t n = recv(sock, buf, sizeof(buf), 0);
        if (n <= 0) break;
        out.append(buf, (size_t)n);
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
        if (pos + (size_t)chunk > raw.size()) {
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
                       int timeoutMs) {
    HttpResult r;
    UrlParts p = parseUrl(url);
    if (!p.ok) {
        r.error = "unsupported_url";
        return r;
    }
    if (p.https) {
        return httpsRequestViaJava(method, url, body, referer, extraHeaders, timeoutMs);
    }
    if (timeoutMs <= 0) timeoutMs = 8000;

    std::string err;
    int sock = connectWithTimeout(p.host, p.port, timeoutMs, err);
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
    // 插件 headers 原样写进请求（名值均剔除 CR/LF，避免头注入）
    if (!extraHeaders.empty()) req << extraHeaders;
    if (!headerPresent(extraHeaders, "User-Agent")) req << "User-Agent: " << kUserAgent << "\r\n";
    if (!headerPresent(extraHeaders, "Accept")) req << "Accept: */*\r\n";
    if (!referer.empty() && !headerPresent(extraHeaders, "Referer")) {
        req << "Referer: " << referer << "\r\n";
    }
    if (method == "POST" && !headerPresent(extraHeaders, "Content-Type")) {
        req << "Content-Type: application/x-www-form-urlencoded\r\n";
    }
    if (method == "POST") req << "Content-Length: " << body.size() << "\r\n";
    req << "Connection: close\r\n\r\n";
    if (method == "POST") req << body;

    if (!sendAll(sock, req.str())) {
        close(sock);
        r.error = "send_failed";
        return r;
    }
    std::string raw = readAll(sock, timeoutMs);
    close(sock);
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
    char buf[64];
    struct sockaddr_in* sa = (struct sockaddr_in*)res->ai_addr;
    inet_ntop(AF_INET, &sa->sin_addr, buf, sizeof(buf));
    freeaddrinfo(res);
    return std::string(buf);
}

} // namespace lumina
