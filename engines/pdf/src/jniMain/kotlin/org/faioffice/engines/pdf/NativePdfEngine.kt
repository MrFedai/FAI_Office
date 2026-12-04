/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.faioffice.core.files.FileAccess
import org.faioffice.core.files.FileRef
import org.faioffice.core.files.FileResult
import java.util.concurrent.Executors

/**
 * The one engine thread of the process (PHASE4_PLAN Decisions, engine isolation): PDFium is not thread-safe, so
 * every PDFium call of every engine and document runs here, one after the other (an actor). A daemon thread with a
 * large stack, because deeply nested hostile files recurse in PDFium's parser.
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

    /** Runs [block] on the engine thread; a Java heap shortage there (arrays, decoded text) is [PdfError.OutOfMemory]. */
    suspend fun <T> result(block: () -> PdfResult<T>): PdfResult<T> =
        run {
            try {
                block()
            } catch (_: OutOfMemoryError) {
                PdfResult.Failure(PdfError.OutOfMemory)
            }
        }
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

    /** Coroutines that keep a [FileAccess.readRandom] block open while its document is open. */
    private val holders = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override suspend fun open(
        files: FileAccess,
        ref: FileRef,
        password: String?,
    ): PdfResult<PdfDocument> {
        val answer = CompletableDeferred<PdfResult<PdfDocument>>()
        val holder =
            holders.launch {
                val read = files.readRandom(ref) { reader -> hold(ReaderSource(reader), password, answer) }
                if (read is FileResult.Failure) answer.complete(PdfResult.Failure(PdfError.File(read.error)))
            }
        // Ended without answering: cancelled before the document opened (the engine closed meanwhile).
        holder.invokeOnCompletion { answer.complete(PdfResult.Failure(PdfError.Closed)) }
        return try {
            answer.await()
        } catch (e: CancellationException) {
            holder.cancel() // closes a document that opened after all
            throw e
        }
    }

    /**
     * Inside the readRandom block: opens the document over [source], answers, and keeps the block (and with it the
     * file) open until the document closes. A document nobody receives any more is closed again.
     */
    private suspend fun hold(
        source: ReaderSource,
        password: String?,
        answer: CompletableDeferred<PdfResult<PdfDocument>>,
    ) {
        if (source.size == 0L) {
            answer.complete(PdfResult.Failure(PdfError.Damaged))
            return
        }
        val opened =
            withContext(NonCancellable) {
                openNative(password, source) { pw, err -> PdfiumNative.openCustom(source.size, source, pw, err) }
            }
        if (opened !is PdfResult.Success) {
            answer.complete(opened)
            return
        }
        val document = opened.value
        try {
            if (answer.complete(opened)) document.closed.await()
        } finally {
            withContext(NonCancellable) { document.close() }
        }
    }

    override suspend fun openFile(
        path: String,
        password: String?,
    ): PdfResult<PdfDocument> =
        openNative(password) { pw, err -> PdfiumNative.openFile(path.encodeToByteArray(), pw, err) }

    override suspend fun openBytes(
        bytes: ByteArray,
        password: String?,
    ): PdfResult<PdfDocument> = openNative(password) { pw, err -> PdfiumNative.openBytes(bytes, pw, err) }

    private suspend fun openNative(
        password: String?,
        source: ReaderSource? = null,
        native: (ByteArray?, IntArray) -> Long,
    ): PdfResult<NativePdfDocument> =
        PdfiumEngineThread.result {
            val notReady = ready()
            if (notReady != null) return@result PdfResult.Failure(notReady)
            val error = IntArray(1)
            val handle = native(password?.encodeToByteArray(), error)
            if (handle == 0L) {
                val fileError = source?.error
                return@result PdfResult.Failure(
                    if (fileError != null) PdfError.File(fileError) else PdfiumNative.error(error[0], password != null),
                )
            }
            val rejected =
                when {
                    PdfiumNative.pageCount(handle) <= 0 -> PdfError.Damaged
                    PdfiumNative.formType(handle) == PdfiumNative.FORM_XFA_FULL -> XFA_ONLY
                    else -> null
                }
            if (rejected != null) {
                PdfiumNative.closeDocument(handle)
                return@result PdfResult.Failure(rejected)
            }
            val document = NativePdfDocument(this, handle, PdfiumNative.pageCount(handle))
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

    override suspend fun close() {
        PdfiumEngineThread.run {
            if (closed) return@run
            documents.toList().forEach { it.closeOnEngineThread() }
            if (holding) PdfiumLibrary.release()
            holding = false
            closed = true
        }
        holders.cancel()
    }

    private companion object {
        val XFA_ONLY = PdfError.Unsupported(PdfError.Feature.XfaForm)
    }
}
