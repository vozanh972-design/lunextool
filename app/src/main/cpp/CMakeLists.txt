cmake_minimum_required(VERSION 3.22.1)

project("app_native_bundle")

find_library(
    log-lib
    log
)

set(COMMON_COMPILE_OPTIONS
    -O3
    -fvisibility=hidden
    -fvisibility-inlines-hidden
    -fomit-frame-pointer
    -fdata-sections
    -ffunction-sections
    -fno-rtti
    -fno-exceptions
)

set(COMMON_LINK_OPTIONS
    -Wl,--gc-sections
    -Wl,--strip-all
    -Wl,--exclude-libs,ALL
)

macro(add_so_module TARGET_NAME SOURCE_FILE)
    add_library(${TARGET_NAME} SHARED ${SOURCE_FILE})
    target_compile_options(${TARGET_NAME} PRIVATE ${COMMON_COMPILE_OPTIONS})
    target_link_options(${TARGET_NAME} PRIVATE ${COMMON_LINK_OPTIONS})
    target_link_libraries(${TARGET_NAME} ${log-lib})
endmacro()

# 1. Các module phân mảnh cốt lõi (Core Security & Graphics & Crypto)
add_so_module(androidx.graphics.path androidx_graphics_path.cpp)
add_so_module(distract-config distract_config.cpp)
add_so_module(sqlitejni sqlitejni.cpp)
add_so_module(imagepipeline imagepipeline.cpp)
add_so_module(app_vault sponsor_vault.cpp)
add_so_module(golike_sec golike_security.cpp)
add_so_module(androidx.graphics.matrix androidx_graphics_matrix.cpp)
add_so_module(matrix_pipeline matrix_pipeline.cpp)

# 2. Các module mồi nhử ngẫu nhiên (13 .so ngẫu nhiên cho lần build này)
add_so_module(fb_bridge_58 decoys.cpp)
add_so_module(superpack_stream_60 decoys.cpp)
add_so_module(secguard_jni decoys.cpp)
add_so_module(hybrid_bridge_filter decoys.cpp)
add_so_module(meta_early decoys.cpp)
add_so_module(profiler_tracer_53 decoys.cpp)
add_so_module(distract_tracer_81 decoys.cpp)
add_so_module(xlog_early decoys.cpp)
add_so_module(folly_native decoys.cpp)
add_so_module(distract_engine_43 decoys.cpp)
add_so_module(art_opt_parser_6 decoys.cpp)
add_so_module(art_opt_helper_37 decoys.cpp)
add_so_module(hybrid_bridge_transport decoys.cpp)
