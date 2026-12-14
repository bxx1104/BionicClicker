package com.liuxi.bionicclicker

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.RuntimeEnvironment

/** 内核配置读写、点位编解码、v1.4 旧键迁移。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClickConfigTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        ClickConfig.resetForTest()
    }

    @Test
    fun defaultsMatchLegacyBehaviour() {
        ClickConfig.init(app)
        assertEquals(1, ClickConfig.getInt("mode", 99))
        assertEquals(0, ClickConfig.getInt("endMode", 99))
        assertEquals(100, ClickConfig.getInt("endCount", 99))
        assertEquals(3, ClickConfig.getInt("countdown", 99))
        assertEquals(100, ClickConfig.getInt("interval", 99))
        assertEquals(1, ClickConfig.getInt("intervalScheme", 99))
        assertEquals(100, ClickConfig.getInt("speedPct", 99))
        assertEquals(20, ClickConfig.getInt("jitterRange", 99))
        assertTrue(ClickConfig.loadPoints().isEmpty())
    }

    @Test
    fun setIntRoundTrip() {
        ClickConfig.init(app)
        ClickConfig.setInt("mode", 2)
        ClickConfig.setInt("jitterRange", 55)
        assertEquals(2, ClickConfig.getInt("mode", 1))
        assertEquals(55, ClickConfig.getInt("jitterRange", 20))
    }

    @Test
    fun pointsRoundTripAndMutations() {
        ClickConfig.init(app)
        ClickConfig.addPoint(10, 20)
        ClickConfig.addPoint(30, 40)
        assertEquals(2, ClickConfig.loadPoints().size)
        ClickConfig.toggleAt(0)
        assertEquals(false, ClickConfig.loadPoints()[0].enabled)
        ClickConfig.removeAt(1)
        assertEquals(1, ClickConfig.loadPoints().size)
        ClickConfig.savePoints(listOf(ClickPoint(7, 8), ClickPoint(9, 10, false)))
        val pts = ClickConfig.loadPoints()
        assertEquals(7, pts[0].x)
        assertEquals(false, pts[1].enabled)
        ClickConfig.removeLastPoint()
        assertEquals(1, ClickConfig.loadPoints().size)
    }

    @Test
    fun migratesLegacyV14Prefs() {
        val sp = app.getSharedPreferences("bionic_prefs", android.content.Context.MODE_PRIVATE)
        sp.edit()
            .putInt("mode", 2)
            .putInt("endMode", 1)
            .putInt("endCount", 250)
            .putInt("countdown", 5)
            .putInt("interval", 300)
            .putInt("intervalScheme", 0)
            .putInt("speedPct", 200)
            .putInt("jitterRange", 12)
            .putString("points", "[{\"x\":111,\"y\":222,\"enabled\":true},{\"x\":333,\"y\":444,\"enabled\":false}]")
            .commit()

        ClickConfig.init(app)
        assertEquals(2, ClickConfig.getInt("mode", 1))
        assertEquals(1, ClickConfig.getInt("endMode", 0))
        assertEquals(250, ClickConfig.getInt("endCount", 100))
        assertEquals(5, ClickConfig.getInt("countdown", 3))
        assertEquals(300, ClickConfig.getInt("interval", 100))
        assertEquals(0, ClickConfig.getInt("intervalScheme", 1))
        assertEquals(200, ClickConfig.getInt("speedPct", 100))
        assertEquals(12, ClickConfig.getInt("jitterRange", 20))
        val pts = ClickConfig.loadPoints()
        assertEquals(2, pts.size)
        assertEquals(111, pts[0].x)
        assertEquals(222, pts[0].y)
        assertEquals(false, pts[1].enabled)
    }

    @Test
    fun persistedBlobSurvivesReinit() {
        ClickConfig.init(app)
        ClickConfig.setInt("mode", 0)
        ClickConfig.addPoint(123, 456)
        ClickConfig.resetForTest()
        ClickConfig.init(app)
        assertEquals(0, ClickConfig.getInt("mode", 1))
        assertEquals(123, ClickConfig.loadPoints()[0].x)
    }

    @Test
    fun coreVersionIsReported() {
        ClickConfig.init(app)
        assertTrue(ClickConfig.coreVersion().startsWith("bionic-core"))
    }
}
