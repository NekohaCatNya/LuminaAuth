#pragma once

#include <string>

namespace lumina {

// 解析 HAR 或小黄鸟原始 HTTP 会话，返回给 Kotlin 的 Analysis JSON。
// rawOnly=true 时只接受小黄鸟「原始会话」。
std::string harAnalyzeJson(const std::string& raw, bool rawOnly);

// 从当前启用插件复用一个检测请求，返回 HarRequest JSON；失败返回 {"error":"..."}。
std::string harCheckFromPluginJson(const std::string& checkJson,
                                   const std::string& globalHeadersJson);

// 按 BuildSpec JSON 生成插件 YAML；失败返回 {"error":"..."}。
std::string harBuildYamlJson(const std::string& specJson);

} // namespace lumina
