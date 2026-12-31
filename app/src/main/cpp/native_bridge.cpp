#include <jni.h>
#include <string>
#include <android/log.h>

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

static lumina::LogRingBuffer* g_log = nullptr;

static JavaVM* g_javaVm = nullptr;
static jclass g_httpsClass = nullptr;
static jmethodID g_httpsMethod = nullptr;
static const char* kHttpsMethodSig =
    "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;I)Ljava/lang/String;";

extern "C" {

JNIEXPORT void JNICALL
Java_com_luminaauth_NativeBridge_nativeInit(JNIEnv* env, jclass cls) {
    if (!g_log) g_log = new lumina::LogRingBuffer(kLogCapacity);
    env->GetJavaVM(&g_javaVm);
    LOGD("Native bridge initialized");
}

JNIEXPORT void JNICALL
Java_com_luminaauth_NativeBridge_nativeRegisterHttpsTransport(JNIEnv* env, jclass cls, jclass clazz) {
    if (g_httpsClass != nullptr) {
        env->DeleteGlobalRef(g_httpsClass);
        g_httpsClass = nullptr;
        g_httpsMethod = nullptr;
    }
    if (clazz == nullptr) return;
    g_httpsClass = (jclass)env->NewGlobalRef(clazz);
    if (g_httpsClass == nullptr) return;
    g_httpsMethod = env->GetStaticMethodID(g_httpsClass, "request", kHttpsMethodSig);
    if (g_httpsMethod == nullptr) {
        env->ExceptionClear();
        env->DeleteGlobalRef(g_httpsClass);
        g_httpsClass = nullptr;
    }
}

JNIEXPORT void JNICALL
Java_com_luminaauth_NativeBridge_nativeAddLogRaw(JNIEnv* env, jclass cls, jstring line) {
    if (!g_log || line == nullptr) return;
    const char* cstr = env->GetStringUTFChars(line, nullptr);
    if (cstr == nullptr) return;
    g_log->push(cstr);
    env->ReleaseStringUTFChars(line, cstr);
}

JNIEXPORT jlongArray JNICALL
Java_com_luminaauth_NativeBridge_nativeLogBounds(JNIEnv* env, jclass cls) {
    uint64_t first = 0, last = 0;
    if (g_log) g_log->bounds(first, last);
    jlongArray out = env->NewLongArray(2);
    if (out == nullptr) return nullptr;
    jlong vals[2] = {(jlong)first, (jlong)last};
    env->SetLongArrayRegion(out, 0, 2, vals);
    return out;
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeLogRange(JNIEnv* env, jclass cls, jlong startSeq, jint count) {
    if (!g_log || count <= 0) return env->NewStringUTF("");
    std::string out = g_log->getRange((uint64_t)startSeq, (size_t)count);
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT void JNICALL
Java_com_luminaauth_NativeBridge_nativeAddLog(JNIEnv* env, jclass cls, jstring line, jboolean isDetail) {
    const char* cstr = env->GetStringUTFChars(line, nullptr);
    (void)isDetail;
    g_log->push(cstr);
    env->ReleaseStringUTFChars(line, cstr);
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeGetAllText(JNIEnv* env, jclass cls, jboolean isDetail) {
    (void)isDetail;
    std::string out = g_log->getAllText();
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeGetTailText(JNIEnv* env, jclass cls, jboolean isDetail, jint maxLines) {
    (void)isDetail;
    std::string out;
    const size_t limit = maxLines > 0 ? static_cast<size_t>(maxLines) : 0;
    out = g_log->getTailText(limit);
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT void JNICALL
Java_com_luminaauth_NativeBridge_nativeClear(JNIEnv* env, jclass cls, jboolean isDetail) {
    (void)isDetail;
    g_log->clear();
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeParseDrcom(JNIEnv* env, jclass cls, jstring body) {
    const char* cbody = env->GetStringUTFChars(body, nullptr);
    lumina::LoginResponse res = lumina::parseDrcomResponse(std::string(cbody));
    env->ReleaseStringUTFChars(body, cbody);

    // 返回 JSON 格式结果: {"valid":1,"result":1,"msg":"xxx"}
    char buf[1024];
    snprintf(buf, sizeof(buf), "{\"valid\":%d,\"result\":%d,\"msg\":\"%s\"}",
             res.valid ? 1 : 0, res.result, res.msg.c_str());
    return env->NewStringUTF(buf);
}


// 插件体系：YAML 解析、校验、check/login 全在 C++；Kotlin 只传文本与运行期状态。
JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativePluginLoad(JNIEnv* env, jclass cls,
                                                  jstring yaml, jstring fileName, jstring source) {
    const char* cy = env->GetStringUTFChars(yaml, nullptr);
    const char* cf = (fileName != nullptr) ? env->GetStringUTFChars(fileName, nullptr) : "";
    const char* cs = (source != nullptr) ? env->GetStringUTFChars(source, nullptr) : "";
    std::string json = lumina::pluginLoadJson(std::string(cy), std::string(cf), std::string(cs));
    env->ReleaseStringUTFChars(yaml, cy);
    if (fileName != nullptr) env->ReleaseStringUTFChars(fileName, cf);
    if (source != nullptr) env->ReleaseStringUTFChars(source, cs);
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativePluginCheck(JNIEnv* env, jclass cls,
                                                    jstring pluginId, jstring stateJson) {
    const char* cid = env->GetStringUTFChars(pluginId, nullptr);
    const char* cstate = (stateJson != nullptr) ? env->GetStringUTFChars(stateJson, nullptr) : "{}";
    std::string json = lumina::pluginCheckJson(std::string(cid), std::string(cstate));
    env->ReleaseStringUTFChars(pluginId, cid);
    if (stateJson != nullptr) env->ReleaseStringUTFChars(stateJson, cstate);
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativePluginLogin(JNIEnv* env, jclass cls,
                                                    jstring pluginId, jstring stateJson) {
    const char* cid = env->GetStringUTFChars(pluginId, nullptr);
    const char* cstate = (stateJson != nullptr) ? env->GetStringUTFChars(stateJson, nullptr) : "{}";
    std::string json = lumina::pluginLoginJson(std::string(cid), std::string(cstate));
    env->ReleaseStringUTFChars(pluginId, cid);
    if (stateJson != nullptr) env->ReleaseStringUTFChars(stateJson, cstate);
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT void JNICALL
Java_com_luminaauth_NativeBridge_nativeSetBindIface(JNIEnv* env, jclass cls, jstring iface) {
    const char* ciface = env->GetStringUTFChars(iface, nullptr);
    lumina::setBindInterface(std::string(ciface));
    env->ReleaseStringUTFChars(iface, ciface);
}

// HAR / 小黄鸟原始会话解析与插件生成：解析、打分、字段识别、YAML 全在 C++。
JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeHarAnalyze(JNIEnv* env, jclass cls,
                                                  jstring raw, jboolean rawOnly) {
    const char* c = env->GetStringUTFChars(raw, nullptr);
    std::string json = lumina::harAnalyzeJson(std::string(c), rawOnly == JNI_TRUE);
    env->ReleaseStringUTFChars(raw, c);
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeHarCheckFromPlugin(JNIEnv* env, jclass cls,
                                                          jstring checkJson,
                                                          jstring globalHeadersJson) {
    const char* cc = env->GetStringUTFChars(checkJson, nullptr);
    const char* cg = (globalHeadersJson != nullptr)
                         ? env->GetStringUTFChars(globalHeadersJson, nullptr) : "{}";
    std::string json = lumina::harCheckFromPluginJson(std::string(cc), std::string(cg));
    env->ReleaseStringUTFChars(checkJson, cc);
    if (globalHeadersJson != nullptr) env->ReleaseStringUTFChars(globalHeadersJson, cg);
    return env->NewStringUTF(json.c_str());
}

JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeHarBuildYaml(JNIEnv* env, jclass cls,
                                                    jstring specJson) {
    const char* c = env->GetStringUTFChars(specJson, nullptr);
    std::string json = lumina::harBuildYamlJson(std::string(c));
    env->ReleaseStringUTFChars(specJson, c);
    return env->NewStringUTF(json.c_str());
}

// 把响应体转义成 JSON 字符串字面量（引号、反斜杠、换行、控制字符）
static std::string jsonEscape(const std::string& in) {
    std::string out;
    out.reserve(in.size() + 16);
    for (size_t i = 0; i < in.size(); ++i) {
        unsigned char c = (unsigned char)in[i];
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out += (char)c;
                }
        }
    }
    return out;
}

// 认证等 HTTP 请求：走原生 socket，按 SO_BINDTODEVICE 绑定的网卡出站。
// 返回 {"code":200,"body":"...","error":""}；error 非空表示传输层失败。
JNIEXPORT jstring JNICALL
Java_com_luminaauth_NativeBridge_nativeHttpRequest(JNIEnv* env, jclass cls,
                                                  jstring method, jstring url,
                                                  jstring body, jstring referer,
                                                  jstring headers, jint timeoutMs) {
    const char* cm = env->GetStringUTFChars(method, nullptr);
    const char* cu = env->GetStringUTFChars(url, nullptr);
    const char* cb = (body != nullptr) ? env->GetStringUTFChars(body, nullptr) : "";
    const char* cr = (referer != nullptr) ? env->GetStringUTFChars(referer, nullptr) : "";
    const char* ch = (headers != nullptr) ? env->GetStringUTFChars(headers, nullptr) : "";

    lumina::HttpResult res = lumina::httpRequest(std::string(cm), std::string(cu),
                                                 std::string(cb), std::string(cr),
                                                 std::string(ch), (int)timeoutMs);

    env->ReleaseStringUTFChars(method, cm);
    env->ReleaseStringUTFChars(url, cu);
    if (body != nullptr) env->ReleaseStringUTFChars(body, cb);
    if (referer != nullptr) env->ReleaseStringUTFChars(referer, cr);
    if (headers != nullptr) env->ReleaseStringUTFChars(headers, ch);

    std::string json = "{\"code\":" + std::to_string(res.code)
                     + ",\"error\":\"" + jsonEscape(res.error) + "\""
                     + ",\"body\":\"" + jsonEscape(res.body) + "\"}";
    return env->NewStringUTF(json.c_str());
}

}

namespace lumina {

static std::string jstringToStd(JNIEnv* env, jstring value) {
    if (value == nullptr) return "";
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return "";
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

bool httpsTransportAvailable() {
    return g_javaVm != nullptr && g_httpsClass != nullptr && g_httpsMethod != nullptr;
}

HttpResult httpsRequestViaJava(const std::string& method,
                               const std::string& url,
                               const std::string& body,
                               const std::string& referer,
                               const std::string& extraHeaders,
                               int timeoutMs) {
    HttpResult r;
    if (!httpsTransportAvailable()) {
        r.error = "https_transport_unavailable";
        return r;
    }
    JNIEnv* env = nullptr;
    bool attached = false;
    jint state = g_javaVm->GetEnv((void**)&env, JNI_VERSION_1_6);
    if (state == JNI_EDETACHED) {
        if (g_javaVm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
            r.error = "https_jni_attach_failed";
            return r;
        }
        attached = true;
    } else if (state != JNI_OK || env == nullptr) {
        r.error = "https_jni_env_failed";
        return r;
    }

    jstring jm = env->NewStringUTF(method.c_str());
    jstring ju = env->NewStringUTF(url.c_str());
    jstring jb = body.empty() ? nullptr : env->NewStringUTF(body.c_str());
    jstring jr = referer.empty() ? nullptr : env->NewStringUTF(referer.c_str());
    jstring jh = extraHeaders.empty() ? nullptr : env->NewStringUTF(extraHeaders.c_str());
    auto result = (jstring)env->CallStaticObjectMethod(g_httpsClass, g_httpsMethod,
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
    if (attached) g_javaVm->DetachCurrentThread();
    return r;
}

} // namespace lumina
