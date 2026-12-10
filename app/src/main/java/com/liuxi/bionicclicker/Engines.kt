package com.liuxi.bionicclicker

import java.security.SecureRandom
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt
import kotlin.random.Random

/** 单次点击动作的全部参数。 */
data class ClickAction(
    val x: Float,
    val y: Float,
    val pressMs: Long,
    val sleepMs: Long,
    val awaitCompletion: Boolean
)

interface ClickEngine {
    /** 每次「开始任务」时调用：重置随机源与内部状态（对应原版每个任务新建 Random）。 */
    fun reset()

    /** 生成第 i 次点击（i 从 0 开始，全局累计、跨点位不重置）的动作参数。 */
    fun next(i: Int, base: ClickPoint): ClickAction
}

/** 普通模式：固定坐标、固定间隔；等待手势完成后再计时，节奏精准。 */
class NormalEngine(
    private val intervalMs: Long,
    private val speedFactor: Double = 1.0
) : ClickEngine {
    override fun reset() {}
    override fun next(i: Int, base: ClickPoint): ClickAction =
        ClickAction(
            base.x.toFloat(), base.y.toFloat(), 100L,
            max(20L, (intervalMs * speedFactor).roundToLong()), true
        )
}

/**
 * 仿生模式：与 FingerLike（MIT 协议）逐字一致。
 * 源码出处：
 *  - lib/providers/clicker_state.dart  _executeClickTask()
 *  - lib/constants/clicker_constants.dart
 *  - android/.../ClickerAccessibilityService.kt（StrokeDescription(path, 0, 100)）
 *  - android/.../MainActivity.kt（clickAt 发起手势后立即返回，不等待完成回调）
 *
 * 规则：
 *  1. 坐标偏移 dx/dy = random.nextInt(20*2+1) - 20 → [-20,+20] 整数均匀分布，x/y 独立，不做边界裁剪；
 *  2. 间隔 base = 110 + (i / 300) * 30（每满 300 次 +30ms 疲劳减速），封顶 min(510, base)，
 *     再叠加 random.nextInt(15*2+1) - 15 → ±15ms 整数均匀抖动；
 *  3. 按压固定 100ms，发起手势后立即进入休眠计时（awaitCompletion = false）。
 */
class BionicEngine(
    private val seed: Long? = null,
    private val jitterRange: Int = 20,
    private val speedFactor: Double = 1.0
) : ClickEngine {
    private var rnd: Random = Random.Default

    init {
        reset()
    }

    override fun reset() {
        rnd = if (seed != null) Random(seed) else Random(SecureRandom().nextLong())
    }

    override fun next(i: Int, base: ClickPoint): ClickAction {
        val dx = rnd.nextInt(jitterRange * 2 + 1) - jitterRange
        val dy = rnd.nextInt(jitterRange * 2 + 1) - jitterRange
        val baseDelay = 110 + (i / 300) * 30
        val actualDelay = min(510, baseDelay)
        val variation = rnd.nextInt(31) - 15
        // 1.0× 时保持原版：固定 100ms 按压、发完即计时；
        // 非 1.0× 时按压随倍率缩放且休眠不短于按压，避免下一次手势取消上一次导致丢点击。
        val press = if (speedFactor == 1.0) 100L
        else (100 * speedFactor).roundToLong().coerceIn(20L, 400L)
        var sleep = max(10L, ((actualDelay + variation) * speedFactor).roundToLong())
        if (speedFactor != 1.0) sleep = max(sleep, press)
        return ClickAction(
            (base.x + dx).toFloat(),
            (base.y + dy).toFloat(),
            press,
            sleep,
            false
        )
    }
}

