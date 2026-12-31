#pragma once

#include <string>

namespace lumina {

// ---------------------------------------------------------------------------
// WebView 兜底核心（C++）：
// - 页面执行器状态机、JS 生成/结果判定、重试与超时
// - 跨进程 pending 请求状态与等待（:autologin 进程）
// - 认证编排的纯逻辑辅助（顺序重排、配置合并、结果码映射等）
// Kotlin 仅保留 Android WebView/Activity/Service/Notification/Provider 等平台壳。
// ---------------------------------------------------------------------------

// Runner：每次创建由整数 handle 标识，事件驱动并返回动作 JSON（不持有任何 JNI 引用）。
long long fallbackRunnerCreate(const std::string& requestJson);
std::string fallbackRunnerEvent(long long handle, const std::string& eventJson);
bool fallbackRunnerDestroy(long long handle);

// 按请求计算 headless/activity 超时，返回 {"totalMs":..,"loadMs":..,"domMs":..,"verifyMs":..}。
std::string fallbackTimeoutsJson(const std::string& requestJson, bool headless);

// PendingFallbackStore：同一时间只允许一个 active 请求，所有等待使用 shared_ptr 快照避免悬空。
bool fallbackPendingBegin(const std::string& requestJson, const std::string& requestId);
std::string fallbackPendingGetRequest(const std::string& requestId);
void fallbackPendingClear(const std::string& requestId);
bool fallbackPendingMarkState(const std::string& requestId, const std::string& state);
bool fallbackPendingMarkRunning(const std::string& requestId);
bool fallbackPendingCancel(const std::string& requestId, const std::string& reason);
bool fallbackPendingReport(const std::string& requestId,
                           const std::string& stage,
                           const std::string& code,
                           const std::string& detail,
                           bool selectorHit);
std::string fallbackPendingStateJson(const std::string& requestId);
std::string fallbackPendingCurrentId();
bool fallbackPendingSelectorHit(const std::string& requestId);
bool fallbackPendingIsCancelled(const std::string& requestId);
// 返回 {"code":"..."}；超时为 {"code":null}。
std::string fallbackPendingAwait(const std::string& requestId,
                                 const std::string& stage,
                                 long long timeoutMs);
std::string fallbackPendingAwaitActivity(const std::string& requestId,
                                         long long waitUserMs,
                                         long long runningMs);

// 认证编排纯逻辑辅助。
std::string fallbackEffectiveOrderJson(const std::string& orderJson, const std::string& remembered);
std::string fallbackMergeWebviewConfigJson(const std::string& configJson,
                                           const std::string& pluginHostsJson,
                                           const std::string& loginUrl);
std::string fallbackCodeMessage(const std::string& code);
std::string fallbackClassifyFailText(const std::string& text);
std::string fallbackMapHttpFailure(const std::string& reason);
std::string fallbackLastSuccessCheck(const std::string& recordJson,
                                     const std::string& pluginId,
                                     const std::string& hash,
                                     const std::string& ssid);
std::string fallbackLastSuccessBuild(const std::string& pluginId,
                                     const std::string& hash,
                                     const std::string& ssid,
                                     const std::string& method);

// Coordinator：认证编排状态机（HTTP/验证/headless/activity 决策全部在 C++）。
long long fallbackCoordinatorCreate(const std::string& inputJson);
std::string fallbackCoordinatorEvent(long long handle, const std::string& eventJson);
bool fallbackCoordinatorDestroy(long long handle);

} // namespace lumina
