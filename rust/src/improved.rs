// Single-octave, three-coordinate ImprovedNoise only. Each lane represents
// a different point, so SIMD never changes the order of a reduction.
use std::ops::{Add, Mul, Sub};

pub(crate) struct Noise {
    pub(crate) permutation: [i8; 256],
    pub(crate) origin: [f64; 3],
}

struct Cell {
    local: [f64; 3],
    dots: [f64; 8],
}

// The high four hashes repeat directions in a specific order.
const GRADIENTS: [[i8; 3]; 16] = [
    [1, 1, 0], [-1, 1, 0], [1, -1, 0], [-1, -1, 0],
    [1, 0, 1], [-1, 0, 1], [1, 0, -1], [-1, 0, -1],
    [0, 1, 1], [0, -1, 1], [0, 1, -1], [0, -1, -1],
    [1, 1, 0], [0, -1, 1], [-1, 1, 0], [0, -1, -1],
];

impl Noise {
    #[inline(always)]
    fn hash(&self, index: usize) -> usize {
        self.permutation[index & 255] as u8 as usize
    }

    #[inline(always)]
    fn cell(&self, point: [f64; 3]) -> Cell {
        let mut base = [0; 3];
        let mut local = [0.0; 3];
        for axis in 0..3 {
            let pos = point[axis] + self.origin[axis];
            let floor = pos.floor();
            base[axis] = floor as i32 as u8 as usize;
            local[axis] = pos - floor;
        }
        let mut dots = [0.0; 8];
        for dx in 0..2 {
            let hx = self.hash(base[0] + dx);
            let x = local[0] - dx as f64;
            for dy in 0..2 {
                let hxy = self.hash(hx + base[1] + dy);
                let y = local[1] - dy as f64;
                for dz in 0..2 {
                    let g = GRADIENTS[self.hash(hxy + base[2] + dz) & 15];
                    let z = local[2] - dz as f64;
                    dots[dx + 2 * dy + 4 * dz] =
                        g[0] as f64 * x + g[1] as f64 * y + g[2] as f64 * z;
                }
            }
        }
        Cell { local, dots }
    }
}

trait Lane: Copy + Add<Output = Self> + Sub<Output = Self> + Mul<Output = Self> {
    fn splat(value: f64) -> Self;
}

impl Lane for f64 {
    #[inline(always)]
    fn splat(value: f64) -> Self { value }
}

#[inline(always)]
fn fade<T: Lane>(t: T) -> T {
    t * t * t * (t * (t * T::splat(6.0) - T::splat(15.0)) + T::splat(10.0))
}

#[inline(always)]
fn lerp<T: Lane>(t: T, a: T, b: T) -> T {
    a + t * (b - a)
}

#[inline(always)]
fn interpolate<T: Lane>(local: [T; 3], d: [T; 8]) -> T {
    let [x, y, z] = local.map(fade);
    let lo = lerp(y, lerp(x, d[0], d[1]), lerp(x, d[2], d[3]));
    let hi = lerp(y, lerp(x, d[4], d[5]), lerp(x, d[6], d[7]));
    lerp(z, lo, hi)
}

#[cfg(target_arch = "aarch64")]
mod neon {
    use super::*;
    use core::arch::aarch64::*;

    #[derive(Clone, Copy)]
    struct Pair(float64x2_t);

    // Only called by the NEON-checked path. Load/store exactly two f64s.
    impl Pair {
        #[inline(always)]
        fn new(a: f64, b: f64) -> Self {
            Self(unsafe { vld1q_f64([a, b].as_ptr()) })
        }
    }

    impl Lane for Pair {
        #[inline(always)]
        fn splat(value: f64) -> Self { Self(unsafe { vdupq_n_f64(value) }) }
    }

    impl Add for Pair {
        type Output = Self;
        #[inline(always)]
        fn add(self, rhs: Self) -> Self { Self(unsafe { vaddq_f64(self.0, rhs.0) }) }
    }

    impl Sub for Pair {
        type Output = Self;
        #[inline(always)]
        fn sub(self, rhs: Self) -> Self { Self(unsafe { vsubq_f64(self.0, rhs.0) }) }
    }

    impl Mul for Pair {
        type Output = Self;
        #[inline(always)]
        fn mul(self, rhs: Self) -> Self { Self(unsafe { vmulq_f64(self.0, rhs.0) }) }
    }

    #[inline(always)]
    pub(super) fn evaluate(a: Cell, b: Cell) -> [f64; 2] {
        let local = std::array::from_fn(|i| Pair::new(a.local[i], b.local[i]));
        let dots = std::array::from_fn(|i| Pair::new(a.dots[i], b.dots[i]));
        let mut result = [0.0; 2];
        unsafe { vst1q_f64(result.as_mut_ptr(), interpolate(local, dots).0) };
        result
    }
}

pub(crate) fn has_neon() -> bool {
    #[cfg(target_arch = "aarch64")]
    { std::arch::is_aarch64_feature_detected!("neon") }
    #[cfg(not(target_arch = "aarch64"))]
    { false }
}

pub(crate) fn fill(noise: &Noise, xyz: &[f64], out: &mut [f64], vector: bool) {
    let n = out.len();
    let cell = |i: usize| noise.cell([xyz[i], xyz[n + i], xyz[2 * n + i]]);
    let mut i = 0;
    if vector && has_neon() {
        #[cfg(target_arch = "aarch64")]
        while i + 1 < n {
            let pair = neon::evaluate(cell(i), cell(i + 1));
            out[i..i + 2].copy_from_slice(&pair);
            i += 2;
        }
    }
    while i < n {
        let c = cell(i);
        out[i] = interpolate(c.local, c.dots);
        i += 1;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lattice_and_period() {
        let noise = Noise { permutation: std::array::from_fn(|i| i as i8), origin: [0.0; 3] };
        let mut out = [0.0; 3];
        fill(&noise, &[0.0, -0.25, 255.75, 0.0, 0.5, 0.5, 0.0, 0.75, 0.75], &mut out, false);
        assert_eq!(out[0], 0.0);
        assert_eq!(out[1].to_bits(), out[2].to_bits());
    }

    #[cfg(target_arch = "aarch64")]
    #[test]
    fn pairs_and_tail_match_scalar() {
        assert!(has_neon());
        let noise = Noise {
            permutation: std::array::from_fn(|i| (73 * i + 11) as i8),
            origin: [32.7, 0.56, 81.94],
        };
        let xyz: [f64; 771] = std::array::from_fn(|i| (i as f64 - 385.0) / 13.0);
        let mut scalar = [0.0; 257];
        let mut vector = scalar;
        fill(&noise, &xyz, &mut scalar, false);
        fill(&noise, &xyz, &mut vector, true);
        assert_eq!(scalar.map(f64::to_bits), vector.map(f64::to_bits));
    }
}
