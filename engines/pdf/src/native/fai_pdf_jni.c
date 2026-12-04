/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

/*
 * JNI bridge between org.faioffice.engines.pdf.PdfiumNative and PDFium (PHASE4_PLAN P4.1, P4.2). One source for
 * every platform: Linux x64, Android arm64 (NDK) and Windows x64 later. Only the engine thread calls it, so there is
 * no locking here.
 *
 * Handles travel to Kotlin as jlong; 0 is "none". A document handle points to fai_doc; a page handle is PDFium's
 * FPDF_PAGE, a link FPDF_LINK, a bookmark FPDF_BOOKMARK. Android tags heap pointers in the top byte, so a handle may
 * be negative: errors never travel in a handle, they go to an int[1] out parameter.
 *
 * Text from PDFium (metadata, bookmark titles) is returned as UTF-16LE bytes without the terminator; URIs as their
 * 7-bit bytes. Kotlin decodes both.
 */

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#if defined(__GLIBC__)
#include <malloc.h>
#endif

#include "fpdf_annot.h"
#include "fpdf_doc.h"
#include "fpdf_edit.h"
#include "fpdf_formfill.h"
#include "fpdf_javascript.h"
#include "fpdf_ppo.h"
#include "fpdf_save.h"
#include "fpdf_signature.h"
#include "fpdf_text.h"
#include "fpdfview.h"

/* Must equal PdfiumNative.ABI; raised whenever a signature below changes. */
#define FAI_BRIDGE_ABI 7

/* Codes beyond FPDF_ERR_* (fpdfview.h), mirrored in PdfiumNative. */
#define FAI_ERR_OUT_OF_MEMORY 100
#define FAI_ERR_BITMAP 101
#define FAI_ERR_ARGUMENT 102
#define FAI_ERR_IMPORT 103
#define FAI_ERR_SAVE 104
#define FAI_ERR_WRITE 105

#define FAI_JNI(name) Java_org_faioffice_engines_pdf_PdfiumNative_##name

typedef struct {
    FPDF_DOCUMENT doc;
    /* Copy of the PDF for documents opened from memory: PDFium reads it while the document is open. */
    void *data;
    /* Documents opened through a read callback (openCustom): PDFium keeps a pointer to access until the close. */
    FPDF_FILEACCESS access;
    JavaVM *vm;
    jobject source;     /* global ref to the Kotlin ReaderSource */
    jmethodID read;     /* boolean read(long position, byte[] buffer, int length) */
    jbyteArray buffer;  /* global ref, reused between reads, grown when a larger block is asked for */
    jsize capacity;
} fai_doc;

static fai_doc *doc_of(jlong handle) { return (fai_doc *)(intptr_t)handle; }

static FPDF_DOCUMENT pdf_of(jlong handle) { return doc_of(handle)->doc; }

static FPDF_PAGE page_of(jlong handle) { return (FPDF_PAGE)(intptr_t)handle; }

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

/* New Java byte array holding n bytes of data; NULL (with a pending OutOfMemoryError) when Java has no room. */
static jbyteArray java_bytes(JNIEnv *env, const void *data, size_t n) {
    jbyteArray out = (*env)->NewByteArray(env, (jsize)n);
    if (out != NULL) (*env)->SetByteArrayRegion(env, out, 0, (jsize)n, (const jbyte *)data);
    return out;
}

static void set_error(JNIEnv *env, jintArray error, jint code) {
    (*env)->SetIntArrayRegion(env, error, 0, 1, &code);
}

/* Frees a document record and whatever it holds (not the PDFium document: the caller closes that first). */
static void free_doc(JNIEnv *env, fai_doc *d) {
    if (d->source != NULL) (*env)->DeleteGlobalRef(env, d->source);
    if (d->buffer != NULL) (*env)->DeleteGlobalRef(env, d->buffer);
    free(d->data);
    free(d);
}

/* Finishes an open: a handle for a loaded document, otherwise 0 with the reason in error[0]. Owns d either way. */
static jlong finish_open(JNIEnv *env, fai_doc *d, FPDF_DOCUMENT doc, jintArray error) {
    if (doc == NULL) {
        unsigned long code = FPDF_GetLastError();
        free_doc(env, d);
        set_error(env, error, code == FPDF_ERR_SUCCESS ? FPDF_ERR_UNKNOWN : (jint)code);
        return 0;
    }
    d->doc = doc;
    return (jlong)(intptr_t)d;
}

static fai_doc *new_doc(void) { return calloc(1, sizeof(fai_doc)); }

JNIEXPORT jint JNICALL FAI_JNI(abiVersion)(JNIEnv *env, jclass cls) {
    (void)env, (void)cls;
    return FAI_BRIDGE_ABI;
}

/*
 * Blocks of at least this many bytes are mapped on their own (glibc): rendered tiles and page placeholders (64 KB to
 * 1 MB, PHASE4_PLAN P4.3) go back to the system the moment they are freed. Left to itself glibc raises the threshold
 * past the tile size after the first such free, and the tiles the viewer evicts stay resident as holes in the
 * per-thread arenas (tens of MB over the 64 MB tile cache on the budget run).
 */
#define FAI_MMAP_THRESHOLD (64 * 1024)

JNIEXPORT void JNICALL FAI_JNI(initLibrary)(JNIEnv *env, jclass cls) {
    (void)env, (void)cls;
#if defined(__GLIBC__)
    /* Process-wide (Skia's tile pixels too), set before PDFium allocates; a fixed value turns the dynamic one off. */
    mallopt(M_MMAP_THRESHOLD, FAI_MMAP_THRESHOLD);
#endif
    FPDF_LIBRARY_CONFIG config;
    memset(&config, 0, sizeof config);
    config.version = 2; /* no V8 isolate, default font paths */
    FPDF_InitLibraryWithConfig(&config);
}

JNIEXPORT void JNICALL FAI_JNI(destroyLibrary)(JNIEnv *env, jclass cls) {
    (void)env, (void)cls;
    FPDF_DestroyLibrary();
}

/*
 * Gives the free memory of every malloc arena back to the system (glibc: free pages inside an arena as well, not only
 * its top) once the viewer has let go of images; elsewhere a no-op. Can take a few milliseconds on a large heap, so
 * it runs on the engine thread while the viewer is idle.
 */
JNIEXPORT void JNICALL FAI_JNI(trimMemory)(JNIEnv *env, jclass cls) {
    (void)env, (void)cls;
#if defined(__GLIBC__)
    malloc_trim(0);
#endif
}

/* ---- Opening ------------------------------------------------------------------------------------------------- */

JNIEXPORT jlong JNICALL FAI_JNI(openFile)(JNIEnv *env, jclass cls, jbyteArray path, jbyteArray password,
                                          jintArray error) {
    (void)cls;
    char *p = c_string(env, path);
    char *pw = c_string(env, password);
    fai_doc *d = new_doc();
    jlong handle = 0;
    if (p == NULL || d == NULL || (password != NULL && pw == NULL)) {
        free(d);
        set_error(env, error, FAI_ERR_OUT_OF_MEMORY);
    } else {
        /* UTF-8 path: what fopen takes on Linux and Android. Windows opens through openCustom. */
        handle = finish_open(env, d, FPDF_LoadDocument(p, pw), error);
    }
    free(p);
    free(pw);
    return handle;
}

JNIEXPORT jlong JNICALL FAI_JNI(openBytes)(JNIEnv *env, jclass cls, jbyteArray bytes, jbyteArray password,
                                           jintArray error) {
    (void)cls;
    jsize n = (*env)->GetArrayLength(env, bytes);
    fai_doc *d = new_doc();
    char *pw = c_string(env, password);
    if (d == NULL || (password != NULL && pw == NULL) || (d->data = malloc(n > 0 ? (size_t)n : 1)) == NULL) {
        free(d);
        free(pw);
        set_error(env, error, FAI_ERR_OUT_OF_MEMORY);
        return 0;
    }
    (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *)d->data);
    jlong handle = finish_open(env, d, FPDF_LoadMemDocument64(d->data, (size_t)n, pw), error);
    free(pw);
    return handle;
}

/*
 * PDFium's read callback: fills out with size bytes at position from the Kotlin source. PDFium calls it on the
 * engine thread, inside one of the bridge calls below, both while opening and later (objects load lazily). Returns
 * non-zero on success; a Java exception is cleared and reported as a failed read.
 */
