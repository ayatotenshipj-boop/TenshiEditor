#![deny(unsafe_op_in_unsafe_fn)]
#![deny(
    clippy::undocumented_unsafe_blocks,
    clippy::multiple_unsafe_ops_per_block,
    clippy::missing_safety_doc
)]

pub mod beat_detector;
pub mod beat_parser;
pub mod error;
pub mod mp4_inspector;
pub mod timeline;
pub mod updater;

use beat_detector::{BeatAnalysisResult, BeatOnset};
use beat_parser::ParsedBeatSheet;
use error::CoreError;
use mp4_inspector::Mp4Metadata;
use timeline::{
    AudioEditResult, AudioSegment, BoxSplitGeometry, ClipRef, CropTransform, DeviceCapabilities,
    ExportPlan, ExportProfile, FrameRange, ProjectState, SpeedRamp, SpeedRampPoint,
    SpeedRampPreset, SpeedRampStep, TimelineSlot,
};
use updater::UpdateInfo;

uniffi::setup_scaffolding!();

#[uniffi::export]
pub fn core_version() -> String {
    env!("CARGO_PKG_VERSION").to_string()
}

#[uniffi::export]
pub fn ffi_snap_us_to_frame(timestamp_us: i64, fps: u32) -> i64 {
    beat_parser::snap_us_to_frame(timestamp_us, fps)
}

#[uniffi::export]
pub fn ffi_parse_beat_xml(xml_bytes: Vec<u8>, fps: u32) -> Result<ParsedBeatSheet, CoreError> {
    beat_parser::parse_beat_xml(&xml_bytes, fps)
}

#[uniffi::export]
pub fn ffi_parse_amproj_bytes(zip_bytes: Vec<u8>, fps: u32) -> Result<ParsedBeatSheet, CoreError> {
    beat_parser::parse_amproj_bytes(&zip_bytes, fps)
}

#[uniffi::export]
pub fn ffi_detect_beats_pcm(
    mono_samples: Vec<f32>,
    sample_rate: u32,
) -> Result<BeatAnalysisResult, CoreError> {
    beat_detector::detect_beats_pcm(&mono_samples, sample_rate)
}

#[uniffi::export]
pub fn ffi_detect_beats_pcm_with_offset(
    mono_samples: Vec<f32>,
    sample_rate: u32,
    start_offset_us: i64,
) -> Result<BeatAnalysisResult, CoreError> {
    beat_detector::detect_beats_pcm_with_offset(&mono_samples, sample_rate, start_offset_us)
}

#[uniffi::export]
pub fn ffi_detect_beats_pcm_i16_bytes(
    pcm_i16_le: Vec<u8>,
    sample_rate: u32,
) -> Result<BeatAnalysisResult, CoreError> {
    beat_detector::detect_beats_pcm_i16_bytes(&pcm_i16_le, sample_rate)
}

#[uniffi::export]
pub fn ffi_detect_beats_pcm_i16_bytes_with_offset(
    pcm_i16_le: Vec<u8>,
    sample_rate: u32,
    start_offset_us: i64,
) -> Result<BeatAnalysisResult, CoreError> {
    beat_detector::detect_beats_pcm_i16_bytes_with_offset(&pcm_i16_le, sample_rate, start_offset_us)
}

#[uniffi::export]
pub fn ffi_filter_onsets_by_sensitivity(
    onsets: Vec<BeatOnset>,
    sensitivity: f32,
    fps: u32,
) -> Vec<i64> {
    beat_detector::filter_onsets_by_sensitivity(&onsets, sensitivity, fps)
}

#[uniffi::export]
pub fn ffi_compute_waveform_peaks(mono_samples: Vec<f32>, bucket_count: u32) -> Vec<f32> {
    beat_detector::compute_waveform_peaks(&mono_samples, bucket_count)
}

#[uniffi::export]
pub fn ffi_compute_waveform_peaks_i16_bytes(pcm_i16_le: Vec<u8>, bucket_count: u32) -> Vec<f32> {
    beat_detector::compute_waveform_peaks_i16_bytes(&pcm_i16_le, bucket_count)
}

#[uniffi::export]
pub fn ffi_inspect_mp4_file(path: String) -> Result<Mp4Metadata, CoreError> {
    mp4_inspector::inspect_mp4_file(&path)
}

#[uniffi::export]
pub fn ffi_compute_box_split_rects(
    canvas_w: u32,
    canvas_h: u32,
) -> Result<BoxSplitGeometry, CoreError> {
    timeline::compute_box_split_rects(canvas_w, canvas_h)
}

