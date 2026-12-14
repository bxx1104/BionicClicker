//! 与 Kotlin `kotlin.random.Random(seed)` 逐位一致的随机源。
//!
//! Kotlin/JVM 的带种子随机数用的是 Marsaglia "xorwow" 算法
//! （kotlin-stdlib `libraries/stdlib/src/kotlin/random/XorWowRandom.kt`）。
//! 这里逐行复刻，保证同一个 seed 在 Rust 与 Kotlin 下产生完全相同的序列，
//! 因此点击逻辑里每一次 `nextInt(41)` / `nextDouble()` 的取值顺序都不会变。

#[derive(Clone, Debug)]
pub struct XorWow {
    x: i32,
    y: i32,
    z: i32,
    w: i32,
    v: i32,
    addend: i32,
}

impl XorWow {
    /// 对应 Kotlin `Random(seed: Long)`：`XorWowRandom(seed.toInt(), seed.shr(32).toInt())`。
    pub fn from_seed_long(seed: i64) -> Self {
        Self::from_pair(seed as i32, (seed >> 32) as i32)
    }

    /// 对应 Kotlin `XorWowRandom(seed1: Int, seed2: Int)`，含构造时丢弃 64 个值的预热。
    pub fn from_pair(seed1: i32, seed2: i32) -> Self {
        let mut s = XorWow {
            x: seed1,
            y: seed2,
            z: 0,
            w: 0,
            v: !seed1,
            addend: seed1.wrapping_shl(10) ^ (((seed2 as u32) >> 4) as i32),
        };
        for _ in 0..64 {
            s.next_int();
        }
        s
    }

    pub fn next_int(&mut self) -> i32 {
        let mut t = self.x;
        t ^= ((t as u32) >> 2) as i32;
        self.x = self.y;
        self.y = self.z;
        self.z = self.w;
        let v0 = self.v;
        self.w = v0;
        t = (t ^ t.wrapping_shl(1)) ^ v0 ^ v0.wrapping_shl(4);
        self.v = t;
        self.addend = self.addend.wrapping_add(362437);
        t.wrapping_add(self.addend)
    }

    /// 对应 Kotlin `nextBits(bitCount)` = `nextInt().takeUpperBits(bitCount)`。
    /// 注意 bitCount == 0 时 still 消耗一次 nextInt()（掩码为 0），与 Kotlin 一致。
    pub fn next_bits(&mut self, bit_count: i32) -> i32 {
        let v = self.next_int();
        if bit_count <= 0 {
            0
        } else {
            ((v as u32) >> (32 - bit_count)) as i32
        }
    }

    /// 对应 Kotlin `nextInt(until)` → `nextInt(0, until)`。until 必须为正。
    pub fn next_int_until(&mut self, until: i32) -> i32 {
        debug_assert!(until > 0);
        let n = until;
        if n & n.wrapping_neg() == n {
            // 2 的幂：直接取高位
            let bit_count = 31 - (n as u32).leading_zeros() as i32;
            self.next_bits(bit_count)
        } else {
            loop {
                let bits = ((self.next_int() as u32) >> 1) as i32;
                let v = bits % n;
                if bits.wrapping_sub(v).wrapping_add(n - 1) >= 0 {
                    return v;
                }
            }
        }
    }

    /// 对应 Kotlin `nextDouble()` = `doubleFromParts(nextBits(26), nextBits(27))`，
    /// JVM 实现为 `((hi26.toLong() shl 27) + low27) / 2^53`。
    pub fn next_double(&mut self) -> f64 {
        let hi = self.next_bits(26);
        let lo = self.next_bits(27);
        (((hi as i64) << 27) + (lo as i64)) as f64 / ((1i64 << 53) as f64)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 与 Kotlin 对照用的取样点：同一个 seed 下取值必须完全相同。
    #[test]
    fn deterministic_probe() {
        let mut r = XorWow::from_seed_long(2024);
        let a = r.next_int();
        let b = r.next_int_until(41);
        let c = r.next_double();
        // 仅用于记录当前实现输出，交叉校验见 kotlin 侧 RngDumpTest
        println!("probe: {a} {b} {c}");
        assert!(c >= 0.0 && c < 1.0);
    }

    #[test]
    fn bounds_are_respected() {
        let mut r = XorWow::from_seed_long(7);
        for _ in 0..100_000 {
            let v = r.next_int_until(41);
            assert!((0..41).contains(&v));
            let d = r.next_double();
            assert!((0.0..1.0).contains(&d));
        }
    }
}