static int read_block(void *param, unsigned long position, unsigned char *out, unsigned long size) {
    fai_doc *d = param;
    JNIEnv *env = NULL;
    if ((*d->vm)->GetEnv(d->vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK || env == NULL) return 0;
    if (size == 0) return 1;
    if (size > INT32_MAX) return 0;
    if ((jsize)size > d->capacity) {
        jbyteArray local = (*env)->NewByteArray(env, (jsize)size);
        if (local == NULL) {
            (*env)->ExceptionClear(env);
            return 0;
        }
        jbyteArray global = (*env)->NewGlobalRef(env, local);
        (*env)->DeleteLocalRef(env, local);
        if (global == NULL) return 0;
        if (d->buffer != NULL) (*env)->DeleteGlobalRef(env, d->buffer);
        d->buffer = global;
        d->capacity = (jsize)size;
    }
    jboolean ok = (*env)->CallBooleanMethod(env, d->source, d->read, (jlong)position, d->buffer, (jint)size);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return 0;
    }
    if (!ok) return 0;
    (*env)->GetByteArrayRegion(env, d->buffer, 0, (jsize)size, (jbyte *)out);
    return 1;
}

/*
 * Opens a document of size bytes read through source.read(long, byte[], int) (FPDF_LoadCustomDocument): nothing is
 * copied into memory up front, PDFium asks for the blocks it needs while the document is open.
 */
JNIEXPORT jlong JNICALL FAI_JNI(openCustom)(JNIEnv *env, jclass cls, jlong size, jobject source,
                                            jbyteArray password, jintArray error) {
    (void)cls;
    /* m_FileLen is an unsigned long: 32 bits on Windows. */
    if (size <= 0 || (sizeof(unsigned long) < 8 && (uint64_t)size > UINT32_MAX)) {
        set_error(env, error, FPDF_ERR_FORMAT);
        return 0;
    }
    fai_doc *d = new_doc();
    char *pw = c_string(env, password);
    if (d == NULL || (password != NULL && pw == NULL)) {
        free(d);
        free(pw);
        set_error(env, error, FAI_ERR_OUT_OF_MEMORY);
        return 0;
    }
    jclass sourceClass = (*env)->GetObjectClass(env, source);
    d->read = (*env)->GetMethodID(env, sourceClass, "read", "(J[BI)Z");
    (*env)->DeleteLocalRef(env, sourceClass);
    if (d->read == NULL || (*env)->GetJavaVM(env, &d->vm) != JNI_OK ||
        (d->source = (*env)->NewGlobalRef(env, source)) == NULL) {
        (*env)->ExceptionClear(env);
        free_doc(env, d);
        free(pw);
        set_error(env, error, FPDF_ERR_UNKNOWN);
        return 0;
    }
    d->access.m_FileLen = (unsigned long)size;
    d->access.m_GetBlock = read_block;
    d->access.m_Param = d;
    jlong handle = finish_open(env, d, FPDF_LoadCustomDocument(&d->access, pw), error);
    free(pw);
    return handle;
}

JNIEXPORT void JNICALL FAI_JNI(closeDocument)(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    fai_doc *d = doc_of(handle);
    if (d == NULL) return;
    FPDF_CloseDocument(d->doc);
    free_doc(env, d);
}

/* ---- Document ------------------------------------------------------------------------------------------------ */

JNIEXPORT jint JNICALL FAI_JNI(pageCount)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env, (void)cls;
    return FPDF_GetPageCount(pdf_of(handle));
}

/* FORMTYPE_* of fpdf_formfill.h: none, AcroForm, XFA with a PDF fallback, XFA only. */
JNIEXPORT jint JNICALL FAI_JNI(formType)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env, (void)cls;
    return FPDF_GetFormType(pdf_of(handle));
}

JNIEXPORT jint JNICALL FAI_JNI(signatureCount)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env, (void)cls;
    return FPDF_GetSignatureCount(pdf_of(handle));
}

/* PDF version times ten (17 for 1.7), or 0 when unknown. */
JNIEXPORT jint JNICALL FAI_JNI(fileVersion)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env, (void)cls;
    int version = 0;
    return FPDF_GetFileVersion(pdf_of(handle), &version) ? version : 0;
}

/* The Info dictionary entry tag (UTF-8 key such as "Title") as UTF-16LE; NULL when absent or empty. */
JNIEXPORT jbyteArray JNICALL FAI_JNI(metaText)(JNIEnv *env, jclass cls, jlong handle, jbyteArray tag) {
    (void)cls;
    char *t = c_string(env, tag);
    if (t == NULL) return NULL;
    jbyteArray out = NULL;
    unsigned long n = FPDF_GetMetaText(pdf_of(handle), t, NULL, 0);
    if (n > 2) {
        void *buf = malloc(n);
        if (buf != NULL) {
            FPDF_GetMetaText(pdf_of(handle), t, buf, n);
            out = java_bytes(env, buf, n - 2);
            free(buf);
        }
    }
    free(t);
    return out;
}

JNIEXPORT jboolean JNICALL FAI_JNI(pageSize)(JNIEnv *env, jclass cls, jlong handle, jint index, jdoubleArray size) {
    (void)cls;
    double wh[2];
    if (!FPDF_GetPageSizeByIndex(pdf_of(handle), index, &wh[0], &wh[1])) return JNI_FALSE;
    (*env)->SetDoubleArrayRegion(env, size, 0, 2, wh);
    return JNI_TRUE;
}

/* ---- Destinations -------------------------------------------------------------------------------------------- */

/* Page index of a destination, else of a GoTo action; -1 when neither leads to a page of this document. */
static int target_page(FPDF_DOCUMENT doc, FPDF_DEST dest, FPDF_ACTION action) {
    if (dest == NULL && action != NULL && FPDFAction_GetType(action) == PDFACTION_GOTO)
        dest = FPDFAction_GetDest(doc, action);
    return dest == NULL ? -1 : FPDFDest_GetDestPageIndex(doc, dest);
}

/* URI of a URI action, NULL for any other action. */
static jbyteArray target_uri(JNIEnv *env, FPDF_DOCUMENT doc, FPDF_ACTION action) {
    if (action == NULL || FPDFAction_GetType(action) != PDFACTION_URI) return NULL;
    unsigned long n = FPDFAction_GetURIPath(doc, action, NULL, 0);
    if (n <= 1) return NULL;
    void *buf = malloc(n);
    if (buf == NULL) return NULL;
    FPDFAction_GetURIPath(doc, action, buf, n);
    jbyteArray out = java_bytes(env, buf, n - 1);
    free(buf);
    return out;
}

/* ---- Outline ------------------------------------------------------------------------------------------------- */

/* First child of bookmark (0: of the outline root); 0 when there is none. */
JNIEXPORT jlong JNICALL FAI_JNI(bookmarkFirstChild)(JNIEnv *env, jclass cls, jlong handle, jlong bookmark) {
    (void)env, (void)cls;
    return (jlong)(intptr_t)FPDFBookmark_GetFirstChild(pdf_of(handle), (FPDF_BOOKMARK)(intptr_t)bookmark);
}

JNIEXPORT jlong JNICALL FAI_JNI(bookmarkNextSibling)(JNIEnv *env, jclass cls, jlong handle, jlong bookmark) {
    (void)env, (void)cls;
    return (jlong)(intptr_t)FPDFBookmark_GetNextSibling(pdf_of(handle), (FPDF_BOOKMARK)(intptr_t)bookmark);
}

/* Title as UTF-16LE; NULL when empty. */
JNIEXPORT jbyteArray JNICALL FAI_JNI(bookmarkTitle)(JNIEnv *env, jclass cls, jlong bookmark) {
    (void)cls;
    FPDF_BOOKMARK b = (FPDF_BOOKMARK)(intptr_t)bookmark;
    unsigned long n = FPDFBookmark_GetTitle(b, NULL, 0);
    if (n <= 2) return NULL;
    void *buf = malloc(n);
    if (buf == NULL) return NULL;
    FPDFBookmark_GetTitle(b, buf, n);
    jbyteArray out = java_bytes(env, buf, n - 2);
    free(buf);
    return out;
}

