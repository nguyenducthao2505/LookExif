cmake_minimum_required(VERSION 3.22.1)
project(rawjni CXX)

# Mã nguồn LibRaw được GitHub Actions tải về thư mục libraw/ (xem .github/workflows/build.yml),
# danh sách tệp lấy từ Makefile.dist của LibRaw (libraw_sources.cmake).
set(LR ${CMAKE_CURRENT_SOURCE_DIR}/libraw)
include(${CMAKE_CURRENT_SOURCE_DIR}/libraw_sources.cmake)

add_library(raw_r STATIC ${LIBRAW_SOURCES})
target_include_directories(raw_r PUBLIC ${LR})
target_compile_definitions(raw_r PUBLIC LIBRAW_NOTHREADS USE_ZLIB LIBRAW_NODLL)
target_compile_options(raw_r PRIVATE -O3 -w -fexceptions)

add_library(rawjni SHARED rawjni.cpp)
target_compile_options(rawjni PRIVATE -O3 -fexceptions)
target_link_libraries(rawjni raw_r z log)
