#include <jni.h>
#include <android/log.h>

#include <cstdio>
#include <cstdlib>
#include <mutex>
#include <string>

#include "log_ring_buffer.h"
#include "fast_json.h"
#include "native_http.h"
#include "plugin_engine.h"
#include "har_generator.h"

#define TAG "LuminaNative"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, TAG, __VA_ARGS__)

// 普通日志与详细日志共用同一个 1000 条环形缓冲，按写入时间统一排序；
// 超出后覆盖最旧的一条。isDetail 参数保留仅为兼容旧 JNI 签名，不再区分缓冲。
static constexpr size_t kLogCapacity = 1000;

static lumina::LogRingBuffer& logBuffer() {
    static lumina::LogRingBuffer instance(kLogCapacity);
    return instance;
}

static JavaVM* g_javaVm = nullptr;
static std::mutex g_httpsMutex;
static jclass g_httpsClass = nullptr;
static jmethodID g_httpsMethod = nullptr;
static const char* kHttpsMethodSig =
    "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/String;";

// 安全读取 Java String：null / GetStringUTFChars 失败都走 fallback，不会把空指针交给 std::string。
static std::string jniString(JNIEnv* env, jstring value, const char* fallback = "") {
    if (env == nullptr || value == nullptr) return fallback ? std::string(fallback) : std::string();
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return fallback ? std::string(fallback) : std::string();
    }
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

static void appendUnicodeEscape(std::string& out, unsigned cp) {
    static const char* hex = "0123456789abcdef";
    out += "\\u";
    out.push_back(hex[(cp >> 12) & 0xF]);
    out.push_back(hex[(cp >> 8) & 0xF]);
    out.push_back(hex[(cp >> 4) & 0xF]);
    out.push_back(hex[cp & 0xF]);
}

// 把任意字节串转成合法 JSON 字符串内容，并保证最终字节序列是合法 Modified UTF-8：
// - ASCII 控制字符/引号/反斜杠按 JSON 转义；
// - 合法 UTF-8 的 BMP 字符原样输出（Modified UTF-8 与 UTF-8 在 BMP 非 NUL 范围内一致）；
// - 4 字节 UTF-8 补充平面字符转成 \uXXXX\uXXXX 代理对；
// - Modified UTF-8 的 C0 80（嵌入 NUL）转成 \u0000；
// - 非法 UTF-8 字节替换成 \uFFFD，避免 NewStringUTF 收到非法编码。
static void appendJsonEscapedUtf8(std::string& out, const std::string& in) {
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
        unsigned cp = 0;
        size_t len = 0;
        unsigned minCp = 0;
        if ((c & 0xE0) == 0xC0) { cp = c & 0x1F; len = 2; minCp = 0x80; }
        else if ((c & 0xF0) == 0xE0) { cp = c & 0x0F; len = 3; minCp = 0x800; }
        else if ((c & 0xF8) == 0xF0) { cp = c & 0x07; len = 4; minCp = 0x10000; }
        bool valid = len > 0 && i + len <= in.size();
        if (valid) {
            for (size_t k = 1; k < len; ++k) {
                unsigned char cc = (unsigned char)in[i + k];
                if ((cc & 0xC0) != 0x80) { valid = false; break; }
                cp = (cp << 6) | (cc & 0x3F);
            }
            if (valid && (cp < minCp || cp > 0x10FFFF)) valid = false;
        }
        if (!valid) {
            appendUnicodeEscape(out, 0xFFFD);
            ++i;
            continue;
        }
        if (cp >= 0xD800 && cp <= 0xDFFF) {
            // 输入可能来自 GetStringUTFChars 的 Modified UTF-8（代理对是 3+3 字节），
            // 也可能来自网络普通 UTF-8（合法 UTF-8 本不该出现代理码点）；统一转义成 JSON \uXXXX。
            appendUnicodeEscape(out, cp);
        } else if (cp <= 0xFFFF) {
            out.append(in, i, len);
        } else {
            unsigned v = cp - 0x10000;
            appendUnicodeEscape(out, 0xD800 + (v >> 10));
            appendUnicodeEscape(out, 0xDC00 + (v & 0x3FF));
        }
        i += len;
    }
}