JNIEXPORT jint JNICALL FAI_JNI(bookmarkPage)(JNIEnv *env, jclass cls, jlong handle, jlong bookmark) {
    (void)env, (void)cls;
    FPDF_BOOKMARK b = (FPDF_BOOKMARK)(intptr_t)bookmark;
    return target_page(pdf_of(handle), FPDFBookmark_GetDest(pdf_of(handle), b), FPDFBookmark_GetAction(b));
}

JNIEXPORT jbyteArray JNICALL FAI_JNI(bookmarkUri)(JNIEnv *env, jclass cls, jlong handle, jlong bookmark) {
    (void)cls;
    return target_uri(env, pdf_of(handle), FPDFBookmark_GetAction((FPDF_BOOKMARK)(intptr_t)bookmark));
}

/* ---- Pages --------------------------------------------------------------------------------------------------- */

/* Loads page index; 0 when it is missing or cannot be loaded. Closed with closePage before the document. */
JNIEXPORT jlong JNICALL FAI_JNI(loadPage)(JNIEnv *env, jclass cls, jlong handle, jint index) {
    (void)env, (void)cls;
    return (jlong)(intptr_t)FPDF_LoadPage(pdf_of(handle), index);
}

JNIEXPORT void JNICALL FAI_JNI(closePage)(JNIEnv *env, jclass cls, jlong page) {
    (void)env, (void)cls;
    if (page != 0) FPDF_ClosePage(page_of(page));
}

/*
 * Geometry of a loaded page into out[0..6]: its box in PDF space (left, bottom, right, top; the crop box within the
 * media box), its /Rotate in quarter turns clockwise, and its shown width and height in points.
 */
JNIEXPORT void JNICALL FAI_JNI(pageGeometry)(JNIEnv *env, jclass cls, jlong page, jdoubleArray out) {
    (void)cls;
    FPDF_PAGE p = page_of(page);
    FS_RECTF box;
    double g[7] = {0, 0, 0, 0, 0, 0, 0};
    g[5] = FPDF_GetPageWidthF(p);
    g[6] = FPDF_GetPageHeightF(p);
    if (FPDF_GetPageBoundingBox(p, &box)) {
        g[0] = box.left, g[1] = box.bottom, g[2] = box.right, g[3] = box.top;
    } else {
        g[2] = g[5], g[3] = g[6];
    }
    int rotation = FPDFPage_GetRotation(p);
    g[4] = rotation < 0 ? 0 : rotation;
    (*env)->SetDoubleArrayRegion(env, out, 0, 7, g);
}

/*
 * Renders a loaded page laid out as size_x x size_y pixels, of which the width x height window starting at
 * (start_x, start_y) lands in argb (0xAARRGGBB, on white, annotations included). PDFium's BGRA byte order is a
 * 0xAARRGGBB int on little-endian machines (every target), so the buffer goes to Java unchanged. Kotlin checks the
 * limits; the buffer is ours, not pinned Java memory, so the garbage collector is never held up.
 */
JNIEXPORT jint JNICALL FAI_JNI(render)(JNIEnv *env, jclass cls, jlong page, jint start_x, jint start_y, jint size_x,
                                       jint size_y, jint width, jint height, jintArray argb) {
    (void)cls;
    if (width <= 0 || height <= 0 || size_x <= 0 || size_y <= 0 ||
        (*env)->GetArrayLength(env, argb) != (jsize)((int64_t)width * height))
        return FAI_ERR_BITMAP;
    size_t stride = (size_t)width * 4;
    void *pixels = malloc(stride * (size_t)height);
    if (pixels == NULL) return FAI_ERR_OUT_OF_MEMORY;
    FPDF_BITMAP bitmap = FPDFBitmap_CreateEx(width, height, FPDFBitmap_BGRA, pixels, (int)stride);
    if (bitmap == NULL) {
        free(pixels);
        return FAI_ERR_BITMAP;
    }
    FPDFBitmap_FillRect(bitmap, 0, 0, width, height, 0xFFFFFFFF);
    FPDF_RenderPageBitmap(bitmap, page_of(page), -start_x, -start_y, size_x, size_y, 0, FPDF_ANNOT);
    FPDFBitmap_Destroy(bitmap);
    (*env)->SetIntArrayRegion(env, argb, 0, width * height, (const jint *)pixels);
    free(pixels);
    return 0;
}

/*
 * Characters of a loaded page: five doubles each, the Unicode code point and its box in PDF space (left, bottom,
 * right, top; zeros when PDFium has none, as for the line breaks it adds). NULL when the text cannot be read.
 */
JNIEXPORT jdoubleArray JNICALL FAI_JNI(pageChars)(JNIEnv *env, jclass cls, jlong page) {
    (void)cls;
    FPDF_TEXTPAGE text = FPDFText_LoadPage(page_of(page));
    if (text == NULL) return NULL;
    int count = FPDFText_CountChars(text);
    if (count < 0) count = 0;
    jdoubleArray out = NULL;
    double *values = malloc(((size_t)count * 5 + 1) * sizeof(double));
    if (values != NULL) {
        for (int i = 0; i < count; i++) {
            double *v = values + (size_t)i * 5;
            double left = 0, right = 0, bottom = 0, top = 0;
            v[0] = FPDFText_GetUnicode(text, i);
            if (!FPDFText_GetCharBox(text, i, &left, &right, &bottom, &top)) left = right = bottom = top = 0;
            v[1] = left, v[2] = bottom, v[3] = right, v[4] = top;
        }
        out = (*env)->NewDoubleArray(env, count * 5);
        if (out != NULL) (*env)->SetDoubleArrayRegion(env, out, 0, count * 5, values);
        free(values);
    }
    FPDFText_ClosePage(text);
    return out;
}

/* Next link annotation of a loaded page after position pos[0] (0 to start), which it advances; 0 at the end. */
JNIEXPORT jlong JNICALL FAI_JNI(nextLink)(JNIEnv *env, jclass cls, jlong page, jintArray pos) {
    (void)cls;
    int start = 0;
    FPDF_LINK link = NULL;
    (*env)->GetIntArrayRegion(env, pos, 0, 1, &start);
    if (!FPDFLink_Enumerate(page_of(page), &start, &link)) return 0;
    (*env)->SetIntArrayRegion(env, pos, 0, 1, &start);
    return (jlong)(intptr_t)link;
}

/* Rectangle of a link in PDF space into out[0..3]: left, bottom, right, top. */
JNIEXPORT jboolean JNICALL FAI_JNI(linkRect)(JNIEnv *env, jclass cls, jlong link, jdoubleArray out) {
    (void)cls;
    FS_RECTF rect;
    if (!FPDFLink_GetAnnotRect((FPDF_LINK)(intptr_t)link, &rect)) return JNI_FALSE;
    double r[4] = {rect.left, rect.bottom, rect.right, rect.top};
    (*env)->SetDoubleArrayRegion(env, out, 0, 4, r);
    return JNI_TRUE;
}

JNIEXPORT jint JNICALL FAI_JNI(linkPage)(JNIEnv *env, jclass cls, jlong handle, jlong link) {
    (void)env, (void)cls;
    FPDF_LINK l = (FPDF_LINK)(intptr_t)link;
    return target_page(pdf_of(handle), FPDFLink_GetDest(pdf_of(handle), l), FPDFLink_GetAction(l));
}

JNIEXPORT jbyteArray JNICALL FAI_JNI(linkUri)(JNIEnv *env, jclass cls, jlong handle, jlong link) {
    (void)cls;
    return target_uri(env, pdf_of(handle), FPDFLink_GetAction((FPDF_LINK)(intptr_t)link));
}

/* ---- Page editing (P4.9) ------------------------------------------------------------------------------------- */

/* Bytes handed to the Kotlin sink per call while saving. */
#define FAI_WRITE_CHUNK (64 * 1024)

/* FPDF_FILEWRITE that hands every block to the Kotlin sink's boolean write(byte[] buffer, int length). */
typedef struct {
    FPDF_FILEWRITE base; /* first: PDFium hands back a pointer to it */
    JNIEnv *env;
    jobject sink;
    jmethodID write;
    jbyteArray buffer;
    int failed;
} fai_writer;

