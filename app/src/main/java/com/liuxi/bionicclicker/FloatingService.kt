package com.liuxi.bionicclicker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 悬浮窗前台服务：控制条 + 悬浮球 + 编号靶标 + 倒计时 + 点击任务调度。
 * 多点位按序号轮询，每点每轮 1 次；疲劳计数 i 全局累计（跨点位不重置）。
 */
class FloatingService : Service() {

    companion object {
        const val ACTION_START = "com.liuxi.bionicclicker.START"
        const val ACTION_STOP = "com.liuxi.bionicclicker.STOP"
        const val ACTION_REFRESH = "com.liuxi.bionicclicker.REFRESH"
        private const val NOTIF_ID = 1001
        private const val CHANNEL_ID = "clicker_task"

        @Volatile
        var active: Boolean = false
            internal set

        /** 测试钩子：注入假的 Root 通道；生产环境为 null 时走真实 su。 */
        internal var rootChannelProvider: (() -> ClickChannel?)? = null
    }

    // ---- 内部测试钩子（仅同模块单元测试使用） ----
    internal fun debugTogglePlayPause() = togglePlayPause()
    internal fun debugBarClick(id: Int) {
        barView?.findViewById<View>(id)?.performClick()
    }
    internal fun debugState(): Triple<Boolean, Boolean, Int> = Triple(running, paused, clickCount)
    internal fun debugTargetCount(): Int = targetViews.size
    internal fun debugTargetTouchable(): Boolean =
        targetViews.firstOrNull()?.let {
            val p = it.layoutParams as WindowManager.LayoutParams
            p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0
        } ?: false

