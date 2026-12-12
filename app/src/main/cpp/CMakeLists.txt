# Zoro Radar Native — ملف CMake
cmake_minimum_required(VERSION 3.22.1)
project("zoro-radar" CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -O2 -fvisibility=hidden")

add_library(zoro_radar SHARED NativeScanner.cpp)

find_library(log-lib log)
target_link_libraries(zoro_radar ${log-lib})