static int write_block(FPDF_FILEWRITE *self, const void *data, unsigned long size) {
    fai_writer *w = (fai_writer *)self;
    JNIEnv *env = w->env;
    const unsigned char *p = data;
    while (!w->failed && size > 0) {
        jsize n = size > FAI_WRITE_CHUNK ? FAI_WRITE_CHUNK : (jsize)size;
        (*env)->SetByteArrayRegion(env, w->buffer, 0, n, (const jbyte *)p);
        jboolean ok = (*env)->CallBooleanMethod(env, w->sink, w->write, w->buffer, (jint)n);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            ok = JNI_FALSE;
        }
        if (!ok) w->failed = 1;
        p += n;
        size -= (unsigned long)n;
    }
    return !w->failed;
}

/*
 * Imports the output pages of source s at the end of dest, in output order (the positions i with source_of[i] == s).
 * One FPDF_ImportPagesByIndex call per batch, so objects the pages share (fonts, images) are copied once; a page
 * asked for twice goes to a later batch (an index appears at most once per call). at[i] receives the index in dest
 * of output page i. Returns 0 or an error code; idx and taken are scratch arrays of n entries.
 */
static int import_source(FPDF_DOCUMENT dest, FPDF_DOCUMENT src, int s, const jint *source_of, const jint *pages,
                         jsize n, int *at, int *idx, unsigned char *taken) {
    int src_count = FPDF_GetPageCount(src);
    memset(taken, 0, (size_t)n);
    for (;;) {
        int k = 0;
        int base = FPDF_GetPageCount(dest);
        for (jsize i = 0; i < n; i++) {
            if (taken[i] || source_of[i] != s) continue;
            if (pages[i] < 0 || pages[i] >= src_count) return FAI_ERR_ARGUMENT;
            int repeated = 0;
            for (int j = 0; j < k && !repeated; j++) repeated = idx[j] == pages[i];
            if (repeated) continue;
            at[i] = base + k;
            idx[k++] = pages[i];
            taken[i] = 1;
        }
        if (k == 0) return 0;
        if (!FPDF_ImportPagesByIndex(dest, src, idx, (unsigned long)k, base)) return FAI_ERR_IMPORT;
        if (FPDF_GetPageCount(dest) != base + k) return FAI_ERR_IMPORT;
    }
}

/* Puts dest's pages in output order (at[i]: where output page i is now) and turns them by turns[i] quarter turns. */
static int arrange(FPDF_DOCUMENT dest, const int *at, const jint *turns, jsize n) {
    int moved = 0;
    for (jsize i = 0; i < n && !moved; i++) moved = at[i] != (int)i;
    /* Moving every page, in output order, to the front leaves the document in that order. */
    if (moved && !FPDF_MovePages(dest, at, (unsigned long)n, 0)) return FAI_ERR_IMPORT;
    for (jsize i = 0; i < n; i++) {
        if ((turns[i] & 3) == 0) continue;
        FPDF_PAGE page = FPDF_LoadPage(dest, (int)i);
        if (page == NULL) return FAI_ERR_IMPORT;
        int rotation = FPDFPage_GetRotation(page);
        FPDFPage_SetRotation(page, ((rotation < 0 ? 0 : rotation) + turns[i]) & 3);
        FPDF_ClosePage(page);
    }
    return 0;
}

/* Saves dest through sink.write(byte[], int) with FPDF_SaveAsCopy flags (FPDF_INCREMENTAL, FPDF_NO_INCREMENTAL, 0). */
static int save_to(JNIEnv *env, FPDF_DOCUMENT dest, jobject sink, FPDF_DWORD flags) {
    fai_writer w;
    memset(&w, 0, sizeof w);
    w.base.version = 1;
    w.base.WriteBlock = write_block;
    w.env = env;
    w.sink = sink;
    jclass sinkClass = (*env)->GetObjectClass(env, sink);
    w.write = (*env)->GetMethodID(env, sinkClass, "write", "([BI)Z");
    (*env)->DeleteLocalRef(env, sinkClass);
    if (w.write == NULL) {
        (*env)->ExceptionClear(env);
        return FAI_ERR_ARGUMENT;
    }
    w.buffer = (*env)->NewByteArray(env, FAI_WRITE_CHUNK);
    if (w.buffer == NULL) {
        (*env)->ExceptionClear(env);
        return FAI_ERR_OUT_OF_MEMORY;
    }
    int saved = FPDF_SaveAsCopy(dest, &w.base, flags);
    (*env)->DeleteLocalRef(env, w.buffer);
    if (w.failed) return FAI_ERR_WRITE;
    return saved ? 0 : FAI_ERR_SAVE;
}

/*
 * Builds a new document from pages of open documents and saves it through sink (P4.9): output page i is page
 * pages[i] of document sources[source_of[i]], turned turns[i] quarter turns clockwise on top of its own /Rotate.
 * Every operation of the page grid (order, rotation, deletion, extraction, merge, split) ends in one such call, so
 * the open documents themselves never change. Returns 0 or an error code.
 */
JNIEXPORT jint JNICALL FAI_JNI(compose)(JNIEnv *env, jclass cls, jlongArray sources, jintArray source_of,
                                        jintArray pages, jintArray turns, jobject sink) {
    (void)cls;
    jsize sources_n = (*env)->GetArrayLength(env, sources);
    jsize n = (*env)->GetArrayLength(env, pages);
    if (n <= 0 || sources_n <= 0 || (*env)->GetArrayLength(env, source_of) != n ||
        (*env)->GetArrayLength(env, turns) != n)
        return FAI_ERR_ARGUMENT;
    jlong *docs = malloc((size_t)sources_n * sizeof(jlong));
    jint *of = malloc((size_t)n * sizeof(jint));
    jint *pg = malloc((size_t)n * sizeof(jint));
    jint *tn = malloc((size_t)n * sizeof(jint));
    int *at = malloc((size_t)n * sizeof(int));
    int *idx = malloc((size_t)n * sizeof(int));
    unsigned char *taken = malloc((size_t)n);
    FPDF_DOCUMENT dest = NULL;
    int code = 0;
    if (docs == NULL || of == NULL || pg == NULL || tn == NULL || at == NULL || idx == NULL || taken == NULL) {
        code = FAI_ERR_OUT_OF_MEMORY;
    } else {
        (*env)->GetLongArrayRegion(env, sources, 0, sources_n, docs);
        (*env)->GetIntArrayRegion(env, source_of, 0, n, of);
        (*env)->GetIntArrayRegion(env, pages, 0, n, pg);
        (*env)->GetIntArrayRegion(env, turns, 0, n, tn);
        for (jsize i = 0; i < n && code == 0; i++) {
            if (of[i] < 0 || of[i] >= sources_n) code = FAI_ERR_ARGUMENT;
        }
        for (jsize s = 0; s < sources_n && code == 0; s++) {
            if (docs[s] == 0) code = FAI_ERR_ARGUMENT;
        }
    }
    if (code == 0 && (dest = FPDF_CreateNewDocument()) == NULL) code = FAI_ERR_OUT_OF_MEMORY;
    for (jsize s = 0; s < sources_n && code == 0; s++) {
        code = import_source(dest, pdf_of(docs[s]), (int)s, of, pg, n, at, idx, taken);
    }
    if (code == 0) code = arrange(dest, at, tn, n);
    if (code == 0) {
        FPDF_CopyViewerPreferences(dest, pdf_of(docs[0]));
        code = save_to(env, dest, sink, FPDF_NO_INCREMENTAL);
    }
    if (dest != NULL) FPDF_CloseDocument(dest);
    free(docs);
    free(of);
    free(pg);
    free(tn);
    free(at);
    free(idx);
    free(taken);
    return code;
}

/* ---- Saving (P4.6, P4.7) ------------------------------------------------------------------------------------- */

/*
 * Saves an open document with its changes (filled form fields, annotations) through sink: an incremental update
 * appended to the original bytes, or the whole file written anew (flags 0). Returns 0 or an error code.
 */
JNIEXPORT jint JNICALL FAI_JNI(saveDocument)(JNIEnv *env, jclass cls, jlong handle, jboolean incremental,
                                             jobject sink) {
    (void)cls;
    return save_to(env, pdf_of(handle), sink, incremental ? FPDF_INCREMENTAL : 0);
}

/* ---- Form filling (P4.7) ------------------------------------------------------------------------------------- */

/* PDFium refused a form change. */
#define FAI_ERR_FORM 110

