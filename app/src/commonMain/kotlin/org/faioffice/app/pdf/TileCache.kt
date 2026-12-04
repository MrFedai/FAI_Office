/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

/**
 * Least recently used cache with a cap in bytes (MASTER_SPEC section 7: PDF page / tile cache at most 64 MB, one
 * copy). It holds the only reference the viewer keeps to a decoded tile or page placeholder: the engine's pixel
 * array is dropped once the image exists, and an evicted image is no longer drawn. Not thread-safe: the viewer uses
 * it on the main thread only (put after a render, touch when the visible set changes, get while drawing).
 */
class TileCache<K : Any, V : Any>(
    val capBytes: Long,
    private val sizeOf: (V) -> Long,
) {
    // Kotlin's common LinkedHashMap keeps insertion order only: a touch moves the key to the end by re-inserting it.
    private val entries = LinkedHashMap<K, V>()

    /** Bytes held now; never above [capBytes]. */
    var bytes: Long = 0L
        private set

    /** Entries evicted to make room since the cache was made (tests, budget report). */
    var evictions: Int = 0
        private set

    val size: Int get() = entries.size

    operator fun get(key: K): V? = entries[key]

    operator fun contains(key: K): Boolean = entries.containsKey(key)

    /** Marks [key] as just used, if present. */
    fun touch(key: K) {
        val value = entries.remove(key) ?: return
        entries[key] = value
    }

    /**
     * Stores [value] as the most recently used entry, evicting the least recently used ones until it fits. A value
     * larger than the whole cap is not stored (false); it would only push everything else out.
     */
    fun put(
        key: K,
        value: V,
    ): Boolean {
        val size = sizeOf(value)
        remove(key)
        if (size > capBytes) return false
        val iterator = entries.entries.iterator()
        while (bytes + size > capBytes && iterator.hasNext()) {
            bytes -= sizeOf(iterator.next().value)
            iterator.remove()
            evictions++
        }
        entries[key] = value
        bytes += size
        return true
    }

    fun remove(key: K): V? = entries.remove(key)?.also { bytes -= sizeOf(it) }

    fun clear() {
        entries.clear()
        bytes = 0L
    }

    /** Keys from least to most recently used. */
    fun keys(): List<K> = entries.keys.toList()
}
