//! AES-256-GCM at-rest encryption for LuminaAuth credentials and plugin files.
//!
//! Key generation, key persistence and authenticated encryption/decryption all
//! live in this Rust module. Kotlin only passes bytes across JNI and wraps the
//! ciphertext in a short text envelope for SharedPreferences/YAML file storage.

use aes_gcm::{
    aead::{rand_core::RngCore, Aead, OsRng, Payload},
    Aes256Gcm, KeyInit, Nonce,
};
use std::collections::HashMap;
use std::ffi::c_int;
use std::fs::{self, DirBuilder, OpenOptions};
use std::io::Write;
use std::os::unix::fs::{DirBuilderExt, OpenOptionsExt};
use std::path::Path;
use std::process;
use std::ptr;
use std::slice;
use std::sync::{Mutex, OnceLock};

const KEY_FILE: &str = "lumina_store_aes256.key";
const KEY_SUBDIR: &str = "key_v1";
const NONCE_LEN: usize = 12;
const TAG_LEN: usize = 16;
const MAX_INPUT_BYTES: usize = 8 * 1024 * 1024;
const MAX_KEY_DIR_BYTES: usize = 4096;
const MAX_CONTEXT_BYTES: usize = 512;
const DOMAIN_AAD: &[u8] = b"LuminaAuth secure storage v2";
const ERR_ARGS: c_int = -1;
const ERR_KEY: c_int = -2;
const ERR_CRYPTO: c_int = -3;
const ERR_LARGE: c_int = -4;
const ERR_KEY_BAD: c_int = -5;

fn key_cache() -> &'static Mutex<HashMap<String, [u8; 32]>> {
    static CACHE: OnceLock<Mutex<HashMap<String, [u8; 32]>>> = OnceLock::new();
    CACHE.get_or_init(|| Mutex::new(HashMap::new()))
}

enum KeyFileState {
    Valid([u8; 32]),
    Missing,
    Bad,
}

fn read_key_file(path: &Path) -> KeyFileState {
    match fs::read(path) {
        Ok(mut bytes) if bytes.len() == 32 => {
            let mut key = [0u8; 32];
            key.copy_from_slice(&bytes);
            bytes.fill(0);
            KeyFileState::Valid(key)
        }
        Ok(mut bytes) => {
            bytes.fill(0);
            KeyFileState::Bad
        }
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => KeyFileState::Missing,
        Err(_) => KeyFileState::Bad,
    }
}

fn create_key_atomic(base: &Path, key_dir: &Path, key_path: &Path) -> Result<[u8; 32], c_int> {
    let mut key = [0u8; 32];
    OsRng.fill_bytes(&mut key);
    let mut suffix = [0u8; 8];
    OsRng.fill_bytes(&mut suffix);
    let tmp_name = format!(
        ".{}.tmp.{}.{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}",
        KEY_SUBDIR, process::id(),
        suffix[0], suffix[1], suffix[2], suffix[3],
        suffix[4], suffix[5], suffix[6], suffix[7],
    );
    let tmp_dir = base.join(tmp_name);
    let mut builder = DirBuilder::new();
    builder.mode(0o700);
    if builder.create(&tmp_dir).is_err() {
        key.fill(0);
        return Err(ERR_KEY);
    }
    let tmp_key = tmp_dir.join(KEY_FILE);
    let write_result = (|| -> std::io::Result<()> {
        let mut opts = OpenOptions::new();
        opts.write(true).create_new(true).mode(0o600);
        let mut file = opts.open(&tmp_key)?;
        file.write_all(&key)?;
        file.sync_all()?;
        Ok(())
    })();
    if write_result.is_err() {
        let _ = fs::remove_dir_all(&tmp_dir);
        key.fill(0);
        return Err(ERR_KEY);
    }
    // 先把密钥完整写进临时目录并 fsync，再原子 rename 整个目录发布。
    // 目标已存在（其他进程抢先完成）时 rename 失败，直接读取已发布目录里的密钥。
    // 这样不存在“空/半截密钥文件”被其他进程读到的窗口，也不依赖 hard link 权限。
    if fs::rename(&tmp_dir, key_dir).is_err() {
        let _ = fs::remove_dir_all(&tmp_dir);
        return match read_key_file(key_path) {
            KeyFileState::Valid(existing) => {
                key.fill(0);
                Ok(existing)
            }
            _ => {
                key.fill(0);
                Err(ERR_KEY)
            }
        };
    }
    if let Ok(dir) = fs::File::open(base) {
        let _ = dir.sync_all();
    }
    Ok(key)
}

