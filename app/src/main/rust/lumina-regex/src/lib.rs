//! Rust 原生桥接：线性时间正则匹配 + AES-256-GCM 加密存储。
//!
//! 使用 `regex::bytes`，匹配对象是原始字节，允许 HTTP 响应不是合法 UTF-8；
//! 匹配时间与输入长度近似线性，不会出现 `std::regex` 的指数回溯。

mod security;

use regex::bytes::{Captures, Regex, RegexBuilder};
use std::os::raw::c_int;
use std::slice;

const MAX_PATTERN_BYTES: usize = 1024;
const MAX_REGEX_SIZE: usize = 4 * 1024 * 1024;

pub struct LuminaRegex {
    inner: Regex,
}

#[no_mangle]
pub extern "C" fn lumina_regex_compile(
    pattern: *const u8,
    pattern_len: usize,
    case_insensitive: c_int,
) -> *mut LuminaRegex {
    if pattern.is_null() || pattern_len == 0 || pattern_len > MAX_PATTERN_BYTES {
        return std::ptr::null_mut();
    }
    let bytes = unsafe { slice::from_raw_parts(pattern, pattern_len) };
    let pattern_str = match std::str::from_utf8(bytes) {
        Ok(s) => s,
        Err(_) => return std::ptr::null_mut(),
    };
    let mut builder = RegexBuilder::new(pattern_str);
    builder.case_insensitive(case_insensitive != 0);
    builder.size_limit(MAX_REGEX_SIZE);
    match builder.build() {
        Ok(inner) => Box::into_raw(Box::new(LuminaRegex { inner })),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub unsafe extern "C" fn lumina_regex_free(re: *mut LuminaRegex) {
    if !re.is_null() {
        drop(Box::from_raw(re));
    }
}

unsafe fn haystack<'a>(text: *const u8, text_len: usize) -> Option<&'a [u8]> {
    if text_len == 0 {
        Some(&[])
    } else if text.is_null() {
        None
    } else {
        Some(slice::from_raw_parts(text, text_len))
    }
}

unsafe fn find_impl(
    re: *const LuminaRegex,
    text: *const u8,
    text_len: usize,
    group: usize,
    out_start: *mut usize,
    out_end: *mut usize,
    full_match: bool,
) -> c_int {
    if re.is_null() {
        return -1;
    }
    let hay = match haystack(text, text_len) {
        Some(h) => h,
        None => return -1,
    };
    let regex = &(*re).inner;
    let caps: Captures<'_> = match regex.captures(hay) {
        Some(c) => c,
        None => return 0,
    };
    if full_match {
        match caps.get(0) {
            Some(m) if m.start() == 0 && m.end() == hay.len() => {}
            _ => return 0,
        }
    }
    if group >= regex.captures_len() {
        return 0;
    }
    match caps.get(group) {
        Some(m) => {
            if !out_start.is_null() {
                *out_start = m.start();
            }
            if !out_end.is_null() {
                *out_end = m.end();
            }
            1
        }
        // 整体匹配成功，但该捕获组没有参与匹配（等价于空字符串）。
        None => 2,
    }
}

#[no_mangle]
pub unsafe extern "C" fn lumina_regex_search(
    re: *const LuminaRegex,
    text: *const u8,
    text_len: usize,
    group: usize,
    out_start: *mut usize,
    out_end: *mut usize,
) -> c_int {
    find_impl(re, text, text_len, group, out_start, out_end, false)
}

#[no_mangle]
pub unsafe extern "C" fn lumina_regex_full_match(
    re: *const LuminaRegex,
    text: *const u8,
    text_len: usize,
    group: usize,
    out_start: *mut usize,
    out_end: *mut usize,
) -> c_int {
    find_impl(re, text, text_len, group, out_start, out_end, true)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn compile(pattern: &str, icase: bool) -> *mut LuminaRegex {
        lumina_regex_compile(pattern.as_ptr(), pattern.len(), icase as c_int)
    }

    #[test]
    fn captures_and_unmatched_groups() {
        unsafe {
            let re = compile(r"(user)|(admin)", false);
            assert!(!re.is_null());
            let text = b"a=1&user=alice&b=2";
            let mut s = 0usize;
            let mut e = 0usize;
            assert_eq!(lumina_regex_search(re, text.as_ptr(), text.len(), 1, &mut s, &mut e), 1);
            assert_eq!(&text[s..e], b"user");
            // 整体匹配但第二捕获组未参与 -> 2，由 C++ 侧当作空字符串
            assert_eq!(lumina_regex_search(re, text.as_ptr(), text.len(), 2, &mut s, &mut e), 2);
            // 超出捕获组数量 -> 不匹配
            assert_eq!(lumina_regex_search(re, text.as_ptr(), text.len(), 3, &mut s, &mut e), 0);
            lumina_regex_free(re);
        }
    }

    #[test]
    fn full_match_and_case_insensitive() {
        unsafe {
            let re = compile(r"^([A-Z]+)\s+(\S+)$", true);
            assert!(!re.is_null());
            let text = b"get /path";
            let mut s = 0usize;
            let mut e = 0usize;
            assert_eq!(lumina_regex_full_match(re, text.as_ptr(), text.len(), 1, &mut s, &mut e), 1);
            assert_eq!(&text[s..e], b"get");
            let extra = b"get /path trailing";
            assert_eq!(lumina_regex_full_match(re, extra.as_ptr(), extra.len(), 0, &mut s, &mut e), 0);
            lumina_regex_free(re);
        }
    }

    #[test]
    fn invalid_pattern_and_invalid_utf8_are_safe() {
        unsafe {
            assert!(compile("(", false).is_null());
            let re = compile(r"abc", false);
            assert!(!re.is_null());
            let bytes = b"\xff\xfe abc \xff";
            assert_eq!(lumina_regex_search(re, bytes.as_ptr(), bytes.len(), 0, std::ptr::null_mut(), std::ptr::null_mut()), 1);
            lumina_regex_free(re);
        }
    }

    #[test]
    fn catastrophic_pattern_is_linear() {
        unsafe {
            let re = compile(r"(a+)+$", false);
            assert!(!re.is_null());
            let mut text = vec![b'a'; 5000];
            text.push(b'b');
            let start = std::time::Instant::now();
            assert_eq!(lumina_regex_search(re, text.as_ptr(), text.len(), 0, std::ptr::null_mut(), std::ptr::null_mut()), 0);
            assert!(start.elapsed().as_secs_f64() < 1.0);
            lumina_regex_free(re);
        }
    }
}
