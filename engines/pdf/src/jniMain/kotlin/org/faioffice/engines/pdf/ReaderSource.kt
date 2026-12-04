/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.engines.pdf

import kotlinx.coroutines.runBlocking
import org.faioffice.core.files.FileAccessException
import org.faioffice.core.files.FileError
import org.faioffice.core.files.RandomAccessReader
import org.faioffice.core.files.readBytes

/**
 * PDFium's read callback for a document opened from a Phase 3 [RandomAccessReader] (FPDF_LoadCustomDocument). The
 * bridge calls [read] on the engine thread, inside a PDFium call, so the suspending reader is driven with
 * `runBlocking` there: the engine thread waits for the file layer's I/O thread, never the other way round. Reads
 * go through a small cache of aligned blocks ([CACHE_BLOCKS] x [BLOCK_BYTES], 1 MiB), because PDFium asks for many
 * short pieces. The first file error is kept in [error] so the open can report it instead of "damaged".
 */
internal class ReaderSource(
    private val reader: RandomAccessReader,
) {
    val size: Long = reader.size

    var error: FileError? = null
        private set

    private val blocks =
        object : LinkedHashMap<Long, ByteArray>(CACHE_BLOCKS, LOAD_FACTOR, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean =
                this.size > CACHE_BLOCKS
        }

    /** Called by the bridge: fills `buffer[0, length)` with the bytes at [position]; false when that fails. */
    @Suppress("TooGenericExceptionCaught") // a JNI callback: no exception may travel back into PDFium
    fun read(
        position: Long,
        buffer: ByteArray,
        length: Int,
    ): Boolean {
        if (position < 0 || length < 0 || length > buffer.size || position > size - length) return false
        return try {
            var done = 0
            while (done < length) {
                val at = position + done
                val start = at - at % BLOCK_BYTES
                val block = block(start)
                val offset = (at - start).toInt()
                val n = minOf(length - done, block.size - offset)
                check(n > 0) { "empty block at $start" }
                block.copyInto(buffer, done, offset, offset + n)
                done += n
            }
            true
        } catch (e: FileAccessException) {
            if (error == null) error = e.error
            false
        } catch (_: OutOfMemoryError) {
            false
        } catch (e: Exception) {
            if (error == null) error = FileError.IoError(e.toString())
            false
        }
    }

    private fun block(start: Long): ByteArray =
        blocks.getOrPut(start) {
            val length = minOf(BLOCK_BYTES.toLong(), size - start).toInt()
            val bytes = runBlocking { reader.readBytes(start, length) }
            if (bytes.size != length) {
                throw FileAccessException(FileError.IoError("file ended before its $size bytes"))
            }
            bytes
        }

    private companion object {
        const val BLOCK_BYTES = 64 * 1024
        const val CACHE_BLOCKS = 16
        const val LOAD_FACTOR = 0.75f
    }
}
