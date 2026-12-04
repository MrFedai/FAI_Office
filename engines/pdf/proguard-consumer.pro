# This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
# not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
#
# Android release (R8, consumer rules of engines:pdf): the JNI bridge (src/native/fai_pdf_jni.c) calls
# ReaderSource.read(long, byte[], int) by name for documents opened from a FileRef; nothing in Kotlin calls it.
# Native methods themselves stay through the default proguard-android-optimize.txt rules.
-keep class org.faioffice.engines.pdf.ReaderSource {
    boolean read(long, byte[], int);
}
# The save callback of page editing (P4.9, FPDF_SaveAsCopy): ComposeSink.write(byte[], int), called from C only.
-keep class org.faioffice.engines.pdf.ComposeSink {
    boolean write(byte[], int);
}
