cmake_minimum_required(VERSION 3.22.1)
project(usbaudio CXX)
add_library(usbaudio SHARED usb_iso.cpp)
target_compile_options(usbaudio PRIVATE -O2 -Wall)
# 16 KB page-size compatibility (required on newer Android devices).
target_link_options(usbaudio PRIVATE -Wl,-z,max-page-size=16384)
find_library(log-lib log)
target_link_libraries(usbaudio ${log-lib})
