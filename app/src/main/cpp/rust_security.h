#ifndef LUMINA_RUST_SECURITY_H
#define LUMINA_RUST_SECURITY_H

#include <cstddef>

// Rust AES-256-GCM 存储加密模块导出的 C ABI。
// 成功返回 0；失败返回负错误码。成功时 *out 由 lumina_secure_free 释放。
extern "C" {
int lumina_secure_encrypt(const unsigned char* key_dir, size_t key_dir_len,
                          const unsigned char* context, size_t context_len,
                          const unsigned char* plain, size_t plain_len,
                          unsigned char** out, size_t* out_len);
int lumina_secure_decrypt(const unsigned char* key_dir, size_t key_dir_len,
                          const unsigned char* context, size_t context_len,
                          const unsigned char* cipher, size_t cipher_len,
                          unsigned char** out, size_t* out_len);
void lumina_secure_free(unsigned char* ptr, size_t len);
}

#endif  // LUMINA_RUST_SECURITY_H
