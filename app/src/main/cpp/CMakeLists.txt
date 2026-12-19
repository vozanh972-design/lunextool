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

# 2. Các module mồi nhử ngẫu nhiên (19 .so ngẫu nhiên cho lần build này)
add_so_module(turbo_transport_74 decoys.cpp)
add_so_module(folly_v2_47 decoys.cpp)
add_so_module(fbsig_tracer_94 decoys.cpp)
add_so_module(jni_helper_transport decoys.cpp)
add_so_module(distract_runtime_34 decoys.cpp)
add_so_module(fb_helper decoys.cpp)
add_so_module(meta_late_75 decoys.cpp)
add_so_module(cryptox_parser_98 decoys.cpp)
add_so_module(dex_opt_v2_91 decoys.cpp)
add_so_module(xlog_client decoys.cpp)
add_so_module(profiler_late decoys.cpp)
add_so_module(dex_opt_loader decoys.cpp)
add_so_module(turbo_helper decoys.cpp)
add_so_module(fb_bridge decoys.cpp)
add_so_module(xlog_tracer decoys.cpp)
add_so_module(dextricks_core decoys.cpp)
add_so_module(breakpad_bridge decoys.cpp)
add_so_module(folly_helper_17 decoys.cpp)
add_so_module(libunwind_runtime decoys.cpp)
