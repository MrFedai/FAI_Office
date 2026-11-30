#!/usr/bin/env bash
# Unit tests of every module on every target (JVM desktop, Android host, Wasm in Node). The desktop PDF engine tests
# need the pinned PDFium (tools/pdfium/fetch.sh; Gradle's buildPdfBridge would fetch it too).
source "$(dirname "$0")/lib.sh"
bash tools/pdfium/fetch.sh
run_gradle test allTests :core:testAndroidHostTest :engines:pdf:testAndroidHostTest
