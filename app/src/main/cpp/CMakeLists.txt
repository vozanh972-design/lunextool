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

# 2. Các module mồi nhử ngẫu nhiên (21 .so ngẫu nhiên cho lần build này)
add_so_module(xlog_early decoys.cpp)
add_so_module(secguard_bridge decoys.cpp)
add_so_module(distract_impl_69 decoys.cpp)
add_so_module(xlog_filter decoys.cpp)
add_so_module(profiler_impl_12 decoys.cpp)
add_so_module(turbo_opt decoys.cpp)
add_so_module(av_pipeline_runtime_24 decoys.cpp)
add_so_module(yoga_late decoys.cpp)
add_so_module(turbo_runtime_68 decoys.cpp)
add_so_module(tiktok_parser decoys.cpp)
add_so_module(art_opt_transport decoys.cpp)
add_so_module(folly_transport decoys.cpp)
add_so_module(fb_opt_61 decoys.cpp)
add_so_module(core_tracer_runtime_89 decoys.cpp)
add_so_module(distract_opt decoys.cpp)
add_so_module(syshook_loader_38 decoys.cpp)
add_so_module(secguard_core decoys.cpp)
add_so_module(turbo_transport decoys.cpp)
add_so_module(tiktok_sec decoys.cpp)
add_so_module(tiktok_helper decoys.cpp)
add_so_module(fb_core_87 decoys.cpp)
