package ru.rainedev.sirinmusic.playback

import org.junit.Assert.assertEquals
import org.junit.Test

/** Выборка ресурсов кеша для вытеснения: старые первые, закреплённые (скачанные) не вытесняются. */
class CacheTrimTest {
    private fun res(key: String, touch: Long) = CacheTrim.Resource(key, bytes = 10, oldestTouch = touch)

    @Test fun oldestTouchedGoesFirst() {
        val order = CacheTrim.evictionOrder(
            listOf(res("c", 30), res("a", 10), res("b", 20)),
            emptySet(),
        )
        assertEquals(listOf("a", "b", "c"), order)
    }

    @Test fun pinnedResourcesAreNeverEvicted() {
        val order = CacheTrim.evictionOrder(
            listOf(res("old", 10), res("pinned", 20), res("new", 30)),
            setOf("pinned"),
        )
        assertEquals(listOf("old", "new"), order)
    }

    @Test fun allPinnedLeavesNothingToEvict() {
        val order = CacheTrim.evictionOrder(
            listOf(res("a", 10), res("b", 20)),
            setOf("a", "b"),
        )
        assertEquals(emptyList<String>(), order)
    }

    @Test fun emptyCacheHasNoEvictionOrder() {
        assertEquals(emptyList<String>(), CacheTrim.evictionOrder(emptyList(), emptySet()))
    }
}
