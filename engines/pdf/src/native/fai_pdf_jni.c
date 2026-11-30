/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * JNI bridge between org.faioffice.engines.pdf.PdfiumNative and PDFium (PHASE4_PLAN P4.1). One source for every
 * platform: Linux x64 now, Android arm64 (NDK, P4.1b) and Windows x64 later. Only the engine thread calls it, so
 * there is no locking here. It opens only what the document API needs and grows item by item.
 *
 * A handle is a pointer to fai_doc, passed to Kotlin as jlong; 0 is "no document". Android tags heap pointers in the
 * top byte, so a handle may be negative: errors never travel in the handle, they go to an int[1] out parameter.
 */

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

#include "fpdfview.h"

/* Must equal PdfiumNative.ABI; raised whenever a signature below changes. */
#define FAI_BRIDGE_ABI 1

/* Codes beyond FPDF_ERR_* (fpdfview.h), mirrored in PdfiumNative. */
#define FAI_ERR_OUT_OF_MEMORY 100
#define FAI_ERR_BITMAP 101

#define FAI_JNI(name) Java_org_faioffice_engines_pdf_PdfiumNative_##name

typedef struct {
    FPDF_DOCUMENT doc;
    /* Copy of the PDF for documents opened from memory: PDFium reads it while the document is open. */
    void *data;
} fai_doc;

static fai_doc *doc_of(jlong handle) { return (fai_doc *)(intptr_t)handle; }

/* NUL-terminated copy of a Java byte array (UTF-8 text from Kotlin); NULL for a null array or on allocation failure. */
static char *c_string(JNIEnv *env, jbyteArray bytes) {
    if (bytes == NULL) return NULL;
    jsize n = (*env)->GetArrayLength(env, bytes);
    char *s = malloc((size_t)n + 1);
    if (s == NULL) return NULL;
    (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *)s);
    s[n] = '\0';
    return s;
}

static void set_error(JNIEnv *env, jintArray error, jint code) {
    (*env)->SetIntArrayRegion(env, error, 0, 1, &code);
}

/* Wraps a freshly loaded document (or reports why it failed); takes ownership of data. */
static jlong wrap(JNIEnv *env, FPDF_DOCUMENT doc, void *data, jintArray error) {
    if (doc == NULL) {
        unsigned long code = FPDF_GetLastError();
        free(data);
        set_error(env, error, code == FPDF_ERR_SUCCESS ? FPDF_ERR_UNKNOWN : (jint)code);
        return 0;
    }
    fai_doc *d = malloc(sizeof *d);
    if (d == NULL) {
        FPDF_CloseDocument(doc);
        free(data);
        set_error(env, error, FAI_ERR_OUT_OF_MEMORY);
        return 0;
    }
    d->doc = doc;
    d->data = data;
    return (jlong)(intptr_t)d;
}

JNIEXPORT jint JNICALL FAI_JNI(abiVersion)(JNIEnv *env, jclass cls) {
    (void)env, (void)cls;
    return FAI_BRIDGE_ABI;
}

JNIEXPORT void JNICALL FAI_JNI(initLibrary)(JNIEnv *env, jclass cls) {
    (void)env, (void)cls;
    FPDF_LIBRARY_CONFIG config;
    memset(&config, 0, sizeof config);
    config.version = 2; /* no V8 isolate, default font paths */
    FPDF_InitLibraryWithConfig(&config);
}

JNIEXPORT void JNICALL FAI_JNI(destroyLibrary)(JNIEnv *env, jclass cls) {
    (void)env, (void)cls;
    FPDF_DestroyLibrary();
}

