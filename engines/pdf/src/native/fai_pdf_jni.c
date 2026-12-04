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

#include "fpdf_doc.h"
#include "fpdf_edit.h"
#include "fpdf_formfill.h"
#include "fpdf_ppo.h"
#include "fpdf_save.h"
#include "fpdf_signature.h"
#include "fpdf_text.h"
#include "fpdfview.h"

/* Must equal PdfiumNative.ABI; raised whenever a signature below changes. */
#define FAI_BRIDGE_ABI 4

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

/* Saves dest as a whole new file (no incremental update) through sink.write(byte[], int). */
static int save_to(JNIEnv *env, FPDF_DOCUMENT dest, jobject sink) {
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
    int saved = FPDF_SaveAsCopy(dest, &w.base, FPDF_NO_INCREMENTAL);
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
        code = save_to(env, dest, sink);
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
