//! 点击任务的核心状态：配置、点位、调度（对应 FloatingService.startEngine 的决策部分）。
//!
//! 原 Kotlin 版把「点位轮询 + 结束条件 + 间隔方案 + 按压裁剪」散落在服务里，
//! 这里全部收进 Rust，Kotlin 只负责「按结果发起一次手势再睡 sleep 毫秒」。

use crate::engine::{ClickAction, Engine};
use crate::rng::XorWow;

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Point {
    pub x: i32,
    pub y: i32,
    pub enabled: bool,
}

impl Point {
    pub fn new(x: i32, y: i32, enabled: bool) -> Self {
        Point { x, y, enabled }
    }
}

#[derive(Clone, Debug)]
pub struct Config {
    /// 0=普通 1=仿生 2=超级仿生
    pub mode: i32,
    /// 0=无限循环 1=按总次数 2=按总轮数
    pub end_mode: i32,
    pub end_count: i32,
    pub countdown: i32,
    /// 普通模式固定间隔（毫秒）
    pub interval: i32,
    /// 0=按算法间隔 1=整周期 1..2000ms 完全随机
    pub interval_scheme: i32,
    /// 速度倍率百分比（25..400）
    pub speed_pct: i32,
    /// 坐标抖动半径（像素，0..100）
    pub jitter_range: i32,
    pub points: Vec<Point>,
}

impl Default for Config {
    fn default() -> Self {
        Config {
            mode: 1,
            end_mode: 0,
            end_count: 100,
            countdown: 3,
            interval: 100,
            interval_scheme: 1,
            speed_pct: 100,
            jitter_range: 20,
            points: Vec::new(),
        }
    }
}

impl Config {
    /// 键名与 Android 侧历史 SharedPreferences 键一一对应，便于迁移。
    pub fn set_int(&mut self, key: &str, v: i32) {
        match key {
            "mode" => self.mode = v,
            "endMode" => self.end_mode = v,
            "endCount" => self.end_count = v,
            "countdown" => self.countdown = v,
            "interval" => self.interval = v,
            "intervalScheme" => self.interval_scheme = v,
            "speedPct" => self.speed_pct = v,
            "jitterRange" => self.jitter_range = v,
            _ => {}
        }
    }

    pub fn get_int(&self, key: &str, def: i32) -> i32 {
        match key {
            "mode" => self.mode,
            "endMode" => self.end_mode,
            "endCount" => self.end_count,
            "countdown" => self.countdown,
            "interval" => self.interval,
            "intervalScheme" => self.interval_scheme,
            "speedPct" => self.speed_pct,
            "jitterRange" => self.jitter_range,
            _ => def,
        }
    }

    /// 序列化为单行文本（Kotlin 侧只做一次性存取，不参与逻辑）：
    /// `mode=1;endMode=0;endCount=100;countdown=3;interval=100;scheme=1;speed=100;jitter=20;points=x,y,e|x,y,e`
    pub fn to_blob(&self) -> String {
        let pts = self
            .points
            .iter()
            .map(|p| format!("{},{},{}", p.x, p.y, if p.enabled { 1 } else { 0 }))
            .collect::<Vec<_>>()
            .join("|");
        format!(
            "mode={};endMode={};endCount={};countdown={};interval={};scheme={};speed={};jitter={};points={}",
            self.mode,
            self.end_mode,
            self.end_count,
            self.countdown,
            self.interval,
            self.interval_scheme,
            self.speed_pct,
            self.jitter_range,
            pts
        )
    }

    pub fn from_blob(blob: &str) -> Config {
        let mut cfg = Config::default();
        for part in blob.split(';') {
            let part = part.trim();
            if part.is_empty() {
                continue;
            }
            let Some((k, v)) = part.split_once('=') else {
                continue;
            };
            let k = k.trim();
            let v = v.trim();
            if k == "points" {
                cfg.points = parse_points(v);
                continue;
            }
            if let Ok(n) = v.parse::<i32>() {
                cfg.set_int(k, n);
            }
        }
        cfg
    }
}

fn parse_points(s: &str) -> Vec<Point> {
    let s = s.trim();
    if s.is_empty() {
        return Vec::new();
    }
    s.split('|')
        .filter_map(|item| {
            let mut it = item.split(',');
            let x = it.next()?.trim().parse::<i32>().ok()?;
            let y = it.next()?.trim().parse::<i32>().ok()?;
            let e = it.next().unwrap_or("1").trim();
            Some(Point::new(x, y, e != "0"))
        })
        .collect()
}

/// 一步调度的结果。
#[derive(Clone, Copy, Debug)]
pub struct Step {
    pub action: ClickAction,
    /// 实际使用的按压时长（间隔方案 1 会被裁剪）
    pub press_ms: i64,
    /// 实际使用的休眠时长
    pub sleep_ms: i64,
    /// 本次点击在全局序列中的序号（从 0 开始，跨点位不重置）
    pub index: i64,
}

