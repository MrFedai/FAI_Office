/* This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was
 * not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package org.faioffice.app.pdf

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The tile cache evicts least recently used entries by bytes and never holds more than its cap (P4.3). */
class TileCacheTest {
    private fun cache(cap: Long) = TileCache<String, Int>(cap) { it.toLong() }

    @Test
    fun evictsLeastRecentlyUsedToStayUnderTheCap() {
        val cache = cache(100)
        assertTrue(cache.put("a", 30))
        assertTrue(cache.put("b", 30))
        assertTrue(cache.put("c", 30))
        assertEquals(90, cache.bytes)
        assertTrue(cache.put("d", 30))
        assertFalse("a" in cache, "the oldest entry goes first")
        assertEquals(listOf("b", "c", "d"), cache.keys())
        assertEquals(90, cache.bytes)
        assertEquals(1, cache.evictions)
    }

    @Test
    fun touchedEntriesSurvive() {
        val cache = cache(100)
        cache.put("a", 40)
        cache.put("b", 40)
        cache.touch("a")
        cache.put("c", 40)
        assertTrue("a" in cache)
        assertFalse("b" in cache)
        assertEquals(listOf("a", "c"), cache.keys())
    }

    @Test
    fun oneLargeEntryEvictsSeveralAndAnOversizedOneIsRefused() {
        val cache = cache(100)
        cache.put("a", 20)
        cache.put("b", 20)
        cache.put("c", 20)
        cache.put("big", 90)
        assertEquals(listOf("big"), cache.keys())
        assertEquals(90, cache.bytes)
        assertFalse(cache.put("huge", 101), "larger than the cap: not stored")
        assertEquals(listOf("big"), cache.keys(), "and nothing evicted for it")
        assertNull(cache["huge"])
    }

    @Test
    fun replacingAKeyCountsItOnce() {
        val cache = cache(100)
        cache.put("a", 60)
        cache.put("a", 70)
        assertEquals(70, cache.bytes)
        assertEquals(70, cache["a"])
        assertTrue(cache.remove("a"))
        assertFalse(cache.remove("a"))
        assertEquals(0, cache.bytes)
        cache.put("b", 10)
        cache.clear()
        assertEquals(0, cache.bytes)
        assertEquals(0, cache.size)
    }

    @Test
    fun everyValueLetGoIsReleasedOnceAndNoneStillHeld() {
        val released = mutableListOf<Int>()
        val cache = TileCache<String, Int>(100, release = { released += it }) { it.toLong() }
        cache.put("a", 40)
        cache.put("b", 41)
        cache.put("c", 42)
        assertEquals(listOf(40), released, "evicted: released at once")
        cache.put("b", 43)
        assertEquals(listOf(40, 41), released, "replaced: the old value is released")
        cache.put("b", 43)
        assertEquals(listOf(40, 41), released, "the same value again is only touched")
        cache.remove("c")
        assertEquals(listOf(40, 41, 42), released)
        cache.put("d", 20)
        cache.clear()
        assertEquals(listOf(40, 41, 42, 43, 20), released, "cleared: everything held goes")
    }
}
