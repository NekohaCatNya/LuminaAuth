#include "log_ring_buffer.h"

namespace lumina {

LogRingBuffer::LogRingBuffer(size_t capacity)
    : m_capacity(capacity), m_head(0), m_count(0) {
    m_buf.resize(capacity);
    m_seq.resize(capacity, 0);
}

void LogRingBuffer::push(const std::string& line) {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_buf[m_head] = line;
    m_seq[m_head] = m_nextSeq++;
    m_head = (m_head + 1) % m_capacity;
    if (m_count < m_capacity) m_count++;
}

std::string LogRingBuffer::getAllText() const {
    std::lock_guard<std::mutex> lock(m_mutex);
    std::string out;
    out.reserve(m_count * 128);
    // 从最老的开始输出
    size_t start = (m_count == m_capacity) ? m_head : 0;
    for (size_t i = 0; i < m_count; i++) {
        size_t idx = (start + i) % m_capacity;
        out += m_buf[idx];
        out += '\n';
    }
    return out;
}

std::string LogRingBuffer::getTailText(size_t maxLines) const {
    std::lock_guard<std::mutex> lock(m_mutex);
    if (maxLines == 0 || m_count == 0) return {};
    const size_t n = maxLines < m_count ? maxLines : m_count;
    const size_t oldest = (m_count == m_capacity) ? m_head : 0;
    const size_t start = (oldest + (m_count - n)) % m_capacity;
    std::string out;
    out.reserve(n * 128);
    for (size_t i = 0; i < n; i++) {
        out += m_buf[(start + i) % m_capacity];
        out += '\n';
    }
    return out;
}

std::string LogRingBuffer::getRange(uint64_t startSeq, size_t count) const {
    std::lock_guard<std::mutex> lock(m_mutex);
    if (m_count == 0 || count == 0) return {};
    const size_t oldest = (m_count == m_capacity) ? m_head : 0;
    const uint64_t firstSeq = m_seq[oldest];
    const size_t offset = startSeq > firstSeq ? (size_t)(startSeq - firstSeq) : 0;
    if (offset >= m_count) return {};
    size_t n = m_count - offset;
    if (n > count) n = count;
    std::string out;
    out.reserve(n * 128);
    const size_t begin = (oldest + offset) % m_capacity;
    for (size_t i = 0; i < n; i++) {
        const size_t idx = (begin + i) % m_capacity;
        out += std::to_string(m_seq[idx]);
        out += '\t';
        out += m_buf[idx];
        out += '\n';
    }
    return out;
}

void LogRingBuffer::bounds(uint64_t& firstSeq, uint64_t& lastSeq) const {
    std::lock_guard<std::mutex> lock(m_mutex);
    if (m_count == 0) {
        firstSeq = 0;
        lastSeq = 0;
        return;
    }
    const size_t oldest = (m_count == m_capacity) ? m_head : 0;
    const size_t newest = (m_count == m_capacity) ? (m_head + m_capacity - 1) % m_capacity : m_count - 1;
    firstSeq = m_seq[oldest];
    lastSeq = m_seq[newest];
}

void LogRingBuffer::clear() {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_head = 0;
    m_count = 0;
}

size_t LogRingBuffer::size() const {
    std::lock_guard<std::mutex> lock(m_mutex);
    return m_count;
}

}
