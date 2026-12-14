//! 三种点击模式的决策模型，逐行对应原 Kotlin 实现（Engines.kt）。
//!
//! - `NormalEngine`：固定坐标、固定间隔，等待手势完成后计时。
//! - `BionicEngine`：与 FingerLike（MIT）`_executeClickTask()` 参数完全一致。
//! - `SuperBionicEngine`：在仿生疲劳基线上叠加游走、高斯抖动、连击与停顿。

use crate::rng::XorWow;

/// 单次点击动作的全部参数（对应 Kotlin `ClickAction`）。
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct ClickAction {
    pub x: f32,
    pub y: f32,
    pub press_ms: i64,
    pub sleep_ms: i64,
    pub await_completion: bool,
}

/// Kotlin `Double.roundToLong()` == `java.lang.Math.round(d)` == `floor(d + 0.5)`。
#[inline]
fn jround(v: f64) -> i64 {
    (v + 0.5).floor() as i64
}

#[inline]
fn jround_i32(v: f64) -> i32 {
    jround(v) as i32
}

/// 普通模式：固定坐标、固定间隔（毫秒）。
pub struct NormalEngine {
    interval_ms: i64,
    speed_factor: f64,
}

impl NormalEngine {
    pub fn new(interval_ms: i64, speed_factor: f64) -> Self {
        NormalEngine { interval_ms, speed_factor }
    }

    pub fn reset(&mut self) {}

    pub fn next(&mut self, _i: i64, base: (i32, i32)) -> ClickAction {
        ClickAction {
            x: base.0 as f32,
            y: base.1 as f32,
            press_ms: 100,
            sleep_ms: jround((self.interval_ms as f64) * self.speed_factor).max(20),
            await_completion: true,
        }
    }
}

/// 仿生模式：±jitter 整数抖动、110ms 起步每 300 次 +30ms（封顶 510）、±15ms 抖动。
pub struct BionicEngine {
    rng: XorWow,
    seed: i64,
    jitter_range: i32,
    speed_factor: f64,
}

impl BionicEngine {
    pub fn new(seed: i64, jitter_range: i32, speed_factor: f64) -> Self {
        let mut s = BionicEngine {
            rng: XorWow::from_seed_long(seed),
            seed,
            jitter_range,
            speed_factor,
        };
        s.reset();
        s
    }

    /// 每次「开始任务」重置随机源（对应原版每个任务新建 Random）。
    pub fn reset(&mut self) {
        self.rng = XorWow::from_seed_long(self.seed);
    }

    pub fn next(&mut self, i: i64, base: (i32, i32)) -> ClickAction {
        let jr = self.jitter_range;
        let dx = self.rng.next_int_until(jr * 2 + 1) - jr;
        let dy = self.rng.next_int_until(jr * 2 + 1) - jr;

        let base_delay = 110 + (i / 300) * 30;
        let actual_delay = base_delay.min(510);
        let variation = self.rng.next_int_until(31) - 15;

        // 1.0× 保持原版：固定 100ms 按压、发完即计时；
        // 非 1.0× 时按压随倍率缩放且休眠不短于按压，避免下一次手势取消上一次导致丢点击。
        let press = if self.speed_factor == 1.0 {
            100
        } else {
            jround(100.0 * self.speed_factor).clamp(20, 400)
        };
        let mut sleep = jround((actual_delay + variation as i64) as f64 * self.speed_factor).max(10);
        if self.speed_factor != 1.0 {
            sleep = sleep.max(press);
        }

        ClickAction {
            x: (base.0 + dx) as f32,
            y: (base.1 + dy) as f32,
            press_ms: press,
            sleep_ms: sleep,
            await_completion: false,
        }
    }
}

/// 超级仿生模式：疲劳基线 + OU 游走 + 高斯抖动 + 连击 + 随机停顿 + 手部漂移。
pub struct SuperBionicEngine {
    rng: XorWow,
    seed: i64,
    jitter_range: i32,
    speed_factor: f64,
    wander: f64,
    drift_x: f64,
    drift_y: f64,
    last_dx: i32,
    last_dy: i32,
    burst_left: i32,
}

impl SuperBionicEngine {
    pub fn new(seed: i64, jitter_range: i32, speed_factor: f64) -> Self {
        let mut s = SuperBionicEngine {
            rng: XorWow::from_seed_long(seed),
            seed,
            jitter_range,
            speed_factor,
            wander: 0.0,
            drift_x: 0.0,
            drift_y: 0.0,
            last_dx: i32::MIN,
            last_dy: i32::MIN,
            burst_left: 0,
        };
        s.reset();
        s
    }

