cmake_minimum_required(VERSION 3.22.1)
project(iottools_terminal LANGUAGES C)

add_library(termux SHARED termux.c)
target_compile_features(termux PRIVATE c_std_11)
target_compile_options(termux PRIVATE
    -Wall
    -Wextra
    -Werror
    -Os
    -fno-stack-protector
    -ffunction-sections
    -fdata-sections
)
