package com.liuxi.bionicclicker

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.liuxi.bionicclicker.databinding.ActivityMainBinding
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private val points = mutableListOf<ClickPoint>()

    private val notifPerm =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyTheme()
        super.onCreate(savedInstanceState)
        ClickConfig.init(this)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        setupListeners()
        loadConfigToUi()
        points.clear()
        points.addAll(ClickConfig.loadPoints())
        renderPoints()
        renderSchemes()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        if (i?.getBooleanExtra("show_settings", false) == true) showSettingsDialog()
    }

    override fun onResume() {
        super.onResume()
        refreshPerms()
        points.clear()
        points.addAll(ClickConfig.loadPoints())
        renderPoints()
    }

    private fun applyTheme() {
        val mode = when (Prefs.getInt(this, "theme", 0)) {
            1 -> AppCompatDelegate.MODE_NIGHT_NO
            2 -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        AppCompatDelegate.setDefaultNightMode(mode)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    /** 真实屏幕尺寸（含系统栏），与手势坐标系一致。 */
    private fun realSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= 30) {
            val bnd = windowManager.currentWindowMetrics.bounds
            Pair(bnd.width(), bnd.height())
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    // ---------- 权限 ----------

    private fun isAccEnabled(): Boolean {
        if (ClickerAccessibilityService.instance != null) return true
        val cn = ComponentName(this, ClickerAccessibilityService::class.java)
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        for (s in splitter) {
            if (ComponentName.unflattenFromString(s) == cn) return true
        }
        return false
    }

    private fun refreshPerms() {
        val acc = isAccEnabled()
        val ovl = Settings.canDrawOverlays(this)
        b.tvAccStatus.setText(if (acc) R.string.perm_ok else R.string.perm_off)
        b.tvOverlayStatus.setText(if (ovl) R.string.perm_ok else R.string.perm_off)
        b.btnAcc.setText(if (acc) R.string.perm_ok else R.string.perm_go_open)
        b.btnOverlay.setText(if (ovl) R.string.perm_ok else R.string.perm_go_open)
        refreshRootUi()
    }

    private fun refreshRootUi() {
        val checked = Prefs.getBool(this, "rootChecked", false)
        val ok = Prefs.getBool(this, "rootOk", false)
        b.tvRootStatus.setText(
            when {
                !checked -> R.string.root_unknown
                ok -> R.string.root_ok
                else -> R.string.root_fail
            }
        )
        b.btnRoot.setText(if (checked && ok) R.string.perm_ok else R.string.root_check)
        b.btnRoot.isEnabled = true
    }

    private fun checkRoot() {
        b.btnRoot.isEnabled = false
        b.tvRootStatus.setText(R.string.root_checking)
        Thread {
            val ok = RootShell.checkRootSync()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                Prefs.setBool(this, "rootChecked", true)
                Prefs.setBool(this, "rootOk", ok)
                refreshRootUi()
                toast(getString(if (ok) R.string.toast_root_ok else R.string.toast_root_failed))
            }
        }.start()
    }

    // ---------- 配置 UI ----------

    private fun currentMode(): Int = when (b.rgMode.checkedRadioButtonId) {
        R.id.rbNormal -> 0
        R.id.rbSuper -> 2
        else -> 1
    }

    private fun currentEndMode(): Int = when (b.rgEnd.checkedRadioButtonId) {
        R.id.rbClicks -> 1
        R.id.rbRounds -> 2
        else -> 0
    }

    private fun currentClickMethod(): Int =
        if (b.rgClickMethod.checkedRadioButtonId == R.id.rbRoot) 1 else 0

    private fun updateClickMethodDesc() {
        val root = currentClickMethod() == 1
        b.tvClickMethodDesc.setText(
            if (root) R.string.click_method_root_desc else R.string.click_method_acc_desc
        )
        b.tvAccHint.visibility = if (root) View.VISIBLE else View.GONE
    }

    private fun updateModeDesc() {
        val mode = currentMode()
        b.tvModeDesc.setText(
            when (mode) {
                0 -> R.string.mode_normal_desc
                2 -> R.string.mode_super_desc
                else -> R.string.mode_bionic_desc
            }
        )
        b.llInterval.visibility = if (mode == 0) View.VISIBLE else View.GONE
    }

    private fun setupListeners() {
        b.btnAcc.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        b.btnOverlay.setOnClickListener {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        }
        b.rgClickMethod.setOnCheckedChangeListener { _, _ ->
            Prefs.setInt(this, "clickMethod", currentClickMethod())
            updateClickMethodDesc()
        }
        b.btnRoot.setOnClickListener { checkRoot() }
        b.rgMode.setOnCheckedChangeListener { _, _ ->
            updateModeDesc()
            ClickConfig.setInt("mode", currentMode())
        }
        b.rgEnd.setOnCheckedChangeListener { _, _ ->
            val show = currentEndMode() != 0
            b.etEndCount.visibility = if (show) View.VISIBLE else View.GONE
            b.tvEndCountLabel.visibility = if (show) View.VISIBLE else View.GONE
            ClickConfig.setInt("endMode", currentEndMode())
        }
        b.rgIntervalScheme.setOnCheckedChangeListener { _, _ ->
            ClickConfig.setInt(
                "intervalScheme",
                if (b.rgIntervalScheme.checkedRadioButtonId == R.id.rbSlow) 1 else 0
            )
        }
        b.sbSpeed.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val pct = (progress + 25).coerceIn(25, 400)
                b.tvSpeedVal.text = (pct / 100.0).toString() + "×"
                ClickConfig.setInt("speedPct", pct)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        b.sbJitter.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                val r = progress.coerceIn(0, 100)
                b.tvJitterVal.text = r.toString() + "px"
                ClickConfig.setInt("jitterRange", r)
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })
        b.btnAddPoint.setOnClickListener {
            val (w, h) = realSize()
            points.add(ClickPoint(w / 2, h / 2))
            ClickConfig.savePoints(points)
            renderPoints()
        }
        b.btnSaveScheme.setOnClickListener { saveScheme() }
        b.btnLoadScheme.setOnClickListener { loadScheme() }
        b.btnDeleteScheme.setOnClickListener { deleteScheme() }
        b.btnSettings.setOnClickListener { showSettingsDialog() }
        b.btnAbout.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.about)
                .setMessage(R.string.about_text)
                .setPositiveButton(R.string.close, null)
                .show()
        }
        b.btnStart.setOnClickListener { startTask() }
    }

    private fun loadConfigToUi() {
        if (Prefs.getInt(this, "clickMethod", 0) == 1) {
            b.rgClickMethod.check(R.id.rbRoot)
        } else {
            b.rgClickMethod.check(R.id.rbAccMethod)
        }
        updateClickMethodDesc()
        when (ClickConfig.getInt("mode", 1)) {
            0 -> b.rgMode.check(R.id.rbNormal)
            2 -> b.rgMode.check(R.id.rbSuper)
            else -> b.rgMode.check(R.id.rbBionic)
        }
        when (ClickConfig.getInt("endMode", 0)) {
            1 -> b.rgEnd.check(R.id.rbClicks)
            2 -> b.rgEnd.check(R.id.rbRounds)
            else -> b.rgEnd.check(R.id.rbInfinite)
        }
        b.etEndCount.setText(ClickConfig.getInt("endCount", 100).toString())
        b.etEndCount.visibility = if (currentEndMode() == 0) View.GONE else View.VISIBLE
        b.tvEndCountLabel.visibility = if (currentEndMode() == 0) View.GONE else View.VISIBLE
        b.etCountdown.setText(ClickConfig.getInt("countdown", 3).toString())
        if (ClickConfig.getInt("intervalScheme", 1) == 1) {
            b.rgIntervalScheme.check(R.id.rbSlow)
        } else {
            b.rgIntervalScheme.check(R.id.rbAlgo)
        }
        b.etInterval.setText(ClickConfig.getInt("interval", 100).toString())
        val pct = ClickConfig.getInt("speedPct", 100).coerceIn(25, 400)
        b.sbSpeed.progress = pct - 25
        b.tvSpeedVal.text = (pct / 100.0).toString() + "×"
        val range = ClickConfig.getInt("jitterRange", 20).coerceIn(0, 100)
        b.sbJitter.progress = range
        b.tvJitterVal.text = range.toString() + "px"
        updateModeDesc()
    }

    private fun saveConfigFromUi() {
        ClickConfig.setInt("mode", currentMode())
        ClickConfig.setInt("endMode", currentEndMode())
        val count = (b.etEndCount.text.toString().toIntOrNull() ?: 100).coerceAtLeast(1)
        ClickConfig.setInt("endCount", count)
        b.etEndCount.setText(count.toString())
        val cd = (b.etCountdown.text.toString().toIntOrNull() ?: 3).coerceIn(0, 10)
        ClickConfig.setInt("countdown", cd)
        b.etCountdown.setText(cd.toString())
        val iv = (b.etInterval.text.toString().toIntOrNull() ?: 100).coerceAtLeast(20)
        ClickConfig.setInt("interval", iv)
        b.etInterval.setText(iv.toString())
    }

    // ---------- 点位列表 ----------

    private fun renderPoints() {
        b.llPoints.removeAllViews()
        b.tvPointsEmpty.visibility = if (points.isEmpty()) View.VISIBLE else View.GONE
        points.forEachIndexed { idx, pt ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, 6, 0, 6)
            }
            val label = TextView(this).apply {
                text = "${idx + 1}.  (${pt.x}, ${pt.y})"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val sw = SwitchCompat(this).apply {
                isChecked = pt.enabled
                setOnCheckedChangeListener { _, checked ->
                    pt.enabled = checked
                    ClickConfig.savePoints(points)
                }
            }
            val del = ImageButton(this).apply {
                setImageResource(R.drawable.ic_close)
                setBackgroundResource(android.R.color.transparent)
                setColorFilter(ContextCompat.getColor(this@MainActivity, R.color.danger))
                setOnClickListener {
                    points.removeAt(idx)
                    ClickConfig.savePoints(points)
                    renderPoints()
                }
            }
            row.addView(label)
            row.addView(sw)
            row.addView(del)
            b.llPoints.addView(row)
        }
        refreshService()
    }

    /** 主界面改动后同步到运行中的悬浮服务（服务未运行则忽略）。 */
    private fun refreshService() {
        if (!FloatingService.active) return
        runCatching {
            startService(
                Intent(this, FloatingService::class.java)
                    .setAction(FloatingService.ACTION_REFRESH)
            )
        }
    }

    // ---------- 方案 ----------

    private fun renderSchemes() {
        val names = Prefs.loadSchemes(this).map { it.optString("name", "") }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        b.spSchemes.adapter = adapter
    }

    private fun saveScheme() {
        val name = b.etSchemeName.text.toString().trim()
        if (name.isEmpty()) {
            toast(getString(R.string.scheme_name_hint))
            return
        }
        saveConfigFromUi()
        val ptsArr = JSONArray()
        points.forEach { p ->
            ptsArr.put(JSONObject().put("x", p.x).put("y", p.y).put("enabled", p.enabled))
        }
        val obj = JSONObject()
            .put("name", name)
            .put("mode", currentMode())
            .put("endMode", currentEndMode())
            .put("endCount", ClickConfig.getInt("endCount", 100))
            .put("countdown", ClickConfig.getInt("countdown", 3))
            .put("interval", ClickConfig.getInt("interval", 100))
            .put("points", ptsArr)
        val list = Prefs.loadSchemes(this)
        val old = list.indexOfFirst { it.optString("name") == name }
        if (old >= 0) list[old] = obj else list.add(obj)
        Prefs.saveSchemes(this, list)
        renderSchemes()
        toast(getString(R.string.toast_saved))
    }

    private fun loadScheme() {
        val list = Prefs.loadSchemes(this)
        val idx = b.spSchemes.selectedItemPosition
        if (idx < 0 || idx >= list.size) return
        val o = list[idx]
        ClickConfig.setInt("mode", o.optInt("mode", 1))
        ClickConfig.setInt("endMode", o.optInt("endMode", 0))
        ClickConfig.setInt("endCount", o.optInt("endCount", 100))
        ClickConfig.setInt("countdown", o.optInt("countdown", 3))
        ClickConfig.setInt("interval", o.optInt("interval", 100))
        points.clear()
        val arr = o.optJSONArray("points") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val p = arr.getJSONObject(i)
            points.add(ClickPoint(p.getInt("x"), p.getInt("y"), p.optBoolean("enabled", true)))
        }
        ClickConfig.savePoints(points)
        loadConfigToUi()
        renderPoints()
        toast(getString(R.string.toast_loaded))
    }

    private fun deleteScheme() {
        val list = Prefs.loadSchemes(this)
        val idx = b.spSchemes.selectedItemPosition
        if (idx < 0 || idx >= list.size) return
        list.removeAt(idx)
        Prefs.saveSchemes(this, list)
        renderSchemes()
    }

    // ---------- 设置 ----------

    private fun showSettingsDialog() {
        val v = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)
        val rgTheme = v.findViewById<RadioGroup>(R.id.rgTheme)
        when (Prefs.getInt(this, "theme", 0)) {
            1 -> rgTheme.check(R.id.rbLight)
            2 -> rgTheme.check(R.id.rbDark)
            else -> rgTheme.check(R.id.rbSystem)
        }
        val sbSize = v.findViewById<SeekBar>(R.id.sbBubbleSize)
        sbSize.progress = Prefs.getInt(this, "bubbleSize", 56).coerceIn(40, 80) - 40
        val sbAlpha = v.findViewById<SeekBar>(R.id.sbBubbleAlpha)
        sbAlpha.progress = Prefs.getInt(this, "bubbleAlpha", 80).coerceIn(30, 100) - 30
        val swLog = v.findViewById<SwitchCompat>(R.id.swLog)
        swLog.isChecked = Prefs.getBool(this, "log", false)
        AlertDialog.Builder(this)
            .setTitle(R.string.settings)
            .setView(v)
            .setPositiveButton(R.string.close) { _, _ ->
                val theme = when (rgTheme.checkedRadioButtonId) {
                    R.id.rbLight -> 1
                    R.id.rbDark -> 2
                    else -> 0
                }
                Prefs.setInt(this, "theme", theme)
                Prefs.setInt(this, "bubbleSize", sbSize.progress + 40)
                Prefs.setInt(this, "bubbleAlpha", sbAlpha.progress + 30)
                Prefs.setBool(this, "log", swLog.isChecked)
                applyTheme()
            }
            .show()
    }

    // ---------- 开始 ----------

    private fun startTask() {
        val useRoot = currentClickMethod() == 1
        // Root 方式不依赖无障碍服务；无障碍方式仍要求开启无障碍服务
        if (!useRoot && !isAccEnabled()) {
            toast(getString(R.string.toast_need_accessibility))
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            toast(getString(R.string.toast_need_overlay))
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }
        if (points.none { it.enabled }) {
            toast(getString(R.string.toast_need_point))
            return
        }
        saveConfigFromUi()
        ClickConfig.savePoints(points)
        val (w, h) = realSize()
        Prefs.setInt(this, "resW", w)
        Prefs.setInt(this, "resH", h)
        ContextCompat.startForegroundService(
            this,
            Intent(this, FloatingService::class.java).setAction(FloatingService.ACTION_START)
        )
        moveTaskToBack(true)
    }
}