/*
 * Form fill environment of one document, made once when it opens with an AcroForm. JavaScript never runs: no
 * IPDF_JSPLATFORM is given and the PDFium build has no V8, and the bridge never calls FORM_DoDocumentJSAction or
 * the page and document actions. No callback is set (PDFium checks each before calling); the info record stays
 * alive as long as the environment.
 */
typedef struct {
    FPDF_FORMFILLINFO info;
    FPDF_FORMHANDLE form;
} fai_form;

static FPDF_FORMHANDLE form_of(jlong handle) { return ((fai_form *)(intptr_t)handle)->form; }

/* The environment of a document (a form handle), 0 when PDFium refuses it. Exit it before closing the document. */
JNIEXPORT jlong JNICALL FAI_JNI(formInit)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env, (void)cls;
    fai_form *f = calloc(1, sizeof(fai_form));
    if (f == NULL) return 0;
    f->info.version = 1;
    f->form = FPDFDOC_InitFormFillEnvironment(pdf_of(handle), &f->info);
    if (f->form == NULL) {
        free(f);
        return 0;
    }
    return (jlong)(intptr_t)f;
}

JNIEXPORT void JNICALL FAI_JNI(formExit)(JNIEnv *env, jclass cls, jlong form) {
    (void)env, (void)cls;
    fai_form *f = (fai_form *)(intptr_t)form;
    if (f == NULL) return;
    FPDFDOC_ExitFormFillEnvironment(f->form);
    free(f);
}

/* Every page is announced after loading and before closing, so the form layer keeps a view of it meanwhile. */
JNIEXPORT void JNICALL FAI_JNI(formPageLoaded)(JNIEnv *env, jclass cls, jlong form, jlong page) {
    (void)env, (void)cls;
    FORM_OnAfterLoadPage(page_of(page), form_of(form));
}

JNIEXPORT void JNICALL FAI_JNI(formPageClosing)(JNIEnv *env, jclass cls, jlong form, jlong page) {
    (void)env, (void)cls;
    FORM_OnBeforeClosePage(page_of(page), form_of(form));
}

/* Ends any edit in progress, so its value is in the document (before saving). */
JNIEXPORT void JNICALL FAI_JNI(formCommit)(JNIEnv *env, jclass cls, jlong form) {
    (void)env, (void)cls;
    FORM_ForceToKillFocus(form_of(form));
}

/* render() with the form layer drawn on top (FPDF_FFLDraw): the fields as the form layer shows them. */
JNIEXPORT jint JNICALL FAI_JNI(renderForm)(JNIEnv *env, jclass cls, jlong form, jlong page, jint start_x,
                                           jint start_y, jint size_x, jint size_y, jint width, jint height,
                                           jintArray argb) {
    (void)cls;
    if (width <= 0 || height <= 0 || size_x <= 0 || size_y <= 0 ||
        (*env)->GetArrayLength(env, argb) != (jsize)((int64_t)width * height))
        return FAI_ERR_BITMAP;
    size_t stride = (size_t)width * 4;
    void *pixels = malloc(stride * (size_t)height);
    if (pixels == NULL) return FAI_ERR_OUT_OF_MEMORY;
    FPDF_BITMAP bitmap = FPDFBitmap_CreateEx(width, height, FPDFBitmap_BGRA, pixels, (int)stride);
    if (bitmap == NULL) {
        free(pixels);
        return FAI_ERR_BITMAP;
    }
    FPDFBitmap_FillRect(bitmap, 0, 0, width, height, 0xFFFFFFFF);
    FPDF_RenderPageBitmap(bitmap, page_of(page), -start_x, -start_y, size_x, size_y, 0, FPDF_ANNOT);
    FPDF_FFLDraw(form_of(form), bitmap, page_of(page), -start_x, -start_y, size_x, size_y, 0, FPDF_ANNOT);
    FPDFBitmap_Destroy(bitmap);
    (*env)->SetIntArrayRegion(env, argb, 0, width * height, (const jint *)pixels);
    free(pixels);
    return 0;
}

JNIEXPORT jint JNICALL FAI_JNI(annotCount)(JNIEnv *env, jclass cls, jlong page) {
    (void)env, (void)cls;
    return FPDFPage_GetAnnotCount(page_of(page));
}

/* Annotation index of a page when it is a widget, else NULL. Closed with FPDFPage_CloseAnnot. */
static FPDF_ANNOTATION widget_at(jlong page, jint index) {
    FPDF_ANNOTATION annot = FPDFPage_GetAnnot(page_of(page), index);
    if (annot != NULL && FPDFAnnot_GetSubtype(annot) != FPDF_ANNOT_WIDGET) {
        FPDFPage_CloseAnnot(annot);
        return NULL;
    }
    return annot;
}

/* Field events whose JavaScript the form holds but never runs: keystroke, format, validate, calculate. */
static const int FAI_FIELD_EVENTS[] = {FPDF_ANNOT_AACTION_KEY_STROKE, FPDF_ANNOT_AACTION_FORMAT,
                                       FPDF_ANNOT_AACTION_VALIDATE, FPDF_ANNOT_AACTION_CALCULATE};

/*
 * Widget index of a page into out[0..10]: field type (FPDF_FORMFIELD_*), field flags (/Ff), rectangle in PDF space
 * (left, bottom, right, top), checked, /MaxLen (0: none), option count, annotation flags (/F), number of field
 * events with JavaScript. False when the annotation is not a widget.
 */
JNIEXPORT jboolean JNICALL FAI_JNI(formField)(JNIEnv *env, jclass cls, jlong form, jlong page, jint index,
                                              jdoubleArray out) {
    (void)cls;
    FPDF_ANNOTATION annot = widget_at(page, index);
    if (annot == NULL) return JNI_FALSE;
    FPDF_FORMHANDLE h = form_of(form);
    double v[11] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    FS_RECTF rect;
    float max_len = 0;
    v[0] = FPDFAnnot_GetFormFieldType(h, annot);
    v[1] = FPDFAnnot_GetFormFieldFlags(h, annot);
    if (FPDFAnnot_GetRect(annot, &rect)) v[2] = rect.left, v[3] = rect.bottom, v[4] = rect.right, v[5] = rect.top;
    v[6] = FPDFAnnot_IsChecked(h, annot) ? 1 : 0;
    if (FPDFAnnot_GetNumberValue(annot, "MaxLen", &max_len)) v[7] = max_len;
    v[8] = FPDFAnnot_GetOptionCount(h, annot);
    v[9] = FPDFAnnot_GetFlags(annot);
    for (size_t e = 0; e < sizeof FAI_FIELD_EVENTS / sizeof FAI_FIELD_EVENTS[0]; e++) {
        if (FPDFAnnot_GetFormAdditionalActionJavaScript(h, annot, FAI_FIELD_EVENTS[e], NULL, 0) > 2) v[10] += 1;
    }
    FPDFPage_CloseAnnot(annot);
    (*env)->SetDoubleArrayRegion(env, out, 0, 11, v);
    return JNI_TRUE;
}

/* One text of a widget: what 0 its field name, 1 value, 2 export value, 3 label of option; n bytes into buf. */
static unsigned long field_text(FPDF_FORMHANDLE h, FPDF_ANNOTATION annot, jint what, jint option, FPDF_WCHAR *buf,
                                unsigned long n) {
    switch (what) {
    case 0:
        return FPDFAnnot_GetFormFieldName(h, annot, buf, n);
    case 1:
        return FPDFAnnot_GetFormFieldValue(h, annot, buf, n);
    case 2:
        return FPDFAnnot_GetFormFieldExportValue(h, annot, buf, n);
    case 3:
        return FPDFAnnot_GetOptionLabel(h, annot, option, buf, n);
    default:
        return 0;
    }
}

/* A text of a widget (field_text) as UTF-16LE; NULL when empty or not a widget. */
JNIEXPORT jbyteArray JNICALL FAI_JNI(formFieldText)(JNIEnv *env, jclass cls, jlong form, jlong page, jint index,
                                                    jint what, jint option) {
    (void)cls;
    FPDF_ANNOTATION annot = widget_at(page, index);
    if (annot == NULL) return NULL;
    FPDF_FORMHANDLE h = form_of(form);
    jbyteArray out = NULL;
    unsigned long n = field_text(h, annot, what, option, NULL, 0);
    if (n > 2) {
        FPDF_WCHAR *buf = malloc(n);
        if (buf != NULL) {
            if (field_text(h, annot, what, option, buf, n) == n) out = java_bytes(env, buf, n - 2);
            free(buf);
        }
    }
    FPDFPage_CloseAnnot(annot);
    return out;
}