JNIEXPORT jlong JNICALL FAI_JNI(openFile)(JNIEnv *env, jclass cls, jbyteArray path, jbyteArray password,
                                          jintArray error) {
    (void)cls;
    char *p = c_string(env, path);
    char *pw = c_string(env, password);
    jlong handle = 0;
    if (p == NULL || (password != NULL && pw == NULL)) {
        set_error(env, error, FAI_ERR_OUT_OF_MEMORY);
    } else {
        /* UTF-8 path: what fopen takes on Linux and Android. Windows needs FPDF_LoadCustomDocument (P4.2). */
        handle = wrap(env, FPDF_LoadDocument(p, pw), NULL, error);
    }
    free(p);
    free(pw);
    return handle;
}

JNIEXPORT jlong JNICALL FAI_JNI(openBytes)(JNIEnv *env, jclass cls, jbyteArray bytes, jbyteArray password,
                                           jintArray error) {
    (void)cls;
    jsize n = (*env)->GetArrayLength(env, bytes);
    void *data = malloc(n > 0 ? (size_t)n : 1);
    char *pw = c_string(env, password);
    if (data == NULL || (password != NULL && pw == NULL)) {
        free(data);
        free(pw);
        set_error(env, error, FAI_ERR_OUT_OF_MEMORY);
        return 0;
    }
    (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *)data);
    jlong handle = wrap(env, FPDF_LoadMemDocument64(data, (size_t)n, pw), data, error);
    free(pw);
    return handle;
}

JNIEXPORT jint JNICALL FAI_JNI(pageCount)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env, (void)cls;
    return FPDF_GetPageCount(doc_of(handle)->doc);
}

JNIEXPORT jboolean JNICALL FAI_JNI(pageSize)(JNIEnv *env, jclass cls, jlong handle, jint index, jdoubleArray size) {
    (void)cls;
    double wh[2];
    if (!FPDF_GetPageSizeByIndex(doc_of(handle)->doc, index, &wh[0], &wh[1])) return JNI_FALSE;
    (*env)->SetDoubleArrayRegion(env, size, 0, 2, wh);
    return JNI_TRUE;
}

/*
 * Renders the whole page into width x height pixels on white, annotations included. PDFium's BGRA byte order is
 * a 0xAARRGGBB int on little-endian machines (every target), so the buffer goes to Java unchanged. Kotlin checks
 * the size limits; the buffer is ours, not pinned Java memory, so the garbage collector is never held up.
 */
JNIEXPORT jint JNICALL FAI_JNI(renderPage)(JNIEnv *env, jclass cls, jlong handle, jint index, jint width, jint height,
                                           jintArray argb) {
    (void)cls;
    if (width <= 0 || height <= 0 || (*env)->GetArrayLength(env, argb) != (jsize)((int64_t)width * height))
        return FAI_ERR_BITMAP;
    FPDF_PAGE page = FPDF_LoadPage(doc_of(handle)->doc, index);
    if (page == NULL) return FPDF_ERR_PAGE;
    size_t stride = (size_t)width * 4;
    void *pixels = malloc(stride * (size_t)height);
    if (pixels == NULL) {
        FPDF_ClosePage(page);
        return FAI_ERR_OUT_OF_MEMORY;
    }
    FPDF_BITMAP bitmap = FPDFBitmap_CreateEx(width, height, FPDFBitmap_BGRA, pixels, (int)stride);
    if (bitmap == NULL) {
        free(pixels);
        FPDF_ClosePage(page);
        return FAI_ERR_BITMAP;
    }
    FPDFBitmap_FillRect(bitmap, 0, 0, width, height, 0xFFFFFFFF);
    FPDF_RenderPageBitmap(bitmap, page, 0, 0, width, height, 0, FPDF_ANNOT);
    FPDFBitmap_Destroy(bitmap);
    FPDF_ClosePage(page);
    (*env)->SetIntArrayRegion(env, argb, 0, width * height, (const jint *)pixels);
    free(pixels);
    return 0;
}

JNIEXPORT void JNICALL FAI_JNI(closeDocument)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env, (void)cls;
    fai_doc *d = doc_of(handle);
    if (d == NULL) return;
    FPDF_CloseDocument(d->doc);
    free(d->data);
    free(d);
}
