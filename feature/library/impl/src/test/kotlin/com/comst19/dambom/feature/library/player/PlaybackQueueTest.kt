package com.comst19.dambom.feature.library.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackQueueTest {
    @Test
    fun `resolveQueuePosition preserves order, skips unavailable items, and finds neighbors`() {
        val queue = PlaybackQueue(videoIds = listOf("a", "missing", "b", "c"), isPrivate = false)
        val available = setOf("a", "b", "c")

        val middle = resolveQueuePosition(queue, currentId = "b", currentIsPrivate = false, availableIds = available)
        assertEquals("a", middle.previousId)
        assertEquals("c", middle.nextId)
        assertEquals(1, middle.currentIndex)
        assertEquals(3, middle.totalCount)
        assertTrue(middle.hasQueue)

        val first = resolveQueuePosition(queue, currentId = "a", currentIsPrivate = false, availableIds = available)
        assertNull(first.previousId)
        assertEquals("b", first.nextId)
        assertEquals(0, first.currentIndex)
        assertTrue(first.hasQueue)

        val last = resolveQueuePosition(queue, currentId = "c", currentIsPrivate = false, availableIds = available)
        assertEquals("b", last.previousId)
        assertNull(last.nextId)
        assertEquals(2, last.currentIndex)
        assertTrue(last.hasQueue)
    }

    @Test
    fun `resolveQueuePosition enforces scope isolation and disables single item queues`() {
        val publicQueue = PlaybackQueue(videoIds = listOf("a", "b"), isPrivate = false)
        val mismatched =
            resolveQueuePosition(
                queue = publicQueue,
                currentId = "a",
                currentIsPrivate = true,
                availableIds = setOf("a", "b"),
            )
        assertFalse(mismatched.hasQueue)
        assertNull(mismatched.nextId)

        val singleAvailable =
            resolveQueuePosition(
                queue = publicQueue,
                currentId = "a",
                currentIsPrivate = false,
                availableIds = setOf("a"),
            )
        assertFalse(singleAvailable.hasQueue)
        assertEquals(1, singleAvailable.totalCount)
        assertEquals(0, singleAvailable.currentIndex)
    }

    @Test
    fun `clearPrivateQueue resets only private queue and matching pending auto play`() {
        val holder = PlaybackQueueHolder()
        holder.setQueue(listOf("v1", "v2"), isPrivate = false)
        holder.requestAutoPlay("v2")

        holder.clearPrivateQueue()
        assertEquals(listOf("v1", "v2"), holder.queue.value.videoIds)
        assertFalse(holder.consumeAutoPlay("v1"))
        assertTrue(holder.consumeAutoPlay(String("v2".toCharArray())))
        assertFalse(holder.consumeAutoPlay("v2"))

        holder.requestAutoPlay("v2")
        holder.setQueue(listOf("v1", "v2"), isPrivate = false)
        assertFalse(holder.consumeAutoPlay("v2"))

        holder.setQueue(listOf("p1", "p2"), isPrivate = true)
        holder.requestAutoPlay("p2")
        holder.clearPrivateQueue()

        val queueIds = holder.queue.value.videoIds
        assertTrue(queueIds.isEmpty())
        assertFalse(holder.consumeAutoPlay("p2"))
    }
}