JNIEXPORT jboolean JNICALL FAI_JNI(formOptionSelected)(JNIEnv *env, jclass cls, jlong form, jlong page, jint index,
                                                       jint option) {
    (void)env, (void)cls;
    FPDF_ANNOTATION annot = widget_at(page, index);
    if (annot == NULL) return JNI_FALSE;
    jboolean selected = FPDFAnnot_IsOptionSelected(form_of(form), annot, option) ? JNI_TRUE : JNI_FALSE;
    FPDFPage_CloseAnnot(annot);
    return selected;
}

/* Number of document-level JavaScript actions (never run); 0 when none or unreadable. */
JNIEXPORT jint JNICALL FAI_JNI(documentScripts)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env, (void)cls;
    int n = FPDFDoc_GetJavaScriptActionCount(pdf_of(handle));
    return n < 0 ? 0 : n;
}

/*
 * Replaces the text of a text field (or editable combo box) with text (UTF-16LE): the form layer edits it like
 * typing (it keeps /MaxLen), then the focus ends, which writes the value and a new appearance. 0 or an error code.
 */
JNIEXPORT jint JNICALL FAI_JNI(formSetText)(JNIEnv *env, jclass cls, jlong form, jlong page, jint index,
                                            jbyteArray text) {
    (void)cls;
    FPDF_ANNOTATION annot = widget_at(page, index);
    if (annot == NULL) return FAI_ERR_ARGUMENT;
    FPDF_FORMHANDLE h = form_of(form);
    jsize n = (*env)->GetArrayLength(env, text);
    FPDF_WCHAR *wide = malloc((size_t)n + sizeof(FPDF_WCHAR));
    int code = 0;
    if (wide == NULL) {
        code = FAI_ERR_OUT_OF_MEMORY;
    } else {
        (*env)->GetByteArrayRegion(env, text, 0, n, (jbyte *)wide);
        wide[n / 2] = 0;
        if (!FORM_SetFocusedAnnot(h, annot)) {
            code = FAI_ERR_FORM;
        } else {
            FORM_SelectAllText(h, page_of(page));
            FORM_ReplaceSelection(h, page_of(page), wide);
            if (!FORM_ForceToKillFocus(h)) code = FAI_ERR_FORM;
        }
        free(wide);
    }
    FPDFPage_CloseAnnot(annot);
    return code;
}

/* Clicks the middle of a check box or radio button (as a pointer would): toggles or chooses it. 0 or a code. */
JNIEXPORT jint JNICALL FAI_JNI(formClick)(JNIEnv *env, jclass cls, jlong form, jlong page, jint index) {
    (void)env, (void)cls;
    FPDF_ANNOTATION annot = widget_at(page, index);
    if (annot == NULL) return FAI_ERR_ARGUMENT;
    FPDF_FORMHANDLE h = form_of(form);
    FS_RECTF rect;
    int code = 0;
    if (!FPDFAnnot_GetRect(annot, &rect)) {
        code = FAI_ERR_ARGUMENT;
    } else {
        double x = (rect.left + rect.right) / 2;
        double y = (rect.top + rect.bottom) / 2;
        FORM_OnMouseMove(h, page_of(page), 0, x, y);
        if (!FORM_OnLButtonDown(h, page_of(page), 0, x, y)) code = FAI_ERR_FORM;
        FORM_OnLButtonUp(h, page_of(page), 0, x, y);
        FORM_ForceToKillFocus(h);
    }
    FPDFPage_CloseAnnot(annot);
    return code;
}

/* Selects or clears option of a combo box or list box, then ends the focus (writes value and appearance). */
JNIEXPORT jint JNICALL FAI_JNI(formSelectOption)(JNIEnv *env, jclass cls, jlong form, jlong page, jint index,
                                                 jint option, jboolean selected) {
    (void)env, (void)cls;
    FPDF_ANNOTATION annot = widget_at(page, index);
    if (annot == NULL) return FAI_ERR_ARGUMENT;
    FPDF_FORMHANDLE h = form_of(form);
    int code = 0;
    if (!FORM_SetFocusedAnnot(h, annot) || !FORM_SetIndexSelected(h, page_of(page), option, selected)) {
        code = FAI_ERR_FORM;
    }
    if (!FORM_ForceToKillFocus(h) && code == 0) code = FAI_ERR_FORM;
    FPDFPage_CloseAnnot(annot);
    return code;
}

/* ---- Annotations (P4.6) -------------------------------------------------------------------------------------- */

/*
 * Annotations are addressed by their index in the page's /Annots array, valid until the annotations of that page
 * change (Kotlin reads the list again after every change; annotCount is in the form section above). Coordinates are
 * in PDF space; Kotlin maps them to the shown page. Form fields (widgets) belong to form filling (P4.7) and are never
 * changed here.
 */

/* NUL-terminated UTF-16LE copy of a Java byte array (FPDF_WIDESTRING); NULL for a null array or no memory. */
static unsigned short *wide_string(JNIEnv *env, jbyteArray bytes) {
    if (bytes == NULL) return NULL;
    jsize n = (*env)->GetArrayLength(env, bytes);
    unsigned short *s = calloc((size_t)n / 2 + 1, sizeof(unsigned short));
    if (s == NULL) return NULL;
    (*env)->GetByteArrayRegion(env, bytes, 0, (n / 2) * 2, (jbyte *)s);
    return s;
}

/*
 * Renders the page into one pixel with annotations: PDFium then writes the appearance stream of every annotation that
 * has none (new or recoloured ones), so a saved file shows them in any reader.
 */
static void refresh_appearances(FPDF_PAGE page) {
    FPDF_BITMAP bitmap = FPDFBitmap_Create(1, 1, 0);
    if (bitmap == NULL) return;
    FPDF_RenderPageBitmap(bitmap, page, 0, 0, 1, 1, 0, FPDF_ANNOT);
    FPDFBitmap_Destroy(bitmap);
}

/* 0xAARRGGBB of an annotation's colour; -1 when it has none. */
static double annot_color(FPDF_ANNOTATION annot) {
    unsigned int r = 0, g = 0, b = 0, a = 0;
    if (!FPDFAnnot_GetColor(annot, FPDFANNOT_COLORTYPE_Color, &r, &g, &b, &a)) return -1;
    return (double)(((uint32_t)(a & 0xFF) << 24) | ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF));
}

static int set_color(FPDF_ANNOTATION annot, jint argb) {
    uint32_t c = (uint32_t)argb;
    return FPDFAnnot_SetColor(annot, FPDFANNOT_COLORTYPE_Color, (c >> 16) & 0xFF, (c >> 8) & 0xFF, c & 0xFF,
                              (c >> 24) & 0xFF);
}


/*
 * One annotation into out[0..8]: rect (left, bottom, right, top), colour (0xAARRGGBB or -1), border width (-1 when
 * the annotation has no /Border), quad count, ink stroke count, flags. Returns the FPDF_ANNOT_* subtype, -1 when the
 * index holds no annotation.
 */
JNIEXPORT jint JNICALL FAI_JNI(annotRead)(JNIEnv *env, jclass cls, jlong page, jint index, jdoubleArray out) {
    (void)cls;
    FPDF_ANNOTATION annot = FPDFPage_GetAnnot(page_of(page), index);
    if (annot == NULL) return -1;
    double v[9] = {0, 0, 0, 0, -1, -1, 0, 0, 0};
    FS_RECTF rect;
    if (FPDFAnnot_GetRect(annot, &rect)) v[0] = rect.left, v[1] = rect.bottom, v[2] = rect.right, v[3] = rect.top;
    int subtype = FPDFAnnot_GetSubtype(annot);
    if (subtype != FPDF_ANNOT_WIDGET && subtype != FPDF_ANNOT_LINK) {
        float h = 0, vr = 0, w = 0;
        v[4] = annot_color(annot);
        if (FPDFAnnot_HasKey(annot, "Border") && FPDFAnnot_GetBorder(annot, &h, &vr, &w)) v[5] = w;
        v[6] = (double)FPDFAnnot_CountAttachmentPoints(annot);
        v[7] = subtype == FPDF_ANNOT_INK ? (double)FPDFAnnot_GetInkListCount(annot) : 0;
    }
    v[8] = FPDFAnnot_GetFlags(annot);
    FPDFPage_CloseAnnot(annot);
    (*env)->SetDoubleArrayRegion(env, out, 0, 9, v);
    return subtype;
}

