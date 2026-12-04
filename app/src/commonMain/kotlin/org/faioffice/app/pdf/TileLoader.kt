/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Fills a [TileCache] with what the viewer wants now (P4.3). [request] gives the wanted keys in priority order; work
 * for a key that is no longer wanted is cancelled at once (scrolled away, zoom changed), and at most [maxParallel]
 * loads run, so little is ever queued on the one engine thread behind what is on screen. [load] does the expensive
 * part off the caller's thread (render on the engine thread, image conversion on a background thread); everything
 * else, cache included, happens on [scope]'s thread, the main thread in the app. [onLoaded] runs after each stored
 * key. A key whose load answered null (an engine error) is not asked for again until [reset]. A loaded value that is
 * not stored (no longer wanted, or larger than the cache) goes to [release] at once.
 */
class TileLoader<K : Any, V : Any>(
    private val scope: CoroutineScope,
    private val cache: TileCache<K, V>,
    private val maxParallel: Int = DEFAULT_PARALLEL,
    private val load: suspend (K) -> V?,
    private val onLoaded: (K) -> Unit = {},
    private val release: (V) -> Unit = {},
) {
    private var wanted: List<K> = emptyList()
    private var wantedSet: Set<K> = emptySet()
    private val running = LinkedHashMap<K, Job>()
    private val failed = mutableSetOf<K>()

    // Loaded since the last request: not loaded again before the next one, even if evicted meanwhile, so a wanted
    // set larger than the cache cannot keep the engine busy forever.
    private val loadedNow = mutableSetOf<K>()

    /** Keys being loaded now. */
    val inFlight: Set<K> get() = running.keys.toSet()

    /** Loads cancelled because their key was no longer wanted (tests, diagnostics). */
    var cancelled: Int = 0
        private set

    /** Replaces the wanted keys ([keys] in priority order, first = most urgent). */
    fun request(keys: List<K>) {
        wanted = keys
        wantedSet = keys.toHashSet()
        loadedNow.clear()
        // Most urgent last: it ends up the most recently used, the last to be evicted.
        for (i in keys.indices.reversed()) cache.touch(keys[i])
        val stale = running.keys.filter { it !in wantedSet }
        for (key in stale) {
            running.remove(key)?.cancel()
            cancelled++
        }
        pump()
    }

    /** Cancels everything and forgets failures (document closed, or a fresh start). */
    fun reset() {
        running.values.forEach { it.cancel() }
        running.clear()
        failed.clear()
        loadedNow.clear()
        wanted = emptyList()
        wantedSet = emptySet()
    }

    private fun pump() {
        if (running.size >= maxParallel) return
        for (key in wanted) {
            if (running.size >= maxParallel) return
            if (key in running || key in cache || key in failed || key in loadedNow) continue
            start(key)
        }
    }

    private fun start(key: K) {
        // Tracked before it starts: on an immediate dispatcher the load may finish inside start().
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val self = coroutineContext[Job]
                try {
                    val value = load(key)
                    if (running[key] !== self) {
                        value?.let(release)
                    } else if (value == null) {
                        failed += key
                    } else if (!cache.put(key, value)) {
                        failed += key
                        release(value)
                    } else {
                        loadedNow += key
                        onLoaded(key)
                    }
                } finally {
                    if (running[key] === self) running.remove(key)
                }
                pump()
            }
        running[key] = job
        job.start()
    }

    companion object {
        const val DEFAULT_PARALLEL: Int = 2
    }
}
