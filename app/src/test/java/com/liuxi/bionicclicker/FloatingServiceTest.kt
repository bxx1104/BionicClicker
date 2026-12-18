package com.liuxi.bionicclicker

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import java.time.Duration

/** 记录手势调用与时间戳的假无障碍服务（不触碰真实框架）。 */
private class RecordingClicker : ClickerAccessibilityService() {
    val clicks = mutableListOf<Triple<Float, Float, Long>>()
    val times = mutableListOf<Long>()
    override fun performClick(x: Float, y: Float, durationMs: Long, callback: ((Boolean) -> Unit)?) {
        clicks.add(Triple(x, y, durationMs))
        times.add(android.os.SystemClock.elapsedRealtime())
        callback?.invoke(true)
    }
}

/** 记录 Root 通道点击的假实现（JVM 单测里没有真实 su）。 */
private class FakeRootChannel : ClickChannel {
    val clicks = mutableListOf<Triple<Float, Float, Long>>()
    val times = mutableListOf<Long>()
    var failAfter: Int = Int.MAX_VALUE
    var closed = false
    override fun click(x: Float, y: Float, pressMs: Long): Boolean {
        if (clicks.size >= failAfter) return false
        clicks.add(Triple(x, y, pressMs))
        times.add(android.os.SystemClock.elapsedRealtime())
        return true
    }

    override fun close() {
        closed = true
    }
}

