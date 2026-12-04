/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The loader works on what is wanted now, two at a time, and cancels what scrolled away (P4.3). */
@OptIn(ExperimentalCoroutinesApi::class)
class TileLoaderTest {
    private class Loads {
        val gates = mutableMapOf<String, CompletableDeferred<Int?>>()
        val started = mutableListOf<String>()
        val cancelled = mutableListOf<String>()

        suspend fun load(key: String): Int? {
            started += key
            return try {
                gates.getOrPut(key) { CompletableDeferred() }.await()
            } catch (e: CancellationException) {
                cancelled += key
                throw e
            }
        }

        fun finish(
            key: String,
            value: Int?,
        ) = gates.getValue(key).complete(value)
    }

    private fun TestScope.loader(
        loads: Loads,
        cache: TileCache<String, Int>,
        loaded: MutableList<String> = mutableListOf(),
    ) = TileLoader(backgroundScope, cache, maxParallel = 2, load = loads::load, onLoaded = { loaded += it })

    @Test
    fun offScreenWorkIsCancelled() =
        runTest {
            val loads = Loads()
            val cache = TileCache<String, Int>(1000) { it.toLong() }
            val loaded = mutableListOf<String>()
            val loader = loader(loads, cache, loaded)

            loader.request(listOf("a", "b", "c"))
            runCurrent()
            assertEquals(listOf("a", "b"), loads.started, "two at a time, most urgent first")
            assertEquals(setOf("a", "b"), loader.inFlight)

            // Scrolled: a and b are off screen now.
            loader.request(listOf("c", "d"))
            runCurrent()
            assertEquals(listOf("a", "b"), loads.cancelled)
            assertEquals(2, loader.cancelled)
            assertEquals(listOf("a", "b", "c", "d"), loads.started)

            loads.finish("c", 10)
            runCurrent()
            assertTrue("c" in cache)
            assertEquals(listOf("c"), loaded)
            assertFalse("a" in cache || "b" in cache, "cancelled work stores nothing")
            assertEquals(setOf("d"), loader.inFlight)
        }

    @Test
    fun stillWantedWorkContinuesAndCachedKeysAreNotLoadedAgain() =
        runTest {
            val loads = Loads()
            val cache = TileCache<String, Int>(1000) { it.toLong() }
            val loader = loader(loads, cache)
            cache.put("cached", 1)

            loader.request(listOf("cached", "a", "b"))
            runCurrent()
            assertEquals(listOf("a", "b"), loads.started)
            loader.request(listOf("b", "a", "c"))
            runCurrent()
            assertTrue(loads.cancelled.isEmpty(), "a and b are still wanted")
            loads.finish("a", 5)
            runCurrent()
            assertEquals(listOf("a", "b", "c"), loads.started, "the freed slot takes the next wanted key")
        }

    @Test
    fun aFailedKeyIsNotAskedForAgainUntilReset() =
        runTest {
            val loads = Loads()
            val cache = TileCache<String, Int>(1000) { it.toLong() }
            val loader = loader(loads, cache)

            loader.request(listOf("x"))
            runCurrent()
            loads.finish("x", null)
            runCurrent()
            loader.request(listOf("x"))
            runCurrent()
            assertEquals(listOf("x"), loads.started)

            loader.reset()
            loads.gates.remove("x")
            loader.request(listOf("x"))
            runCurrent()
            assertEquals(listOf("x", "x"), loads.started)
        }

    @Test
    fun aValueTheCacheCannotHoldIsReleasedAtOnce() =
        runTest {
            val loads = Loads()
            val released = mutableListOf<Int>()
            val cache = TileCache<String, Int>(100) { it.toLong() }
            val loader =
                TileLoader(backgroundScope, cache, load = loads::load, release = { released += it })
            loader.request(listOf("huge", "fits"))
            runCurrent()
            loads.finish("huge", 500)
            loads.finish("fits", 50)
            runCurrent()
            assertEquals(listOf(500), released, "not stored, so not kept anywhere")
            assertEquals(listOf("fits"), cache.keys())
        }

    @Test
    fun resetCancelsEverything() =
        runTest {
            val loads = Loads()
            val loader = loader(loads, TileCache(1000) { it.toLong() })
            loader.request(listOf("a", "b"))
            runCurrent()
            loader.reset()
            runCurrent()
            assertEquals(listOf("a", "b"), loads.cancelled)
            assertTrue(loader.inFlight.isEmpty())
        }
}