/* Quad points of a markup annotation, eight doubles per quad (x1 y1 x2 y2 x3 y3 x4 y4); NULL on failure. */
JNIEXPORT jdoubleArray JNICALL FAI_JNI(annotQuads)(JNIEnv *env, jclass cls, jlong page, jint index) {
    (void)cls;
    FPDF_ANNOTATION annot = FPDFPage_GetAnnot(page_of(page), index);
    if (annot == NULL) return NULL;
    size_t n = FPDFAnnot_CountAttachmentPoints(annot);
    jdoubleArray out = NULL;
    double *v = malloc((n * 8 + 1) * sizeof(double));
    if (v != NULL) {
        size_t k = 0;
        for (size_t i = 0; i < n; i++) {
            FS_QUADPOINTSF q;
            if (!FPDFAnnot_GetAttachmentPoints(annot, i, &q)) continue;
            double quad[8] = {q.x1, q.y1, q.x2, q.y2, q.x3, q.y3, q.x4, q.y4};
            memcpy(v + k * 8, quad, sizeof quad);
            k++;
        }
        out = (*env)->NewDoubleArray(env, (jsize)(k * 8));
        if (out != NULL) (*env)->SetDoubleArrayRegion(env, out, 0, (jsize)(k * 8), v);
        free(v);
    }
    FPDFPage_CloseAnnot(annot);
    return out;
}

/* Ink strokes: for each stroke its point count, then x and y of every point. NULL on failure. */
JNIEXPORT jdoubleArray JNICALL FAI_JNI(annotInk)(JNIEnv *env, jclass cls, jlong page, jint index) {
    (void)cls;
    FPDF_ANNOTATION annot = FPDFPage_GetAnnot(page_of(page), index);
    if (annot == NULL) return NULL;
    unsigned long strokes = FPDFAnnot_GetInkListCount(annot);
    size_t total = 0;
    for (unsigned long s = 0; s < strokes; s++) total += 1 + 2 * (size_t)FPDFAnnot_GetInkListPath(annot, s, NULL, 0);
    jdoubleArray out = NULL;
    double *v = malloc((total + 1) * sizeof(double));
    FS_POINTF *points = NULL;
    if (v != NULL) {
        size_t k = 0;
        for (unsigned long s = 0; s < strokes; s++) {
            unsigned long n = FPDFAnnot_GetInkListPath(annot, s, NULL, 0);
            FS_POINTF *grown = realloc(points, (n + 1) * sizeof(FS_POINTF));
            if (grown == NULL) break;
            points = grown;
            n = FPDFAnnot_GetInkListPath(annot, s, points, n);
            if (k + 1 + 2 * (size_t)n > total) break;
            v[k++] = (double)n;
            for (unsigned long i = 0; i < n; i++) v[k++] = points[i].x, v[k++] = points[i].y;
        }
        out = (*env)->NewDoubleArray(env, (jsize)k);
        if (out != NULL) (*env)->SetDoubleArrayRegion(env, out, 0, (jsize)k, v);
    }
    free(points);
    free(v);
    FPDFPage_CloseAnnot(annot);
    return out;
}

/* A text entry (key in UTF-8, such as "Contents" or "T"; a name such as "Subtype" too) as UTF-16LE; NULL if empty. */
JNIEXPORT jbyteArray JNICALL FAI_JNI(annotText)(JNIEnv *env, jclass cls, jlong page, jint index, jbyteArray key) {
    (void)cls;
    char *k = c_string(env, key);
    FPDF_ANNOTATION annot = k == NULL ? NULL : FPDFPage_GetAnnot(page_of(page), index);
    jbyteArray out = NULL;
    if (annot != NULL) {
        unsigned long n = FPDFAnnot_GetStringValue(annot, k, NULL, 0);
        if (n > 2) {
            void *buf = malloc(n);
            if (buf != NULL) {
                FPDFAnnot_GetStringValue(annot, k, buf, n);
                out = java_bytes(env, buf, n - 2);
                free(buf);
            }
        }
        FPDFPage_CloseAnnot(annot);
    }
    free(k);
    return out;
}

/* Copies the strokes of an ink request (lengths[i] points each, x and y in xy) into the annotation. */
static int add_strokes(JNIEnv *env, FPDF_ANNOTATION annot, jdoubleArray ink_points, jintArray ink_lengths) {
    jsize strokes = (*env)->GetArrayLength(env, ink_lengths);
    jsize values = (*env)->GetArrayLength(env, ink_points);
    jint *lengths = malloc(((size_t)strokes + 1) * sizeof(jint));
    double *xy = malloc(((size_t)values + 1) * sizeof(double));
    FS_POINTF *points = malloc(((size_t)values / 2 + 1) * sizeof(FS_POINTF));
    int ok = lengths != NULL && xy != NULL && points != NULL;
    if (ok) {
        (*env)->GetIntArrayRegion(env, ink_lengths, 0, strokes, lengths);
        (*env)->GetDoubleArrayRegion(env, ink_points, 0, values, xy);
    }
    jsize at = 0;
    for (jsize s = 0; s < strokes && ok; s++) {
        jint n = lengths[s];
        ok = n > 0 && at + 2 * n <= values;
        for (jint i = 0; i < n && ok; i++) points[i].x = (float)xy[at + 2 * i], points[i].y = (float)xy[at + 2 * i + 1];
        if (ok) ok = FPDFAnnot_AddInkStroke(annot, points, (size_t)n) >= 0;
        at += 2 * n;
    }
    free(lengths);
    free(xy);
    free(points);
    return ok;
}

/*
 * Creates an annotation of FPDF_ANNOT_* subtype at the end of the page's /Annots: rect (left, bottom, right, top),
 * colour argb, border width (ink thickness; <= 0 leaves none), quads (eight doubles each; markup) or ink strokes
 * (ink_lengths[i] points each, x and y in ink_points). It prints (flag 4). Returns its index, or -1 with nothing
 * left behind.
 */
JNIEXPORT jint JNICALL FAI_JNI(annotCreate)(JNIEnv *env, jclass cls, jlong page, jint subtype, jdoubleArray rect,
                                            jint argb, jdouble width, jdoubleArray quads, jdoubleArray ink_points,
                                            jintArray ink_lengths) {
    (void)cls;
    FPDF_PAGE p = page_of(page);
    if ((*env)->GetArrayLength(env, rect) != 4) return -1;
    double r[4];
    (*env)->GetDoubleArrayRegion(env, rect, 0, 4, r);
    FPDF_ANNOTATION annot = FPDFPage_CreateAnnot(p, subtype);
    if (annot == NULL) return -1;
    FS_RECTF box = {(float)r[0], (float)r[3], (float)r[2], (float)r[1]};
    /* argb 0: no /C (free text keeps its text colour in /DA, and /C would paint a background). */
    int ok = FPDFAnnot_SetRect(annot, &box) && (argb == 0 || set_color(annot, argb)) &&
             FPDFAnnot_SetFlags(annot, FPDF_ANNOT_FLAG_PRINT);
    if (ok && width > 0) ok = FPDFAnnot_SetBorder(annot, 0, 0, (float)width);
    if (ok && quads != NULL) {
        jsize n = (*env)->GetArrayLength(env, quads) / 8;
        for (jsize i = 0; i < n && ok; i++) {
            double q[8];
            (*env)->GetDoubleArrayRegion(env, quads, i * 8, 8, q);
            FS_QUADPOINTSF quad = {(float)q[0], (float)q[1], (float)q[2], (float)q[3],
                                   (float)q[4], (float)q[5], (float)q[6], (float)q[7]};
            ok = FPDFAnnot_AppendAttachmentPoints(annot, &quad);
        }
    }
    if (ok && ink_points != NULL && ink_lengths != NULL) ok = add_strokes(env, annot, ink_points, ink_lengths);
    int index = ok ? FPDFPage_GetAnnotIndex(p, annot) : -1;
    FPDFPage_CloseAnnot(annot);
    if (index < 0) {
        int last = FPDFPage_GetAnnotCount(p) - 1;
        if (last >= 0) FPDFPage_RemoveAnnot(p, last);
        return -1;
    }
    return index;
}

