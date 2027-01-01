package com.luminaauth.security

import android.content.Context
import android.util.Base64
import com.luminaauth.LogBuffer
import com.luminaauth.NativeBridge
import java.io.File

/**
 * 敏感数据落盘加密：AES-256-GCM 与密钥管理在 Rust 侧完成，这里只负责
 * UTF-8/Base64 包装、AAD 用途绑定和统一存放密钥的无备份私有目录。
 */
object SecureStorage {
    private const val ENVELOPE_PREFIX = "LUMINAENC1:"
    private const val KEY_DIR_NAME = "secure_store"

    fun isEncrypted(stored: String): Boolean = stored.startsWith(ENVELOPE_PREFIX)

    fun encryptText(context: Context, plaintext: String, aadContext: String): String? {
        val plain = plaintext.toByteArray(Charsets.UTF_8)
        return try {
            val encrypted = NativeBridge.nativeSecureEncrypt(keyDir(context), aadContext, plain)
                ?: return null
            ENVELOPE_PREFIX + Base64.encodeToString(encrypted, Base64.NO_WRAP)
        } catch (t: Throwable) {
            LogBuffer.addDetail("SECURITY", "encrypt_fail err=${t.javaClass.simpleName}")
            null
        } finally {
            plain.fill(0)
        }
    }

    fun decryptText(context: Context, stored: String, aadContext: String): String? {
        if (!isEncrypted(stored)) return null
        var plain: ByteArray? = null
        return try {
            val encoded = stored.substring(ENVELOPE_PREFIX.length)
            if (encoded.isEmpty()) return null
            val encrypted = Base64.decode(encoded, Base64.DEFAULT)
            plain = NativeBridge.nativeSecureDecrypt(keyDir(context), aadContext, encrypted)
                ?: return null
            plain.toString(Charsets.UTF_8)
        } catch (t: Throwable) {
            LogBuffer.addDetail("SECURITY", "decrypt_fail err=${t.javaClass.simpleName}")
            null
        } finally {
            plain?.fill(0)
        }
    }

    private fun keyDir(context: Context): String =
        File(context.noBackupFilesDir, KEY_DIR_NAME).absolutePath
}
