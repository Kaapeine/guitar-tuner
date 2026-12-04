cmake_minimum_required(VERSION 3.22.1)
project(tunerengine CXX)

# Oboe comes from its AAR through Prefab (buildFeatures.prefab in app/build.gradle.kts).
find_package(oboe REQUIRED CONFIG)

add_library(tunerengine SHARED
    Engine.cpp
    Player.cpp
    jni.cpp
)
target_compile_features(tunerengine PRIVATE cxx_std_17)
target_include_directories(tunerengine PRIVATE third_party)
target_compile_options(tunerengine PRIVATE -Wall -Wextra -O2)
target_link_libraries(tunerengine PRIVATE oboe::oboe log)