fn load_or_create_key(dir_path: &str) -> Result<[u8; 32], c_int> {
    if dir_path.is_empty() {
        return Err(ERR_ARGS);
    }
    // 进程内缓存：密钥目录发布后内容不变，避免每次加解密都 reread 磁盘。
    let mut cache = key_cache().lock().unwrap_or_else(|e| e.into_inner());
    if let Some(key) = cache.get(dir_path) {
        return Ok(*key);
    }
    let base = Path::new(dir_path);
    fs::create_dir_all(base).map_err(|_| ERR_KEY)?;
    let key_dir = base.join(KEY_SUBDIR);
    let key_path = key_dir.join(KEY_FILE);
    let key = match read_key_file(&key_path) {
        KeyFileState::Valid(key) => key,
        KeyFileState::Missing => create_key_atomic(base, &key_dir, &key_path)?,
        KeyFileState::Bad => return Err(ERR_KEY_BAD),
    };
    cache.insert(dir_path.to_string(), key);
    Ok(key)
}

fn build_aad(context: &[u8]) -> Result<Vec<u8>, c_int> {
    if context.is_empty() || context.len() > MAX_CONTEXT_BYTES {
        return Err(ERR_ARGS);
    }
    let mut aad = Vec::with_capacity(DOMAIN_AAD.len() + 1 + context.len());
    aad.extend_from_slice(DOMAIN_AAD);
    aad.push(0);
    aad.extend_from_slice(context);
    Ok(aad)
}

fn encrypt_bytes(key: &[u8; 32], context: &[u8], plain: &[u8]) -> Result<Vec<u8>, c_int> {
    let aad = build_aad(context)?;
    let cipher = Aes256Gcm::new_from_slice(key).map_err(|_| ERR_KEY)?;
    let mut nonce_bytes = [0u8; NONCE_LEN];
    OsRng.fill_bytes(&mut nonce_bytes);
    let nonce = Nonce::from_slice(&nonce_bytes);
    let ciphertext = cipher
        .encrypt(nonce, Payload { msg: plain, aad: &aad })
        .map_err(|_| ERR_CRYPTO)?;
    let mut out = Vec::with_capacity(NONCE_LEN + ciphertext.len());
    out.extend_from_slice(&nonce_bytes);
    out.extend_from_slice(&ciphertext);
    Ok(out)
}

fn decrypt_bytes(key: &[u8; 32], context: &[u8], data: &[u8]) -> Result<Vec<u8>, c_int> {
    if data.len() < NONCE_LEN + TAG_LEN {
        return Err(ERR_CRYPTO);
    }
    let aad = build_aad(context)?;
    let (nonce_bytes, ciphertext) = data.split_at(NONCE_LEN);
    let cipher = Aes256Gcm::new_from_slice(key).map_err(|_| ERR_KEY)?;
    let nonce = Nonce::from_slice(nonce_bytes);
    cipher
        .decrypt(nonce, Payload { msg: ciphertext, aad: &aad })
        .map_err(|_| ERR_CRYPTO)
}

fn bytes_str<'a>(ptr: *const u8, len: usize, max_len: usize) -> Option<&'a str> {
    if ptr.is_null() || len == 0 || len > max_len {
        return None;
    }
    let bytes = unsafe { slice::from_raw_parts(ptr, len) };
    std::str::from_utf8(bytes).ok()
}