    pub fn reset(&mut self) {
        self.rng = XorWow::from_seed_long(self.seed);
        self.wander = 0.0;
        self.drift_x = 0.0;
        self.drift_y = 0.0;
        self.last_dx = i32::MIN;
        self.last_dy = i32::MIN;
        self.burst_left = 0;
    }

    /// 标准正态分布（Box-Muller），与 Kotlin 侧同一均匀随机源，消耗顺序一致。
    fn gauss(&mut self) -> f64 {
        let mut u1;
        loop {
            u1 = self.rng.next_double();
            if u1 > 1e-12 {
                break;
            }
        }
        let u2 = self.rng.next_double();
        (-2.0 * u1.ln()).sqrt() * (2.0 * std::f64::consts::PI * u2).cos()
    }

    pub fn next(&mut self, i: i64, base: (i32, i32)) -> ClickAction {
        let fatigue = (110.0 + (i / 300) as f64 * 30.0).min(510.0);

        self.wander = (self.wander * 0.9 + self.gauss() * 4.0).clamp(-25.0, 25.0);
        let mut interval = fatigue + self.wander + self.gauss() * 10.0;

        if self.burst_left == 0 && self.rng.next_double() < 0.03 {
            self.burst_left = 4 + self.rng.next_int_until(5);
        }
        if self.burst_left > 0 {
            interval *= 0.78;
            self.burst_left -= 1;
        }

        let r = self.rng.next_double();
        if r < 0.004 {
            interval += 2500.0 + self.rng.next_double() * 2500.0;
        } else if r < 0.016 {
            interval += 600.0 + self.rng.next_double() * 1200.0;
        }
        let interval = interval.clamp(70.0, 6000.0);

        let press_base = jround(90.0 + self.gauss() * 18.0).clamp(55, 160);
        let press = if self.speed_factor == 1.0 {
            press_base
        } else {
            jround(press_base as f64 * self.speed_factor).clamp(30, 400)
        };

        let jr = self.jitter_range;
        let drift_limit = jr as f64 * 0.3;
        self.drift_x = (self.drift_x * 0.97 + self.gauss() * 0.8).clamp(-drift_limit, drift_limit);
        self.drift_y = (self.drift_y * 0.97 + self.gauss() * 0.8).clamp(-drift_limit, drift_limit);
        let clip = jround_i32(jr as f64 * 1.1);
        let mut dx = if jr == 0 {
            0
        } else {
            jround_i32(self.gauss() * jr as f64 * 0.35 + self.drift_x).clamp(-clip, clip)
        };
        let dy = if jr == 0 {
            0
        } else {
            jround_i32(self.gauss() * jr as f64 * 0.35 + self.drift_y).clamp(-clip, clip)
        };
        if jr > 0 && dx == self.last_dx && dy == self.last_dy {
            dx = (dx + 1).clamp(-clip, clip);
        }
        self.last_dx = dx;
        self.last_dy = dy;

        let sleep = jround(interval * self.speed_factor).max(press + 10);

        ClickAction {
            x: (base.0 + dx) as f32,
            y: (base.1 + dy) as f32,
            press_ms: press,
            sleep_ms: sleep,
            await_completion: false,
        }
    }
}

/// 引擎枚举，按配置里的 mode 选择。
pub enum Engine {
    Normal(NormalEngine),
    Bionic(BionicEngine),
    Super(SuperBionicEngine),
}

impl Engine {
    pub fn new(mode: i32, interval_ms: i64, seed: i64, jitter_range: i32, speed_factor: f64) -> Self {
        match mode {
            0 => Engine::Normal(NormalEngine::new(interval_ms, speed_factor)),
            2 => Engine::Super(SuperBionicEngine::new(seed, jitter_range, speed_factor)),
            _ => Engine::Bionic(BionicEngine::new(seed, jitter_range, speed_factor)),
        }
    }

    pub fn reset(&mut self) {
        match self {
            Engine::Normal(e) => e.reset(),
            Engine::Bionic(e) => e.reset(),
            Engine::Super(e) => e.reset(),
        }
    }

    pub fn next(&mut self, i: i64, base: (i32, i32)) -> ClickAction {
        match self {
            Engine::Normal(e) => e.next(i, base),
            Engine::Bionic(e) => e.next(i, base),
            Engine::Super(e) => e.next(i, base),
        }
    }
}