/**
 * 在 JVM 上真实启动 FloatingService：走 onStartCommand → 悬浮层 inflate →
 * 控制条按钮 → 协程点击循环，用 ShadowLooper 推进时间验证行为。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FloatingServiceTest {

    private lateinit var app: Application
    private lateinit var rec: RecordingClicker

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        FloatingService.active = false
        ShadowSettings.setCanDrawOverlays(true)
        Settings.Secure.putString(
            app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ComponentName(app, ClickerAccessibilityService::class.java).flattenToString()
        )
        rec = RecordingClicker()
        ClickerAccessibilityService.instance = rec
        ClickConfig.resetForTest()
        ClickConfig.init(app)
        ClickConfig.setInt("countdown", 0)
        ClickConfig.setInt("speedPct", 100)
        ClickConfig.setInt("jitterRange", 20)
        ClickConfig.setInt("intervalScheme", 0)
        Prefs.setInt(app, "clickMethod", 0)
        FloatingService.rootChannelProvider = null
    }

    @After
    fun tearDown() {
        ClickerAccessibilityService.instance = null
        FloatingService.active = false
        FloatingService.rootChannelProvider = null
        Prefs.setInt(app, "clickMethod", 0)
    }

    private fun idle(seconds: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))
    }

    private fun launch(): Pair<FloatingService, ServiceController<FloatingService>> {
        val intent = Intent(app, FloatingService::class.java).setAction(FloatingService.ACTION_START)
        val c = Robolectric.buildService(FloatingService::class.java, intent)
        val s = c.create().get()
        c.startCommand(0, 1)
        return Pair(s, c)
    }

    private fun play(s: FloatingService) = s.debugBarClick(R.id.btnPlayPause)

    @Test
    fun startOnlyShowsOverlayAndDoesNotAutoClick() {
        ClickConfig.savePoints(listOf(ClickPoint(400, 800)))
        ClickConfig.setInt("mode", 1)
        val (s, _) = launch()
        idle(3)
        assertEquals(0, rec.clicks.size)
        assertEquals(false, s.debugState().first)
        assertEquals(1, s.debugTargetCount())
        play(s)
        idle(3)
        assertTrue(rec.clicks.size > 0)
        s.debugBarClick(R.id.btnClose)
    }

    @Test
    fun bionicEndByClicksAndJitterRange() {
        ClickConfig.savePoints(listOf(ClickPoint(400, 800)))
        ClickConfig.setInt("mode", 1)
        ClickConfig.setInt("endMode", 1)
        ClickConfig.setInt("endCount", 6)
        val (s, _) = launch()
        play(s)
        idle(10)
        assertEquals(6, rec.clicks.size)
        rec.clicks.forEach { (x, y, press) ->
            assertTrue(x >= 380f && x <= 420f)
            assertTrue(y >= 780f && y <= 820f)
            assertEquals(100L, press)
        }
        assertEquals(false, s.debugState().first)
    }

    @Test
    fun multiPointRotationAndRoundsEnd() {
        ClickConfig.savePoints(listOf(ClickPoint(200, 300), ClickPoint(600, 900)))
        ClickConfig.setInt("mode", 1)
        ClickConfig.setInt("endMode", 2)
        ClickConfig.setInt("endCount", 2)
        val (s, _) = launch()
        play(s)
        idle(10)
        assertEquals(4, rec.clicks.size)
        assertTrue(rec.clicks[0].first in 180f..220f)
        assertTrue(rec.clicks[1].first in 580f..620f)
        assertTrue(rec.clicks[2].first in 180f..220f)
        assertTrue(rec.clicks[3].first in 580f..620f)
    }

    @Test
    fun pauseResumeAndClose() {
        ClickConfig.savePoints(listOf(ClickPoint(400, 800)))
        ClickConfig.setInt("mode", 1)
        ClickConfig.setInt("endMode", 0)
        val (s, _) = launch()
        play(s)
        idle(2)
        val n1 = s.debugState().third
        assertTrue(n1 > 0)
        s.debugTogglePlayPause()
        assertEquals(true, s.debugState().second)
        idle(3)
        assertEquals(n1, s.debugState().third)
        s.debugTogglePlayPause()
        idle(2)
        assertTrue(s.debugState().third > n1)
        s.debugBarClick(R.id.btnClose)
        assertEquals(0, s.debugTargetCount())
        assertEquals(false, s.debugState().first)
    }

    @Test
    fun superModeHasVariedPressAndOffsets() {
        ClickConfig.savePoints(listOf(ClickPoint(500, 500)))
        ClickConfig.setInt("mode", 2)
        ClickConfig.setInt("endMode", 1)
        ClickConfig.setInt("endCount", 60)
        val (s, _) = launch()
        play(s)
        idle(90)
        assertEquals(60, rec.clicks.size)
        assertTrue(rec.clicks.map { it.third }.distinct().size > 3)
        rec.clicks.forEach { (x, y, _) ->
            assertTrue(x >= 478f && x <= 522f)
            assertTrue(y >= 478f && y <= 522f)
        }
    }

    @Test
    fun normalModeAwaitsAndFixedCoords() {
        ClickConfig.savePoints(listOf(ClickPoint(123, 456)))
        ClickConfig.setInt("mode", 0)
        ClickConfig.setInt("interval", 40)
        ClickConfig.setInt("endMode", 1)
        ClickConfig.setInt("endCount", 5)
        val (s, _) = launch()
        play(s)
        idle(5)
        assertEquals(5, rec.clicks.size)
        rec.clicks.forEach { (x, y, _) ->
            assertEquals(123f, x, 0f)
            assertEquals(456f, y, 0f)
        }
    }

    @Test
    fun refreshSyncsPointsWhileRunning() {
        ClickConfig.savePoints(listOf(ClickPoint(400, 800)))
        ClickConfig.setInt("mode", 1)
        ClickConfig.setInt("endMode", 0)
        val (s, _) = launch()
        play(s)
        idle(1)
        assertEquals(1, s.debugTargetCount())
        ClickConfig.savePoints(listOf(ClickPoint(10, 10), ClickPoint(20, 20)))
        s.onStartCommand(
            Intent(app, FloatingService::class.java).setAction(FloatingService.ACTION_REFRESH), 0, 2
        )
        assertEquals(2, s.debugTargetCount())
        s.debugBarClick(R.id.btnClose)
    }

    @Test
    fun overlayRevokedStopsInsteadOfClickingBlind() {
        ShadowSettings.setCanDrawOverlays(false)
        ClickConfig.savePoints(listOf(ClickPoint(400, 800)))
        ClickConfig.setInt("mode", 1)
        val (s, _) = launch()
        idle(3)
        assertEquals(0, rec.clicks.size)
        assertEquals(false, s.debugState().first)
    }

    @Test
    fun lowSpeedFactorDoesNotCancelGestures() {
        ClickConfig.savePoints(listOf(ClickPoint(400, 800)))
        ClickConfig.setInt("mode", 1)
        ClickConfig.setInt("speedPct", 25)
        ClickConfig.setInt("endMode", 1)
        ClickConfig.setInt("endCount", 10)
        val (s, _) = launch()
        play(s)
        idle(10)
        assertEquals(10, rec.clicks.size)
        rec.clicks.forEach { assertEquals(25L, it.third) }
    }

    @Test
    fun targetsNotTouchableWhileRunningButTouchableWhenPaused() {
        ClickConfig.savePoints(listOf(ClickPoint(400, 800)))
        ClickConfig.setInt("mode", 1)
        ClickConfig.setInt("endMode", 0)
        val (s, _) = launch()
        idle(1)
        assertEquals(true, s.debugTargetTouchable())
        play(s)
        idle(1)
        assertEquals(true, s.debugState().first)
        assertEquals(false, s.debugTargetTouchable())
        s.debugTogglePlayPause()
        assertEquals(true, s.debugTargetTouchable())
        s.debugTogglePlayPause()
        idle(1)
        assertEquals(false, s.debugTargetTouchable())
        s.debugBarClick(R.id.btnClose)
    }

    @Test
    fun slowSchemeUniformWithinTwoSeconds() {
        ClickConfig.savePoints(listOf(ClickPoint(400, 800)))
        ClickConfig.setInt("mode", 1)
        ClickConfig.setInt("intervalScheme", 1)
        ClickConfig.setInt("endMode", 1)
        ClickConfig.setInt("endCount", 30)
        val (s, _) = launch()
        play(s)
        idle(120)
        assertEquals(30, rec.clicks.size)
        val deltas = rec.times.zipWithNext { a, b -> b - a }
        assertEquals(29, deltas.size)
        deltas.forEach { d -> assertTrue("delta=$d deltas=$deltas", d in 1L..2000L) }
        assertTrue(deltas.distinct().size > 10)
        rec.clicks.forEachIndexed { idx, c ->
            if (idx < deltas.size) assertTrue("press=${c.third} delta=${deltas[idx]}", c.third <= deltas[idx])
        }
    }

    @Test
    fun slowSchemeNormalModeCycleExact() {
        ClickConfig.savePoints(listOf(ClickPoint(123, 456)))
        ClickConfig.setInt("mode", 0)
        ClickConfig.setInt("intervalScheme", 1)
        ClickConfig.setInt("endMode", 1)
        ClickConfig.setInt("endCount", 10)
        val (s, _) = launch()
        play(s)
        idle(60)
        assertEquals(10, rec.clicks.size)
        val deltas = rec.times.zipWithNext { a, b -> b - a }
        deltas.forEach { d -> assertTrue(d in 1L..2000L) }
    }

    @Test
    fun rootMethodClicksThroughSuChannelWithoutAccessibility() {
        ClickConfig.savePoints(listOf(ClickPoint(400, 800)))
        ClickConfig.setInt("mode", 1)
        ClickConfig.setInt("endMode", 1)
        ClickConfig.setInt("endCount", 5)
        Prefs.setInt(app, "clickMethod", 1)
        ClickerAccessibilityService.instance = null // Root 方式不依赖无障碍
        val fake = FakeRootChannel()
        FloatingService.rootChannelProvider = { fake }
        val (s, _) = launch()
        play(s)
        idle(10)
        assertEquals(5, fake.clicks.size)
        assertEquals(0, rec.clicks.size)
        fake.clicks.forEach { (x, y, press) ->
            assertTrue(x >= 380f && x <= 420f)
            assertTrue(y >= 780f && y <= 820f)
            assertEquals(100L, press)
        }
        assertEquals(false, s.debugState().first)
    }

    @Test
    fun rootMethodKeepsSlowRandomTwoSecondLogic() {
        ClickConfig.savePoints(listOf(ClickPoint(400, 800)))
        ClickConfig.setInt("mode", 2)
        ClickConfig.setInt("intervalScheme", 1)
        ClickConfig.setInt("endMode", 1)
        ClickConfig.setInt("endCount", 20)
        Prefs.setInt(app, "clickMethod", 1)
        ClickerAccessibilityService.instance = null
        val fake = FakeRootChannel()
        FloatingService.rootChannelProvider = { fake }
        val (s, _) = launch()
        play(s)
        idle(90)
        assertEquals(20, fake.clicks.size)
        val deltas = fake.times.zipWithNext { a, b -> b - a }
        assertEquals(19, deltas.size)
        // 周期目标 1..2000ms；Root 路径要做命令耗时补偿，JVM 假时钟下允许 ±几毫秒测量误差
        deltas.forEach { d -> assertTrue("delta=$d", d in 1L..2010L) }
        assertTrue(deltas.count { it <= 2000L } >= 15)
        assertTrue(deltas.distinct().size > 8)
    }

    @Test
    fun rootUnavailableStopsTaskWithoutClicks() {
        ClickConfig.savePoints(listOf(ClickPoint(400, 800)))
        ClickConfig.setInt("mode", 1)
        Prefs.setInt(app, "clickMethod", 1)
        ClickerAccessibilityService.instance = null
        FloatingService.rootChannelProvider = { null }
        val (s, _) = launch()
        play(s)
        idle(3)
        assertEquals(false, s.debugState().first)
        assertEquals(0, rec.clicks.size)
        assertEquals(0, s.debugState().third)
    }

    @Test
    fun rootChannelFailureMidRunStopsAndCloses() {
        ClickConfig.savePoints(listOf(ClickPoint(400, 800)))
        ClickConfig.setInt("mode", 1)
        ClickConfig.setInt("endMode", 0)
        Prefs.setInt(app, "clickMethod", 1)
        ClickerAccessibilityService.instance = null
        val fake = FakeRootChannel().apply { failAfter = 2 }
        FloatingService.rootChannelProvider = { fake }
        val (s, _) = launch()
        play(s)
        idle(10)
        assertEquals(2, fake.clicks.size)
        assertEquals(false, s.debugState().first)
        assertTrue(fake.closed)
    }
}