cmake_minimum_required(VERSION 3.22.1)
project(windroid_probe LANGUAGES CXX)

add_library(windroid_probe SHARED vulkan_probe.cpp)
target_compile_features(windroid_probe PRIVATE cxx_std_17)
target_link_libraries(windroid_probe PRIVATE vulkan)
