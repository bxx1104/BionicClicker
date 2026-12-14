//! 与原 Kotlin `EngineTest.kt` 一一对应的断言，外加调度器行为测试。
//! 这些用例保证「点击逻辑完全不变」。

use bionic_core::core::{Config, Core, Point, STATUS_OK};
use bionic_core::engine::{BionicEngine, NormalEngine, SuperBionicEngine};

fn pt(x: i32, y: i32) -> (i32, i32) {
    (x, y)
}

#[test]
fn bionic_offset_range_and_press() {
    let mut e = BionicEngine::new(42, 20, 1.0);
    for i in 0..20000 {
        let a = e.next(i % 5000, pt(500, 800));
        assert!(a.x >= 480.0 && a.x <= 520.0, "x out of range: {}", a.x);
        assert!(a.y >= 780.0 && a.y <= 820.0, "y out of range: {}", a.y);
        assert_eq!(100, a.press_ms);
        assert!(!a.await_completion);
    }
}

#[test]
fn bionic_delay_segments() {
    let mut e = BionicEngine::new(7, 20, 1.0);
    for _ in 0..2000 {
        let a0 = e.next(0, pt(0, 0));
        assert!((95..=125).contains(&a0.sleep_ms), "i=0 sleep={}", a0.sleep_ms);
        let a300 = e.next(300, pt(0, 0));
        assert!((125..=155).contains(&a300.sleep_ms), "i=300 sleep={}", a300.sleep_ms);
        let a4200 = e.next(4200, pt(0, 0));
        assert!((495..=525).contains(&a4200.sleep_ms), "i=4200 sleep={}", a4200.sleep_ms);
        let a99999 = e.next(99999, pt(0, 0));
        assert!((495..=525).contains(&a99999.sleep_ms), "i=99999 sleep={}", a99999.sleep_ms);
    }
}

#[test]
fn super_bounds() {
    let mut e = SuperBionicEngine::new(9, 20, 1.0);
    for i in 0..20000 {
        let a = e.next(i, pt(500, 800));
        assert!(a.x >= 478.0 && a.x <= 522.0, "x={}", a.x);
        assert!(a.y >= 778.0 && a.y <= 822.0, "y={}", a.y);
        assert!((55..=160).contains(&a.press_ms), "press={}", a.press_ms);
        assert!(a.sleep_ms >= a.press_ms + 10, "sleep={} press={}", a.sleep_ms, a.press_ms);
        assert!((70..=6000).contains(&a.sleep_ms), "sleep={}", a.sleep_ms);
    }
}

#[test]
fn normal_fixed() {
    let mut e = NormalEngine::new(200, 1.0);
    let a = e.next(3, pt(10, 20));
    assert_eq!(10.0, a.x);
    assert_eq!(20.0, a.y);
    assert_eq!(200, a.sleep_ms);
    assert!(a.await_completion);
}

#[test]
fn bionic_range_and_speed_adjustable() {
    let mut e = BionicEngine::new(3, 0, 2.0);
    for i in 0..500 {
        let a = e.next(i % 300, pt(100, 100));
        assert_eq!(100.0, a.x);
        assert_eq!(100.0, a.y);
        assert!((190..=250).contains(&a.sleep_ms), "sleep={}", a.sleep_ms);
    }
    let mut e2 = BionicEngine::new(4, 50, 1.0);
    for i in 0..2000 {
        let a = e2.next(i % 300, pt(500, 500));
        assert!(a.x >= 450.0 && a.x <= 550.0, "x={}", a.x);
        assert!(a.y >= 450.0 && a.y <= 550.0, "y={}", a.y);
    }
}

#[test]
fn super_range_zero_means_exact() {
    let mut e = SuperBionicEngine::new(5, 0, 1.0);
    for i in 0..500 {
        let a = e.next(i, pt(300, 300));
        assert_eq!(300.0, a.x);
        assert_eq!(300.0, a.y);
    }
}

fn core_with(points: Vec<Point>, mode: i32, scheme: i32) -> Core {
    let mut c = Core::new();
    let mut cfg = Config::default();
    cfg.mode = mode;
    cfg.interval_scheme = scheme;
    cfg.points = points;
    c.load(&cfg.to_blob());
    c
}

#[test]
fn scheduler_round_robin_and_rounds() {
    let mut c = core_with(
        vec![Point::new(100, 200, true), Point::new(300, 400, true), Point::new(500, 600, false)],
        1,
        0,
    );
    assert!(c.start_task(1, 2));
    let mut out = [0f64; 6];
    let mut xs = Vec::new();
    for _ in 0..6 {
        assert_eq!(STATUS_OK, c.next_step(&mut out));
        xs.push(out[0]);
    }
    // 交替访问两个启用点，禁用点被跳过；抖动 ±20 内
    assert!((80.0..=120.0).contains(&xs[0]), "{:?}", xs);
    assert!((280.0..=320.0).contains(&xs[1]), "{:?}", xs);
    assert!((80.0..=120.0).contains(&xs[2]), "{:?}", xs);
    assert!((280.0..=320.0).contains(&xs[3]), "{:?}", xs);
}

#[test]
fn scheduler_needs_point_when_none_enabled() {
    let mut c = core_with(vec![Point::new(1, 1, false)], 0, 0);
    assert!(!c.start_task(1, 2));
    assert!(!c.is_running());
    // 未启动时下一次调用直接判定结束（对应 Kotlin 侧“无点位直接提示并 return”）
    assert_eq!(2, c.next_step(&mut [0f64; 6]));
}

#[test]
fn slow_scheme_interval_within_2s() {
    let mut c = core_with(vec![Point::new(500, 500, true)], 1, 1);
    assert!(c.start_task(11, 22));
    let mut out = [0f64; 6];
    for _ in 0..500 {
        assert_eq!(STATUS_OK, c.next_step(&mut out));
        let sleep = out[3];
        assert!((1..=2000).contains(&(sleep as i64)), "sleep={}", sleep);
        assert!(out[2] <= sleep, "press={} sleep={}", out[2], sleep);
    }
}

#[test]
fn click_count_tracks_steps() {
    let mut c = core_with(vec![Point::new(500, 500, true)], 1, 0);
    assert!(c.start_task(3, 4));
    let mut out = [0f64; 6];
    for _ in 0..3 {
        assert_eq!(STATUS_OK, c.next_step(&mut out));
    }
    assert_eq!(3, c.click_count());
}

#[test]
fn config_blob_roundtrip() {
    let mut cfg = Config::default();
    cfg.mode = 2;
    cfg.end_mode = 1;
    cfg.end_count = 55;
    cfg.points = vec![Point::new(10, 20, true), Point::new(30, 40, false)];
    let blob = cfg.to_blob();
    let back = Config::from_blob(&blob);
    assert_eq!("mode=2;endMode=1;endCount=55;countdown=3;interval=100;scheme=1;speed=100;jitter=20", &blob[..blob.find(";points=").unwrap()]);
    assert_eq!(back.mode, 2);
    assert_eq!(back.end_count, 55);
    assert_eq!(back.points.len(), 2);
    assert!(back.points[0].enabled);
    assert!(!back.points[1].enabled);
}