#[uniffi::export]
pub fn ffi_clamp_clip_speed(speed: f32) -> f32 {
    timeline::clamp_clip_speed(speed)
}

#[uniffi::export]
pub fn ffi_clamp_box_crop_y(crop_y: f32) -> f32 {
    timeline::clamp_box_crop_y(crop_y)
}

#[uniffi::export]
pub fn ffi_compute_consumed_source_us(slot_duration_us: i64, speed: f32) -> i64 {
    timeline::compute_consumed_source_us(slot_duration_us, speed)
}

#[uniffi::export]
pub fn ffi_speed_ramp_preset_points(preset: SpeedRampPreset) -> Vec<SpeedRampPoint> {
    timeline::speed_ramp_preset_points(preset)
}

#[uniffi::export]
pub fn ffi_evaluate_speed_ramp(ramp: SpeedRamp, fallback_speed: f32, norm_t: f32) -> f32 {
    timeline::evaluate_speed_ramp(&ramp, fallback_speed, norm_t)
}

#[uniffi::export]
pub fn ffi_compute_ramp_source_offset_us(
    ramp: SpeedRamp,
    fallback_speed: f32,
    slot_duration_us: i64,
    output_offset_us: i64,
) -> i64 {
    timeline::compute_ramp_source_offset_us(
        &ramp,
        fallback_speed,
        slot_duration_us,
        output_offset_us,
    )
}

#[uniffi::export]
pub fn ffi_compute_consumed_source_us_with_ramp(
    slot_duration_us: i64,
    fallback_speed: f32,
    ramp: SpeedRamp,
) -> i64 {
    timeline::compute_consumed_source_us_with_ramp(slot_duration_us, fallback_speed, &ramp)
}

#[uniffi::export]
pub fn ffi_build_speed_ramp_steps(
    ramp: SpeedRamp,
    fallback_speed: f32,
    slot_duration_us: i64,
    step_count: u32,
) -> Vec<SpeedRampStep> {
    timeline::build_speed_ramp_steps(&ramp, fallback_speed, slot_duration_us, step_count)
}

#[uniffi::export]
pub fn ffi_clamp_crop_transform(crop: CropTransform) -> CropTransform {
    timeline::clamp_crop_transform(crop)
}

#[uniffi::export]
pub fn ffi_clamp_slip_frame(
    requested_slip: i64,
    clip_duration_us: i64,
    slot_frames: i64,
    fps: u32,
) -> i64 {
    timeline::clamp_slip_frame(requested_slip, clip_duration_us, slot_frames, fps)
}

#[uniffi::export]
pub fn ffi_clamp_slip_frame_with_speed(
    requested_slip: i64,
    clip_duration_us: i64,
    slot_frames: i64,
    fps: u32,
    speed: f32,
) -> i64 {
    timeline::clamp_slip_frame_with_speed(requested_slip, clip_duration_us, slot_frames, fps, speed)
}

#[uniffi::export]
pub fn ffi_build_contiguous_slots_from_beats(
    beat_frames: Vec<i64>,
    total_frames: i64,
    default_box_id: String,
) -> Result<Vec<TimelineSlot>, CoreError> {
    timeline::build_contiguous_slots_from_beats(&beat_frames, total_frames, &default_box_id)
}

#[uniffi::export]
pub fn ffi_compute_next_beat_slot_range(
    beat_frames: Vec<i64>,
    current_end_frame: i64,
    total_frames: i64,
) -> Option<FrameRange> {
    timeline::compute_next_beat_slot_range(&beat_frames, current_end_frame, total_frames)
}

#[uniffi::export]
pub fn ffi_split_audio_segment_at_frame(
    segments: Vec<AudioSegment>,
    segment_id: String,
    split_frame: i64,
    new_segment_id: String,
    fps: u32,
) -> Result<Vec<AudioSegment>, CoreError> {
    timeline::split_audio_segment_at_frame(
        &segments,
        &segment_id,
        split_frame,
        &new_segment_id,
        fps,
    )
}

#[uniffi::export]
pub fn ffi_delete_audio_segment_ripple(
    segments: Vec<AudioSegment>,
    beat_frames: Vec<i64>,
    segment_id: String,
) -> Result<AudioEditResult, CoreError> {
    timeline::delete_audio_segment_ripple(&segments, &beat_frames, &segment_id)
}