/// 调度状态码。
pub const STATUS_OK: i32 = 0;
pub const STATUS_NEED_POINT: i32 = 1;
pub const STATUS_FINISHED: i32 = 2;

pub struct Core {
    pub cfg: Config,
    engine: Option<Engine>,
    slow_rng: XorWow,
    interval_scheme: i32,
    index: i64,
    rounds: i64,
    cursor: i64,
    click_count: i64,
    running: bool,
    /// next_point 因轮数上限返回 None 时为 true，用于区分“没有可用点位”
    round_limit_hit: bool,
}

impl Default for Core {
    fn default() -> Self {
        Core {
            cfg: Config::default(),
            engine: None,
            slow_rng: XorWow::from_seed_long(0),
            interval_scheme: 1,
            index: 0,
            rounds: 0,
            cursor: -1,
            click_count: 0,
            running: false,
            round_limit_hit: false,
        }
    }
}

impl Core {
    pub fn new() -> Self {
        Core::default()
    }

    pub fn load(&mut self, blob: &str) {
        self.cfg = Config::from_blob(blob);
    }

    pub fn save(&self) -> String {
        self.cfg.to_blob()
    }

    pub fn click_count(&self) -> i64 {
        self.click_count
    }

    pub fn is_running(&self) -> bool {
        self.running
    }

    /// 对应 Kotlin `startEngine()` 的前半段：无可用点位时直接返回 false（不重置状态）。
    pub fn start_task(&mut self, engine_seed: i64, slow_seed: i64) -> bool {
        if !self.cfg.points.iter().any(|p| p.enabled) {
            return false;
        }
        let speed_factor = self.cfg.speed_pct.clamp(25, 400) as f64 / 100.0;
        let jitter = self.cfg.jitter_range.clamp(0, 100);
        let mut engine = Engine::new(
            self.cfg.mode,
            self.cfg.interval as i64,
            engine_seed,
            jitter,
            speed_factor,
        );
        engine.reset();
        self.engine = Some(engine);
        self.interval_scheme = self.cfg.interval_scheme;
        self.slow_rng = XorWow::from_seed_long(slow_seed);
        self.index = 0;
        self.rounds = 0;
        self.cursor = -1;
        self.click_count = 0;
        self.running = true;
        self.round_limit_hit = false;
        true
    }

    pub fn stop_task(&mut self) {
        self.running = false;
    }

    fn end_reached(&self) -> bool {
        match self.cfg.end_mode {
            1 => self.index >= self.cfg.end_count.max(1) as i64,
            2 => self.rounds >= self.cfg.end_count.max(1) as i64,
            _ => false,
        }
    }

    /// 按序号轮询，每点每轮 1 次；跳过未启用的点位；跨轮时轮数 +1。
    fn next_point(&mut self) -> Option<Point> {
        let n = self.cfg.points.len() as i64;
        if n == 0 {
            return None;
        }
        let mut idx = self.cursor;
        let mut steps = 0;
        loop {
            idx = (idx + 1) % n;
            steps += 1;
            if steps > n {
                return None;
            }
            if self.cfg.points[idx as usize].enabled {
                break;
            }
        }
        if self.cursor >= 0 && idx <= self.cursor {
            self.rounds += 1;
            if self.cfg.end_mode == 2 && self.rounds >= self.cfg.end_count.max(1) as i64 {
                self.round_limit_hit = true;
                return None;
            }
        }
        self.cursor = idx;
        Some(self.cfg.points[idx as usize])
    }

    /// 取下一步；返回状态码，`out` 依次写入 [x, y, press, sleep, index, await]。
    pub fn next_step(&mut self, out: &mut [f64; 6]) -> i32 {
        if !self.running {
            return STATUS_FINISHED;
        }
        if self.end_reached() {
            return STATUS_FINISHED;
        }
        self.round_limit_hit = false;
        let Some(pt) = self.next_point() else {
            return if self.round_limit_hit { STATUS_FINISHED } else { STATUS_NEED_POINT };
        };
        let Some(engine) = self.engine.as_mut() else {
            return STATUS_FINISHED;
        };
        let a = engine.next(self.index, (pt.x, pt.y));

        let mut press = a.press_ms;
        let mut sleep = a.sleep_ms;
        if self.interval_scheme == 1 {
            // 整周期在 1..2000ms 内均匀随机；按压压缩到不超过周期，保证手势完整、周期精确等于随机值
            let drawn = (self.slow_rng.next_int_until(2000) + 1) as i64;
            if a.await_completion {
                press = a.press_ms.min((drawn / 2).max(1));
                sleep = drawn - press;
            } else {
                press = a.press_ms.min(drawn);
                sleep = drawn;
            }
        }

        out[0] = a.x as f64;
        out[1] = a.y as f64;
        out[2] = press as f64;
        out[3] = sleep as f64;
        out[4] = self.index as f64;
        out[5] = if a.await_completion { 1.0 } else { 0.0 };

        self.index += 1;
        self.click_count = self.index;
        STATUS_OK
    }
}
