package com.liuxi.bionicclicker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验证仿生模式与 FingerLike 源码参数一致，以及超级仿生模式的边界。 */
class EngineTest {

    @Test
    fun bionicOffsetRangeAndPress() {
        val e = BionicEngine(42L)
        repeat(20000) { i ->
            val a = e.next(i % 5000, ClickPoint(500, 800))
            assertTrue(a.x >= 480f && a.x <= 520f)
            assertTrue(a.y >= 780f && a.y <= 820f)
            assertEquals(100L, a.pressMs)
            assertFalse(a.awaitCompletion)
        }
    }

    @Test
    fun bionicDelaySegments() {
        val e = BionicEngine(7L)
        repeat(2000) {
            val a0 = e.next(0, ClickPoint(0, 0))
            assertTrue(a0.sleepMs in 95L..125L)
            val a300 = e.next(300, ClickPoint(0, 0))
            assertTrue(a300.sleepMs in 125L..155L)
            val a4200 = e.next(4200, ClickPoint(0, 0))
            assertTrue(a4200.sleepMs in 495L..525L)
            val a99999 = e.next(99999, ClickPoint(0, 0))
            assertTrue(a99999.sleepMs in 495L..525L)
        }
    }

    @Test
    fun superBounds() {
        val e = SuperBionicEngine(9L)
        repeat(20000) { i ->
            val a = e.next(i, ClickPoint(500, 800))
            assertTrue(a.x >= 478f && a.x <= 522f)
            assertTrue(a.y >= 778f && a.y <= 822f)
            assertTrue(a.pressMs in 55L..160L)
            assertTrue(a.sleepMs >= a.pressMs + 10)
            assertTrue(a.sleepMs in 70L..6000L)
        }
    }

    @Test
    fun normalFixed() {
        val e = NormalEngine(200)
        val a = e.next(3, ClickPoint(10, 20))
        assertEquals(10f, a.x, 0f)
        assertEquals(20f, a.y, 0f)
        assertEquals(200L, a.sleepMs)
        assertTrue(a.awaitCompletion)
    }

    @Test
    fun bionicRangeAndSpeedAdjustable() {
        val e = BionicEngine(3L, 0, 2.0)
        repeat(500) {
            val a = e.next(it % 300, ClickPoint(100, 100))
            assertEquals(100f, a.x, 0f)
            assertEquals(100f, a.y, 0f)
            assertTrue(a.sleepMs in 190L..250L)
        }
        val e2 = BionicEngine(4L, 50, 1.0)
        repeat(2000) {
            val a = e2.next(it % 300, ClickPoint(500, 500))
            assertTrue(a.x >= 450f && a.x <= 550f)
            assertTrue(a.y >= 450f && a.y <= 550f)
        }
    }

    @Test
    fun superRangeZeroMeansExact() {
        val e = SuperBionicEngine(5L, 0, 1.0)
        repeat(500) {
            val a = e.next(it, ClickPoint(300, 300))
            assertEquals(300f, a.x, 0f)
            assertEquals(300f, a.y, 0f)
        }
    }
}