fn input_slice<'a>(ptr: *const u8, len: usize) -> Option<&'a [u8]> {
    if len == 0 {
        Some(&[])
    } else if ptr.is_null() || len > MAX_INPUT_BYTES {
        None
    } else {
        Some(unsafe { slice::from_raw_parts(ptr, len) })
    }
}

fn export_vec(mut data: Vec<u8>, out: *mut *mut u8, out_len: *mut usize) -> c_int {
    // 用恰好等于 len 的新缓冲区交给调用方，并在返回前清零旧缓冲区，
    // 避免 into_boxed_slice 收缩容量时把明文副本遗留在已释放堆内存里。
    let mut exact = vec![0u8; data.len()];
    exact.copy_from_slice(&data);
    data.fill(0);
    let boxed = exact.into_boxed_slice();
    let len = boxed.len();
    let raw = boxed.as_ptr() as *mut u8;
    std::mem::forget(boxed);
    unsafe {
        *out = raw;
        *out_len = len;
    }
    0
}

#[no_mangle]
pub unsafe extern "C" fn lumina_secure_encrypt(
    key_dir: *const u8,
    key_dir_len: usize,
    context: *const u8,
    context_len: usize,
    plain: *const u8,
    plain_len: usize,
    out: *mut *mut u8,
    out_len: *mut usize,
) -> c_int {
    if out.is_null() || out_len.is_null() {
        return ERR_ARGS;
    }
    *out = ptr::null_mut();
    *out_len = 0;
    let dir = match bytes_str(key_dir, key_dir_len, MAX_KEY_DIR_BYTES) {
        Some(v) => v,
        None => return ERR_ARGS,
    };
    let ctx = match bytes_str(context, context_len, MAX_CONTEXT_BYTES) {
        Some(v) => v.as_bytes(),
        None => return ERR_ARGS,
    };
    if plain_len > MAX_INPUT_BYTES {
        return ERR_LARGE;
    }
    let plain = match input_slice(plain, plain_len) {
        Some(v) => v,
        None => return ERR_ARGS,
    };
    let mut key = match load_or_create_key(dir) {
        Ok(v) => v,
        Err(e) => return e,
    };
    let result = encrypt_bytes(&key, ctx, plain);
    key.fill(0);
    match result {
        Ok(data) => export_vec(data, out, out_len),
        Err(e) => e,
    }
}

#[no_mangle]
pub unsafe extern "C" fn lumina_secure_decrypt(
    key_dir: *const u8,
    key_dir_len: usize,
    context: *const u8,
    context_len: usize,
    cipher: *const u8,
    cipher_len: usize,
    out: *mut *mut u8,
    out_len: *mut usize,
) -> c_int {
    if out.is_null() || out_len.is_null() {
        return ERR_ARGS;
    }
    *out = ptr::null_mut();
    *out_len = 0;
    let dir = match bytes_str(key_dir, key_dir_len, MAX_KEY_DIR_BYTES) {
        Some(v) => v,
        None => return ERR_ARGS,
    };
    let ctx = match bytes_str(context, context_len, MAX_CONTEXT_BYTES) {
        Some(v) => v.as_bytes(),
        None => return ERR_ARGS,
    };
    if cipher_len > MAX_INPUT_BYTES + NONCE_LEN + TAG_LEN {
        return ERR_LARGE;
    }
    if cipher.is_null() || cipher_len < NONCE_LEN + TAG_LEN {
        return ERR_CRYPTO;
    }
    let data = slice::from_raw_parts(cipher, cipher_len);
    let mut key = match load_or_create_key(dir) {
        Ok(v) => v,
        Err(e) => return e,
    };
    let result = decrypt_bytes(&key, ctx, data);
    key.fill(0);
    match result {
        Ok(data) => export_vec(data, out, out_len),
        Err(e) => e,
    }
}