    private lateinit var wm: WindowManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())

    private val points = mutableListOf<ClickPoint>()
    private val targetViews = mutableListOf<View>()
    private var barView: View? = null
    private var bubbleView: TextView? = null
    private var countdownView: TextView? = null
    private var barParams: WindowManager.LayoutParams? = null

    private var runJob: Job? = null
    private var startJob: Job? = null

    @Volatile
    private var running = false

    @Volatile
    private var paused = false
    private var clickCount = 0
    private var targetsVisible = true
    private var logger: ClickLogger? = null
    private var rootChannel: ClickChannel? = null
    private var screenReceiver: BroadcastReceiver? = null

    private var dragStartX = 0f
    private var dragStartY = 0f
    private var dragOrigX = 0
    private var dragOrigY = 0
    private var targetMoved = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        active = true
        ClickConfig.init(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopEverything()
                return START_NOT_STICKY
            }
            ACTION_REFRESH -> {
                // 主界面改动点位/加载方案后同步到运行中的服务
                if (barView == null && bubbleView == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                points.clear()
                points.addAll(ClickConfig.loadPoints())
                rebuildTargets()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (!android.provider.Settings.canDrawOverlays(this)) {
                    toast(getString(R.string.toast_need_overlay))
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundCompat()
                startJob?.cancel()
                runJob?.cancel()
                running = false
                paused = false
                teardownOverlays()

                points.clear()
                points.addAll(ClickConfig.loadPoints())
                checkResolution()
                showBar()
                rebuildTargets()
                registerScreenReceiver()
                // 只拉起悬浮窗待命，不自动开始点击；由控制条 ▶ 触发倒计时+开跑
                toast(getString(R.string.toast_overlay_ready))
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, FloatingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(getString(R.string.notif_title))
            .setOngoing(true)
            .addAction(0, getString(R.string.notif_stop), stopIntent)
            .build()
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            ServiceCompat.startForeground(
                this, NOTIF_ID, notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    // ---------- 悬浮窗基础设施 ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun overlayAlpha(): Float = Prefs.getInt(this, "bubbleAlpha", 80) / 100f

    private fun overlayParams(w: Int, h: Int, x: Int, y: Int): WindowManager.LayoutParams {
        // FLAG_LAYOUT_IN_SCREEN：让悬浮窗布局原点 = 整屏物理原点（含状态栏区域），
        // 与 dispatchGesture 的手势坐标、MotionEvent.rawX/rawY 同一坐标系，修复靶标与落点偏移。
        val flags = (WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        return WindowManager.LayoutParams(
            w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.x = x
            this.y = y
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    /** 真实屏幕尺寸（含系统栏），用于中心放置与分辨率校验。 */
    private fun realDisplaySize(): Pair<Int, Int> {
        return if (android.os.Build.VERSION.SDK_INT >= 30) {
            val b = wm.currentWindowMetrics.bounds
            Pair(b.width(), b.height())
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Pair(dm.widthPixels, dm.heightPixels)
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun checkResolution() {
        val (w, h) = realDisplaySize()
        val oldW = Prefs.getInt(this, "resW", 0)
        val oldH = Prefs.getInt(this, "resH", 0)
        if (oldW > 0 && oldH > 0 && (oldW != w || oldH != h)) {
            toast(getString(R.string.toast_res_changed))
        }
        Prefs.setInt(this, "resW", w)
        Prefs.setInt(this, "resH", h)
    }

    // ---------- 控制条 ----------

    private fun showBar() {
        if (barView != null) return
        val v = LayoutInflater.from(this).inflate(R.layout.view_control_bar, null)
        val p = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            barParams?.x ?: 40, barParams?.y ?: 200
        )
        barParams = p
        v.findViewById<ImageButton>(R.id.btnPlayPause).setOnClickListener { togglePlayPause() }
        v.findViewById<ImageButton>(R.id.btnStop).setOnClickListener { stopEngine() }
        v.findViewById<ImageButton>(R.id.btnAdd).setOnClickListener { addPointAtCenter() }
        v.findViewById<ImageButton>(R.id.btnRemove).setOnClickListener { removeLastPoint() }
        v.findViewById<ImageButton>(R.id.btnEye).setOnClickListener { toggleTargets() }
        v.findViewById<ImageButton>(R.id.btnSettings).setOnClickListener {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .putExtra("show_settings", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        v.findViewById<ImageButton>(R.id.btnCollapse).setOnClickListener { collapseToBubble() }
        v.findViewById<ImageButton>(R.id.btnClose).setOnClickListener { stopEverything() }
        val drag = v.findViewById<ImageView>(R.id.barDrag)
        drag.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = ev.rawX; dragStartY = ev.rawY
                    dragOrigX = p.x; dragOrigY = p.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    p.x = dragOrigX + (ev.rawX - dragStartX).toInt()
                    p.y = dragOrigY + (ev.rawY - dragStartY).toInt()
                    runCatching { wm.updateViewLayout(v, p) }
                    true
                }
                else -> false
            }
        }
        runCatching { wm.addView(v, p) }
        barView = v
        updatePlayIcon()
        updateCount()
    }

    private fun collapseToBubble() {
        barView?.let { runCatching { wm.removeView(it) } }
        barView = null
        if (bubbleView != null) return
        val size = dp(Prefs.getInt(this, "bubbleSize", 56).coerceIn(40, 80))
        val v = LayoutInflater.from(this).inflate(R.layout.view_bubble, null) as TextView
        v.text = clickCount.toString()
        v.alpha = overlayAlpha()
        val p = overlayParams(size, size, 40, 400)
        var downX = 0f
        var downY = 0f
        var moved = false
        v.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX; downY = ev.rawY
                    dragOrigX = p.x; dragOrigY = p.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downX
                    val dy = ev.rawY - downY
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    if (moved) {
                        p.x = dragOrigX + dx.toInt()
                        p.y = dragOrigY + dy.toInt()
                        runCatching { wm.updateViewLayout(v, p) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) expandToBar()
                    true
                }
                else -> false
            }
        }
        runCatching { wm.addView(v, p) }
        bubbleView = v
    }

    private fun expandToBar() {
        bubbleView?.let { runCatching { wm.removeView(it) } }
        bubbleView = null
        showBar()
    }

    private fun updatePlayIcon() {
        barView?.findViewById<ImageButton>(R.id.btnPlayPause)
            ?.setImageResource(if (running && !paused) R.drawable.ic_pause else R.drawable.ic_play)
        applyTargetTouchability()
    }

    /**
     * 关键修复：注入的手势会命中坐标处最上层可触摸窗口——即我们自己的靶标悬浮窗，
     * 导致"靶标显示时点不动、隐藏后才正常"。运行中给靶标加 FLAG_NOT_TOUCHABLE
     * 保持显示但触摸穿透；暂停/停止时恢复可触摸，供拖动校准与长按菜单。
     */
    private fun applyTargetTouchability() {
        val touchable = !running || paused
        targetViews.forEach { v ->
            val p = v.layoutParams as? WindowManager.LayoutParams ?: return@forEach
            val want = if (touchable) {
                p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            } else {
                p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            }
            if (want != p.flags) {
                p.flags = want
                runCatching { wm.updateViewLayout(v, p) }
            }
        }
    }

    private fun updateCount() {
        bubbleView?.text = clickCount.toString()
        barView?.findViewById<TextView>(R.id.barCount)?.text = clickCount.toString()
    }

    // ---------- 靶标 ----------

    private fun rebuildTargets() {
        targetViews.forEach { runCatching { wm.removeView(it) } }
        targetViews.clear()
        points.forEachIndexed { idx, pt -> addTargetView(idx, pt) }
        applyTargetsVisibility()
    }

    private fun addTargetView(idx: Int, pt: ClickPoint) {
        val v = LayoutInflater.from(this).inflate(R.layout.view_target, null)
        v.findViewById<TextView>(R.id.targetNumber).text = (idx + 1).toString()
        v.alpha = if (pt.enabled) overlayAlpha() else 0.3f
        val size = dp(52)
        val p = overlayParams(size, size, pt.x - size / 2, pt.y - size / 2)
        if (running && !paused) {
            p.flags = p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        val longPress = Runnable { showTargetMenu(v, idx) }
        v.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    handler.postDelayed(longPress, 500)
                    dragStartX = ev.rawX; dragStartY = ev.rawY
                    dragOrigX = p.x; dragOrigY = p.y
                    targetMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - dragStartX
                    val dy = ev.rawY - dragStartY
                    if (abs(dx) > 8 || abs(dy) > 8) {
                        targetMoved = true
                        handler.removeCallbacks(longPress)
                    }
                    if (targetMoved) {
                        p.x = dragOrigX + dx.toInt()
                        p.y = dragOrigY + dy.toInt()
                        runCatching { wm.updateViewLayout(v, p) }
                        pt.x = p.x + size / 2
                        pt.y = p.y + size / 2
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(longPress)
                    if (targetMoved) ClickConfig.savePoints(points)
                    true
                }
                else -> false
            }
        }
        runCatching { wm.addView(v, p) }
        targetViews.add(v)
    }

    private fun showTargetMenu(anchor: View, idx: Int) {
        if (idx >= points.size) return
        val pt = points[idx]
        val popup = PopupMenu(ContextThemeWrapper(this, R.style.Theme_BionicClicker), anchor)
        popup.menu.add(0, 1, 0, getString(if (pt.enabled) R.string.menu_disable else R.string.menu_enable))
        popup.menu.add(0, 2, 1, getString(R.string.menu_delete))
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    ClickConfig.toggleAt(idx)
                    points.clear()
                    points.addAll(ClickConfig.loadPoints())
                    rebuildTargets()
                }
                2 -> {
                    ClickConfig.removeAt(idx)
                    points.clear()
                    points.addAll(ClickConfig.loadPoints())
                    rebuildTargets()
                }
            }
            true
        }
        popup.show()
    }

    private fun applyTargetsVisibility() {
        targetViews.forEach { it.visibility = if (targetsVisible) View.VISIBLE else View.GONE }
    }

    private fun toggleTargets() {
        targetsVisible = !targetsVisible
        applyTargetsVisibility()
        barView?.findViewById<ImageButton>(R.id.btnEye)
            ?.setImageResource(if (targetsVisible) R.drawable.ic_eye else R.drawable.ic_eye_off)
    }

    private fun addPointAtCenter() {
        val (w, h) = realDisplaySize()
        ClickConfig.addPoint(w / 2, h / 2)
        points.clear()
        points.addAll(ClickConfig.loadPoints())
        rebuildTargets()
    }

    private fun removeLastPoint() {
        ClickConfig.removeLastPoint()
        points.clear()
        points.addAll(ClickConfig.loadPoints())
        rebuildTargets()
    }

    // ---------- 倒计时 ----------

    private suspend fun showCountdown(seconds: Int) {
        val v = LayoutInflater.from(this).inflate(R.layout.view_countdown, null) as TextView
        val (w, h) = realDisplaySize()
        val size = dp(96)
        val p = overlayParams(size, size, w / 2 - size / 2, h / 2 - size / 2)
        countdownView = v
        runCatching { wm.addView(v, p) }
        for (s in seconds downTo 1) {
            v.text = s.toString()
            delay(1000)
        }
        runCatching { wm.removeView(v) }
        countdownView = null
    }

    // ---------- 任务调度 ----------

    private fun togglePlayPause() {
        if (!running) {
            startJob?.cancel()
            startJob = scope.launch {
                val cd = ClickConfig.getInt("countdown", 3).coerceIn(0, 10)
                if (cd > 0) showCountdown(cd)
                startEngine()
            }
        } else {
            paused = !paused
            updatePlayIcon()
        }
    }

    private fun stopEngine() {
        running = false
        paused = false
        runJob?.cancel()
        ClickConfig.stopTask()
        updatePlayIcon()
    }

    private fun startEngine() {
        // 全部决策交给 Rust：模式、抖动、间隔、轮询、结束判定
        if (!ClickConfig.startTask()) {
            toast(getString(R.string.toast_need_point))
            return
        }
        runJob?.cancel()
        clickCount = 0
        running = true
        paused = false
        logger = ClickLogger(this, Prefs.getBool(this, "log", false))
        updatePlayIcon()
        updateCount()
        runJob = scope.launch { runLoop() }
    }

    private fun closeRootChannel() {
        runCatching { rootChannel?.close() }
        rootChannel = null
    }

    /** 打开 Root 点击通道：测试可注入；生产走常驻 su shell（后台线程握手，避免卡主线程）。 */
    private suspend fun openRootChannel(): ClickChannel? {
        rootChannel?.let { return it }
        rootChannelProvider?.let { provider ->
            return provider()?.also { rootChannel = it }
        }
        return withContext(Dispatchers.IO) {
            RootShell.open()?.also { rootChannel = it }
        }
    }

    private suspend fun CoroutineScope.runLoop() {
        val useRoot = Prefs.getInt(this@FloatingService, "clickMethod", 0) == 1
        val root = if (useRoot) openRootChannel() else null
        if (useRoot && root == null) {
            toast(getString(R.string.toast_root_unavailable))
            running = false
            ClickConfig.stopTask()
            logger?.close()
            logger = null
            updatePlayIcon()
            return
        }
        val out = DoubleArray(6)
        var finished = false
        try {
            while (isActive && running) {
                while (paused && isActive && running) delay(120)
                if (!running || !isActive) break
                val svc = if (useRoot) null else ClickerAccessibilityService.instance
                if (!useRoot && svc == null) {
                    toast(getString(R.string.toast_service_lost))
                    break
                }
                when (ClickConfig.nextStep(out)) {
                    ClickConfig.STATUS_NEED_POINT -> {
                        toast(getString(R.string.toast_need_point))
                        break
                    }
                    ClickConfig.STATUS_FINISHED -> {
                        finished = true
                        break
                    }
                }
                val x = out[0].toFloat()
                val y = out[1].toFloat()
                val press = out[2].toLong()
                val sleep = out[3].toLong()
                val idx = out[4].toInt()
                val await = out[5] > 0.5
                if (root != null) {
                    // Root 通道：input 命令同步返回，命令自身耗时包含进程启动，
                    // 按与无障碍相同的目标周期（等待模式=按压+间隔，非等待模式=间隔）扣除已耗时。
                    val t0 = SystemClock.elapsedRealtime()
                    val ok = root.click(x, y, press)
                    if (!ok) {
                        toast(getString(R.string.toast_root_lost))
                        closeRootChannel()
                        break
                    }
                    val elapsed = SystemClock.elapsedRealtime() - t0
                    logger?.log(idx, x, y, press, sleep)
                    clickCount = ClickConfig.clickCount()
                    updateCount()
                    val target = if (await) press + sleep else sleep
                    delay(max(0L, target - elapsed))
                } else {
                    if (await) {
                        try {
                            kotlinx.coroutines.withTimeout(3000) {
                                suspendCancellableCoroutine { cont ->
                                    svc!!.performClick(x, y, press) {
                                        if (cont.isActive) cont.resume(Unit)
                                    }
                                }
                            }
                        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                            // 手势回调超时（服务异常等）：跳过等待继续节奏，避免任务挂死
                        }
                    } else {
                        svc!!.performClick(x, y, press, null)
                    }
                    logger?.log(idx, x, y, press, sleep)
                    clickCount = ClickConfig.clickCount()
                    updateCount()
                    delay(sleep)
                }
            }
            if (finished && running) {
                toast(getString(R.string.toast_task_done, clickCount))
            }
        } finally {
            running = false
            logger?.close()
            logger = null
            updatePlayIcon()
        }
    }

    // ---------- 息屏自动暂停 ----------

    private fun registerScreenReceiver() {
        if (screenReceiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                if (i?.action == Intent.ACTION_SCREEN_OFF && running) {
                    paused = true
                    updatePlayIcon()
                }
            }
        }
        ContextCompat.registerReceiver(
            this, r, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        screenReceiver = r
    }

    // ---------- 清理 ----------

    private fun teardownOverlays() {
        barView?.let { runCatching { wm.removeView(it) } }
        barView = null
        bubbleView?.let { runCatching { wm.removeView(it) } }
        bubbleView = null
        countdownView?.let { runCatching { wm.removeView(it) } }
        countdownView = null
        targetViews.forEach { runCatching { wm.removeView(it) } }
        targetViews.clear()
    }

    private fun stopEverything() {
        startJob?.cancel()
        stopEngine()
        closeRootChannel()
        teardownOverlays()
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        active = false
        startJob?.cancel()
        scope.cancel()
        closeRootChannel()
        teardownOverlays()
        screenReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenReceiver = null
        logger?.close()
        logger = null
        super.onDestroy()
    }
}