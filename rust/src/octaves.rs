// Each active octave is [xo, yo, zo, frequency, amplitude, persistence].
// Java keeps the original factors even when an intermediate octave is absent.
use crate::improved::{self, Noise};

pub(super) const STRIDE: usize = 6;
pub(super) const MAX_LEVELS: usize = 64;
const SECOND_SCALE: f64 = 1.0181268882175227;

#[inline(always)]
fn wrap(x: f64) -> f64 {
    const PERIOD: f64 = 33_554_432.0;
    x - (x / PERIOD + 0.5).floor() * PERIOD
}

pub(super) struct Stack<'a> {
    pub(super) parameters: &'a [f64],
    pub(super) tables: &'a [i8],
}

impl Stack<'_> {
    fn perlin(&self, xyz: &[f64], out: &mut [f64], work: &mut [f64], scale: f64, neon: bool) {
        let (scaled, values) = work.split_at_mut(xyz.len());
        out.fill(0.0);
        for (params, table) in self.parameters.chunks_exact(STRIDE).zip(self.tables.chunks_exact(256)) {
            let mut noise = Noise {
                permutation: [0; 256],
                origin: [params[0], params[1], params[2]],
            };
            noise.permutation.copy_from_slice(table);
            for (dst, &src) in scaled.iter_mut().zip(xyz) {
                *dst = wrap((src * scale) * params[3]);
            }
            improved::fill(&noise, scaled, values, neon);
            for (sum, &value) in out.iter_mut().zip(values.iter()) {
                // Do not combine the weights or reorder the reduction.
                *sum += (params[4] * value) * params[5];
            }
        }
    }

    // split < 0 selects standalone Perlin. Otherwise split counts first-stack levels.
    pub(super) fn sample(&self, split: i32, factor: f64, data: &mut [f64], neon: bool) {
        let n = data.len() / 9;
        let (xyz, rest) = data.split_at_mut(3 * n);
        let (out, rest) = rest.split_at_mut(n);
        let (other, work) = rest.split_at_mut(n);
        if split < 0 {
            self.perlin(xyz, out, work, 1.0, neon);
            return;
        }
        let (a, b) = self.parameters.split_at(split as usize * STRIDE);
        let (pa, pb) = self.tables.split_at(split as usize * 256);
        Stack { parameters: a, tables: pa }.perlin(xyz, out, work, 1.0, neon);
        Stack { parameters: b, tables: pb }.perlin(xyz, other, work, SECOND_SCALE, neon);
        for (dst, &rhs) in out.iter_mut().zip(other.iter()) {
            *dst = (*dst + rhs) * factor;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn wrap_half_period() {
        assert_eq!(wrap(16_777_216.0), -16_777_216.0);
        assert_eq!(wrap(-16_777_216.0), -16_777_216.0);
        assert_eq!(wrap(-33_554_432.25), -0.25);
    }

    #[test]
    fn two_stacks_and_tail() {
        let params = [1., 2., 3., 0.25, 1., 0.5, 0., 3., 4., 1., -0.25, 0.125];
        let tables: [i8; 512] = std::array::from_fn(|i| (i * 37 + i / 256) as i8);
        let stack = Stack { parameters: &params, tables: &tables };
        let mut data = [0.; 27];
        data[..9].copy_from_slice(&[0., -1.25, 4., 7., 8., 9., -3., 4., 5.]);
        let mut first = data;
        let mut second = data;
        for v in &mut second[..9] { *v *= SECOND_SCALE; }
        Stack { parameters: &params[..6], tables: &tables[..256] }.sample(-1, 1., &mut first, false);
        Stack { parameters: &params[6..], tables: &tables[256..] }.sample(-1, 1., &mut second, false);
        stack.sample(1, 0.75, &mut data, improved::has_neon());
        for i in 9..12 {
            assert_eq!(data[i].to_bits(), ((first[i] + second[i]) * 0.75).to_bits());
        }
    }
}
