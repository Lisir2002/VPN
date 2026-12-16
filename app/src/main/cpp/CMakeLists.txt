cmake_minimum_required(VERSION 3.22.1)
project(riolu_workdir C)

add_library(riolu_workdir SHARED workdir.c)

# 本地 Linux 用户态的原生层：进程与伪终端控制、子进程系统调用过滤
add_library(riolu_exec SHARED exec.c sandbox.c)

# 规则里用到的结构体布局与系统调用号要跟内核一致，C11 加上 POSIX 扩展最稳
set_target_properties(riolu_exec PROPERTIES
    C_STANDARD 11
    C_STANDARD_REQUIRED ON
    C_EXTENSIONS ON
)

target_compile_options(riolu_exec PRIVATE
    -Wall
    -Wextra
    -fvisibility=hidden
)

# 过滤规则里的系统调用号按 aarch64 写，其它架构上行为未经验证
if(ANDROID AND NOT CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
    message(WARNING "riolu_exec 面向 arm64-v8a：在其它架构上系统调用号会不同，行为未经验证")
endif()