#[uniffi::export]
pub fn ffi_trim_audio_segment_ripple(
    segments: Vec<AudioSegment>,
    beat_frames: Vec<i64>,
    segment_id: String,
    trim_start: bool,
    delta_frames: i64,
    fps: u32,
    max_source_duration_us: i64,
) -> Result<AudioEditResult, CoreError> {
    timeline::trim_audio_segment_ripple(
        &segments,
        &beat_frames,
        &segment_id,
        trim_start,
        delta_frames,
        fps,
        max_source_duration_us,
    )
}

#[uniffi::export]
pub fn ffi_split_slot_at_frame(
    project: ProjectState,
    slot_id: String,
    split_frame: i64,
    new_slot_id: String,
) -> Result<Vec<TimelineSlot>, CoreError> {
    timeline::split_slot_at_frame(&project, &slot_id, split_frame, &new_slot_id)
}

#[uniffi::export]
pub fn ffi_trim_slot_ripple(
    project: ProjectState,
    slot_id: String,
    trim_start: bool,
    delta_frames: i64,
) -> Result<Vec<TimelineSlot>, CoreError> {
    timeline::trim_slot_ripple(&project, &slot_id, trim_start, delta_frames)
}

#[uniffi::export]
pub fn ffi_trim_slot_roll(
    project: ProjectState,
    left_slot_id: String,
    new_boundary_frame: i64,
) -> Result<Vec<TimelineSlot>, CoreError> {
    timeline::trim_slot_roll(&project, &left_slot_id, new_boundary_frame)
}

#[uniffi::export]
pub fn ffi_duplicate_slot(
    project: ProjectState,
    slot_id: String,
    new_slot_id: String,
) -> Result<Vec<TimelineSlot>, CoreError> {
    timeline::duplicate_slot(&project, &slot_id, &new_slot_id)
}

#[uniffi::export]
pub fn ffi_delete_slot_ripple(
    project: ProjectState,
    slot_id: String,
) -> Result<Vec<TimelineSlot>, CoreError> {
    timeline::delete_slot_ripple(&project, &slot_id)
}

#[uniffi::export]
pub fn ffi_append_free_clip_slot(
    project: ProjectState,
    clip: ClipRef,
    slot_id: String,
) -> Vec<TimelineSlot> {
    timeline::append_free_clip_slot(&project, clip, &slot_id)
}

#[uniffi::export]
pub fn ffi_validate_timeline(project: ProjectState) -> Result<(), CoreError> {
    timeline::validate_timeline(&project)
}

#[uniffi::export]
pub fn ffi_build_export_plan(
    project: ProjectState,
    caps: DeviceCapabilities,
    profile: ExportProfile,
) -> Result<ExportPlan, CoreError> {
    timeline::build_export_plan(&project, caps, profile)
}

#[uniffi::export]
pub fn ffi_serialize_project_json(project: ProjectState) -> Result<String, CoreError> {
    timeline::serialize_project_json(&project)
}

#[uniffi::export]
pub fn ffi_deserialize_project_json(json: String) -> Result<ProjectState, CoreError> {
    timeline::deserialize_project_json(&json)
}

#[uniffi::export]
pub fn ffi_parse_github_release(
    json: String,
    current_version: String,
    expected_repo: String,
) -> Result<Option<UpdateInfo>, CoreError> {
    updater::parse_github_release(&json, &current_version, &expected_repo)
}

#[uniffi::export]
pub fn ffi_parse_sha256_checksum_file(text: String) -> Result<String, CoreError> {
    updater::parse_sha256_checksum_file(&text)
}

#[uniffi::export]
pub fn ffi_verify_file_sha256(file_path: String, expected_hex: String) -> Result<bool, CoreError> {
    updater::verify_file_sha256(&file_path, &expected_hex)
}

#[cfg(test)]
mod tests {
    use crate::core_version;
    use crate::error::CoreError;

    #[test]
    fn core_error_messages_are_human_readable() {
        let sec = CoreError::SecurityLimitExceeded {
            detail: "xml depth exceeded".to_string(),
        };
        assert!(sec.to_string().contains("xml depth exceeded"));

        let inv = CoreError::TimelineInvariant {
            detail: "gap detected".to_string(),
        };
        assert!(inv.to_string().contains("gap detected"));
    }

    #[test]
    fn core_version_is_semver() {
        let v = core_version();
        let parts: Vec<&str> = v.split('.').collect();
        assert_eq!(parts.len(), 3);
        assert!(parts.iter().all(|p| p.parse::<u32>().is_ok()));
    }
}
