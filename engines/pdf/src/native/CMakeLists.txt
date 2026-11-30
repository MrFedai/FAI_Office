# This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
# not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
#
# JNI bridge libfaipdf (fai_pdf_jni.c) against the pinned PDFium prebuilt (tools/pdfium/fetch.sh). One build
# description for every target:
#   Linux x64 (now):      engines/pdf/build.gradle.kts, task buildPdfBridge (-DPDFIUM_DIR=... -DJDK_HOME=...)
#   Android arm64 (P4.1b): the NDK toolchain file (jni.h from the NDK sysroot, no JDK_HOME)
#   Windows x64 (deferred): links bin/pdfium.dll through lib/pdfium.dll.lib
cmake_minimum_required(VERSION 3.22)
project(faipdf C)

set(PDFIUM_DIR "" CACHE PATH "Unpacked PDFium prebuilt (include/, lib/)")
if(NOT EXISTS "${PDFIUM_DIR}/include/fpdfview.h")
    message(FATAL_ERROR "PDFIUM_DIR='${PDFIUM_DIR}' has no include/fpdfview.h: run tools/pdfium/fetch.sh")
endif()

add_library(faipdf SHARED fai_pdf_jni.c)
set_target_properties(faipdf PROPERTIES C_STANDARD 11 C_STANDARD_REQUIRED ON C_VISIBILITY_PRESET hidden)
target_include_directories(faipdf SYSTEM PRIVATE "${PDFIUM_DIR}/include")

if(NOT ANDROID)
    set(JDK_HOME "" CACHE PATH "JDK whose include/ holds jni.h")
    if(NOT EXISTS "${JDK_HOME}/include/jni.h")
        message(FATAL_ERROR "JDK_HOME='${JDK_HOME}' has no include/jni.h")
    endif()
    if(WIN32)
        target_include_directories(faipdf SYSTEM PRIVATE "${JDK_HOME}/include" "${JDK_HOME}/include/win32")
    else()
        target_include_directories(faipdf SYSTEM PRIVATE "${JDK_HOME}/include" "${JDK_HOME}/include/linux")
    endif()
endif()

if(WIN32)
    target_link_libraries(faipdf PRIVATE "${PDFIUM_DIR}/lib/pdfium.dll.lib")
else()
    # By name, not by path: DT_NEEDED then reads libpdfium.so, whatever folder the build used.
    target_link_directories(faipdf PRIVATE "${PDFIUM_DIR}/lib")
    target_link_libraries(faipdf PRIVATE pdfium)
endif()

if(MSVC)
    target_compile_options(faipdf PRIVATE /W4 /WX)
else()
    target_compile_options(faipdf PRIVATE -Wall -Wextra -Werror)
    # Every symbol resolved at link time; the bridge finds libpdfium.so next to itself (packaged app, tests).
    target_link_options(faipdf PRIVATE -Wl,--no-undefined)
    set_target_properties(faipdf PROPERTIES BUILD_RPATH "\$ORIGIN" INSTALL_RPATH "\$ORIGIN")
endif()
if(ANDROID)
    # 16 KB page sizes (Android 15+ devices).
    target_link_options(faipdf PRIVATE -Wl,-z,max-page-size=16384)
endif()
