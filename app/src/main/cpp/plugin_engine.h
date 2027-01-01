#pragma once

#include <string>

namespace lumina {

// 解析并校验一份 YAML 插件，成功时把插件对象留在原生注册表并返回描述 JSON。
// 失败时返回 {"ok":false,"error":"..."}，Kotlin 侧只负责异常展示。
std::string pluginLoadJson(const std::string& yaml,
                           const std::string& fileName,
                           const std::string& source);

// 执行 check / login。pluginId 必须来自 pluginLoadJson 成功的插件。
// stateJson 只携带运行期变量，插件数据留在 C++，不来回穿过 JNI。
std::string pluginCheckJson(const std::string& pluginId, const std::string& stateJson);
std::string pluginLoginJson(const std::string& pluginId, const std::string& stateJson);

// 可取消的登录：调用前先 registerNativeCancelToken(token)，超时/取消时调用
// cancelNativeRequest(token)；底层 HTTP 连接与后续步骤看到标志后会尽快中止。
// 工作线程结束后调用 releaseNativeCancelToken(token)。
void registerNativeCancelToken(unsigned long long token);
void cancelNativeRequest(unsigned long long token);
void releaseNativeCancelToken(unsigned long long token);
std::string pluginLoginJsonCancelable(const std::string& pluginId,
                                      const std::string& stateJson,
                                      unsigned long long token);

// 运行时取插件的 auth / fallback 配置（含插件内容 hash），返回 JSON。
std::string pluginAuthConfigJson(const std::string& pluginId);

} // namespace lumina