/**
 * 超级仿生模式：在仿生模式疲劳基线之上增强随机性。
 *  1. 疲劳基线：与仿生相同趋势（110ms 起步，每 300 次 +30ms，封顶 510ms）；
 *  2. 间隔游走：均值回归随机游走（OU 过程风格）wander = wander*0.9 + N(0,4)，限幅 ±25ms；
 *  3. 间隔抖动：叠加高斯 N(0,10)ms（替代均匀分布，尾部更自然）；
 *  4. 加速连击：3% 概率触发 4–8 次 0.78 倍间隔的短时连击；
 *  5. 随机停顿：1.2% 概率 0.6–1.8s 微停顿；0.4% 概率 2.5–5s 长停顿（模拟分神）；
 *  6. 按压时长：高斯 N(90,18)ms，截断 55–160ms（原版固定 100ms）；
 *  7. 手部漂移：drift = drift*0.97 + N(0,0.8)px 慢速游走，限幅 ±6px；
 *  8. 坐标偏移：高斯 N(0,7)px + 漂移，截断 ±22px，避免与上一次落点完全相同；
 *  9. 休眠不小于 按压时长+10ms，避免下一次手势取消上一次未完成手势。
 */
class SuperBionicEngine(
    private val seed: Long? = null,
    private val jitterRange: Int = 20,
    private val speedFactor: Double = 1.0
) : ClickEngine {
    private var rnd: Random = Random.Default
    private var wander = 0.0
    private var driftX = 0.0
    private var driftY = 0.0
    private var lastDx = Int.MIN_VALUE
    private var lastDy = Int.MIN_VALUE
    private var burstLeft = 0

    init {
        reset()
    }

    override fun reset() {
        rnd = if (seed != null) Random(seed) else Random(SecureRandom().nextLong())
        wander = 0.0
        driftX = 0.0
        driftY = 0.0
        lastDx = Int.MIN_VALUE
        lastDy = Int.MIN_VALUE
        burstLeft = 0
    }

    /** 标准正态分布随机数（Box-Muller 变换），基于任务内同一个均匀随机源。 */
    private fun gauss(): Double {
        var u1: Double
        do {
            u1 = rnd.nextDouble()
        } while (u1 <= 1e-12)
        val u2 = rnd.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * Math.PI * u2)
    }

    override fun next(i: Int, base: ClickPoint): ClickAction {
        val fatigue = min(510.0, 110.0 + (i / 300) * 30.0)

        wander = (wander * 0.9 + gauss() * 4.0).coerceIn(-25.0, 25.0)
        var interval = fatigue + wander + gauss() * 10.0

        if (burstLeft == 0 && rnd.nextDouble() < 0.03) burstLeft = 4 + rnd.nextInt(5)
        if (burstLeft > 0) {
            interval *= 0.78
            burstLeft--
        }

        val r = rnd.nextDouble()
        when {
            r < 0.004 -> interval += 2500 + rnd.nextDouble() * 2500
            r < 0.016 -> interval += 600 + rnd.nextDouble() * 1200
        }
        interval = interval.coerceIn(70.0, 6000.0)

        val pressBase = (90 + gauss() * 18).roundToLong().coerceIn(55L, 160L)
        val press = if (speedFactor == 1.0) pressBase
        else (pressBase * speedFactor).roundToLong().coerceIn(30L, 400L)

        val driftLimit = jitterRange * 0.3
        driftX = (driftX * 0.97 + gauss() * 0.8).coerceIn(-driftLimit, driftLimit)
        driftY = (driftY * 0.97 + gauss() * 0.8).coerceIn(-driftLimit, driftLimit)
        val clip = (jitterRange * 1.1).roundToInt()
        var dx = if (jitterRange == 0) 0 else (gauss() * jitterRange * 0.35 + driftX).roundToInt().coerceIn(-clip, clip)
        var dy = if (jitterRange == 0) 0 else (gauss() * jitterRange * 0.35 + driftY).roundToInt().coerceIn(-clip, clip)
        if (jitterRange > 0 && dx == lastDx && dy == lastDy) dx = (dx + 1).coerceIn(-clip, clip)
        lastDx = dx
        lastDy = dy

        val sleep = max((interval * speedFactor).roundToLong(), press + 10)
        return ClickAction(
            (base.x + dx).toFloat(),
            (base.y + dy).toFloat(),
            press,
            sleep,
            false
        )
    }
}