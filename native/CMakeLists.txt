cmake_minimum_required(VERSION 3.21)
project(pocket_native_bridge LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

find_library(ANDROID_LOG_LIB log REQUIRED)

set(POCKET_ROOT_SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/..")
set(POCKET_GGML_INCLUDE_DIR "${POCKET_ROOT_SOURCE_DIR}/third_party/llama.cpp/ggml/include")
set(POCKET_LLAMA_INCLUDE_DIR "${POCKET_ROOT_SOURCE_DIR}/third_party/llama.cpp/include")
set(POCKET_BMOE_SERVER_INCLUDE_DIR "${POCKET_ROOT_SOURCE_DIR}/server")

function(pocket_configure_jni_target target_name)
    set_target_properties(${target_name} PROPERTIES
        LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/bin"
        BUILD_WITH_INSTALL_RPATH ON
        INSTALL_RPATH "$ORIGIN"
    )
    target_include_directories(${target_name} PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}"
        "${POCKET_GGML_INCLUDE_DIR}"
        "${POCKET_LLAMA_INCLUDE_DIR}"
    )
    target_link_options(${target_name} PRIVATE
        "-Wl,-z,max-page-size=16384"
    )
    target_link_libraries(${target_name} PRIVATE ${ANDROID_LOG_LIB})
endfunction()

# Lightweight hardware probe library (no server code linked).
add_library(probe_jni SHARED
    probe_jni.cpp
)
target_link_libraries(probe_jni PRIVATE ggml ggml-base)
pocket_configure_jni_target(probe_jni)

# Upstream llama-server C++ entrypoint JNI wrapper.
add_library(llama_srv_jni SHARED
    llama_server_jni.cpp
)
target_link_libraries(llama_srv_jni PRIVATE llama-server-impl ggml llama)
pocket_configure_jni_target(llama_srv_jni)

# BigMoeOnEdge MoE streaming server C++ entrypoint JNI wrapper.
add_library(bmoe_srv_jni SHARED
    bmoe_server_jni.cpp
)
target_include_directories(bmoe_srv_jni PRIVATE
    "${POCKET_BMOE_SERVER_INCLUDE_DIR}"
)
target_link_libraries(bmoe_srv_jni PRIVATE bmoe_server ggml llama)
pocket_configure_jni_target(bmoe_srv_jni)
