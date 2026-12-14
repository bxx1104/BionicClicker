//! 交叉校验：与 Kotlin 1.9.24 `kotlin.random.Random(seed)` 输出逐位一致。
//! 期望值由 Kotlin 侧 RngDumpTest 生成（seed=2024 / seed=123456789）。

use bionic_core::rng::XorWow;

#[test]
fn matches_kotlin_sequence() {
    let mut r = XorWow::from_seed_long(2024);
    assert_eq!(-1950186107, r.next_int());
    assert_eq!(6, r.next_int_until(41));
    assert_eq!(27, r.next_int_until(31));
    assert!((r.next_double() - 0.6807042836045919).abs() < 1e-15);
    assert_eq!(788007043, r.next_int());
    assert_eq!(10, r.next_int_until(41));
    assert_eq!(26, r.next_int_until(31));
    assert!((r.next_double() - 0.46046226260954903).abs() < 1e-15);
    assert_eq!(-1827383461, r.next_int());
    assert_eq!(39, r.next_int_until(41));
    assert_eq!(13, r.next_int_until(31));
}

#[test]
fn matches_kotlin_bounded_2000() {
    let mut r = XorWow::from_seed_long(123456789);
    assert_eq!(1630, r.next_int_until(2000));
    assert_eq!(550, r.next_int_until(2000));
    assert_eq!(934, r.next_int_until(2000));
    assert_eq!(1544, r.next_int_until(2000));
    assert_eq!(539, r.next_int_until(2000));
}