#[no_mangle]
pub unsafe extern "C" fn lumina_secure_free(ptr: *mut u8, len: usize) {
    if ptr.is_null() {
        return;
    }
    let slice_ptr = ptr::slice_from_raw_parts_mut(ptr, len);
    drop(Box::from_raw(slice_ptr));
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn temp_dir(tag: &str) -> std::path::PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_nanos())
            .unwrap_or(0);
        std::env::temp_dir().join(format!("lumina_secure_{}_{}_{}", tag, std::process::id(), nanos))
    }

    #[test]
    fn roundtrip_and_random_nonce() {
        let key = [0x42u8; 32];
        let ctx = b"credential:username";
        let plain = "用户名:alice\n密钥:p@ssw0rd\nemoji:🔐".as_bytes();
        let a = encrypt_bytes(&key, ctx, plain).expect("encrypt");
        let b = encrypt_bytes(&key, ctx, plain).expect("encrypt");
        assert_ne!(a, b);
        assert_eq!(decrypt_bytes(&key, ctx, &a).expect("decrypt"), plain);
        assert_eq!(decrypt_bytes(&key, ctx, &b).expect("decrypt"), plain);
        assert!(decrypt_bytes(&key, b"credential:password", &a).is_err());
        assert!(decrypt_bytes(&key, ctx, &a[..NONCE_LEN + TAG_LEN - 1]).is_err());
    }

    #[test]
    fn tamper_is_rejected() {
        let key = [0x11u8; 32];
        let mut data = encrypt_bytes(&key, b"plugin:a.plugin.yaml", b"secret").expect("encrypt");
        let last = data.len() - 1;
        data[last] ^= 0x01;
        assert!(decrypt_bytes(&key, b"plugin:a.plugin.yaml", &data).is_err());
        let mut wrong_key = key;
        wrong_key[0] ^= 0xFF;
        let good = encrypt_bytes(&key, b"plugin:a.plugin.yaml", b"secret").expect("encrypt");
        assert!(decrypt_bytes(&wrong_key, b"plugin:a.plugin.yaml", &good).is_err());
    }

    #[test]
    fn key_file_persists_and_c_abi_roundtrip() {
        let dir = temp_dir("abi");
        let dir_str = dir.to_string_lossy().to_string();
        let ctx = b"plugin:demo.plugin.yaml";
        let plain = b"hello plugin yaml";
        let mut out = ptr::null_mut();
        let mut out_len = 0usize;
        let rc = unsafe {
            lumina_secure_encrypt(
                dir_str.as_ptr(), dir_str.len(),
                ctx.as_ptr(), ctx.len(),
                plain.as_ptr(), plain.len(),
                &mut out, &mut out_len,
            )
        };
        assert_eq!(rc, 0);
        assert!(!out.is_null() && out_len > NONCE_LEN + TAG_LEN);

        let mut dec = ptr::null_mut();
        let mut dec_len = 0usize;
        let rc = unsafe {
            lumina_secure_decrypt(
                dir_str.as_ptr(), dir_str.len(),
                ctx.as_ptr(), ctx.len(),
                out, out_len,
                &mut dec, &mut dec_len,
            )
        };
        assert_eq!(rc, 0);
        let restored = unsafe { slice::from_raw_parts(dec, dec_len) };
        assert_eq!(restored, plain);
        unsafe {
            lumina_secure_free(out, out_len);
            lumina_secure_free(dec, dec_len);
        }

        // 同一进程第二次调用命中缓存，并复用同一把 key。
        let mut out2 = ptr::null_mut();
        let mut out_len2 = 0usize;
        let rc = unsafe {
            lumina_secure_encrypt(
                dir_str.as_ptr(), dir_str.len(),
                ctx.as_ptr(), ctx.len(),
                plain.as_ptr(), plain.len(),
                &mut out2, &mut out_len2,
            )
        };
        assert_eq!(rc, 0);
        assert!(!out2.is_null());
        unsafe { lumina_secure_free(out2, out_len2); }
        let _ = fs::remove_dir_all(&dir);
    }
}
