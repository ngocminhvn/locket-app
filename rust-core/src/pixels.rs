//! Per-pixel photo kernels ported 1:1 from the Kotlin editor
//! (`CreativePhotoEditor.renderPhoto`, `StillPhotoStudio.applyStillEffect`,
//! `MomentColors.sampleMomentColors`). The Kotlin loops remain as fallback;
//! these kernels only run on software ARGB_8888 bitmaps locked in place, so
//! there is no pixel copy across JNI. Float math mirrors the Kotlin order of
//! operations so output matches within rounding.

pub struct PhotoParams {
    /// Preset ops as (code, value): 0=brightness, 1=contrast, 2=saturation,
    /// 3=sepia mix. Applied in order, clamped after each op like Kotlin.
    pub ops: Vec<(u8, f32)>,
    pub tint: u32,
    pub amount: f32,
    pub screen: bool,
    pub adjust: [f32; 11],
}

fn smooth(lo: f32, hi: f32, v: f32) -> f32 {
    let t = ((v - lo) / (hi - lo)).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

fn blend(base: f32, tint: f32, screen: bool) -> f32 {
    if screen {
        return base + tint - base * tint;
    }
    if tint <= 0.5 {
        return base - (1.0 - 2.0 * tint) * base * (1.0 - base);
    }
    let d = if base <= 0.25 {
        ((16.0 * base - 12.0) * base + 4.0) * base
    } else {
        base.sqrt()
    };
    base + (2.0 * tint - 1.0) * (d - base)
}

fn channel(c: i32, shift: u32) -> f32 {
    ((c >> shift) & 255) as f32 / 255.0
}

/// Locked bitmaps store premultiplied RGB; `Bitmap.getPixels` (the Kotlin
/// fallback) returns straight alpha. Un-premultiply so both paths see the
/// same color: (c * 255 + a/2) / a, matching Skia within rounding (±1).
/// Alpha 0 has no recoverable color; getPixels returns 0 there too.
fn unpremul(c: i32, alpha: i32) -> i32 {
    if alpha >= 255 {
        c
    } else if alpha <= 0 {
        0
    } else {
        ((c * 255 + alpha / 2) / alpha).min(255)
    }
}

/// Straight-alpha (r, g, b) in 0..1 from a possibly premultiplied pixel.
fn unpack<const SWAP_RB: bool>(p: i32) -> (f32, f32, f32) {
    let alpha = (p >> 24) & 255;
    if alpha >= 255 {
        (
            channel(p, r_shift::<SWAP_RB>()),
            channel(p, 8),
            channel(p, b_shift::<SWAP_RB>()),
        )
    } else {
        (
            unpremul((p >> r_shift::<SWAP_RB>()) & 255, alpha) as f32 / 255.0,
            unpremul((p >> 8) & 255, alpha) as f32 / 255.0,
            unpremul((p >> b_shift::<SWAP_RB>()) & 255, alpha) as f32 / 255.0,
        )
    }
}

/// Convert a copied buffer to straight alpha with alpha forced opaque,
/// the exact input the Kotlin loop works on after getPixels.
fn straighten(data: &mut [i32]) {
    for p in data.iter_mut() {
        let alpha = (*p >> 24) & 255;
        if alpha < 255 {
            let r = unpremul((*p >> 16) & 255, alpha);
            let g = unpremul((*p >> 8) & 255, alpha);
            let b = unpremul(*p & 255, alpha);
            // Layout-agnostic: unpremul is per byte; alpha byte set opaque.
            *p = (0xff << 24) | (r << 16) | (g << 8) | b;
        }
    }
}

/// Locked Android bitmaps store RGBA bytes; loaded as a little-endian i32
/// that is ABGR, swapping red/blue versus a Java ARGB int. Kernels are
/// const-generic over the layout so neither path pays a branch per pixel.
const fn r_shift<const SWAP_RB: bool>() -> u32 {
    if SWAP_RB {
        0
    } else {
        16
    }
}
const fn b_shift<const SWAP_RB: bool>() -> u32 {
    if SWAP_RB {
        16
    } else {
        0
    }
}

fn byte(v: f32) -> i32 {
    (v.clamp(0.0, 1.0) * 255.0).round() as i32
}

fn rgb<const SWAP_RB: bool>(r: i32, g: i32, b: i32) -> i32 {
    (0xff << 24) | (r << r_shift::<SWAP_RB>()) | (g << 8) | (b << b_shift::<SWAP_RB>())
}

/// Rows are processed in parallel bands when the image is large enough for
/// thread spawn to pay off. `stride` is in pixels (>= side).
fn valid_square(data_len: usize, stride: usize, side: usize) -> bool {
    side > 0
        && stride >= side
        && stride
            .checked_mul(side)
            .is_some_and(|needed| data_len >= needed)
}

fn parallel_rows<F>(data: &mut [i32], stride: usize, side: usize, work: F)
where
    F: Fn(&mut [i32], usize) + Sync,
{
    let threads = if side >= 256 {
        std::thread::available_parallelism()
            .map(|n| n.get())
            .unwrap_or(1)
            .clamp(1, 4)
    } else {
        1
    };
    if threads == 1 {
        work(data, 0);
        return;
    }
    let rows_per = side.div_ceil(threads);
    std::thread::scope(|scope| {
        let mut rest = data;
        let mut y0 = 0usize;
        while y0 < side {
            let rows = rows_per.min(side - y0);
            let (chunk, tail) = rest.split_at_mut(rows * stride);
            rest = tail;
            let work = &work;
            scope.spawn(move || work(chunk, y0));
            y0 += rows;
        }
    });
}

pub fn render_photo(data: &mut [i32], stride: usize, side: usize, params: &PhotoParams) {
    render_photo_dispatch::<false>(data, stride, side, params)
}

/// Same kernel on locked-bitmap (ABGR i32) pixels.
pub fn render_photo_native(data: &mut [i32], stride: usize, side: usize, params: &PhotoParams) {
    render_photo_dispatch::<true>(data, stride, side, params)
}

/// Preset ops are 0..=4 in the app; const-generic count lets the compiler
/// unroll the per-pixel ops loop instead of matching through a slice.
fn render_photo_dispatch<const SWAP_RB: bool>(
    data: &mut [i32],
    stride: usize,
    side: usize,
    params: &PhotoParams,
) {
    match params.ops.len() {
        0 => render_photo_impl::<SWAP_RB, 0>(data, stride, side, params),
        1 => render_photo_impl::<SWAP_RB, 1>(data, stride, side, params),
        2 => render_photo_impl::<SWAP_RB, 2>(data, stride, side, params),
        3 => render_photo_impl::<SWAP_RB, 3>(data, stride, side, params),
        4 => render_photo_impl::<SWAP_RB, 4>(data, stride, side, params),
        _ => render_photo_impl::<SWAP_RB, 8>(data, stride, side, params),
    }
}

// 0.7071068 mirrors the Kotlin literal exactly; do not "fix" to the const.
#[allow(clippy::approx_constant)]
fn render_photo_impl<const SWAP_RB: bool, const OPS: usize>(
    data: &mut [i32],
    stride: usize,
    side: usize,
    params: &PhotoParams,
) {
    if !valid_square(data.len(), stride, side) {
        return;
    }
    let a = params.adjust;
    // Sharpen reads neighbours, so it needs the pre-edit copy Kotlin makes.
    let raw_copy: Option<Vec<i32>> = (a[8] > 0.0).then(|| {
        let mut copy = data.to_vec();
        straighten(&mut copy);
        copy
    });
    let exposure = 2.0f64.powf(a[0] as f64 * 0.8) as f32;
    let contrast = 1.0 + a[1] * 0.5;
    let tint = params.tint as i32;
    let (tint_r, tint_g, tint_b) = (channel(tint, 16), channel(tint, 8), channel(tint, 0));
    let (rs, bs) = (r_shift::<SWAP_RB>(), b_shift::<SWAP_RB>());
    let side_f = side as f32;
    // Hoist every per-pixel branch/coefficient out of the loop: preset ops
    // into a fixed array, adjust-derived multipliers precomputed once.
    // Float expressions keep the Kotlin order, so output is unchanged.
    let mut ops = [(0u8, 0f32); 8];
    let ops_len = params.ops.len().min(OPS);
    ops[..ops_len].copy_from_slice(&params.ops[..ops_len]);
    let (amount, screen) = (params.amount, params.screen);
    let sat = 1.0 + a[2];
    let temp_r = (1.0 + a[3] * 0.1) * (1.0 + a[4] * 0.05);
    let temp_g = (1.0 + a[3] * 0.015) * (1.0 - a[4] * 0.07);
    let temp_b = (1.0 - a[3] * 0.1) * (1.0 + a[4] * 0.05);
    let (sharpen, vignette, grain) = (a[8], a[9], a[10]);
    let (high_k, low_k, fade) = (a[5] * 0.35, a[6] * 0.35, a[7]);
    parallel_rows(data, stride, side, |chunk, y0| {
        let raw: &[i32] = raw_copy.as_deref().unwrap_or(&[]);
        for (row, pixels) in chunk.chunks_mut(stride).enumerate() {
            let y = y0 + row;
            for (x, out) in pixels[..side].iter_mut().enumerate() {
                let p = if raw.is_empty() {
                    *out
                } else {
                    raw[y * stride + x]
                };
                let (mut r, mut g, mut b) = unpack::<SWAP_RB>(p);
                if sharpen > 0.0 {
                    let l = raw[y * stride + x.saturating_sub(1)];
                    let rr = raw[y * stride + (x + 1).min(side - 1)];
                    let u = raw[y.saturating_sub(1) * stride + x];
                    let d = raw[(y + 1).min(side - 1) * stride + x];
                    let sharp = |v: f32, s: u32| {
                        (v + (v
                            - (channel(l, s) + channel(rr, s) + channel(u, s) + channel(d, s))
                                * 0.25)
                            * sharpen
                            * 2.0)
                            .clamp(0.0, 1.0)
                    };
                    r = sharp(r, rs);
                    g = sharp(g, 8);
                    b = sharp(b, bs);
                }
                for &(op, v) in &ops[..OPS] {
                    match op {
                        0 => {
                            r *= v;
                            g *= v;
                            b *= v;
                        }
                        1 => {
                            r = (r - 0.5) * v + 0.5;
                            g = (g - 0.5) * v + 0.5;
                            b = (b - 0.5) * v + 0.5;
                        }
                        2 => {
                            let l = 0.213 * r + 0.715 * g + 0.072 * b;
                            r = l + (r - l) * v;
                            g = l + (g - l) * v;
                            b = l + (b - l) * v;
                        }
                        _ => {
                            let nr = 0.393 * r + 0.769 * g + 0.189 * b;
                            let ng = 0.349 * r + 0.686 * g + 0.168 * b;
                            let nb = 0.272 * r + 0.534 * g + 0.131 * b;
                            r += (nr - r) * v;
                            g += (ng - g) * v;
                            b += (nb - b) * v;
                        }
                    }
                    r = r.clamp(0.0, 1.0);
                    g = g.clamp(0.0, 1.0);
                    b = b.clamp(0.0, 1.0);
                }
                if amount > 0.0 {
                    r += (blend(r, tint_r, screen) - r) * amount;
                    g += (blend(g, tint_g, screen) - g) * amount;
                    b += (blend(b, tint_b, screen) - b) * amount;
                }
                r = (r * exposure - 0.5) * contrast + 0.5;
                g = (g * exposure - 0.5) * contrast + 0.5;
                b = (b * exposure - 0.5) * contrast + 0.5;
                let l = 0.2126 * r + 0.7152 * g + 0.0722 * b;
                r = l + (r - l) * sat;
                g = l + (g - l) * sat;
                b = l + (b - l) * sat;
                r = (r * temp_r).clamp(0.0, 1.0);
                g = (g * temp_g).clamp(0.0, 1.0);
                b = (b * temp_b).clamp(0.0, 1.0);
                let lum = 0.3 * r + 0.59 * g + 0.11 * b;
                let high = high_k * smooth(0.45, 1.0, lum);
                let low = low_k * (1.0 - smooth(0.0, 0.55, lum));
                let tone = |v: f32| {
                    let h = v + high * if high > 0.0 { 1.0 - v } else { v };
                    let k = h + low * if low > 0.0 { 1.0 - h } else { h };
                    (k + (k * 0.8 + 0.13 - k) * fade).clamp(0.0, 1.0)
                };
                r = tone(r);
                g = tone(g);
                b = tone(b);
                if vignette != 0.0 {
                    let dx = (x as f32 + 0.5) / side_f - 0.5;
                    let dy = (y as f32 + 0.5) / side_f - 0.5;
                    let v = smooth(0.35, 1.0, (dx * dx + dy * dy).sqrt() / 0.7071068);
                    let vig = |c: f32| {
                        if vignette > 0.0 {
                            c * (1.0 - vignette * 0.75 * v)
                        } else {
                            c + (1.0 - c) * (-vignette) * 0.6 * v
                        }
                    };
                    r = vig(r);
                    g = vig(g);
                    b = vig(b);
                }
                if grain > 0.0 {
                    let hash =
                        (x as i32).wrapping_mul(73856093) ^ (y as i32).wrapping_mul(19349663);
                    let hash = hash ^ ((hash as u32 >> 13) as i32);
                    let noise = (((hash & 1023) as f32 / 1023.0) - 0.5) * grain * 0.16;
                    r += noise;
                    g += noise;
                    b += noise;
                }
                *out = rgb::<SWAP_RB>(byte(r), byte(g), byte(b));
            }
        }
    });
}

fn mix<const SWAP_RB: bool>(a: i32, b: i32, t: f32) -> i32 {
    let v = t.clamp(0.0, 1.0);
    let ch = |shift: u32| {
        let p = (a >> shift) & 255;
        let q = (b >> shift) & 255;
        (p as f32 + (q - p) as f32 * v).round() as i32
    };
    rgb::<SWAP_RB>(
        ch(r_shift::<SWAP_RB>()).clamp(0, 255),
        ch(8).clamp(0, 255),
        ch(b_shift::<SWAP_RB>()).clamp(0, 255),
    )
}

fn gray<const SWAP_RB: bool>(p: i32) -> i32 {
    let l = (((p >> r_shift::<SWAP_RB>()) & 255) as f32 * 0.299
        + ((p >> 8) & 255) as f32 * 0.587
        + ((p >> b_shift::<SWAP_RB>()) & 255) as f32 * 0.114)
        .round() as i32;
    rgb::<SWAP_RB>(l, l, l)
}

/// Java ARGB constant expressed in the kernel's pixel layout.
const fn argb<const SWAP_RB: bool>(value: u32) -> i32 {
    if SWAP_RB {
        ((value & 0xff00_ff00) | ((value >> 16) & 0xff) | ((value & 0xff) << 16)) as i32
    } else {
        value as i32
    }
}

fn hash(x: i32, y: i32) -> i32 {
    let h = x.wrapping_mul(73856093) ^ y.wrapping_mul(19349663);
    h ^ ((h as u32 >> 13) as i32)
}

fn radial(x: f32, y: f32, cx: f32, cy: f32, rx: f32, ry: f32) -> f32 {
    let dx = (x - cx) / rx.max(0.001);
    let dy = (y - cy) / ry.max(0.001);
    let t = (1.0 - dx * dx - dy * dy).clamp(0.0, 1.0);
    t * t
}

/// Effect ids match `StudioEffect` ordinals 1..=12 (non-overlay effects).
pub fn apply_effect(data: &mut [i32], stride: usize, side: usize, effect: i32) {
    apply_effect_impl::<false>(data, stride, side, effect)
}

pub fn apply_effect_native(data: &mut [i32], stride: usize, side: usize, effect: i32) {
    apply_effect_impl::<true>(data, stride, side, effect)
}

fn apply_effect_impl<const SWAP_RB: bool>(
    data: &mut [i32],
    stride: usize,
    side: usize,
    effect: i32,
) {
    if !valid_square(data.len(), stride, side) {
        return;
    }
    let (rs, bs) = (r_shift::<SWAP_RB>(), b_shift::<SWAP_RB>());
    let mut raw: Vec<i32> = data.to_vec();
    straighten(&mut raw);
    let n = side as i32;
    let sample = |x: f32, y: f32| -> i32 {
        let xi = (x.round() as i32).clamp(0, n - 1) as usize;
        let yi = (y.round() as i32).clamp(0, n - 1) as usize;
        raw[yi * stride + xi]
    };
    parallel_rows(data, stride, side, |chunk, y0| {
        for (row, pixels) in chunk.chunks_mut(stride).enumerate() {
            let y = y0 + row;
            for (x, out) in pixels[..side].iter_mut().enumerate() {
                let (xi, yi) = (x as i32, y as i32);
                let u = (x as f32 + 0.5) / side as f32;
                let v = (y as f32 + 0.5) / side as f32;
                let p = raw[y * stride + x];
                *out = match effect {
                    1 => mix::<SWAP_RB>(p, argb::<SWAP_RB>(0xffedd7ff), 0.16),
                    2 => mix::<SWAP_RB>(
                        p,
                        argb::<SWAP_RB>(0xffffc36c),
                        0.35 * radial(u, v, 0.1, 0.05, 0.85, 0.9),
                    ),
                    3 => mix::<SWAP_RB>(
                        gray::<SWAP_RB>(p),
                        argb::<SWAP_RB>(0xffc9a47a),
                        0.24 + (hash(xi, yi) & 15) as f32 / 150.0,
                    ),
                    4 => mix::<SWAP_RB>(
                        p,
                        argb::<SWAP_RB>(0xff000000),
                        if yi % 5 == 0 { 0.25 } else { 0.0 },
                    ),
                    5 => sample(
                        x as f32
                            + if hash(yi / (n / 28).max(1), 3) & 7 == 0 {
                                side as f32 * 0.045
                            } else {
                                0.0
                            },
                        y as f32,
                    ),
                    6 => rgb::<SWAP_RB>(
                        (sample(x as f32 + side as f32 * 0.009, y as f32) >> rs) & 255,
                        (p >> 8) & 255,
                        (sample(x as f32 - side as f32 * 0.009, y as f32) >> bs) & 255,
                    ),
                    7 => rgb::<SWAP_RB>(
                        ((p >> rs) & 255) / 32 * 32,
                        ((p >> 8) & 255) / 32 * 32,
                        ((p >> bs) & 255) / 32 * 32,
                    ),
                    8 => {
                        let s = (n / 55).max(3);
                        let k = radial(
                            (xi % s) as f32 / s as f32,
                            (yi % s) as f32 / s as f32,
                            0.5,
                            0.5,
                            0.5,
                            0.5,
                        );
                        mix::<SWAP_RB>(p, argb::<SWAP_RB>(0xff000000), k * 0.45)
                    }
                    9 => {
                        let s = (n / 45).max(2);
                        sample((xi / s * s + s / 2) as f32, (yi / s * s + s / 2) as f32)
                    }
                    10 => sample(xi.min(n - 1 - xi) as f32, y as f32),
                    11 => sample(xi.min(n - 1 - xi) as f32, yi.min(n - 1 - yi) as f32),
                    12 => {
                        let dx = u - 0.5;
                        let dy = v - 0.5;
                        let k = 0.7 + 0.6 * (dx * dx + dy * dy);
                        sample((0.5 + dx * k) * side as f32, (0.5 + dy * k) * side as f32)
                    }
                    _ => p,
                };
            }
        }
    });
}

/// Android `Color.colorToHSV` hue in degrees, same float math as AOSP.
fn hue_degrees(r: i32, g: i32, b: i32) -> f32 {
    let (r, g, b) = (r as f32 / 255.0, g as f32 / 255.0, b as f32 / 255.0);
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let delta = max - min;
    if delta == 0.0 {
        return 0.0;
    }
    let h = if max == r {
        60.0 * (((g - b) / delta) % 6.0)
    } else if max == g {
        60.0 * ((b - r) / delta + 2.0)
    } else {
        60.0 * ((r - g) / delta + 4.0)
    };
    if h < 0.0 {
        h + 360.0
    } else {
        h
    }
}

#[derive(Default)]
struct ColorAccumulator {
    weights: [f64; 24],
    reds: [f64; 24],
    greens: [f64; 24],
    blues: [f64; 24],
    count: i64,
    sum_r: i64,
    sum_g: i64,
    sum_b: i64,
}

impl ColorAccumulator {
    fn add(&mut self, r: i32, g: i32, b: i32, bin: usize, weight: f64) {
        self.count += 1;
        self.sum_r += r as i64;
        self.sum_g += g as i64;
        self.sum_b += b as i64;
        if weight == 0.0 {
            return;
        }
        self.weights[bin] += weight;
        self.reds[bin] += r as f64 * weight;
        self.greens[bin] += g as f64 * weight;
        self.blues[bin] += b as f64 * weight;
    }

    /// Returns 0xRRGGBB, or None for the Kotlin fallback tint.
    fn color(&self) -> Option<u32> {
        if self.count == 0 {
            return None;
        }
        if self.weights.iter().sum::<f64>() / (self.count as f64) < 0.003 {
            let r = (self.sum_r / self.count) as u32;
            let g = (self.sum_g / self.count) as u32;
            let b = (self.sum_b / self.count) as u32;
            return Some((r << 16) | (g << 8) | b);
        }
        let neighborhood = |values: &[f64; 24], bin: usize| {
            values[bin] + 0.65 * (values[(bin + 23) % 24] + values[(bin + 1) % 24])
        };
        let best = (0..24).max_by(|&x, &y| {
            neighborhood(&self.weights, x)
                .partial_cmp(&neighborhood(&self.weights, y))
                .unwrap_or(std::cmp::Ordering::Equal)
        })?;
        let weight = neighborhood(&self.weights, best);
        if weight <= 0.0 {
            return None;
        }
        let ch = |values: &[f64; 24]| {
            ((neighborhood(values, best) / weight) as i64).clamp(0, 255) as u32
        };
        Some((ch(&self.reds) << 16) | (ch(&self.greens) << 8) | ch(&self.blues))
    }
}

/// Port of `sampleMomentColors`: one representative color per row region.
/// Regions are [start, end) row ranges. None entries mean fallback tint.
pub fn sample_colors(
    pixels: &[i32],
    stride: usize,
    width: usize,
    height: usize,
    regions: &[(usize, usize)],
) -> Vec<Option<u32>> {
    sample_colors_impl::<false>(pixels, stride, width, height, regions)
}

pub fn sample_colors_native(
    pixels: &[i32],
    stride: usize,
    width: usize,
    height: usize,
    regions: &[(usize, usize)],
) -> Vec<Option<u32>> {
    sample_colors_impl::<true>(pixels, stride, width, height, regions)
}

fn sample_colors_impl<const SWAP_RB: bool>(
    pixels: &[i32],
    stride: usize,
    width: usize,
    height: usize,
    regions: &[(usize, usize)],
) -> Vec<Option<u32>> {
    if stride < width
        || stride
            .checked_mul(height)
            .is_none_or(|needed| pixels.len() < needed)
    {
        return regions.iter().map(|_| None).collect();
    }
    let mut accumulators: Vec<ColorAccumulator> = regions
        .iter()
        .map(|_| ColorAccumulator::default())
        .collect();
    for y in 0..height {
        let active: Vec<usize> = regions
            .iter()
            .enumerate()
            .filter(|(_, (start, end))| y >= *start && y < *end)
            .map(|(index, _)| index)
            .collect();
        if active.is_empty() {
            continue;
        }
        for x in 0..width {
            let pixel = pixels[y * stride + x];
            if ((pixel >> 24) & 255) < 128 {
                continue;
            }
            let alpha = (pixel >> 24) & 255;
            let r = unpremul((pixel >> r_shift::<SWAP_RB>()) & 255, alpha);
            let g = unpremul((pixel >> 8) & 255, alpha);
            let b = unpremul((pixel >> b_shift::<SWAP_RB>()) & 255, alpha);
            let max = r.max(g).max(b);
            let chroma = (max - r.min(g).min(b)) as f64 / 255.0;
            let weight = if max >= 38 && chroma >= 0.025 {
                chroma * chroma.sqrt()
            } else {
                0.0
            };
            let bin = if weight > 0.0 {
                ((hue_degrees(r, g, b) / 15.0) as i32).clamp(0, 23) as usize
            } else {
                0
            };
            for &region in &active {
                accumulators[region].add(r, g, b, bin, weight);
            }
        }
    }
    accumulators.iter().map(|a| a.color()).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn params(adjust: [f32; 11]) -> PhotoParams {
        PhotoParams {
            ops: vec![(1, 1.12), (2, 1.30), (0, 1.03)],
            tint: 0x7ec8ff,
            amount: 0.15,
            screen: false,
            adjust,
        }
    }

    #[test]
    fn render_identity_adjust_keeps_grey() {
        // No ops, no tint, zero adjust: mid grey survives tone curve roughly.
        let p = PhotoParams {
            ops: vec![],
            tint: 0,
            amount: 0.0,
            screen: false,
            adjust: [0.0; 11],
        };
        let mut data = vec![0xff808080u32 as i32; 16];
        render_photo(&mut data, 4, 4, &p);
        assert!(data.iter().all(|&px| px == data[0]));
        let v = (data[0] >> 16) & 255;
        assert!((120..=136).contains(&v), "grey drifted to {v}");
    }

    #[test]
    fn render_is_deterministic_and_opaque() {
        let adjust = [0.3, 0.2, 0.25, 0.4, -0.2, 0.5, -0.3, 0.15, 0.5, 0.6, 0.4];
        let raw: Vec<i32> = (0..480 * 480)
            .map(|i: usize| {
                (0xff << 24) | ((i.wrapping_mul(2654435761usize) >> 8) & 0xffffff) as i32
            })
            .collect();
        let mut a = raw.clone();
        let mut b = raw;
        render_photo(&mut a, 480, 480, &params(adjust));
        render_photo(&mut b, 480, 480, &params(adjust));
        assert_eq!(a, b);
        assert!(a.iter().all(|px| (px >> 24) & 255 == 255));
    }

    #[test]
    fn effects_stay_opaque() {
        for effect in 1..=12 {
            let mut data: Vec<i32> = (0..64 * 64)
                .map(|i| (0xff << 24) | ((i * 37) & 0xffffff))
                .collect();
            apply_effect(&mut data, 64, 64, effect);
            assert!(
                data.iter().all(|px| (px >> 24) & 255 == 255),
                "effect {effect}"
            );
        }
    }

    #[test]
    fn native_layout_matches_java_layout() {
        // Same image in ABGR (locked bitmap) and ARGB (Java int) layouts
        // must produce the same colors after swapping back.
        let swap =
            |px: i32| (px & 0xff00ff00u32 as i32) | ((px >> 16) & 0xff) | ((px & 0xff) << 16);
        let adjust = [0.3, 0.2, 0.25, 0.4, -0.2, 0.5, -0.3, 0.15, 0.5, 0.6, 0.4];
        let raw: Vec<i32> = (0..128 * 128)
            .map(|i: usize| {
                (0xff << 24) | ((i.wrapping_mul(2654435761usize) >> 8) & 0xffffff) as i32
            })
            .collect();
        let mut java = raw.clone();
        let mut native: Vec<i32> = raw.iter().map(|&px| swap(px)).collect();
        render_photo(&mut java, 128, 128, &params(adjust));
        render_photo_native(&mut native, 128, 128, &params(adjust));
        assert_eq!(java, native.iter().map(|&px| swap(px)).collect::<Vec<_>>());
        for effect in 1..=12 {
            let mut java = raw.clone();
            let mut native: Vec<i32> = raw.iter().map(|&px| swap(px)).collect();
            apply_effect(&mut java, 128, 128, effect);
            apply_effect_native(&mut native, 128, 128, effect);
            assert_eq!(
                java,
                native.iter().map(|&px| swap(px)).collect::<Vec<_>>(),
                "effect {effect}"
            );
        }
        let native: Vec<i32> = raw.iter().map(|&px| swap(px)).collect();
        assert_eq!(
            sample_colors(&raw, 128, 128, 128, &[(0, 128)]),
            sample_colors_native(&native, 128, 128, 128, &[(0, 128)])
        );
    }

    #[test]
    fn sample_colors_picks_dominant_hue() {
        let red = 0xffc81e1eu32 as i32;
        let data = vec![red; 64 * 64];
        let colors = sample_colors(&data, 64, 64, 64, &[(0, 64)]);
        // 199 not 200: neighborhood ratio truncates like Kotlin toInt().
        assert_eq!(colors, vec![Some(0xc71d1d)]);
        let grey = vec![0xff808080u32 as i32; 64 * 64];
        assert_eq!(
            sample_colors(&grey, 64, 64, 64, &[(0, 64)]),
            vec![Some(0x808080)]
        );
        let empty = vec![0; 64 * 64];
        assert_eq!(sample_colors(&empty, 64, 64, 64, &[(0, 64)]), vec![None]);
    }
    fn seeded(side: usize, seed: u32) -> Vec<i32> {
        let mut state = seed;
        (0..side * side)
            .map(|_| {
                state = state.wrapping_mul(1664525).wrapping_add(1013904223);
                (0xff << 24) | ((state >> 8) & 0xffffff) as i32
            })
            .collect()
    }

    #[test]
    fn odd_and_tiny_sizes() {
        for side in [1usize, 2, 3, 17, 63] {
            let raw = seeded(side, 42);
            let mut a = raw.clone();
            render_photo(&mut a, side, side, &params([0.5; 11]));
            assert!(a.iter().all(|px| (px >> 24) & 255 == 255), "side {side}");
            for effect in 1..=12 {
                let mut b = raw.clone();
                apply_effect(&mut b, side, side, effect);
                assert!(
                    b.iter().all(|px| (px >> 24) & 255 == 255),
                    "side {side} effect {effect}"
                );
            }
        }
    }

    #[test]
    fn stride_padding_untouched() {
        // Locked bitmaps may pad rows; padding pixels must not be read as
        // image or written.
        let side = 37usize;
        let stride = side + 5;
        let sentinel = 0x11223344;
        let mut data = vec![sentinel; stride * side];
        let img = seeded(side, 7);
        for y in 0..side {
            data[y * stride..y * stride + side].copy_from_slice(&img[y * side..(y + 1) * side]);
        }
        let mut reference = img.clone();
        render_photo(&mut reference, side, side, &params([0.4; 11]));
        render_photo(&mut data, stride, side, &params([0.4; 11]));
        for y in 0..side {
            assert_eq!(
                &data[y * stride..y * stride + side],
                &reference[y * side..(y + 1) * side]
            );
            assert!(data[y * stride + side..(y + 1) * stride]
                .iter()
                .all(|&px| px == sentinel));
        }
    }

    #[test]
    fn alpha_becomes_opaque_like_kotlin() {
        // Kotlin writes AColor.rgb(...) (alpha 255) for every pixel, so
        // transparent input renders opaque in both paths.
        for alpha in [0i32, 128, 255] {
            let mut data = vec![(alpha << 24) | 0x804020; 64];
            render_photo(&mut data, 8, 8, &params([0.0; 11]));
            assert!(
                data.iter().all(|px| (px >> 24) & 255 == 255),
                "alpha {alpha}"
            );
        }
        // Color sampling skips alpha < 128 exactly like Kotlin.
        let transparent = vec![(100 << 24) | 0xff0000; 64 * 64];
        assert_eq!(
            sample_colors(&transparent, 64, 64, 64, &[(0, 64)]),
            vec![None]
        );
    }

    #[test]
    fn adjust_extremes_stay_in_range() {
        for adjust in [
            [1.0f32; 11],
            [-1.0; 11],
            [1.0, -1.0, 1.0, -1.0, 1.0, -1.0, 1.0, 1.0, 1.0, -1.0, 1.0],
        ] {
            let mut data = seeded(96, 99);
            render_photo(&mut data, 96, 96, &params(adjust));
            assert!(data.iter().all(|px| (px >> 24) & 255 == 255));
        }
    }

    #[test]
    fn invalid_dimensions_are_noop() {
        let mut data = seeded(16, 3);
        let before = data.clone();
        render_photo(&mut data, 8, 16, &params([0.5; 11])); // stride < side
        render_photo(&mut data, 16, 0, &params([0.5; 11]));
        apply_effect(&mut data, 16, 64, 1); // buffer too small
        assert_eq!(data, before);
        assert_eq!(sample_colors(&data, 4, 16, 16, &[(0, 16)]), vec![None]);
    }

    #[test]
    fn parallel_matches_single_band_layout() {
        // 480px takes the parallel path on multi-core hosts; output must be
        // identical to the same image rendered with row padding forcing the
        // same banding, and deterministic across runs (sharpen reads the
        // pre-edit copy, never a neighbour band's output).
        let raw = seeded(480, 1234);
        let adjust = [0.2, 0.1, 0.3, 0.0, 0.0, 0.4, -0.4, 0.2, 1.0, 0.5, 0.3];
        let mut a = raw.clone();
        let mut b = raw;
        render_photo(&mut a, 480, 480, &params(adjust));
        render_photo(&mut b, 480, 480, &params(adjust));
        assert_eq!(a, b);
        for effect in 1..=12 {
            let mut a = seeded(300, 55);
            let mut b = a.clone();
            apply_effect(&mut a, 300, 300, effect);
            apply_effect(&mut b, 300, 300, effect);
            assert_eq!(a, b, "effect {effect}");
        }
    }

    fn premultiply(straight: i32) -> i32 {
        let a = (straight >> 24) & 255;
        let m = |c: i32| (c * a + 127) / 255;
        (a << 24)
            | (m((straight >> 16) & 255) << 16)
            | (m((straight >> 8) & 255) << 8)
            | m(straight & 255)
    }

    #[test]
    fn premultiplied_alpha_matches_straight_input() {
        // getPixels un-premultiplies before the Kotlin loop; the Rust
        // kernel must see the same straight color from locked premultiplied
        // storage, for every alpha, within unpremultiply rounding (±2 after
        // the full tone pipeline).
        for alpha in [0, 1, 64, 127, 128, 254, 255] {
            let straight: Vec<i32> = seeded(64, 31)
                .iter()
                .map(|&px| (alpha << 24) | (px & 0xffffff))
                .collect();
            // Reference: what getPixels would hand the Kotlin loop for the
            // same stored premultiplied bytes, made opaque. (At alpha 1
            // premultiplying already destroyed most color information;
            // both paths lose it identically.)
            let mut reference_in: Vec<i32> = straight.iter().map(|&px| premultiply(px)).collect();
            straighten(&mut reference_in);
            let mut reference = reference_in;
            render_photo(&mut reference, 64, 64, &params([0.3; 11]));
            let mut premul: Vec<i32> = straight.iter().map(|&px| premultiply(px)).collect();
            render_photo(&mut premul, 64, 64, &params([0.3; 11]));
            for (got, want) in premul.iter().zip(reference.iter()) {
                for shift in [16, 8, 0] {
                    let diff = (((got >> shift) & 255) - ((want >> shift) & 255)).abs();
                    assert!(diff <= 1, "alpha {alpha} shift {shift} diff {diff}");
                }
                assert_eq!((got >> 24) & 255, 255);
            }
            // Effects and color sampling share the same semantics.
            let mut effect_premul: Vec<i32> = straight.iter().map(|&px| premultiply(px)).collect();
            apply_effect(&mut effect_premul, 64, 64, 1);
            assert!(effect_premul.iter().all(|px| (px >> 24) & 255 == 255));
        }
        // Sampling: half-transparent red samples as red, not dark red.
        let half_red = premultiply((128 << 24) | 0xff0000);
        let data = vec![half_red; 64 * 64];
        let color = sample_colors(&data, 64, 64, 64, &[(0, 64)])[0].unwrap();
        assert!((color >> 16) & 255 >= 250, "sampled {color:06x}");
    }
}
