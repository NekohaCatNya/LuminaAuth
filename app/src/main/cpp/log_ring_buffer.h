#pragma once
#include <string>
#include <vector>
#include <mutex>
#include <cstdint>

namespace lumina {

class LogRingBuffer {
public:
    LogRingBuffer(size_t capacity);

    void push(const std::string& line);
    std::string getAllText() const;
    /** 只复制最后 maxLines 行，供日志页增量刷新，避免每次刷新复制整份环形缓冲。 */
    std::string getTailText(size_t maxLines) const;
    /**
     * 按序号区间取日志：返回 "seq\t行内容\n" 形式的文本。
     * 日志页按滚动方向按需拉取，不再按 "尾部 N 行" 分页。
     */
    std::string getRange(uint64_t startSeq, size_t count) const;
    /** 当前可用的最早 / 最新序号（空缓冲时都为 0）。 */
    void bounds(uint64_t& firstSeq, uint64_t& lastSeq) const;
    void clear();
    size_t size() const;

private:
    size_t m_capacity;
    size_t m_head;     // 下一个写入位置
    size_t m_count;    // 当前元素数
    std::vector<std::string> m_buf;
    /** 与 m_buf 平行的单调递增序号，供跨进程按游标拉取。 */
    std::vector<uint64_t> m_seq;
    uint64_t m_nextSeq = 1;
    mutable std::mutex m_mutex;
};

}
