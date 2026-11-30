/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * The one engine thread of the process (PHASE4_PLAN Decisions, engine isolation): PDFium is not thread-safe, so
 * every PDFium call of every engine and document runs here. A daemon thread with a large stack, because deeply
 * nested hostile files recurse in PDFium's parser.
 */
internal object PdfiumEngineThread {
    private const val STACK_BYTES = 16L * 1024 * 1024

    val dispatcher: ExecutorCoroutineDispatcher by lazy {
        Executors
            .newSingleThreadExecutor { task ->
                Thread(null, task, "fai-pdf-engine", STACK_BYTES).apply { isDaemon = true }
            }.asCoroutineDispatcher()
    }

    suspend fun <T> run(block: () -> T): T = withContext(dispatcher) { block() }
}

/**
 * Library state of the process, touched only on [PdfiumEngineThread]: FPDF_InitLibrary when the first engine needs
 * it, FPDF_DestroyLibrary when the last one closes.
 */
private object PdfiumLibrary {
    private var users = 0

    /** Loads the native libraries with [load] (null on success, else the reason) and takes a hold on PDFium. */
    fun acquire(load: () -> String?): PdfError? {
        val reason = load() ?: bridgeMismatch()
        if (reason != null) return PdfError.NotAvailable(reason)
        if (users == 0) PdfiumNative.initLibrary()
        users++
        return null
    }

    /** Null when the loaded bridge is the one this code was written for. */
    private fun bridgeMismatch(): String? =
        try {
            val abi = PdfiumNative.abiVersion()
            if (abi == PdfiumNative.ABI) null else "PDF bridge ABI $abi, expected ${PdfiumNative.ABI}"
        } catch (e: UnsatisfiedLinkError) {
            "PDF bridge not linked: ${e.message}"
        }

    fun release() {
        users--
        if (users == 0) PdfiumNative.destroyLibrary()
    }
}

/**
 * PDFium through the JNI bridge. [load] loads the native libraries (null on success, otherwise why not) and runs on
 * the engine thread at the first call; a failure is answered with [PdfError.NotAvailable] and tried again next time.
 */
internal class NativePdfEngine(
    private val load: () -> String?,
) : PdfEngine {
    // Engine thread only.
    private var holding = false
    private var closed = false
    private val documents = mutableSetOf<NativePdfDocument>()

    override suspend fun openFile(
        path: String,
        password: String?,
    ): PdfResult<PdfDocument> = open(password) { pw, err -> PdfiumNative.openFile(path.encodeToByteArray(), pw, err) }

    override suspend fun openBytes(
        bytes: ByteArray,
        password: String?,
    ): PdfResult<PdfDocument> = open(password) { pw, err -> PdfiumNative.openBytes(bytes, pw, err) }

    private suspend fun open(
        password: String?,
        native: (ByteArray?, IntArray) -> Long,
    ): PdfResult<PdfDocument> =
        PdfiumEngineThread.run {
            ready()?.let { return@run PdfResult.Failure(it) }
            val error = IntArray(1)
            val handle =
                try {
                    native(password?.encodeToByteArray(), error)
                } catch (_: OutOfMemoryError) {
                    return@run PdfResult.Failure(PdfError.OutOfMemory)
                }
            if (handle == 0L) return@run PdfResult.Failure(PdfiumNative.error(error[0]))
            val document = NativePdfDocument(this, handle, PdfiumNative.pageCount(handle).coerceAtLeast(0))
            documents += document
            PdfResult.Success(document)
        }

    /** Engine thread: null when PDFium is ready for this engine, otherwise the error to answer with. */
    private fun ready(): PdfError? {
        if (closed) return PdfError.Closed
        if (holding) return null
        val error = PdfiumLibrary.acquire(load)
        holding = error == null
        return error
    }

    /** Engine thread: a document closed itself. */
    fun forget(document: NativePdfDocument) {
        documents -= document
    }

    override suspend fun close() =
        PdfiumEngineThread.run {
            if (closed) return@run
            documents.toList().forEach { it.closeOnEngineThread() }
            if (holding) PdfiumLibrary.release()
            holding = false
            closed = true
        }
}

internal class NativePdfDocument(
    private val engine: NativePdfEngine,
    // Engine thread only; 0 once closed.
    private var handle: Long,
    override val pageCount: Int,
) : PdfDocument {
    override suspend fun pageSize(index: Int): PdfResult<PdfPageSize> =
        PdfiumEngineThread.run {
            invalid(index)?.let { return@run PdfResult.Failure(it) }
            val size = DoubleArray(2)
            if (PdfiumNative.pageSize(handle, index, size)) {
                PdfResult.Success(PdfPageSize(size[0], size[1]))
            } else {
                PdfResult.Failure(PdfError.PageNotFound)
            }
        }

    override suspend fun renderPage(
        index: Int,
        widthPx: Int,
        heightPx: Int,
    ): PdfResult<PdfBitmap> {
        val side = 1..PdfDocument.MAX_BITMAP_SIDE
        if (widthPx !in side || heightPx !in side || widthPx.toLong() * heightPx > PdfDocument.MAX_BITMAP_PIXELS) {
            return PdfResult.Failure(PdfError.InvalidArgument("bitmap $widthPx x $heightPx is outside the limits"))
        }
        return PdfiumEngineThread.run {
            invalid(index)?.let { return@run PdfResult.Failure(it) }
            val argb =
                try {
                    IntArray(widthPx * heightPx)
                } catch (_: OutOfMemoryError) {
                    return@run PdfResult.Failure(PdfError.OutOfMemory)
                }
            when (val code = PdfiumNative.renderPage(handle, index, widthPx, heightPx, argb)) {
                0 -> PdfResult.Success(PdfBitmap(widthPx, heightPx, argb))
                else -> PdfResult.Failure(PdfiumNative.error(code))
            }
        }
    }

    override suspend fun close() = PdfiumEngineThread.run { closeOnEngineThread() }

    fun closeOnEngineThread() {
        if (handle == 0L) return
        PdfiumNative.closeDocument(handle)
        handle = 0L
        engine.forget(this)
    }

    private fun invalid(index: Int): PdfError? =
        when {
            handle == 0L -> PdfError.Closed
            index !in 0 until pageCount -> PdfError.PageNotFound
            else -> null
        }
}
