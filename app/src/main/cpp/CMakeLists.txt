cmake_minimum_required(VERSION 3.22.1)
project(xa_native)

enable_language(CXX C)
set(CMAKE_CXX_STANDARD 23)
set(CMAKE_C_STANDARD 23)

add_subdirectory(../../../../mmkv mmkv)
add_subdirectory(../../../../dexkit/DexKit/Core dexkit_static)

add_library(crypto STATIC IMPORTED)
set_target_properties(
        crypto
        PROPERTIES IMPORTED_LOCATION
        ${CMAKE_CURRENT_SOURCE_DIR}/../../../../openssl/lib/${ANDROID_ABI}/libcrypto.a
)

add_library(openssl STATIC IMPORTED)
set_target_properties(
        openssl
        PROPERTIES IMPORTED_LOCATION
        ${CMAKE_CURRENT_SOURCE_DIR}/../../../../openssl/lib/${ANDROID_ABI}/libssl.a
)

add_library(
        ${PROJECT_NAME} SHARED
        md5.cpp
        base64.cpp
        native-lib.cpp
        ../../../../dexkit/DexKit/dexkit/src/main/cpp/native-bridge.cpp
)

target_include_directories(xa_native PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/../../../../openssl/include
        ${CMAKE_CURRENT_SOURCE_DIR}/include)

find_library(log-lib log)

target_link_libraries(xa_native
        crypto
        openssl
        mmkv
        dexkit_static
        z
        ${log-lib})

option(XA_BUILD_ZYGISK "Build native Zygisk injector" OFF)
if(XA_BUILD_ZYGISK)
    add_subdirectory("${CMAKE_CURRENT_SOURCE_DIR}/../../zygisk/cpp" "${CMAKE_CURRENT_BINARY_DIR}/xa_zygisk")
endif()
