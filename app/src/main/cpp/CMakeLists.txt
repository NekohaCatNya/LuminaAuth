cmake_minimum_required(VERSION 3.22)
project(lumina-native)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# ---------------------------------------------------------------------------
# Rust regex bridge：只把插件正则匹配模块用 Rust `regex` 实现（线性时间，
# 不再使用 C++ std::regex），其余 native 源码仍是 C++。
# ---------------------------------------------------------------------------
set(LUMINA_RUST_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../rust/lumina-regex")
get_filename_component(LUMINA_RUST_DIR "${LUMINA_RUST_DIR}" ABSOLUTE)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    set(LUMINA_RUST_TARGET "aarch64-linux-android")
elseif(ANDROID_ABI STREQUAL "x86_64")
    set(LUMINA_RUST_TARGET "x86_64-linux-android")
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    set(LUMINA_RUST_TARGET "armv7-linux-androideabi")
elseif(ANDROID_ABI STREQUAL "x86")
    set(LUMINA_RUST_TARGET "i686-linux-android")
else()
    message(FATAL_ERROR "Unsupported ANDROID_ABI for Rust regex bridge: ${ANDROID_ABI}")
endif()

set(LUMINA_RUST_HINTS "$ENV{HOME}/.cargo/bin")
if(DEFINED ENV{CARGO_HOME} AND NOT "$ENV{CARGO_HOME}" STREQUAL "")
    list(PREPEND LUMINA_RUST_HINTS "$ENV{CARGO_HOME}/bin")
endif()
find_program(LUMINA_CARGO cargo HINTS ${LUMINA_RUST_HINTS})
if(NOT LUMINA_CARGO)
    message(FATAL_ERROR "cargo not found; install Rust and add Android targets (aarch64-linux-android, x86_64-linux-android)")
endif()

set(LUMINA_RUST_CARGO_HOME "")
if(DEFINED ENV{CARGO_HOME} AND NOT "$ENV{CARGO_HOME}" STREQUAL "")
    set(LUMINA_RUST_CARGO_HOME "$ENV{CARGO_HOME}")
else()
    get_filename_component(_lumina_cargo_bin "${LUMINA_CARGO}" DIRECTORY)
    get_filename_component(_lumina_cargo_home_guess "${_lumina_cargo_bin}" DIRECTORY)
    if(EXISTS "${_lumina_cargo_home_guess}/bin/cargo")
        set(LUMINA_RUST_CARGO_HOME "${_lumina_cargo_home_guess}")
    endif()
endif()

set(LUMINA_RUST_RUSTUP_HOME "")
if(DEFINED ENV{RUSTUP_HOME} AND NOT "$ENV{RUSTUP_HOME}" STREQUAL "")
    set(LUMINA_RUST_RUSTUP_HOME "$ENV{RUSTUP_HOME}")
elseif(EXISTS "$ENV{HOME}/.rustup")
    set(LUMINA_RUST_RUSTUP_HOME "$ENV{HOME}/.rustup")
endif()

set(LUMINA_RUST_ENV_ARGS "")
if(LUMINA_RUST_CARGO_HOME)
    list(APPEND LUMINA_RUST_ENV_ARGS "CARGO_HOME=${LUMINA_RUST_CARGO_HOME}")
endif()
if(LUMINA_RUST_RUSTUP_HOME)
    list(APPEND LUMINA_RUST_ENV_ARGS "RUSTUP_HOME=${LUMINA_RUST_RUSTUP_HOME}")
endif()

set(LUMINA_RUST_TARGET_DIR "${CMAKE_CURRENT_BINARY_DIR}/rust-target")
set(LUMINA_RUST_LIB "${LUMINA_RUST_TARGET_DIR}/${LUMINA_RUST_TARGET}/release/liblumina_regex.a")
file(GLOB_RECURSE LUMINA_RUST_SOURCES CONFIGURE_DEPENDS "${LUMINA_RUST_DIR}/src/*.rs")

add_custom_command(
    OUTPUT "${LUMINA_RUST_LIB}"
    COMMAND ${CMAKE_COMMAND} -E env ${LUMINA_RUST_ENV_ARGS}
        "${LUMINA_CARGO}" build --release --offline --locked
        --manifest-path "${LUMINA_RUST_DIR}/Cargo.toml"
        --target "${LUMINA_RUST_TARGET}"
        --target-dir "${LUMINA_RUST_TARGET_DIR}"
    WORKING_DIRECTORY "${LUMINA_RUST_DIR}"
    DEPENDS
        ${LUMINA_RUST_SOURCES}
        "${LUMINA_RUST_DIR}/Cargo.toml"
        "${LUMINA_RUST_DIR}/Cargo.lock"
        "${LUMINA_RUST_DIR}/.cargo/config.toml"
    COMMENT "Building Rust regex bridge (${LUMINA_RUST_TARGET})"
    VERBATIM
)
add_custom_target(lumina-regex-build DEPENDS "${LUMINA_RUST_LIB}")
add_library(lumina_regex STATIC IMPORTED GLOBAL)
set_target_properties(lumina_regex PROPERTIES IMPORTED_LOCATION "${LUMINA_RUST_LIB}")

add_library(lumina-native SHARED
    native_bridge.cpp
    native_http.cpp
    plugin_engine.cpp
    har_generator.cpp
    log_ring_buffer.cpp
    fallback_engine.cpp
    fast_json.cpp
)

find_library(log-lib log)
find_library(z-lib z)
find_library(m-lib m)

target_link_libraries(lumina-native
    lumina_regex
    ${log-lib}
    ${z-lib}
    ${m-lib}
    ${CMAKE_DL_LIBS}
)
add_dependencies(lumina-native lumina-regex-build)

target_compile_options(lumina-native PRIVATE
    -O2
    -Wall
)

target_link_options(lumina-native PRIVATE
    -Wl,--exclude-libs,liblumina_regex.a
)
