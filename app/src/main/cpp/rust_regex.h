#ifndef LUMINA_RUST_REGEX_H
#define LUMINA_RUST_REGEX_H

#include <cstddef>
#include <memory>
#include <string>

// Rust `regex` 模块导出的 C ABI；Opaque 句柄由 Rust 侧管理。
struct LuminaRegex;

extern "C" {
LuminaRegex* lumina_regex_compile(const unsigned char* pattern, size_t pattern_len, int case_insensitive);
void lumina_regex_free(LuminaRegex* re);
int lumina_regex_search(const LuminaRegex* re, const unsigned char* text, size_t text_len,
                        size_t group, size_t* out_start, size_t* out_end);
int lumina_regex_full_match(const LuminaRegex* re, const unsigned char* text, size_t text_len,
                            size_t group, size_t* out_start, size_t* out_end);
}

namespace lumina {

// 线程安全、不可变的 Rust Regex 句柄。多个线程可共享同一个 shared_ptr 并发匹配。
class RustRegex {
public:
    static std::shared_ptr<const RustRegex> compile(const std::string& pattern, bool caseInsensitive = false) {
        if (pattern.empty()) return nullptr;
        LuminaRegex* handle = lumina_regex_compile(
            reinterpret_cast<const unsigned char*>(pattern.data()), pattern.size(),
            caseInsensitive ? 1 : 0);
        if (!handle) return nullptr;
        return std::shared_ptr<const RustRegex>(new RustRegex(handle));
    }

    ~RustRegex() {
        if (handle_) lumina_regex_free(handle_);
    }

    RustRegex(const RustRegex&) = delete;
    RustRegex& operator=(const RustRegex&) = delete;

    // 搜索第一个匹配；group 为捕获组编号（0 表示完整匹配）。
    // 找到返回 true；若指定捕获组未参与匹配，capture 置为空字符串并返回 true。
    bool search(const std::string& text, size_t group = 0, std::string* capture = nullptr) const {
        return matchImpl(false, text, group, capture);
    }

    // 等价于 std::regex_match：整个输入都必须被模式匹配。
    bool fullMatch(const std::string& text, size_t group = 0, std::string* capture = nullptr) const {
        return matchImpl(true, text, group, capture);
    }

private:
    explicit RustRegex(LuminaRegex* handle) : handle_(handle) {}

    bool matchImpl(bool full, const std::string& text, size_t group, std::string* capture) const {
        if (!handle_) return false;
        const unsigned char* data = text.empty()
            ? nullptr
            : reinterpret_cast<const unsigned char*>(text.data());
        size_t start = 0;
        size_t end = 0;
        int result = full
            ? lumina_regex_full_match(handle_, data, text.size(), group,
                                      capture ? &start : nullptr, capture ? &end : nullptr)
            : lumina_regex_search(handle_, data, text.size(), group,
                                  capture ? &start : nullptr, capture ? &end : nullptr);
        if (result == 1) {
            if (capture) capture->assign(text, start, end - start);
            return true;
        }
        if (result == 2) {
            if (capture) capture->clear();
            return true;
        }
        return false;
    }

    LuminaRegex* handle_ = nullptr;
};

}  // namespace lumina

#endif  // LUMINA_RUST_REGEX_H