static std::string jsonEscape(const std::string& in) {
    std::string out;
    out.reserve(in.size() + 16);
    appendJsonEscapedUtf8(out, in);
    return out;
}

extern "C" {

JNIEXPORT void JNICALL
Java_com_luminaauth_NativeBridge_nativeInit(JNIEnv* env, jclass cls) {
    if (env != nullptr) {
        std::lock_guard<std::mutex> lock(g_httpsMutex);
        env->GetJavaVM(&g_javaVm);
    }
    LOGD("Native bridge initialized");
}

JNIEXPORT void JNICALL
Java_com_luminaauth_NativeBridge_nativeRegisterHttpsTransport(JNIEnv* env, jclass cls, jclass clazz) {
    if (env == nullptr) return;
    std::lock_guard<std::mutex> lock(g_httpsMutex);
    if (g_httpsClass != nullptr) {
        env->DeleteGlobalRef(g_httpsClass);
        g_httpsClass = nullptr;
        g_httpsMethod = nullptr;
    }
    if (clazz == nullptr) return;
    jclass global = (jclass)env->NewGlobalRef(clazz);
    if (global == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return;
    }
    jmethodID method = env->GetStaticMethodID(global, "request", kHttpsMethodSig);
    if (method == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteGlobalRef(global);
        return;
    }
    g_httpsClass = global;
    g_httpsMethod = method;
}

JNIEXPORT void JNICALL
Java_com_luminaauth_NativeBridge_nativeAddLogRaw(JNIEnv* env, jclass cls, jstring line) {
    if (env == nullptr || line == nullptr) return;
    const char* cstr = env->GetStringUTFChars(line, nullptr);
    if (cstr == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return;
    }
    logBuffer().push(cstr);
    env->ReleaseStringUTFChars(line, cstr);
}

JNIEXPORT jlongArray JNICALL
Java_com_luminaauth_NativeBridge_nativeLogBounds(JNIEnv* env, jclass cls) {
    uint64_t first = 0, last = 0;
    logBuffer().bounds(first, last);
    jlongArray out = env->NewLongArray(2);
    if (out == nullptr) return nullptr;
    jlong vals[2] = {(jlong)first, (jlong)last};
    env->SetLongArrayRegion(out, 0, 2, vals);
    return out;
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeLogRange(JNIEnv* env, jclass cls, jlong startSeq, jint count) {
    if (count <= 0) return env->NewStringUTF("");
    std::string out = logBuffer().getRange((uint64_t)startSeq, (size_t)count);
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT void JNICALL
Java_com_luminaauth_NativeBridge_nativeAddLog(JNIEnv* env, jclass cls, jstring line, jboolean isDetail) {
    (void)isDetail;
    if (env == nullptr || line == nullptr) return;
    const char* cstr = env->GetStringUTFChars(line, nullptr);
    if (cstr == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return;
    }
    logBuffer().push(cstr);
    env->ReleaseStringUTFChars(line, cstr);
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeGetAllText(JNIEnv* env, jclass cls, jboolean isDetail) {
    (void)isDetail;
    std::string out = logBuffer().getAllText();
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeGetTailText(JNIEnv* env, jclass cls, jboolean isDetail, jint maxLines) {
    (void)isDetail;
    std::string out;
    const size_t limit = maxLines > 0 ? static_cast<size_t>(maxLines) : 0;
    out = logBuffer().getTailText(limit);
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT void JNICALL
Java_com_luminaauth_NativeBridge_nativeClear(JNIEnv* env, jclass cls, jboolean isDetail) {
    (void)isDetail;
    logBuffer().clear();
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeParseDrcom(JNIEnv* env, jclass cls, jstring body) {
    std::string input = jniString(env, body);
    lumina::LoginResponse res = lumina::parseDrcomResponse(input);
    // 返回 JSON 格式结果: {"valid":1,"result":1,"msg":"xxx"}，不再使用固定 1024 缓冲，msg 做完整 JSON 转义。
    std::string out = "{\"valid\":" + std::to_string(res.valid ? 1 : 0) +
                      ",\"result\":" + std::to_string(res.result) +
                      ",\"msg\":\"" + jsonEscape(res.msg) + "\"}";
    return env->NewStringUTF(out.c_str());
}

// 插件体系：YAML 解析、校验、check/login 全在 C++；Kotlin 只传文本与运行期状态。
JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativePluginLoad(JNIEnv* env, jclass cls,
                                                  jstring yaml, jstring fileName, jstring source) {
    std::string json = lumina::pluginLoadJson(jniString(env, yaml),
                                             jniString(env, fileName),
                                             jniString(env, source));
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativePluginCheck(JNIEnv* env, jclass cls,
                                                    jstring pluginId, jstring stateJson) {
    std::string json = lumina::pluginCheckJson(jniString(env, pluginId),
                                               jniString(env, stateJson, "{}"));
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativePluginLogin(JNIEnv* env, jclass cls,
                                                    jstring pluginId, jstring stateJson) {
    std::string json = lumina::pluginLoginJson(jniString(env, pluginId),
                                               jniString(env, stateJson, "{}"));
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeGetAuthConfig(JNIEnv* env, jclass cls, jstring pluginId) {
    if (pluginId == nullptr) return env->NewStringUTF("{\"ok\":false,\"error\":\"plugin_not_loaded\"}");
    std::string json = lumina::pluginAuthConfigJson(jniString(env, pluginId));
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT void JNICALL
Java_com_luminaauth_NativeBridge_nativeSetBindIface(JNIEnv* env, jclass cls, jstring iface) {
    lumina::setBindInterface(jniString(env, iface));
}

// HAR / 小黄鸟原始会话解析与插件生成：解析、打分、字段识别、YAML 全在 C++。
JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeHarAnalyze(JNIEnv* env, jclass cls,
                                                  jstring raw, jboolean rawOnly) {
    std::string json = lumina::harAnalyzeJson(jniString(env, raw), rawOnly == JNI_TRUE);
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeHarCheckFromPlugin(JNIEnv* env, jclass cls,
                                                          jstring checkJson,
                                                          jstring globalHeadersJson) {
    std::string json = lumina::harCheckFromPluginJson(jniString(env, checkJson),
                                                      jniString(env, globalHeadersJson, "{}"));
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeHarBuildYaml(JNIEnv* env, jclass cls,
                                                    jstring specJson) {
    std::string json = lumina::harBuildYamlJson(jniString(env, specJson));
    return env->NewStringUTF(json.c_str());
}

// 认证等 HTTP 请求：走原生 socket，按 SO_BINDTODEVICE 绑定的网卡出站。
// 返回 {"code":200,"body":"...","error":""}；error 非空表示传输层失败。
JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeHttpRequest(JNIEnv* env, jclass cls,
                                                  jstring method, jstring url,
                                                  jstring body, jstring referer,
                                                  jstring headers, jint timeoutMs) {
    lumina::HttpResult res = lumina::httpRequest(jniString(env, method),
                                                 jniString(env, url),
                                                 jniString(env, body),
                                                 jniString(env, referer),
                                                 jniString(env, headers),
                                                 (int)timeoutMs);

    std::string json = "{\"code\":" + std::to_string(res.code)
                     + ",\"error\":\"" + jsonEscape(res.error) + "\""
                     + ",\"body\":\"" + jsonEscape(res.body) + "\"}";
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_luminaauth_NativeBridge_nativeTcpPing(JNIEnv* env, jclass cls,
                                               jstring host, jint port) {
    std::string h = jniString(env, host);
    if (h.empty() || port <= 0 || port > 65535) return JNI_FALSE;
    return lumina::tcpPing(h, (int)port) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeResolveHost(JNIEnv* env, jclass cls, jstring host) {
    std::string h = jniString(env, host);
    if (h.empty()) return env->NewStringUTF("");
    std::string ip = lumina::resolveHost(h);
    return env->NewStringUTF(ip.c_str());
}

}

namespace lumina {

static std::string jstringToStd(JNIEnv* env, jstring value) {
    return jniString(env, value);
}

bool httpsTransportAvailable() {
    std::lock_guard<std::mutex> lock(g_httpsMutex);
    return g_javaVm != nullptr && g_httpsClass != nullptr && g_httpsMethod != nullptr;
}

HttpResult httpsRequestViaJava(const std::string& method,
                               const std::string& url,
                               const std::string& body,
                               const std::string& referer,
                               const std::string& extraHeaders,
                               int timeoutMs) {
    HttpResult r;
    JavaVM* vm = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_httpsMutex);
        if (g_javaVm == nullptr || g_httpsClass == nullptr || g_httpsMethod == nullptr) {
            r.error = "https_transport_unavailable";
            return r;
        }
        vm = g_javaVm;
    }
    JNIEnv* env = nullptr;
    bool attached = false;
    jint state = vm->GetEnv((void**)&env, JNI_VERSION_1_6);
    if (state == JNI_EDETACHED) {
        if (vm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
            r.error = "https_jni_attach_failed";
            return r;
        }
        attached = true;
    } else if (state != JNI_OK || env == nullptr) {
        r.error = "https_jni_env_failed";
        return r;
    }

    // 在锁内取类对象的本地引用：即使随后另一个线程重新注册 HTTPS 类，
    // 本地引用也会保持类存活到本次调用结束，methodID 始终有效，避免悬空全局引用。
    jclass localClass = nullptr;
    jmethodID methodId = nullptr;
    {
        std::lock_guard<std::mutex> lock(g_httpsMutex);
        if (g_httpsClass != nullptr && g_httpsMethod != nullptr) {
            localClass = (jclass)env->NewLocalRef(g_httpsClass);
            methodId = g_httpsMethod;
        }
    }
    if (localClass == nullptr || methodId == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (attached) vm->DetachCurrentThread();
        r.error = "https_transport_unavailable";
        return r;
    }

    jstring jm = env->NewStringUTF(method.c_str());
    jstring ju = env->NewStringUTF(url.c_str());
    jstring jb = body.empty() ? nullptr : env->NewStringUTF(body.c_str());
    jstring jr = referer.empty() ? nullptr : env->NewStringUTF(referer.c_str());
    jstring jh = extraHeaders.empty() ? nullptr : env->NewStringUTF(extraHeaders.c_str());
    auto result = (jstring)env->CallStaticObjectMethod(localClass, methodId,
                                                       jm, ju, jb, jr, jh, (jint)timeoutMs);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        r.error = "https_java_exception";
    } else if (result == nullptr) {
        r.error = "https_empty_result";
    } else {
        std::string encoded = jstringToStd(env, result);
        if (encoded.rfind("OK\n", 0) == 0) {
            size_t nl = encoded.find('\n', 3);
            if (nl == std::string::npos) {
                r.error = "https_bad_result";
            } else {
                r.code = std::atoi(encoded.substr(3, nl - 3).c_str());
                r.body = encoded.substr(nl + 1);
            }
        } else if (encoded.rfind("ERR\n", 0) == 0) {
            r.error = encoded.substr(4);
            if (r.error.empty()) r.error = "https_request_failed";
        } else {
            r.error = "https_bad_result";
        }
    }
    env->DeleteLocalRef(jm);
    env->DeleteLocalRef(ju);
    if (jb != nullptr) env->DeleteLocalRef(jb);
    if (jr != nullptr) env->DeleteLocalRef(jr);
    if (jh != nullptr) env->DeleteLocalRef(jh);
    if (result != nullptr) env->DeleteLocalRef(result);
    env->DeleteLocalRef(localClass);
    if (attached) vm->DetachCurrentThread();
    return r;
}

} // namespace lumina