/* Sets a text entry (key UTF-8, value UTF-16LE) such as "Contents", "T" or "DA". */
JNIEXPORT jboolean JNICALL FAI_JNI(annotSetText)(JNIEnv *env, jclass cls, jlong page, jint index, jbyteArray key,
                                                 jbyteArray value) {
    (void)cls;
    char *k = c_string(env, key);
    unsigned short *v = wide_string(env, value);
    FPDF_ANNOTATION annot = k == NULL || v == NULL ? NULL : FPDFPage_GetAnnot(page_of(page), index);
    jboolean ok = JNI_FALSE;
    if (annot != NULL) {
        ok = FPDFAnnot_SetStringValue(annot, k, v) ? JNI_TRUE : JNI_FALSE;
        FPDFPage_CloseAnnot(annot);
    }
    free(k);
    free(v);
    return ok;
}

/*
 * Sets the normal appearance stream (UTF-16LE of a 7-bit content stream; its /BBox is the annotation's rect), or
 * with a null stream removes the appearance so PDFium draws a new one from the annotation's entries.
 */
JNIEXPORT jboolean JNICALL FAI_JNI(annotSetAppearance)(JNIEnv *env, jclass cls, jlong page, jint index,
                                                       jbyteArray stream) {
    (void)cls;
    unsigned short *v = wide_string(env, stream);
    FPDF_ANNOTATION annot = stream != NULL && v == NULL ? NULL : FPDFPage_GetAnnot(page_of(page), index);
    jboolean ok = JNI_FALSE;
    if (annot != NULL) {
        ok = FPDFAnnot_SetAP(annot, FPDF_ANNOT_APPEARANCEMODE_NORMAL, v) ? JNI_TRUE : JNI_FALSE;
        FPDFPage_CloseAnnot(annot);
    }
    free(v);
    return ok;
}

/* New colour; with regenerate the appearance goes too, so PDFium draws it again in that colour. */
JNIEXPORT jboolean JNICALL FAI_JNI(annotSetColor)(JNIEnv *env, jclass cls, jlong page, jint index, jint argb,
                                                  jboolean regenerate) {
    (void)env, (void)cls;
    FPDF_ANNOTATION annot = FPDFPage_GetAnnot(page_of(page), index);
    if (annot == NULL) return JNI_FALSE;
    if (regenerate) FPDFAnnot_SetAP(annot, FPDF_ANNOT_APPEARANCEMODE_NORMAL, NULL);
    jboolean ok = set_color(annot, argb) ? JNI_TRUE : JNI_FALSE;
    FPDFPage_CloseAnnot(annot);
    return ok;
}

/* Rewrites the ink strokes of an annotation moved by (x, y): removing the ink list is the only way to change one. */
static int move_strokes(FPDF_ANNOTATION annot, float x, float y) {
    unsigned long strokes = FPDFAnnot_GetInkListCount(annot);
    if (strokes == 0) return 1;
    FS_POINTF **paths = calloc(strokes, sizeof(FS_POINTF *));
    unsigned long *counts = calloc(strokes, sizeof(unsigned long));
    int ok = paths != NULL && counts != NULL;
    for (unsigned long s = 0; s < strokes && ok; s++) {
        counts[s] = FPDFAnnot_GetInkListPath(annot, s, NULL, 0);
        paths[s] = malloc((counts[s] + 1) * sizeof(FS_POINTF));
        ok = paths[s] != NULL;
        if (ok) FPDFAnnot_GetInkListPath(annot, s, paths[s], counts[s]);
    }
    if (ok) ok = FPDFAnnot_RemoveInkList(annot);
    for (unsigned long s = 0; s < strokes && ok; s++) {
        for (unsigned long i = 0; i < counts[s]; i++) paths[s][i].x += x, paths[s][i].y += y;
        ok = counts[s] == 0 || FPDFAnnot_AddInkStroke(annot, paths[s], counts[s]) >= 0;
    }
    for (unsigned long s = 0; paths != NULL && s < strokes; s++) free(paths[s]);
    free(paths);
    free(counts);
    return ok;
}

/* Moves an annotation by (dx, dy) in PDF space: its rect, quad points and ink strokes; the appearance follows the
 * rect. */
JNIEXPORT jboolean JNICALL FAI_JNI(annotMove)(JNIEnv *env, jclass cls, jlong page, jint index, jdouble dx,
                                              jdouble dy) {
    (void)env, (void)cls;
    FPDF_ANNOTATION annot = FPDFPage_GetAnnot(page_of(page), index);
    if (annot == NULL) return JNI_FALSE;
    float x = (float)dx, y = (float)dy;
    FS_RECTF rect;
    int ok = FPDFAnnot_GetRect(annot, &rect);
    if (ok) {
        rect.left += x, rect.right += x, rect.top += y, rect.bottom += y;
        ok = FPDFAnnot_SetRect(annot, &rect);
    }
    size_t quads = FPDFAnnot_CountAttachmentPoints(annot);
    for (size_t i = 0; i < quads && ok; i++) {
        FS_QUADPOINTSF q;
        ok = FPDFAnnot_GetAttachmentPoints(annot, i, &q);
        if (!ok) break;
        q.x1 += x, q.x2 += x, q.x3 += x, q.x4 += x;
        q.y1 += y, q.y2 += y, q.y3 += y, q.y4 += y;
        ok = FPDFAnnot_SetAttachmentPoints(annot, i, &q);
    }
    if (ok && FPDFAnnot_GetSubtype(annot) == FPDF_ANNOT_INK) ok = move_strokes(annot, x, y);
    FPDFPage_CloseAnnot(annot);
    return ok ? JNI_TRUE : JNI_FALSE;
}

/* Removes an annotation and the popup it owns (a note's); widgets are refused. */
JNIEXPORT jboolean JNICALL FAI_JNI(annotRemove)(JNIEnv *env, jclass cls, jlong page, jint index) {
    (void)env, (void)cls;
    FPDF_PAGE p = page_of(page);
    FPDF_ANNOTATION annot = FPDFPage_GetAnnot(p, index);
    if (annot == NULL) return JNI_FALSE;
    if (FPDFAnnot_GetSubtype(annot) == FPDF_ANNOT_WIDGET) {
        FPDFPage_CloseAnnot(annot);
        return JNI_FALSE;
    }
    int popup_index = -1;
    FPDF_ANNOTATION popup = FPDFAnnot_GetLinkedAnnot(annot, "Popup");
    if (popup != NULL) {
        popup_index = FPDFPage_GetAnnotIndex(p, popup);
        FPDFPage_CloseAnnot(popup);
    }
    FPDFPage_CloseAnnot(annot);
    /* The later index first, so the earlier one still names its annotation. */
    if (popup_index > index) FPDFPage_RemoveAnnot(p, popup_index);
    jboolean ok = FPDFPage_RemoveAnnot(p, index) ? JNI_TRUE : JNI_FALSE;
    if (ok && popup_index >= 0 && popup_index < index) FPDFPage_RemoveAnnot(p, popup_index);
    return ok;
}

/* New rect (left, bottom, right, top in PDF space), for free text that grew or shrank with its text. */
JNIEXPORT jboolean JNICALL FAI_JNI(annotSetRect)(JNIEnv *env, jclass cls, jlong page, jint index, jdoubleArray rect) {
    (void)cls;
    if ((*env)->GetArrayLength(env, rect) != 4) return JNI_FALSE;
    double r[4];
    (*env)->GetDoubleArrayRegion(env, rect, 0, 4, r);
    FPDF_ANNOTATION annot = FPDFPage_GetAnnot(page_of(page), index);
    if (annot == NULL) return JNI_FALSE;
    FS_RECTF box = {(float)r[0], (float)r[3], (float)r[2], (float)r[1]};
    jboolean ok = FPDFAnnot_SetRect(annot, &box) ? JNI_TRUE : JNI_FALSE;
    FPDFPage_CloseAnnot(annot);
    return ok;
}

/* Draws the appearance streams of a page's new or changed annotations (see refresh_appearances). */
JNIEXPORT void JNICALL FAI_JNI(annotRefresh)(JNIEnv *env, jclass cls, jlong page) {
    (void)env, (void)cls;
    refresh_appearances(page_of(page));
}
