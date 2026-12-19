use std::f64::consts::PI;

use serde::{Deserialize, Serialize};
use stratum_dsp::{analyze_bpm, AnalysisConfig, BeatGrid};

use crate::beat_parser::snap_us_to_frame;
use crate::error::CoreError;

const MIN_SAMPLE_RATE: u32 = 8_000;
const MAX_SAMPLE_RATE: u32 = 192_000;
pub const MAX_PCM_SAMPLES: usize = 16 * 1024 * 1024;
pub const MAX_WAVEFORM_BUCKETS: u32 = 4_096;

const HOP_SECONDS: f64 = 0.0058; // ~5.8 ms (~172 frames/sec, 128 samples @ 22.05 kHz)
const KICK_RMS_WINDOW_SEC: f64 = 0.028; // > 1 full cycle of 50 Hz (20 ms) to kill 808 ripples
const SNARE_RMS_WINDOW_SEC: f64 = 0.018;
const NOISE_FLOOR_AMP: f32 = 0.008; // ~ -42 dBFS noise gate
const MEDIAN_HALF_WINDOW_SEC: f64 = 0.80; // 1.6 s sliding adaptive median/MAD window

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum OnsetBand {
    Kick,
    Secondary,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
pub struct BeatOnset {
    pub timestamp_us: i64,
    pub strength: f32,
    pub band: OnsetBand,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct BeatAnalysisResult {
    pub bpm: f32,
    pub onsets: Vec<BeatOnset>,
}

/// Decodes little-endian signed 16-bit mono PCM bytes directly in native Rust memory
/// (avoiding JVM boxed `List<Float>` allocation spikes) and runs surgical beat detection.
pub fn detect_beats_pcm_i16_bytes(
    pcm_i16_le: &[u8],
    sample_rate: u32,
) -> Result<BeatAnalysisResult, CoreError> {
    detect_beats_pcm_i16_bytes_with_offset(pcm_i16_le, sample_rate, 0)
}

/// Same as [`detect_beats_pcm_i16_bytes`], adding `start_offset_us` (e.g. AAC/MP3 encoder priming
/// `firstPtsUs`) to every detected onset timestamp so markers lock to the exact audio timeline.
pub fn detect_beats_pcm_i16_bytes_with_offset(
    pcm_i16_le: &[u8],
    sample_rate: u32,
    start_offset_us: i64,
) -> Result<BeatAnalysisResult, CoreError> {
    let sample_count = pcm_i16_le.len() / 2;
    if sample_count > MAX_PCM_SAMPLES {
        return Err(CoreError::SecurityLimitExceeded {
            detail: format!("PCM sample count {sample_count} exceeds maximum {MAX_PCM_SAMPLES}"),
        });
    }
    let mut samples = Vec::with_capacity(sample_count);
    let mut max_abs: f32 = 0.0;
    for chunk in pcm_i16_le.chunks_exact(2) {
        let s = i16::from_le_bytes([chunk[0], chunk[1]]);
        let v = (f32::from(s) / 32_768.0).clamp(-1.0, 1.0);
        max_abs = max_abs.max(v.abs());
        samples.push(v);
    }
    detect_beats_pcm_clean(&samples, max_abs, sample_rate, start_offset_us)
}

/// Computes normalized waveform peaks directly from packed little-endian PCM16 bytes.
pub fn compute_waveform_peaks_i16_bytes(pcm_i16_le: &[u8], bucket_count: u32) -> Vec<f32> {
    let buckets = bucket_count.min(MAX_WAVEFORM_BUCKETS) as usize;
    if buckets == 0 {
        return Vec::new();
    }
    let sample_count = (pcm_i16_le.len() / 2).min(MAX_PCM_SAMPLES);
    if sample_count == 0 {
        return vec![0.0; buckets];
    }

    let mut peaks = vec![0.0_f32; buckets];
    for (b, slot) in peaks.iter_mut().enumerate() {
        let start = ((b as u64 * sample_count as u64) / buckets as u64) as usize;
        let end = ((((b + 1) as u64 * sample_count as u64) / buckets as u64) as usize)
            .max(start + 1)
            .min(sample_count);
        let mut peak_i32: i32 = 0;
        for idx in start..end {
            let offset = idx * 2;
            let s = i16::from_le_bytes([pcm_i16_le[offset], pcm_i16_le[offset + 1]]);
            peak_i32 = peak_i32.max(i32::from(s).abs());
        }
        *slot = (peak_i32 as f32 / 32_768.0).clamp(0.0, 1.0);
    }
    peaks
}

/// Analyzes mono PCM audio samples (`[-1.0, 1.0]`) locally in Rust with zero-phase multi-band
/// filtering (`40–140 Hz` Kick + `220–2200 Hz` Snare), adaptive median/MAD thresholding,
/// BPM-aware refractory suppression, and `stratum-dsp` BeatGrid reinforcement.
pub fn detect_beats_pcm(
    mono_samples: &[f32],
    sample_rate: u32,
) -> Result<BeatAnalysisResult, CoreError> {
    detect_beats_pcm_with_offset(mono_samples, sample_rate, 0)
}

pub fn detect_beats_pcm_with_offset(
    mono_samples: &[f32],
    sample_rate: u32,
    start_offset_us: i64,
) -> Result<BeatAnalysisResult, CoreError> {
    if mono_samples.len() > MAX_PCM_SAMPLES {
        return Err(CoreError::SecurityLimitExceeded {
            detail: format!(
                "PCM sample count {} exceeds maximum {MAX_PCM_SAMPLES}",
                mono_samples.len()
            ),
        });
    }
    let mut clean: Vec<f32> = Vec::with_capacity(mono_samples.len());
    let mut max_abs: f32 = 0.0;
    for &s in mono_samples {
        let v = if s.is_finite() {
            s.clamp(-1.0, 1.0)
        } else {
            0.0
        };
        max_abs = max_abs.max(v.abs());
        clean.push(v);
    }
    detect_beats_pcm_clean(&clean, max_abs, sample_rate, start_offset_us)
}

fn detect_beats_pcm_clean(
    clean: &[f32],
    max_abs: f32,
    sample_rate: u32,
    start_offset_us: i64,
) -> Result<BeatAnalysisResult, CoreError> {
    if !(MIN_SAMPLE_RATE..=MAX_SAMPLE_RATE).contains(&sample_rate) {
        return Err(CoreError::InvalidInput {
            detail: format!(
                "sample_rate {sample_rate} outside supported range [{MIN_SAMPLE_RATE}, {MAX_SAMPLE_RATE}]"
            ),
        });
    }
    if clean.is_empty() {
        return Ok(BeatAnalysisResult {
            bpm: 0.0,
            onsets: Vec::new(),
        });
    }

    // Silent, micro-noise floor (< -42 dBFS), or ultra-short clip (< 200 ms) has no reliable beats.
    if max_abs < NOISE_FLOOR_AMP || clean.len() < (sample_rate as usize / 5) {
        return Ok(BeatAnalysisResult {
            bpm: 0.0,
            onsets: Vec::new(),
        });
    }

    // 1. Tempo & HMM BeatGrid from stratum-dsp (we keep beat_grid instead of discarding it!).
    let tempo = analyze_bpm(clean, sample_rate, &AnalysisConfig::default()).ok();
    let (bpm, bpm_confidence, beat_grid) = match tempo {
        Some(res) if res.bpm.is_finite() && res.bpm > 0.0 => (
            res.bpm,
            res.bpm_confidence.clamp(0.0, 1.0),
            Some(res.beat_grid),
        ),
        _ => (0.0, 0.0, None),
    };

    // 2-3. Zero-phase multi-band isolation processed sequentially to halve peak native RAM:
    //      Kick band (40-140 Hz) is enveloped and dropped before allocating the Snare band buffer.
    let sr = f64::from(sample_rate);
    let hop = ((sr * HOP_SECONDS).round() as usize).max(16);
    let hop_sec = hop as f64 / sr;
    let kick_win = ((sr * KICK_RMS_WINDOW_SEC).round() as usize).max(hop);
    let snare_win = ((sr * SNARE_RMS_WINDOW_SEC).round() as usize).max(hop);

    let kick_sig = bandpass_zero_phase(clean, sr, 40.0, 140.0);
    let kick_rms = centered_rms_envelope(&kick_sig, hop, kick_win);
    drop(kick_sig);

    let snare_sig = bandpass_zero_phase(clean, sr, 220.0, 2_200.0);
    let snare_rms = centered_rms_envelope(&snare_sig, hop, snare_win);
    drop(snare_sig);

    let frame_count = kick_rms.len().min(snare_rms.len());
    if frame_count < 6 {
        return Ok(BeatAnalysisResult {
            bpm,
            onsets: Vec::new(),
        });
    }

    // 4. Log-compressed positive onset strength (SuperFlux-style max-of-previous rejection).
    let kick_log: Vec<f32> = kick_rms.iter().map(|&r| (1.0 + 28.0 * r).ln()).collect();
    let snare_log: Vec<f32> = snare_rms.iter().map(|&r| (1.0 + 25.0 * r).ln()).collect();

    let mut kick_flux = vec![0.0_f32; frame_count];
    let mut snare_flux = vec![0.0_f32; frame_count];

    for i in 2..frame_count {
        if kick_rms[i] >= NOISE_FLOOR_AMP {
            let prev = kick_log[i - 1].max(kick_log[i - 2]);
            kick_flux[i] = (kick_log[i] - prev).max(0.0);
        }
        if snare_rms[i] >= NOISE_FLOOR_AMP * 1.5 {
            let prev3 = if i >= 3 {
                snare_log[i - 1].max(snare_log[i - 2]).max(snare_log[i - 3])
            } else {
                snare_log[i - 1].max(snare_log[i - 2])
            };
            let raw = (snare_log[i] - prev3).max(0.0);
            // Reject slow sustained notes/vibrato by requiring a sharp jump above recent pre-onset level.
            let pre_start = i.saturating_sub(6);
            let pre_end = i.saturating_sub(1).max(pre_start + 1);
            let pre_mean =
                snare_log[pre_start..pre_end].iter().sum::<f32>() / (pre_end - pre_start) as f32;
            if snare_log[i] > pre_mean + 0.05 {
                snare_flux[i] = raw;
            }
        }
    }

    // 5. Independent local adaptive thresholding (sliding Median + k * MAD over 1.6 s).
    //    Kicks are NEVER suppressed or demoted by simultaneous loud snares or vocals!
    let half_win = ((MEDIAN_HALF_WINDOW_SEC / hop_sec).round() as usize).max(16);
    let mut kick_candidates = pick_adaptive_peaks(&kick_flux, &kick_log, half_win, 2.6, 0.022);
    let mut snare_candidates = pick_adaptive_peaks(&snare_flux, &snare_log, half_win, 3.0, 0.032);

    // 6. Dynamic BPM-aware refractory window & BeatGrid reinforcement.
    let confident_bpm = bpm_confidence >= 0.40 && (65.0..=200.0).contains(&bpm);
    let (kick_refractory_sec, sec_refractory_sec) = if confident_bpm {
        let beat_sec = 60.0 / f64::from(bpm);
        (
            (0.45 * beat_sec).clamp(0.190, 0.340),
            (0.24 * beat_sec).clamp(0.125, 0.210),
        )
    } else {
        (0.230, 0.140)
    };

    if let Some(ref grid) = beat_grid {
        if bpm_confidence >= 0.45 && (65.0..=200.0).contains(&bpm) {
            apply_beat_grid_reinforcement(&mut kick_candidates, hop_sec, grid);
            apply_beat_grid_reinforcement(&mut snare_candidates, hop_sec, grid);
        }
    }

    // 7. Global strength-ordered Non-Maximum Suppression (NMS).
    let kick_refractory_hops = (kick_refractory_sec / hop_sec).ceil() as usize;
    let sec_refractory_hops = (sec_refractory_sec / hop_sec).ceil() as usize;

    let accepted_kicks = nms_by_strength(kick_candidates, kick_refractory_hops, &[]);
    let accepted_kick_frames: Vec<usize> = accepted_kicks.iter().map(|c| c.frame_idx).collect();
    let accepted_snares =
        nms_by_strength(snare_candidates, sec_refractory_hops, &accepted_kick_frames);

    // 8. Calibrate per-band strengths into smooth, monotonic ranges:
    //    - Kick: [0.50, 1.00]
    //    - Secondary: [0.05, 0.45]
    let mut onsets = Vec::with_capacity(accepted_kicks.len() + accepted_snares.len());
    let safe_offset = start_offset_us.max(0);

    for (frame_idx, strength) in calibrate_strengths(&accepted_kicks, 0.50, 1.00) {
        let ts_us = ((frame_idx as f64) * hop_sec * 1_000_000.0).round() as i64 + safe_offset;
        onsets.push(BeatOnset {
            timestamp_us: ts_us.max(0),
            strength,
            band: OnsetBand::Kick,
        });
    }
    for (frame_idx, strength) in calibrate_strengths(&accepted_snares, 0.05, 0.45) {
        let ts_us = ((frame_idx as f64) * hop_sec * 1_000_000.0).round() as i64 + safe_offset;
        onsets.push(BeatOnset {
            timestamp_us: ts_us.max(0),
            strength,
            band: OnsetBand::Secondary,
        });
    }

    onsets.sort_by_key(|o| o.timestamp_us);
    Ok(BeatAnalysisResult { bpm, onsets })
}

#[derive(Debug, Clone, Copy)]
struct PeakCandidate {
    frame_idx: usize,
    prominence: f32,
}

fn pick_adaptive_peaks(
    flux: &[f32],
    log_env: &[f32],
    half_win: usize,
    k_mad: f32,
    abs_floor: f32,
) -> Vec<PeakCandidate> {
    let n = flux.len();
    if n < 5 {
        return Vec::new();
    }
    let mut scratch: Vec<f32> = Vec::with_capacity(half_win + 4);
    let mut peaks: Vec<PeakCandidate> = Vec::new();

    for i in 2..(n - 2) {
        let val = flux[i];
        if val < abs_floor {
            continue;
        }
        // Strict local maximum in flux curve.
        if !(val > flux[i - 1] && val >= flux[i + 1] && val >= flux[i - 2] && val >= flux[i + 2]) {
            continue;
        }

        let start = i.saturating_sub(half_win);
        let end = (i + half_win + 1).min(n);
        let stride = ((end - start) / 64).max(1);
        scratch.clear();
        let mut j = start;
        while j < end {
            scratch.push(flux[j]);
            j += stride;
        }
        let (med, mad) = median_and_mad(&mut scratch);
        let mad_scale = (1.4826 * mad).max(0.006);
        let threshold = (med + k_mad * mad_scale).max(abs_floor);
        if val <= threshold {
            continue;
        }

        // Onset backtracking: align to the earliest leading edge of the attack (up to 2 hops / ~11.6 ms).
        let mut aligned = i;
        let pre_level = log_env[i.saturating_sub(4)];
        let peak_jump = (log_env[i] - pre_level).max(1e-5);
        for back in 1..=2 {
            let idx = i - back;
            let slope = (log_env[idx] - log_env[idx.saturating_sub(1)]).max(0.0);
            let peak_slope = (log_env[i] - log_env[i - 1]).max(1e-5);
            if slope >= peak_slope * 0.55 && (log_env[idx] - pre_level) >= peak_jump * 0.25 {
                aligned = idx;
            } else {
                break;
            }
        }

        let prominence = (val - threshold) / mad_scale + val * 2.0;
        peaks.push(PeakCandidate {
            frame_idx: aligned,
            prominence,
        });
    }

    peaks
}

fn median_and_mad(values: &mut [f32]) -> (f32, f32) {
    if values.is_empty() {
        return (0.0, 0.0);
    }
    values.sort_unstable_by(|a, b| a.total_cmp(b));
    let mid = values.len() / 2;
    let med = if values.len() % 2 == 0 {
        0.5 * (values[mid - 1] + values[mid])
    } else {
        values[mid]
    };
    for v in values.iter_mut() {
        *v = (*v - med).abs();
    }
    values.sort_unstable_by(|a, b| a.total_cmp(b));
    let mad = if values.len() % 2 == 0 {
        0.5 * (values[mid - 1] + values[mid])
    } else {
        values[mid]
    };
    (med, mad)
}

fn apply_beat_grid_reinforcement(candidates: &mut [PeakCandidate], hop_sec: f64, grid: &BeatGrid) {
    const TOLERANCE_SEC: f64 = 0.035;
    for cand in candidates.iter_mut() {
        let t = cand.frame_idx as f64 * hop_sec;
        if is_near_sorted_times(&grid.downbeats, t, TOLERANCE_SEC) {
            cand.prominence *= 1.22;
        } else if is_near_sorted_times(&grid.beats, t, TOLERANCE_SEC) {
            cand.prominence *= 1.15;
        }
    }
}

fn is_near_sorted_times(times: &[f32], target_sec: f64, tol_sec: f64) -> bool {
    if times.is_empty() {
        return false;
    }
    let idx = times.partition_point(|&t| f64::from(t) < target_sec);
    if idx < times.len() && (f64::from(times[idx]) - target_sec).abs() <= tol_sec {
        return true;
    }
    if idx > 0 && (f64::from(times[idx - 1]) - target_sec).abs() <= tol_sec {
        return true;
    }
    false
}

fn nms_by_strength(
    mut candidates: Vec<PeakCandidate>,
    refractory_hops: usize,
    blocked_frames: &[usize],
) -> Vec<PeakCandidate> {
    candidates.sort_by(|a, b| b.prominence.total_cmp(&a.prominence));
    let mut accepted: Vec<PeakCandidate> = Vec::with_capacity(candidates.len());

    for cand in candidates {
        if blocked_frames
            .iter()
            .any(|&bf| bf.abs_diff(cand.frame_idx) < refractory_hops)
        {
            continue;
        }
        if accepted
            .iter()
            .any(|a| a.frame_idx.abs_diff(cand.frame_idx) < refractory_hops)
        {
            continue;
        }
        accepted.push(cand);
    }

    accepted.sort_by_key(|c| c.frame_idx);
    accepted
}

fn calibrate_strengths(
    accepted: &[PeakCandidate],
    out_min: f32,
    out_max: f32,
) -> Vec<(usize, f32)> {
    if accepted.is_empty() {
        return Vec::new();
    }
    let mut proms: Vec<f32> = accepted.iter().map(|c| c.prominence).collect();
    proms.sort_unstable_by(|a, b| a.total_cmp(b));
    let p95_idx = ((proms.len() as f32 * 0.95).floor() as usize).min(proms.len() - 1);
    let p95 = proms[p95_idx].max(1e-5);

    let span = out_max - out_min;
    accepted
        .iter()
        .map(|c| {
            let rel = (c.prominence / p95).clamp(0.0, 1.0);
            let rank_pos = proms.partition_point(|&p| p < c.prominence);
            let rank_norm = if proms.len() > 1 {
                rank_pos as f32 / (proms.len() - 1) as f32
            } else {
                1.0
            };
            let combined = (0.65 * rel + 0.35 * rank_norm).clamp(0.0, 1.0);
            (
                c.frame_idx,
                (out_min + span * combined).clamp(out_min, out_max),
            )
        })
        .collect()
}

fn centered_rms_envelope(signal: &[f32], hop: usize, window: usize) -> Vec<f32> {
    let n = signal.len();
    if n == 0 || hop == 0 || window == 0 {
        return Vec::new();
    }
    // O(1) memory sliding-window sum of squares in f64 (avoids allocating an n+1 prefix Vec<f64>).
    // Periodically recompute to eliminate floating-point drift on long tracks.
    let half = window / 2;
    let frames = n / hop;
    let mut out = Vec::with_capacity(frames);

    let mut cur_lo = 0usize;
    let mut cur_hi = half.min(n);
    let mut win_sum_sq: f64 = signal[cur_lo..cur_hi]
        .iter()
        .map(|&s| {
            let v = f64::from(s);
            v * v
        })
        .sum();

    for f in 0..frames {
        let center = f * hop;
        let lo = center.saturating_sub(half);
        let hi = (center + half).min(n);

        if f > 0 && f % 1024 == 0 {
            win_sum_sq = signal[lo..hi]
                .iter()
                .map(|&s| {
                    let v = f64::from(s);
                    v * v
                })
                .sum();
        } else {
            for &s in &signal[cur_lo..lo.min(cur_hi)] {
                let v = f64::from(s);
                win_sum_sq -= v * v;
            }
            for &s in &signal[cur_hi.max(lo)..hi] {
                let v = f64::from(s);
                win_sum_sq += v * v;
            }
        }
        cur_lo = lo;
        cur_hi = hi;

        let count = (hi - lo).max(1) as f64;
        let mean_sq = (win_sum_sq / count).max(0.0);
        out.push(mean_sq.sqrt() as f32);
    }
    out
}

#[derive(Debug, Clone, Copy)]
struct Biquad {
    b0: f64,
    b1: f64,
    b2: f64,
    a1: f64,
    a2: f64,
}

impl Biquad {
    fn lowpass(sample_rate: f64, cutoff_hz: f64) -> Self {
        let fc = cutoff_hz.clamp(10.0, sample_rate * 0.45);
        let w0 = 2.0 * PI * fc / sample_rate;
        let cos_w0 = w0.cos();
        let alpha = w0.sin() / std::f64::consts::SQRT_2; // Butterworth Q = 1/sqrt(2)
        let a0 = 1.0 + alpha;
        Self {
            b0: ((1.0 - cos_w0) * 0.5) / a0,
            b1: (1.0 - cos_w0) / a0,
            b2: ((1.0 - cos_w0) * 0.5) / a0,
            a1: (-2.0 * cos_w0) / a0,
            a2: (1.0 - alpha) / a0,
        }
    }

    fn highpass(sample_rate: f64, cutoff_hz: f64) -> Self {
        let fc = cutoff_hz.clamp(10.0, sample_rate * 0.45);
        let w0 = 2.0 * PI * fc / sample_rate;
        let cos_w0 = w0.cos();
        let alpha = w0.sin() / std::f64::consts::SQRT_2;
        let a0 = 1.0 + alpha;
        Self {
            b0: ((1.0 + cos_w0) * 0.5) / a0,
            b1: -(1.0 + cos_w0) / a0,
            b2: ((1.0 + cos_w0) * 0.5) / a0,
            a1: (-2.0 * cos_w0) / a0,
            a2: (1.0 - alpha) / a0,
        }
    }

    fn process_in_place(&self, buf: &mut [f32]) {
        let mut z1 = 0.0_f64;
        let mut z2 = 0.0_f64;
        for sample in buf.iter_mut() {
            let x = f64::from(*sample);
            let y = self.b0 * x + z1;
            z1 = self.b1 * x - self.a1 * y + z2;
            z2 = self.b2 * x - self.a2 * y;
            *sample = y as f32;
        }
    }

    /// Zero-phase forward+reverse filtering (0 ms group delay).
    fn filtfilt_in_place(&self, buf: &mut [f32]) {
        if buf.is_empty() {
            return;
        }
        self.process_in_place(buf);
        buf.reverse();
        self.process_in_place(buf);
        buf.reverse();
    }
}

fn bandpass_zero_phase(input: &[f32], sample_rate: f64, low_hz: f64, high_hz: f64) -> Vec<f32> {
    let mut out = input.to_vec();
    let hpf = Biquad::highpass(sample_rate, low_hz);
    let lpf = Biquad::lowpass(sample_rate, high_hz);
    hpf.filtfilt_in_place(&mut out);
    lpf.filtfilt_in_place(&mut out);
    out
}

/// Instantaneous, zero-recompute filter for the UI's single Sensitivity / Density slider.
///
/// - `sensitivity` in `[0.0, 1.0]`:
///   - `0.00..=0.33`: **Só Kicks fortes** (`min_gap >= 260 ms`)
///   - `0.34..=0.66`: **Kicks principais** (`min_gap >= 190 ms`)
///   - `0.67..=1.00`: **Kicks + Snares** (`min_gap >= 130 ms`)
///
/// Enforces a hard `min_gap_frames` post-snap pass so clustered beats are mathematically impossible.
/// Returns sorted, deduplicated integer frame indices.
pub fn filter_onsets_by_sensitivity(onsets: &[BeatOnset], sensitivity: f32, fps: u32) -> Vec<i64> {
    if onsets.is_empty() || fps == 0 {
        return Vec::new();
    }
    let sens = if sensitivity.is_finite() {
        sensitivity.clamp(0.0, 1.0)
    } else {
        0.5
    };

    let (kick_threshold, allow_secondary, sec_threshold, min_gap_ms) = if sens <= 0.33 {
        let t = sens / 0.33;
        (0.95 - t * 0.27, false, 1.0_f32, 260.0_f64)
    } else if sens <= 0.66 {
        let t = (sens - 0.33) / 0.33;
        (0.68 - t * 0.20, false, 1.0_f32, 190.0_f64)
    } else {
        let t = (sens - 0.66) / 0.34;
        (0.48_f32, true, 0.44 - t * 0.39, 130.0_f64)
    };

    let min_gap_frames = ((min_gap_ms * f64::from(fps)) / 1_000.0).ceil() as i64;

    // Collect passing candidates, prioritizing Kicks and stronger onsets when enforcing min_gap_frames.
    let mut selected: Vec<(i64, u8, f32)> = onsets
        .iter()
        .filter_map(|o| {
            if !o.strength.is_finite() || o.timestamp_us < 0 {
                return None;
            }
            let passes = match o.band {
                OnsetBand::Kick => o.strength >= kick_threshold,
                OnsetBand::Secondary => allow_secondary && o.strength >= sec_threshold,
            };
            if !passes {
                return None;
            }
            let band_prio = if o.band == OnsetBand::Kick { 1u8 } else { 0u8 };
            Some((snap_us_to_frame(o.timestamp_us, fps), band_prio, o.strength))
        })
        .collect();

    selected.sort_by(|a, b| {
        b.1.cmp(&a.1)
            .then_with(|| b.2.total_cmp(&a.2))
            .then_with(|| a.0.cmp(&b.0))
    });

    let mut frames: Vec<i64> = Vec::with_capacity(selected.len());
    for (frame, _, _) in selected {
        if frames.iter().all(|&f| (f - frame).abs() >= min_gap_frames) {
            frames.push(frame);
        }
    }

    frames.sort_unstable();
    frames.dedup();
    frames
}

/// Downsamples mono PCM into `bucket_count` normalized peak amplitudes in `[0.0, 1.0]`
/// for smooth waveform rendering without doing heavy audio math on the JVM.
pub fn compute_waveform_peaks(mono_samples: &[f32], bucket_count: u32) -> Vec<f32> {
    let buckets = bucket_count.min(MAX_WAVEFORM_BUCKETS) as usize;
    if buckets == 0 {
        return Vec::new();
    }
    if mono_samples.is_empty() {
        return vec![0.0; buckets];
    }

    let len = mono_samples.len();
    let mut peaks = vec![0.0_f32; buckets];

    for (b, slot) in peaks.iter_mut().enumerate() {
        let start = ((b as u64 * len as u64) / buckets as u64) as usize;
        let end = ((((b + 1) as u64 * len as u64) / buckets as u64) as usize)
            .max(start + 1)
            .min(len);
        let mut peak: f32 = 0.0;
        for &s in &mono_samples[start..end] {
            if s.is_finite() {
                peak = peak.max(s.abs().min(1.0));
            }
        }
        *slot = peak;
    }

    peaks
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::f32::consts::PI as F32_PI;

    /// Generates a 44.1 kHz synthetic track with 120 BPM kicks (60 Hz decay every 0.5s)
    /// and weaker 1.2 kHz offbeat snares at 0.75s, 1.25s, etc.
    fn synthesize_kick_and_snare_track(sample_rate: u32, duration_secs: usize) -> Vec<f32> {
        let total = sample_rate as usize * duration_secs;
        let mut samples = vec![0.0_f32; total];

        let kick_step = sample_rate as usize / 2;
        let kick_len = (sample_rate as usize) / 10;
        for beat in 1..(duration_secs * 2) {
            let start = beat * kick_step;
            for i in 0..kick_len {
                if start + i < total {
                    let t = i as f32 / sample_rate as f32;
                    let env = (-t * 25.0).exp();
                    let freq = 60.0 + 90.0 * (-t * 40.0).exp();
                    samples[start + i] += 0.95 * env * (2.0 * F32_PI * freq * t).sin();
                }
            }
        }

        let snare_len = (sample_rate as usize) / 20;
        for beat in 1..(duration_secs * 2) {
            let start = beat * kick_step + kick_step / 2;
            for i in 0..snare_len {
                if start + i < total {
                    let t = i as f32 / sample_rate as f32;
                    let env = (-t * 45.0).exp();
                    samples[start + i] += 0.35 * env * (2.0 * F32_PI * 1_200.0 * t).sin();
                }
            }
        }

        samples
    }

    #[test]
    fn detects_synthetic_120bpm_kick_train_with_kick_priority() {
        let sr = 44_100;
        let pcm = synthesize_kick_and_snare_track(sr, 4);
        let result = detect_beats_pcm(&pcm, sr).expect("analysis should succeed");

        let kicks: Vec<&BeatOnset> = result
            .onsets
            .iter()
            .filter(|o| o.band == OnsetBand::Kick)
            .collect();
        let secondaries: Vec<&BeatOnset> = result
            .onsets
            .iter()
            .filter(|o| o.band == OnsetBand::Secondary)
            .collect();

        assert!(
            kicks.len() >= 5,
            "expected at least 5 kick onsets, got {}",
            kicks.len()
        );
        assert!(
            !secondaries.is_empty(),
            "expected offbeat secondary onsets to be detected"
        );

        let avg_kick_strength = kicks.iter().map(|k| k.strength).sum::<f32>() / kicks.len() as f32;
        let avg_sec_strength =
            secondaries.iter().map(|s| s.strength).sum::<f32>() / secondaries.len() as f32;
        assert!(
            avg_kick_strength > avg_sec_strength,
            "kicks ({avg_kick_strength}) should outrank secondary onsets ({avg_sec_strength})"
        );
    }

    #[test]
    fn sensitivity_slider_is_monotonic_and_snaps_to_integer_frames() {
        let sr = 44_100;
        let pcm = synthesize_kick_and_snare_track(sr, 4);
        let result = detect_beats_pcm(&pcm, sr).expect("analysis ok");

        let sparse = filter_onsets_by_sensitivity(&result.onsets, 0.2, 60);
        let medium = filter_onsets_by_sensitivity(&result.onsets, 0.5, 60);
        let dense = filter_onsets_by_sensitivity(&result.onsets, 0.95, 60);

        assert!(sparse.len() <= medium.len());
        assert!(medium.len() <= dense.len());
        assert!(dense.windows(2).all(|w| w[0] < w[1]));
    }

    #[test]
    fn handles_empty_silent_and_nan_pcm_safely() {
        let empty = detect_beats_pcm(&[], 44_100).expect("empty ok");
        assert!(empty.onsets.is_empty());

        let silent = detect_beats_pcm(&vec![0.0_f32; 44_100], 44_100).expect("silent ok");
        assert!(silent.onsets.is_empty());

        let dirty = vec![f32::NAN, f32::INFINITY, f32::NEG_INFINITY, 0.0, 0.5, -0.5];
        let dirty_res = detect_beats_pcm(&dirty, 44_100).expect("dirty ok");
        assert!(dirty_res
            .onsets
            .iter()
            .all(|o| o.strength.is_finite() && o.timestamp_us >= 0));

        let peaks = compute_waveform_peaks(&dirty, 4);
        assert_eq!(peaks.len(), 4);
        assert!(peaks
            .iter()
            .all(|p| p.is_finite() && *p >= 0.0 && *p <= 1.0));
    }

    #[test]
    fn waveform_peaks_match_requested_bucket_count_and_normalized_range() {
        let pcm = synthesize_kick_and_snare_track(44_100, 2);
        let peaks = compute_waveform_peaks(&pcm, 100);
        assert_eq!(peaks.len(), 100);
        assert!(peaks.iter().all(|p| *p >= 0.0 && *p <= 1.0));
        assert!(peaks.iter().any(|p| *p > 0.5));
    }

    #[test]
    fn packed_pcm16_bytes_match_f32_detection_and_waveform_peaks() {
        let sr = 22_050;
        let pcm = synthesize_kick_and_snare_track(sr, 4);
        let mut bytes = Vec::with_capacity(pcm.len() * 2);
        for &s in &pcm {
            let quantized = (s.clamp(-1.0, 1.0) * 32_767.0).round() as i16;
            bytes.extend_from_slice(&quantized.to_le_bytes());
        }

        let res = detect_beats_pcm_i16_bytes(&bytes, sr).expect("pcm16 analysis ok");
        let kick_count = res
            .onsets
            .iter()
            .filter(|o| o.band == OnsetBand::Kick)
            .count();
        assert!(
            kick_count >= 5,
            "expected >= 5 kicks from PCM16 bytes, got {kick_count}"
        );

        let peaks = compute_waveform_peaks_i16_bytes(&bytes, 120);
        assert_eq!(peaks.len(), 120);
        assert!(peaks.iter().all(|p| *p >= 0.0 && *p <= 1.0));
        assert!(peaks.iter().any(|p| *p > 0.5));
    }

    #[test]
    fn caps_waveform_buckets_against_extreme_values() {
        let pcm = vec![0.25_f32; 1024];
        let peaks = compute_waveform_peaks(&pcm, u32::MAX);
        assert!(peaks.len() <= 4_096);
        let bytes = vec![0u8; 2048];
        let peaks_i16 = compute_waveform_peaks_i16_bytes(&bytes, u32::MAX);
        assert!(peaks_i16.len() <= 4_096);
    }

    fn add_kick(buf: &mut [f32], sr: u32, start_sec: f32, amp: f32) {
        let start = (start_sec * sr as f32).round() as usize;
        let len = (sr as f32 * 0.09) as usize;
        for i in 0..len {
            if start + i < buf.len() {
                let t = i as f32 / sr as f32;
                let env = (-t * 28.0).exp();
                let freq = 58.0 + 75.0 * (-t * 42.0).exp();
                buf[start + i] += amp * env * (2.0 * F32_PI * freq * t).sin();
            }
        }
    }

    fn add_snare(buf: &mut [f32], sr: u32, start_sec: f32, amp: f32) {
        let start = (start_sec * sr as f32).round() as usize;
        let len = (sr as f32 * 0.06) as usize;
        let mut lcg: u32 = 0x1234_5678 ^ (start as u32);
        for i in 0..len {
            if start + i < buf.len() {
                let t = i as f32 / sr as f32;
                let env = (-t * 48.0).exp();
                lcg = lcg.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                let noise = ((lcg >> 16) as f32 / 32_768.0) - 1.0;
                let tone = (2.0 * F32_PI * 900.0 * t).sin();
                buf[start + i] += amp * env * (0.55 * tone + 0.45 * noise);
            }
        }
    }

    fn add_hihat(buf: &mut [f32], sr: u32, start_sec: f32, amp: f32) {
        let start = (start_sec * sr as f32).round() as usize;
        let len = (sr as f32 * 0.025) as usize;
        for i in 0..len {
            if start + i < buf.len() {
                let t = i as f32 / sr as f32;
                let env = (-t * 140.0).exp();
                let s =
                    (2.0 * F32_PI * 7_800.0 * t).sin() + 0.5 * (2.0 * F32_PI * 9_400.0 * t).sin();
                buf[start + i] += amp * env * s * 0.65;
            }
        }
    }

    #[test]
    fn no_clustered_beats_on_reverb_and_echo_kicks() {
        let sr = 22_050;
        let mut pcm = vec![0.0_f32; sr as usize * 6];
        for beat in 1..11 {
            let t = beat as f32 * 0.5;
            add_kick(&mut pcm, sr, t, 0.95);
            // Strong echoes 85 ms and 115 ms after each kick
            add_kick(&mut pcm, sr, t + 0.085, 0.55);
            add_kick(&mut pcm, sr, t + 0.115, 0.40);
        }
        let res = detect_beats_pcm(&pcm, sr).expect("analysis ok");
        for sens in [0.2_f32, 0.5, 0.85, 1.0] {
            let frames = filter_onsets_by_sensitivity(&res.onsets, sens, 60);
            assert!(
                frames.len() >= 8 && frames.len() <= 12,
                "sens={sens}: expected ~10 beats without echo clusters, got {}",
                frames.len()
            );
            for w in frames.windows(2) {
                let gap_ms = (w[1] - w[0]) as f32 * 1000.0 / 60.0;
                assert!(
                    gap_ms >= 185.0,
                    "sens={sens}: clustered beats detected with gap {gap_ms:.1} ms ({:?})",
                    w
                );
            }
        }
    }

    #[test]
    fn sustained_808_subbass_triggers_once_at_attack() {
        let sr = 22_050;
        let mut pcm = vec![0.0_f32; sr as usize * 4];
        for &start_sec in &[0.5_f32, 1.8, 3.0] {
            let start = (start_sec * sr as f32) as usize;
            let len = (0.65 * sr as f32) as usize;
            for i in 0..len {
                if start + i < pcm.len() {
                    let t = i as f32 / sr as f32;
                    let attack = (t / 0.006).min(1.0);
                    let tail = if t > 0.55 {
                        ((0.65 - t) / 0.10).max(0.0)
                    } else {
                        1.0
                    };
                    pcm[start + i] += 0.9 * attack * tail * (2.0 * F32_PI * 55.0 * t).sin();
                }
            }
        }
        let res = detect_beats_pcm(&pcm, sr).expect("808 ok");
        let frames = filter_onsets_by_sensitivity(&res.onsets, 0.5, 60);
        assert_eq!(
            frames.len(),
            3,
            "expected exactly 3 onsets for 3 sustained 808 hits, got {:?}",
            frames
        );
        for (&detected, &expected_sec) in frames.iter().zip([0.5_f32, 1.8, 3.0].iter()) {
            let expected_frame = (expected_sec * 60.0).round() as i64;
            assert!(
                (detected - expected_frame).abs() <= 2,
                "808 onset {detected} drifted from expected {expected_frame}"
            );
        }
    }

    #[test]
    fn fast_16th_hihats_do_not_trigger_kick_modes() {
        let sr = 22_050;
        let mut pcm = vec![0.0_f32; sr as usize * 5];
        let beat_sec = 60.0 / 130.0;
        let mut t = 0.4;
        let mut expected_kicks = 0usize;
        while t < 4.5 {
            add_kick(&mut pcm, sr, t, 0.9);
            expected_kicks += 1;
            t += beat_sec;
        }
        // Fast 16th-note 8 kHz hi-hats every 115 ms
        let mut h = 0.2;
        while h < 4.8 {
            add_hihat(&mut pcm, sr, h, 0.75);
            h += 0.115;
        }
        let res = detect_beats_pcm(&pcm, sr).expect("hihat track ok");
        let kick_mode = filter_onsets_by_sensitivity(&res.onsets, 0.50, 60);
        assert!(
            kick_mode.len() >= expected_kicks - 1 && kick_mode.len() <= expected_kicks + 1,
            "expected ~{expected_kicks} beats in kick mode, got {} (hi-hats leaked!)",
            kick_mode.len()
        );
    }

    #[test]
    fn kick_coinciding_with_loud_snare_or_vocal_is_preserved() {
        let sr = 22_050;
        let mut pcm = vec![0.0_f32; sr as usize * 5];
        for beat in 1..9 {
            let t = beat as f32 * 0.5;
            add_kick(&mut pcm, sr, t, 0.65);
            // Loud simultaneous snare/mid burst on every beat
            add_snare(&mut pcm, sr, t, 0.95);
        }
        for s in &mut pcm {
            *s = s.clamp(-1.0, 1.0);
        }
        let res = detect_beats_pcm(&pcm, sr).expect("overlap ok");
        let frames = filter_onsets_by_sensitivity(&res.onsets, 0.50, 60);
        assert!(
            frames.len() >= 7,
            "kicks masked by simultaneous loud snare/vocal: only got {} beats",
            frames.len()
        );
    }

    #[test]
    fn dynamic_track_quiet_verse_and_loud_drop_detects_both() {
        let sr = 22_050;
        let mut pcm = vec![0.0_f32; sr as usize * 8];
        // Quiet verse (-14 dB ~ 0.20 amplitude) from 0.5s to 3.5s
        for beat in 1..8 {
            add_kick(&mut pcm, sr, beat as f32 * 0.5, 0.20);
        }
        // Loud drop (0 dB ~ 0.98 amplitude) from 4.0s to 7.5s
        for beat in 8..16 {
            add_kick(&mut pcm, sr, beat as f32 * 0.5, 0.98);
        }
        let res = detect_beats_pcm(&pcm, sr).expect("dynamic ok");
        let frames = filter_onsets_by_sensitivity(&res.onsets, 0.55, 60);
        let verse_beats = frames.iter().filter(|&&f| f < 225).count();
        let drop_beats = frames.iter().filter(|&&f| f >= 225).count();
        assert!(
            verse_beats >= 5,
            "expected >= 5 verse kicks at -14dB, got {verse_beats}"
        );
        assert!(
            drop_beats >= 6,
            "expected >= 6 drop kicks at 0dB, got {drop_beats}"
        );
    }

    #[test]
    fn distorted_clipped_phonk_style_signal_stays_clean_and_spaced() {
        let sr = 22_050;
        let mut pcm = vec![0.0_f32; sr as usize * 6];
        let mut lcg: u32 = 0xCAFE_BABE;
        for s in &mut pcm {
            lcg = lcg.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            *s = (((lcg >> 16) as f32 / 32_768.0) - 1.0) * 0.06;
        }
        let step = 60.0 / 135.0;
        let mut t = 0.4;
        let mut i = 0usize;
        while t < 5.5 {
            add_kick(&mut pcm, sr, t, 1.8);
            if i % 2 == 1 {
                add_snare(&mut pcm, sr, t + step * 0.5, 1.4);
            }
            // Cowbell 800 Hz
            let c_start = ((t + step * 0.25) * sr as f32) as usize;
            for k in 0..(sr as usize / 18) {
                if c_start + k < pcm.len() {
                    let kt = k as f32 / sr as f32;
                    pcm[c_start + k] +=
                        0.5 * (-kt * 25.0).exp() * (2.0 * F32_PI * 780.0 * kt).sin();
                }
            }
            t += step;
            i += 1;
        }
        // Hard-clip saturation like phonk masters
        for s in &mut pcm {
            *s = (*s * 1.4).clamp(-1.0, 1.0);
        }
        let res = detect_beats_pcm(&pcm, sr).expect("phonk ok");
        let min_frames_60 = (130.0_f64 * 60.0 / 1000.0).ceil() as i64;
        for sens in [0.15_f32, 0.50, 0.85, 1.0] {
            let frames = filter_onsets_by_sensitivity(&res.onsets, sens, 60);
            assert!(
                frames.windows(2).all(|w| w[1] - w[0] >= min_frames_60),
                "sens={sens}: phonk produced clustered beats closer than {min_frames_60} frames: {:?}",
                frames
            );
        }
    }

    #[test]
    fn silence_and_low_noise_floor_emit_zero_beats() {
        let sr = 22_050;
        let mut pcm = vec![0.0_f32; sr as usize * 4];
        let mut lcg: u32 = 42;
        for s in &mut pcm {
            lcg = lcg.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            // -55 dBFS micro-noise (~0.0018)
            *s = ((((lcg >> 16) as f32 / 32_768.0) - 1.0) * 0.0018).clamp(-1.0, 1.0);
        }
        let res = detect_beats_pcm(&pcm, sr).expect("noise floor ok");
        assert!(
            res.onsets.is_empty(),
            "noise floor at -55dBFS must emit 0 beats, got {}",
            res.onsets.len()
        );
    }

    #[test]
    fn attack_alignment_and_frame_lock_accuracy_within_one_frame() {
        let sr = 22_050;
        let offset_us = 32_000_i64; // 32 ms AAC priming offset
        let mut pcm = vec![0.0_f32; sr as usize * 5];
        let kick_times = [0.5_f32, 1.0, 1.5, 2.0, 2.5, 3.0, 3.5, 4.0];
        for &t in &kick_times {
            add_kick(&mut pcm, sr, t, 0.95);
        }
        let res = detect_beats_pcm_with_offset(&pcm, sr, offset_us).expect("offset analysis ok");
        let frames = filter_onsets_by_sensitivity(&res.onsets, 0.50, 60);
        assert_eq!(frames.len(), kick_times.len(), "frames={:?}", frames);
        for (&detected, &t_sec) in frames.iter().zip(kick_times.iter()) {
            let true_us = (f64::from(t_sec) * 1_000_000.0).round() as i64 + offset_us;
            let expected_frame = snap_us_to_frame(true_us, 60);
            assert!(
                (detected - expected_frame).abs() <= 1,
                "detected frame {detected} != expected {expected_frame} (tolerance +-1 frame @ 60fps)"
            );
        }
        assert!(frames.windows(2).all(|w| w[1] - w[0] >= 12));
    }
}
