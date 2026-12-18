package com.liuxi.bionicclicker

import android.content.ComponentName
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.RadioButton
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings

/** 真实 inflate 主界面并模拟点击：权限拦截、加点、模式、方案、开始下发服务。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityTest {

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        FloatingService.active = false
        ClickerAccessibilityService.instance = null
        ClickConfig.resetForTest()
        ClickConfig.init(app)
        ShadowSettings.setCanDrawOverlays(false)
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
        ClickConfig.savePoints(emptyList())
        Prefs.saveSchemes(app, emptyList())
        Prefs.setInt(app, "clickMethod", 0)
        Prefs.setBool(app, "rootChecked", false)
        Prefs.setBool(app, "rootOk", false)
    }

    @Test
    fun fullStartFlowWithPermissionGates() {
        val c = Robolectric.buildActivity(MainActivity::class.java)
        val a = c.setup().get()

        a.findViewById<View>(R.id.btnAddPoint).performClick()
        assertEquals(1, ClickConfig.loadPoints().size)

        a.findViewById<RadioButton>(R.id.rbSuper).performClick()
        assertEquals(2, ClickConfig.getInt("mode", 1))

        a.findViewById<EditText>(R.id.etSchemeName).setText("s1")
        a.findViewById<View>(R.id.btnSaveScheme).performClick()
        assertEquals(1, Prefs.loadSchemes(a).size)

        // 无悬浮窗权限：不下发服务，跳权限设置
        a.findViewById<View>(R.id.btnStart).performClick()
        assertNull(shadowOf(a.application).nextStartedService)

        // 有悬浮窗、无无障碍：跳无障碍设置
        ShadowSettings.setCanDrawOverlays(true)
        a.findViewById<View>(R.id.btnStart).performClick()
        assertNull(shadowOf(a.application).nextStartedService)
        val jump = shadowOf(a).nextStartedActivity
        assertNotNull(jump)
        assertEquals(Settings.ACTION_ACCESSIBILITY_SETTINGS, jump.action)

        // 双权限齐备：下发 FloatingService START
        Settings.Secure.putString(
            a.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ComponentName(a, ClickerAccessibilityService::class.java).flattenToString()
        )
        a.findViewById<View>(R.id.btnStart).performClick()
        val si = shadowOf(a.application).nextStartedService
        assertNotNull(si)
        assertEquals(FloatingService.ACTION_START, si.action)
    }

    @Test
    fun countdownFieldLabeledAndPersisted() {
        val c = Robolectric.buildActivity(MainActivity::class.java)
        val a = c.setup().get()
        val et = a.findViewById<EditText>(R.id.etCountdown)
        assertEquals("3", et.text.toString())
        et.setText("7")
        a.findViewById<View>(R.id.btnAddPoint).performClick() // 触发保存路径无关，直接验证 start 保存
        ShadowSettings.setCanDrawOverlays(true)
        Settings.Secure.putString(
            a.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ComponentName(a, ClickerAccessibilityService::class.java).flattenToString()
        )
        a.findViewById<View>(R.id.btnStart).performClick()
        assertEquals(7, ClickConfig.getInt("countdown", 3))
    }

    @Test
    fun rootClickMethodSkipsAccessibilityGate() {
        val c = Robolectric.buildActivity(MainActivity::class.java)
        val a = c.setup().get()
        a.findViewById<RadioButton>(R.id.rbRoot).performClick()
        assertEquals(1, Prefs.getInt(a, "clickMethod", 0))
        a.findViewById<View>(R.id.btnAddPoint).performClick()
        ShadowSettings.setCanDrawOverlays(true)
        while (shadowOf(a).nextStartedActivity != null) { /* 清空 onCreate 时发出的通知权限请求 */ }
        // 无障碍服务未开启，但选择 Root 方式：直接下发悬浮服务，不跳无障碍设置
        a.findViewById<View>(R.id.btnStart).performClick()
        val si = shadowOf(a.application).nextStartedService
        assertNotNull(si)
        assertEquals(FloatingService.ACTION_START, si.action)
        assertNull(shadowOf(a).nextStartedActivity)
    }

    @Test
    fun rootMethodStillRequiresOverlayPermission() {
        val c = Robolectric.buildActivity(MainActivity::class.java)
        val a = c.setup().get()
        a.findViewById<RadioButton>(R.id.rbRoot).performClick()
        a.findViewById<View>(R.id.btnAddPoint).performClick()
        ShadowSettings.setCanDrawOverlays(false)
        a.findViewById<View>(R.id.btnStart).performClick()
        assertNull(shadowOf(a.application).nextStartedService)
        assertNotNull(shadowOf(a).nextStartedActivity)
    }

    @Test
    fun rootMethodPersistsAcrossReopen() {
        val c1 = Robolectric.buildActivity(MainActivity::class.java).setup()
        c1.get().findViewById<RadioButton>(R.id.rbRoot).performClick()
        c1.pause().stop().destroy()
        val c2 = Robolectric.buildActivity(MainActivity::class.java)
        val a2 = c2.setup().get()
        assertEquals(R.id.rbRoot, a2.findViewById<android.widget.RadioGroup>(R.id.rgClickMethod).checkedRadioButtonId)
    }
}