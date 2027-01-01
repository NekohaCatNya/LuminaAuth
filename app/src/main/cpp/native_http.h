#pragma once
#include <atomic>
#include <string>

namespace lumina {

struct HttpResult {
    int code = 0;
    std::string body;
    std::string error;
};

// Set network interface binding: "" = auto, "wlan0" = WiFi, "rmnet0" = mobile
void setBindInterface(const std::string& iface);

// HTTP GET/POST over raw sockets; HTTPS is delegated to the Java TLS bridge.
HttpResult httpRequest(const std::string& method,
                       const std::string& url,
                       const std::string& body,
                       const std::string& referer,
                       const std::string& extraHeaders,
                       int timeoutMs,
                       const std::atomic<bool>* cancel = nullptr);

// HTTPS 由 Kotlin 的 HttpsTransport 执行；native_bridge.cpp 实现这两个入口。
bool httpsTransportAvailable();
HttpResult httpsRequestViaJava(const std::string& method,
                               const std::string& url,
                               const std::string& body,
                               const std::string& referer,
                               const std::string& extraHeaders,
                               int timeoutMs);

// TCP connect check
bool tcpPing(const std::string& host, int port, int timeoutMs = 3000);

// Resolve host to IP (returns empty string on failure)
std::string resolveHost(const std::string& host);

} // namespace lumina
