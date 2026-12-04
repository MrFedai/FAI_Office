# This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
# not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.
#
# Desktop release (ProGuard, app/build.gradle.kts): the JNI bridge (src/native/fai_pdf_jni.c) looks up
# org.faioffice.engines.pdf.PdfiumNative and its native methods by name. Android's R8 keeps native methods through
# the default proguard-android-optimize.txt rules.
-keepclasseswithmembernames,includedescriptorclasses class org.faioffice.engines.pdf.PdfiumNative {
    native <methods>;
}
# The read callback of documents opened from a FileRef (FPDF_LoadCustomDocument): called from C only.
-keep class org.faioffice.engines.pdf.ReaderSource {
    boolean read(long, byte[], int);
}
# The save callback of page editing (P4.9, FPDF_SaveAsCopy): ComposeSink.write(byte[], int), called from C only.
-keep class org.faioffice.engines.pdf.ComposeSink {
    boolean write(byte[], int);
}
