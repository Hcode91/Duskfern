# SPDX-License-Identifier: GPL-2.0-only
# Native libraries of Duskfern: the Bachata X server (bachata_xserver) and the
# Vortek Vulkan renderer server (vortekrenderer), both LGPL-2.1, and libadrenotools (BSD-2).
cmake_minimum_required(VERSION 3.22.1)
project(duskfern C CXX)

add_subdirectory(xserver)

# Custom Vulkan drivers (Turnip): the library itself, linked into vortekrenderer, and the hook
# libraries it loads by name at run time.
add_subdirectory(libadrenotools)

add_subdirectory(vortek)

# Preloaded into the PS4 core to report crashes before the core can do it itself.
add_subdirectory(crashcatch)
