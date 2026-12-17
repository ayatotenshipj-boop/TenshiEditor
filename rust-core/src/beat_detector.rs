use stratum_dsp::{analyze_bpm, waveform_overview, AnalysisConfig};

use crate::beat_parser::snap_us_to_frame;
use crate::error::CoreError;

const MIN_SAMPLE_RATE: u32 = 8_000;
const MAX_SAMPLE_RATE: u32 = 192_000;
pub const MAX_PCM_SAMPLES: usize = 16 * 1024 * 1024;
pub const MAX_WAVEFORM_BUCKETS: u32 = 4_096;
const ANALYSIS_POINTS_PER_SEC: u64 = 100; // 10 ms hop resolution
const MIN_REFRACTORY_POINTS: usize = 8; // 80 ms refractory window

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum OnsetBand {
    Kick,
    Secondary,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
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
/// (avoiding JVM boxed `List<Float>` allocation spikes) and runs beat detection.
pub fn detect_beats_pcm_i16_bytes(
    pcm_i16_le: &[u8],
    sample_rate: u32,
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
    detect_beats_pcm_clean(&samples, max_abs, sample_rate)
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
        let start = (b * sample_count) / buckets;
        let end = (((b + 1) * sample_count) / buckets)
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

/// Analyzes mono PCM audio samples (`[-1.0, 1.0]`) locally in Rust, prioritizing
/// low-frequency Kicks (< 200 Hz) over secondary mid/high transients (snares/hats).
pub fn detect_beats_pcm(
    mono_samples: &[f32],
    sample_rate: u32,
) -> Result<BeatAnalysisResult, CoreError> {
    if mono_samples.len() > MAX_PCM_SAMPLES {
        return Err(CoreError::SecurityLimitExceeded {
            detail: format!(
                "PCM sample count {} exceeds maximum {MAX_PCM_SAMPLES}",
                mono_samples.len()
            ),
        });
    }
    // Sanitize non-finite samples so corrupted buffers can never panic or emit NaN.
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
    detect_beats_pcm_clean(&clean, max_abs, sample_rate)
}

fn detect_beats_pcm_clean(
    clean: &[f32],
    max_abs: f32,
    sample_rate: u32,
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

    // Silent or ultra-short clip (< 200 ms) has no reliable musical beats.
    if max_abs < 1e-5 || clean.len() < (sample_rate as usize / 5) {
        return Ok(BeatAnalysisResult {
            bpm: 0.0,
            onsets: Vec::new(),
        });
    }

    let points = ((clean.len() as u64 * ANALYSIS_POINTS_PER_SEC) / u64::from(sample_rate))
        .clamp(4, clean.len() as u64) as usize;

    let overview =
        waveform_overview(clean, sample_rate, points).map_err(|err| CoreError::AudioAnalysis {
            detail: err.to_string(),
        })?;

    // Estimate global BPM using stratum-dsp (skips key detection for speed).
    let bpm = analyze_bpm(clean, sample_rate, &AnalysisConfig::default())
        .map(|res| if res.bpm.is_finite() { res.bpm } else { 0.0 })
        .unwrap_or(0.0);

    let onsets = extract_kick_prioritized_onsets(
        &overview.low,
        &overview.mid,
        &overview.high,
        overview.seconds_per_point,
    );

    Ok(BeatAnalysisResult { bpm, onsets })
}

fn extract_kick_prioritized_onsets(
    low: &[f32],
    mid: &[f32],
    high: &[f32],
    seconds_per_point: f64,
) -> Vec<BeatOnset> {
    let n = low.len().min(mid.len()).min(high.len());
    if n < 3 {
        return Vec::new();
    }

    let mut kick_flux = vec![0.0_f32; n];
    let mut sec_flux = vec![0.0_f32; n];
    let mut max_kick_flux: f32 = 0.0;
    let mut max_sec_flux: f32 = 0.0;

    for i in 1..n {
        let dk = (low[i] - low[i - 1]).max(0.0);
        let prev_sec = mid[i - 1] + high[i - 1];
        let curr_sec = mid[i] + high[i];
        let ds = (curr_sec - prev_sec).max(0.0);
        kick_flux[i] = dk;
        sec_flux[i] = ds;
        max_kick_flux = max_kick_flux.max(dk);
        max_sec_flux = max_sec_flux.max(ds);
    }

    if max_kick_flux < 1e-6 && max_sec_flux < 1e-6 {
        return Vec::new();
    }

    // Normalize both flux curves while preserving real energy ratio for kick priority.
    let global_max = max_kick_flux.max(max_sec_flux).max(1e-6);

    let mut raw_peaks: Vec<(usize, f32, OnsetBand)> = Vec::new();
    let window = 6usize;

    for i in 1..(n - 1) {
        let start = i.saturating_sub(window);
        let end = (i + window + 1).min(n);

        let local_kick_mean = kick_flux[start..end].iter().sum::<f32>() / (end - start) as f32;
        let local_sec_mean = sec_flux[start..end].iter().sum::<f32>() / (end - start) as f32;

        let kick_norm = kick_flux[i] / max_kick_flux.max(1e-6);
        let sec_norm = sec_flux[i] / max_sec_flux.max(1e-6);

        let is_kick_peak = kick_flux[i] > kick_flux[i - 1]
            && kick_flux[i] >= kick_flux[i + 1]
            && kick_flux[i] > local_kick_mean * 1.6
            && kick_flux[i] > max_kick_flux * 0.14;

        let is_sec_peak = sec_flux[i] > sec_flux[i - 1]
            && sec_flux[i] >= sec_flux[i + 1]
            && sec_flux[i] > local_sec_mean * 1.6
            && sec_flux[i] > global_max * 0.08;

        if is_kick_peak && kick_norm >= sec_norm * 0.75 {
            // Boost kick strength into [0.55, 1.0] so kicks naturally dominate low/mid sensitivity.
            let norm = kick_norm.clamp(0.0, 1.0);
            let strength = (0.55 + 0.45 * norm).clamp(0.0, 1.0);
            raw_peaks.push((i, strength, OnsetBand::Kick));
        } else if is_sec_peak {
            // Secondary transients occupy [0.05, 0.54] unless extraordinarily louder than kicks.
            let norm = sec_norm.clamp(0.0, 1.0);
            let strength = (0.05 + 0.49 * norm).clamp(0.0, 0.54);
            raw_peaks.push((i, strength, OnsetBand::Secondary));
        }
    }

    // Apply refractory suppression: keep stronger onset within MIN_REFRACTORY_POINTS.
    let mut filtered: Vec<(usize, f32, OnsetBand)> = Vec::with_capacity(raw_peaks.len());
    for peak in raw_peaks {
        if let Some(last) = filtered.last_mut() {
            if peak.0.saturating_sub(last.0) < MIN_REFRACTORY_POINTS {
                if peak.1 > last.1 {
                    *last = peak;
                }
                continue;
            }
        }
        filtered.push(peak);
    }

    filtered
        .into_iter()
        .map(|(idx, strength, band)| {
            let timestamp_us = ((idx as f64) * seconds_per_point * 1_000_000.0).round() as i64;
            BeatOnset {
                timestamp_us: timestamp_us.max(0),
                strength,
                band,
            }
        })
        .collect()
}

/// Instantaneous, zero-recompute filter for the UI's single Sensitivity / Density slider.
///
/// - `sensitivity` in `[0.0, 1.0]`:
///   - `0.0..=0.45`: strong Kicks only -> main Kicks
///   - `0.45..=1.0`: Kicks + secondary beats / snares
///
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

    // Monotonically decreasing threshold: higher sensitivity => lower threshold => more markers.
    let threshold = 1.0 - sens * 0.95;
    let allow_secondary = sens > 0.45;

    let mut frames: Vec<i64> = onsets
        .iter()
        .filter(|o| {
            if !o.strength.is_finite() || o.timestamp_us < 0 {
                return false;
            }
            match o.band {
                OnsetBand::Kick => o.strength >= threshold,
                OnsetBand::Secondary => allow_secondary && o.strength >= threshold,
            }
        })
        .map(|o| snap_us_to_frame(o.timestamp_us, fps))
        .collect();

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
        let start = (b * len) / buckets;
        let end = (((b + 1) * len) / buckets).max(start + 1).min(len);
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
    use std::f32::consts::PI;

    /// Generates a 44.1 kHz synthetic track with 120 BPM kicks (60 Hz decay every 0.5s)
    /// and weaker 2 kHz offbeat snares at 0.75s, 1.25s, etc.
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
                    samples[start + i] += 0.95 * env * (2.0 * PI * freq * t).sin();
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
                    samples[start + i] += 0.35 * env * (2.0 * PI * 2200.0 * t).sin();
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
}
