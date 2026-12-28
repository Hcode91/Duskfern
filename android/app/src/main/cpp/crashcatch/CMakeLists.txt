# SPDX-License-Identifier: GPL-2.0-only
# Loaded by glibc, not by Android, so it must not need any library: the NDK's usual -lm would
# become a dependency on libm.so, which the core's runtime does not have.
set(CMAKE_C_STANDARD_LIBRARIES "")
add_library(ps4_crashcatch SHARED crashcatch.c)
target_compile_options(ps4_crashcatch PRIVATE
    -Wall -Wextra -O2 -ffreestanding -fno-stack-protector -fno-builtin -mno-outline-atomics)
target_link_options(ps4_crashcatch PRIVATE
    -nostdlib -Wl,--as-needed -Wl,--hash-style=both -Wl,--no-undefined)
