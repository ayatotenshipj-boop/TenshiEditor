use serde::{Deserialize, Serialize};

use crate::beat_detector::BeatOnset;
use crate::error::CoreError;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize, uniffi::Enum)]
pub enum AspectRatio {
    /// 3:4 (`1080×1440`) — primary recommended WIS Base format.
    #[default]
    Ratio3x4,
    /// 4:5 (`1080×1350`) — alternative recommended WIS Base format.
    Ratio4x5,
}

impl AspectRatio {
    pub const fn dimensions(self) -> (u32, u32) {
        match self {
            Self::Ratio3x4 => (1080, 1440),
            Self::Ratio4x5 => (1080, 1350),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize, uniffi::Enum)]
pub enum Fps {
    Fps30,
    #[default]
    Fps60,
}

impl Fps {
    pub const fn as_u32(self) -> u32 {
        match self {
            Self::Fps30 => 30,
            Self::Fps60 => 60,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize, uniffi::Enum)]
pub enum VideoCodec {
    #[default]
    H264,
    Hevc,
    Av1,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum ExportProfile {
    /// Compact file size (2s GOP).
    Compact,
    /// Fluid scrubbing for external re-editing in CapCut / Alight Motion / AE (0.5s GOP).
    SmoothEditing,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize, uniffi::Enum)]
pub enum BoxSide {
    #[default]
    A,
    B,
}

pub const MIN_CLIP_SPEED: f32 = 0.25;
pub const MAX_CLIP_SPEED: f32 = 4.0;

fn default_speed() -> f32 {
    1.0
}

#[derive(Debug, Clone, PartialEq, Eq, Default, Serialize, Deserialize, uniffi::Record)]
#[serde(default)]
pub struct ClipRef {
    pub id: String,
    pub uri: String,
    pub display_name: String,
    pub duration_us: i64,
    pub width: u32,
    pub height: u32,
    pub rotation_deg: u16,
    pub keyframes_us: Vec<i64>,
}

/// Top (50%, Clip A) / Bottom (50%, Clip B) WIS split box.
/// Strictly vertical Top/Bottom split — no Left/Right axis exists.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(default)]
pub struct ClipBox {
    pub id: String,
    pub name: String,
    pub clip_a: ClipRef,
    pub clip_b: ClipRef,
    pub clip_a_slip_frame: i64,
    #[serde(default = "default_speed")]
    pub clip_a_speed: f32,
    #[serde(default)]
    pub clip_a_crop_x: f32,
    pub clip_a_crop_y: f32,
    pub clip_b_slip_frame: i64,
    #[serde(default = "default_speed")]
    pub clip_b_speed: f32,
    #[serde(default)]
    pub clip_b_crop_x: f32,
    pub clip_b_crop_y: f32,
}

impl Default for ClipBox {
    fn default() -> Self {
        Self {
            id: String::new(),
            name: String::new(),
            clip_a: ClipRef::default(),
            clip_b: ClipRef::default(),
            clip_a_slip_frame: 0,
            clip_a_speed: default_speed(),
            clip_a_crop_x: 0.0,
            clip_a_crop_y: 0.0,
            clip_b_slip_frame: 0,
            clip_b_speed: default_speed(),
            clip_b_crop_x: 0.0,
            clip_b_crop_y: 0.0,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(default)]
pub struct CropTransform {
    pub scale: f32,
    pub tx: f32,
    pub ty: f32,
}

impl Default for CropTransform {
    fn default() -> Self {
        Self {
            scale: 1.0,
            tx: 0.0,
            ty: 0.0,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Enum)]
pub enum SlotKind {
    BoxSplit {
        box_id: String,
    },
    Winner {
        inherited_from_box_id: String,
        side: BoxSide,
        override_clip: Option<ClipRef>,
        slip_frame: i64,
        #[serde(default = "default_speed")]
        speed: f32,
        crop: CropTransform,
    },
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(default)]
pub struct TimelineSlot {
    pub id: String,
    pub start_frame: i64,
    pub end_frame: i64,
    pub kind: SlotKind,
}

impl Default for TimelineSlot {
    fn default() -> Self {
        Self {
            id: String::new(),
            start_frame: 0,
            end_frame: 0,
            kind: SlotKind::BoxSplit {
                box_id: String::new(),
            },
        }
    }
}

fn default_schema_version() -> u32 {
    3
}

pub const MAX_SUPPORTED_SCHEMA_VERSION: u32 = 5;

fn default_beat_sensitivity() -> f32 {
    0.45
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(default)]
pub struct ProjectState {
    #[serde(default = "default_schema_version")]
    pub schema_version: u32,
    pub id: String,
    pub name: String,
    pub aspect_ratio: AspectRatio,
    pub fps: Fps,
    pub codec: VideoCodec,
    pub audio_uri: Option<String>,
    pub audio_is_aac_compatible: bool,
    pub updated_at_epoch_ms: i64,
    pub boxes: Vec<ClipBox>,
    pub slots: Vec<TimelineSlot>,
    #[serde(default)]
    pub imported_clips: Vec<ClipRef>,
    pub beat_marker_frames: Vec<i64>,
    pub waveform_peaks: Vec<f32>,
    pub detected_bpm: f32,
    #[serde(default = "default_beat_sensitivity")]
    pub beat_sensitivity: f32,
    #[serde(default)]
    pub cached_onsets: Vec<BeatOnset>,
}

impl Default for ProjectState {
    fn default() -> Self {
        Self {
            schema_version: default_schema_version(),
            id: String::new(),
            name: String::new(),
            aspect_ratio: AspectRatio::Ratio3x4,
            fps: Fps::Fps60,
            codec: VideoCodec::H264,
            audio_uri: None,
            audio_is_aac_compatible: false,
            updated_at_epoch_ms: 0,
            boxes: Vec::new(),
            slots: Vec::new(),
            imported_clips: Vec::new(),
            beat_marker_frames: Vec::new(),
            waveform_peaks: Vec::new(),
            detected_bpm: 0.0,
            beat_sensitivity: default_beat_sensitivity(),
            cached_onsets: Vec::new(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct PixelRect {
    pub x: u32,
    pub y: u32,
    pub width: u32,
    pub height: u32,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct BoxSplitGeometry {
    pub rect_a: PixelRect,
    pub rect_b: PixelRect,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct DeviceCapabilities {
    pub has_hw_h264: bool,
    pub has_hw_hevc: bool,
    pub has_hw_av1: bool,
}

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum ExportSlotKind {
    BoxSplit {
        clip_a_uri: String,
        clip_a_duration_us: i64,
        clip_a_slip_us: i64,
        clip_a_speed: f32,
        clip_a_crop_x: f32,
        clip_a_crop_y: f32,
        clip_b_uri: String,
        clip_b_duration_us: i64,
        clip_b_slip_us: i64,
        clip_b_speed: f32,
        clip_b_crop_x: f32,
        clip_b_crop_y: f32,
        geometry: BoxSplitGeometry,
    },
    Winner {
        clip_uri: String,
        clip_duration_us: i64,
        slip_us: i64,
        speed: f32,
        crop: CropTransform,
    },
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ExportSlotPlan {
    pub slot_id: String,
    pub start_us: i64,
    pub end_us: i64,
    pub duration_us: i64,
    pub kind: ExportSlotKind,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ExportPlan {
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub codec: VideoCodec,
    pub keyframe_interval_frames: u32,
    pub can_copy_audio: bool,
    pub audio_uri: Option<String>,
    pub total_frames: i64,
    pub total_duration_us: i64,
    pub slots: Vec<ExportSlotPlan>,
}

/// Converts an integer frame index to exact integer microseconds without float drift.
pub fn frame_to_us(frame: i64, fps: u32) -> i64 {
    if frame <= 0 || fps == 0 {
        return 0;
    }
    let numerator = i128::from(frame) * 1_000_000;
    (numerator / i128::from(fps)) as i64
}

/// Single pixel-exact Top (50%) / Bottom (50%) geometry contract shared by Compose preview
/// and Media3 Transformer. Guarantees 100% canvas coverage with zero black seam and zero overlap.
pub fn compute_box_split_rects(
    canvas_w: u32,
    canvas_h: u32,
) -> Result<BoxSplitGeometry, CoreError> {
    if canvas_w < 2 || canvas_h < 2 {
        return Err(CoreError::InvalidInput {
            detail: format!("canvas dimensions {canvas_w}x{canvas_h} must be at least 2x2"),
        });
    }

    let top_h = canvas_h / 2;
    let bottom_h = canvas_h - top_h;
    Ok(BoxSplitGeometry {
        rect_a: PixelRect {
            x: 0,
            y: 0,
            width: canvas_w,
            height: top_h,
        },
        rect_b: PixelRect {
            x: 0,
            y: top_h,
            width: canvas_w,
            height: bottom_h,
        },
    })
}

/// Clamps playback speed to `[0.25, 4.0]`, replacing non-finite values with `1.0`.
pub fn clamp_clip_speed(speed: f32) -> f32 {
    if speed.is_finite() {
        speed.clamp(MIN_CLIP_SPEED, MAX_CLIP_SPEED)
    } else {
        1.0
    }
}

/// Clamps vertical framing offset inside a 50% Top/Bottom box slot to `[-0.5, 0.5]`.
pub fn clamp_box_crop_y(crop_y: f32) -> f32 {
    if crop_y.is_finite() {
        crop_y.clamp(-0.5, 0.5)
    } else {
        0.0
    }
}

/// Computes how many source-clip microseconds are consumed to fill `slot_duration_us` at `speed`.
pub fn compute_consumed_source_us(slot_duration_us: i64, speed: f32) -> i64 {
    if slot_duration_us <= 0 {
        return 0;
    }
    let safe_speed = clamp_clip_speed(speed);
    ((slot_duration_us as f64) * f64::from(safe_speed)).round() as i64
}

/// Clamps `requested_slip` safely considering playback speed so the clip start offset
/// never overflows past the clip end while respecting consumed source frames.
pub fn clamp_slip_frame_with_speed(
    requested_slip: i64,
    clip_duration_us: i64,
    slot_frames: i64,
    fps: u32,
    speed: f32,
) -> i64 {
    if clip_duration_us <= 0 || slot_frames <= 0 || fps == 0 {
        return 0;
    }
    let safe_speed = clamp_clip_speed(speed);
    let clip_frames = ((i128::from(clip_duration_us) * i128::from(fps)) / 1_000_000) as i64;
    let consumed_frames = ((slot_frames as f64) * f64::from(safe_speed)).ceil() as i64;
    let max_slip = (clip_frames - consumed_frames).max(0);
    requested_slip.clamp(0, max_slip)
}

/// Clamps a `CropTransform` to finite, safe bounds:
/// - `scale` in `[1.0, 4.0]`
/// - `tx`, `ty` in `[-(scale * 1.5), +(scale * 1.5)]`
///
/// Exact per-axis zero-black-void clamping against source/canvas aspect ratio is enforced
/// identically in both Preview (`PreviewPlayer`) and Export (`WinnerCropToCanvasEffect`)
/// so 1-finger panning works even at `scale == 1.0` on cropped 16:9 / 9:16 clips.
pub fn clamp_crop_transform(crop: CropTransform) -> CropTransform {
    let scale = if crop.scale.is_finite() {
        crop.scale.clamp(1.0, 4.0)
    } else {
        1.0
    };
    let max_pan = scale * 1.5;
    let tx = if crop.tx.is_finite() {
        crop.tx.clamp(-max_pan, max_pan)
    } else {
        0.0
    };
    let ty = if crop.ty.is_finite() {
        crop.ty.clamp(-max_pan, max_pan)
    } else {
        0.0
    };
    CropTransform { scale, tx, ty }
}

/// Clamps `requested_slip` safely to `[0, max(0, clip_frames - slot_frames)]` at 1.0x speed.
pub fn clamp_slip_frame(
    requested_slip: i64,
    clip_duration_us: i64,
    slot_frames: i64,
    fps: u32,
) -> i64 {
    clamp_slip_frame_with_speed(requested_slip, clip_duration_us, slot_frames, fps, 1.0)
}

/// Builds a strictly contiguous sequence of timeline slots from beat frame markers.
/// Every pair of consecutive boundaries forms a 90° perpendicular slot with zero gaps.
pub fn build_contiguous_slots_from_beats(
    beat_frames: &[i64],
    total_frames: i64,
    default_box_id: &str,
) -> Result<Vec<TimelineSlot>, CoreError> {
    if total_frames <= 0 {
        return Err(CoreError::InvalidInput {
            detail: "total_frames must be positive".to_string(),
        });
    }

    let mut boundaries: Vec<i64> = Vec::with_capacity(beat_frames.len() + 2);
    boundaries.push(0);
    for &f in beat_frames {
        if f > 0 && f < total_frames {
            boundaries.push(f);
        }
    }
    boundaries.push(total_frames);
    boundaries.sort_unstable();
    boundaries.dedup();

    let mut slots = Vec::with_capacity(boundaries.len().saturating_sub(1));
    for (idx, window) in boundaries.windows(2).enumerate() {
        let start_frame = window[0];
        let end_frame = window[1];
        if end_frame <= start_frame {
            continue;
        }
        slots.push(TimelineSlot {
            id: format!("slot-{idx}"),
            start_frame,
            end_frame,
            kind: SlotKind::BoxSplit {
                box_id: default_box_id.to_string(),
            },
        });
    }

    Ok(slots)
}

/// Validates all mandatory timeline invariants:
/// 1. Non-empty slots starting at frame 0.
/// 2. Positive slot duration (`end_frame > start_frame`).
/// 3. Absolute contiguity (`slot[i].start_frame == slot[i-1].end_frame`).
/// 4. Every referenced `ClipBox` exists and every `CropTransform` is finite with `scale > 0`.
pub fn validate_timeline(project: &ProjectState) -> Result<(), CoreError> {
    if project.slots.is_empty() {
        return Err(CoreError::TimelineInvariant {
            detail: "timeline must contain at least one slot".to_string(),
        });
    }

    for (idx, slot) in project.slots.iter().enumerate() {
        if idx == 0 && slot.start_frame != 0 {
            return Err(CoreError::TimelineInvariant {
                detail: format!(
                    "first slot '{}' must start at frame 0, found {}",
                    slot.id, slot.start_frame
                ),
            });
        }
        if slot.end_frame <= slot.start_frame {
            return Err(CoreError::TimelineInvariant {
                detail: format!(
                    "slot '{}' has non-positive length ({}..{})",
                    slot.id, slot.start_frame, slot.end_frame
                ),
            });
        }
        if idx > 0 {
            let prev_end = project.slots[idx - 1].end_frame;
            if slot.start_frame != prev_end {
                return Err(CoreError::TimelineInvariant {
                    detail: format!(
                        "contiguity violation at slot '{}': start_frame {} != previous end_frame {}",
                        slot.id, slot.start_frame, prev_end
                    ),
                });
            }
        }

        match &slot.kind {
            SlotKind::BoxSplit { box_id } => {
                let clip_box = find_box(project, box_id)?;
                if !clip_box.clip_a_speed.is_finite()
                    || clip_box.clip_a_speed < MIN_CLIP_SPEED
                    || clip_box.clip_a_speed > MAX_CLIP_SPEED
                    || !clip_box.clip_b_speed.is_finite()
                    || clip_box.clip_b_speed < MIN_CLIP_SPEED
                    || clip_box.clip_b_speed > MAX_CLIP_SPEED
                {
                    return Err(CoreError::TimelineInvariant {
                        detail: format!("box '{}' contains out-of-range speed", clip_box.id),
                    });
                }
                if !clip_box.clip_a_crop_x.is_finite()
                    || clip_box.clip_a_crop_x < -0.5
                    || clip_box.clip_a_crop_x > 0.5
                    || !clip_box.clip_a_crop_y.is_finite()
                    || clip_box.clip_a_crop_y < -0.5
                    || clip_box.clip_a_crop_y > 0.5
                    || !clip_box.clip_b_crop_x.is_finite()
                    || clip_box.clip_b_crop_x < -0.5
                    || clip_box.clip_b_crop_x > 0.5
                    || !clip_box.clip_b_crop_y.is_finite()
                    || clip_box.clip_b_crop_y < -0.5
                    || clip_box.clip_b_crop_y > 0.5
                {
                    return Err(CoreError::TimelineInvariant {
                        detail: format!("box '{}' contains invalid crop offset", clip_box.id),
                    });
                }
            }
            SlotKind::Winner {
                inherited_from_box_id,
                override_clip,
                speed,
                crop,
                ..
            } => {
                if override_clip.is_none() {
                    find_box(project, inherited_from_box_id)?;
                }
                if !speed.is_finite() || *speed < MIN_CLIP_SPEED || *speed > MAX_CLIP_SPEED {
                    return Err(CoreError::TimelineInvariant {
                        detail: format!("slot '{}' contains out-of-range speed", slot.id),
                    });
                }
                if !crop.scale.is_finite()
                    || crop.scale < 1.0
                    || crop.scale > 4.0
                    || !crop.tx.is_finite()
                    || !crop.ty.is_finite()
                {
                    return Err(CoreError::TimelineInvariant {
                        detail: format!("slot '{}' contains invalid crop transform", slot.id),
                    });
                }
            }
        }
    }

    Ok(())
}

fn find_box<'a>(project: &'a ProjectState, box_id: &str) -> Result<&'a ClipBox, CoreError> {
    project
        .boxes
        .iter()
        .find(|b| b.id == box_id)
        .ok_or_else(|| CoreError::TimelineInvariant {
            detail: format!("referenced ClipBox '{box_id}' does not exist"),
        })
}

/// Resolves the effective `ClipRef` for a `Winner` slot:
/// uses `override_clip` if set, otherwise inherits `clip_a` or `clip_b` from the referenced `ClipBox`.
pub fn resolve_winner_clip<'a>(
    project: &'a ProjectState,
    slot: &'a TimelineSlot,
) -> Result<&'a ClipRef, CoreError> {
    match &slot.kind {
        SlotKind::Winner {
            inherited_from_box_id,
            side,
            override_clip,
            ..
        } => {
            if let Some(ref custom) = override_clip {
                return Ok(custom);
            }
            let clip_box = find_box(project, inherited_from_box_id)?;
            Ok(match side {
                BoxSide::A => &clip_box.clip_a,
                BoxSide::B => &clip_box.clip_b,
            })
        }
        SlotKind::BoxSplit { .. } => Err(CoreError::InvalidInput {
            detail: format!("slot '{}' is a BoxSplit, not a Winner", slot.id),
        }),
    }
}

/// Generates an immutable `ExportPlan` after validating timeline invariants and hardware capabilities.
pub fn build_export_plan(
    project: &ProjectState,
    caps: DeviceCapabilities,
    profile: ExportProfile,
) -> Result<ExportPlan, CoreError> {
    validate_timeline(project)?;

    match project.codec {
        VideoCodec::H264 if !caps.has_hw_h264 => {
            return Err(CoreError::HardwareUnsupported {
                detail: "H.264 hardware encoder unavailable on this device".to_string(),
            });
        }
        VideoCodec::Hevc if !caps.has_hw_hevc => {
            return Err(CoreError::HardwareUnsupported {
                detail: "HEVC hardware encoder unavailable on this device".to_string(),
            });
        }
        VideoCodec::Av1 if !caps.has_hw_av1 => {
            return Err(CoreError::HardwareUnsupported {
                detail: "AV1 hardware encoder unavailable on this device".to_string(),
            });
        }
        _ => {}
    }

    let (width, height) = project.aspect_ratio.dimensions();
    let fps = project.fps.as_u32();
    let keyframe_interval_frames = match profile {
        ExportProfile::SmoothEditing => (fps / 2).max(1),
        ExportProfile::Compact => fps * 2,
    };

    let mut export_slots = Vec::with_capacity(project.slots.len());
    for slot in &project.slots {
        let start_us = frame_to_us(slot.start_frame, fps);
        let end_us = frame_to_us(slot.end_frame, fps);
        let duration_us = end_us - start_us;

        let kind = match &slot.kind {
            SlotKind::BoxSplit { box_id } => {
                let clip_box = find_box(project, box_id)?;
                let geometry = compute_box_split_rects(width, height)?;
                let speed_a = clamp_clip_speed(clip_box.clip_a_speed);
                let speed_b = clamp_clip_speed(clip_box.clip_b_speed);
                // VideoExporter loops seamlessly when slot_frames * speed > remaining clip tail,
                // so preserve the user's chosen starting moment anywhere inside [0, clip_frames - 1].
                let safe_slip_a = clamp_slip_frame_with_speed(
                    clip_box.clip_a_slip_frame,
                    clip_box.clip_a.duration_us,
                    1,
                    fps,
                    1.0,
                );
                let safe_slip_b = clamp_slip_frame_with_speed(
                    clip_box.clip_b_slip_frame,
                    clip_box.clip_b.duration_us,
                    1,
                    fps,
                    1.0,
                );
                ExportSlotKind::BoxSplit {
                    clip_a_uri: clip_box.clip_a.uri.clone(),
                    clip_a_duration_us: clip_box.clip_a.duration_us,
                    clip_a_slip_us: frame_to_us(safe_slip_a, fps),
                    clip_a_speed: speed_a,
                    clip_a_crop_x: clamp_box_crop_y(clip_box.clip_a_crop_x),
                    clip_a_crop_y: clamp_box_crop_y(clip_box.clip_a_crop_y),
                    clip_b_uri: clip_box.clip_b.uri.clone(),
                    clip_b_duration_us: clip_box.clip_b.duration_us,
                    clip_b_slip_us: frame_to_us(safe_slip_b, fps),
                    clip_b_speed: speed_b,
                    clip_b_crop_x: clamp_box_crop_y(clip_box.clip_b_crop_x),
                    clip_b_crop_y: clamp_box_crop_y(clip_box.clip_b_crop_y),
                    geometry,
                }
            }
            SlotKind::Winner {
                slip_frame,
                speed,
                crop,
                ..
            } => {
                let clip = resolve_winner_clip(project, slot)?;
                let safe_speed = clamp_clip_speed(*speed);
                let safe_slip =
                    clamp_slip_frame_with_speed(*slip_frame, clip.duration_us, 1, fps, 1.0);
                ExportSlotKind::Winner {
                    clip_uri: clip.uri.clone(),
                    clip_duration_us: clip.duration_us,
                    slip_us: frame_to_us(safe_slip, fps),
                    speed: safe_speed,
                    crop: clamp_crop_transform(*crop),
                }
            }
        };

        export_slots.push(ExportSlotPlan {
            slot_id: slot.id.clone(),
            start_us,
            end_us,
            duration_us,
            kind,
        });
    }

    let total_frames = project.slots.last().map_or(0, |s| s.end_frame);
    let total_duration_us = frame_to_us(total_frames, fps);

    Ok(ExportPlan {
        width,
        height,
        fps,
        codec: project.codec,
        keyframe_interval_frames,
        can_copy_audio: project.audio_uri.is_some() && project.audio_is_aac_compatible,
        audio_uri: project.audio_uri.clone(),
        total_frames,
        total_duration_us,
        slots: export_slots,
    })
}

pub fn serialize_project_json(project: &ProjectState) -> Result<String, CoreError> {
    Ok(serde_json::to_string(project)?)
}

pub fn deserialize_project_json(json: &str) -> Result<ProjectState, CoreError> {
    if json.len() > 8 * 1024 * 1024 {
        return Err(CoreError::SecurityLimitExceeded {
            detail: "project JSON exceeds maximum allowed size".to_string(),
        });
    }
    let project: ProjectState = serde_json::from_str(json)?;
    if project.schema_version == 0 || project.schema_version > MAX_SUPPORTED_SCHEMA_VERSION {
        return Err(CoreError::InvalidInput {
            detail: format!(
                "unsupported project schema_version: {}",
                project.schema_version
            ),
        });
    }
    Ok(project)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::error::CoreError;

    fn sample_clip(id: &str, duration_us: i64) -> ClipRef {
        ClipRef {
            id: id.to_string(),
            uri: format!("content://media/external/video/{id}"),
            display_name: format!("Clip {id}"),
            duration_us,
            width: 1920,
            height: 1080,
            rotation_deg: 0,
            keyframes_us: vec![0, 1_000_000],
        }
    }

    fn sample_project() -> ProjectState {
        let clip_a = sample_clip("a1", 5_000_000);
        let clip_b = sample_clip("b1", 5_000_000);
        let box1 = ClipBox {
            id: "box-1".to_string(),
            name: "Caixa 1".to_string(),
            clip_a,
            clip_b,
            clip_a_slip_frame: 12,
            clip_a_speed: 1.5,
            clip_a_crop_x: 0.15,
            clip_a_crop_y: -0.1,
            clip_b_slip_frame: 0,
            clip_b_speed: 1.0,
            clip_b_crop_x: -0.25,
            clip_b_crop_y: 0.2,
        };
        ProjectState {
            schema_version: 3,
            id: "proj-1".to_string(),
            name: "Goku vs Saitama".to_string(),
            aspect_ratio: AspectRatio::Ratio3x4,
            fps: Fps::Fps60,
            codec: VideoCodec::H264,
            audio_uri: Some("content://media/external/audio/1".to_string()),
            audio_is_aac_compatible: true,
            updated_at_epoch_ms: 1_700_000_000_000,
            boxes: vec![box1],
            slots: vec![
                TimelineSlot {
                    id: "slot-0".to_string(),
                    start_frame: 0,
                    end_frame: 60,
                    kind: SlotKind::BoxSplit {
                        box_id: "box-1".to_string(),
                    },
                },
                TimelineSlot {
                    id: "slot-1".to_string(),
                    start_frame: 60,
                    end_frame: 120,
                    kind: SlotKind::Winner {
                        inherited_from_box_id: "box-1".to_string(),
                        side: BoxSide::A,
                        override_clip: None,
                        slip_frame: 10,
                        speed: 1.25,
                        crop: CropTransform {
                            scale: 1.2,
                            tx: 0.05,
                            ty: -0.02,
                        },
                    },
                },
            ],
            imported_clips: vec![sample_clip("a1", 5_000_000), sample_clip("b1", 5_000_000)],
            beat_marker_frames: vec![60],
            waveform_peaks: vec![0.2, 0.8, 0.4],
            detected_bpm: 120.0,
            beat_sensitivity: 0.45,
            cached_onsets: Vec::new(),
        }
    }

    #[test]
    fn enforces_absolute_contiguity_and_rejects_gaps_or_overlaps() {
        let mut proj = sample_project();
        assert!(validate_timeline(&proj).is_ok());

        proj.slots[1].start_frame = 61;
        assert!(matches!(
            validate_timeline(&proj),
            Err(CoreError::TimelineInvariant { .. })
        ));

        proj.slots[1].start_frame = 59;
        assert!(matches!(
            validate_timeline(&proj),
            Err(CoreError::TimelineInvariant { .. })
        ));

        proj.slots[0].start_frame = 1;
        proj.slots[1].start_frame = 60;
        assert!(matches!(
            validate_timeline(&proj),
            Err(CoreError::TimelineInvariant { .. })
        ));
    }

    #[test]
    fn box_split_rects_are_always_top_bottom_zero_seam() {
        for (w, h) in [(1080u32, 1440u32), (1080, 1350), (1081, 1351)] {
            let tb = compute_box_split_rects(w, h).expect("top/bottom");
            assert_eq!(tb.rect_a.x, 0);
            assert_eq!(tb.rect_a.y, 0);
            assert_eq!(tb.rect_a.width, w);
            assert_eq!(tb.rect_b.x, 0);
            assert_eq!(tb.rect_b.y, tb.rect_a.height);
            assert_eq!(tb.rect_b.width, w);
            assert_eq!(tb.rect_a.height + tb.rect_b.height, h);
        }
    }

    #[test]
    fn speed_and_crop_y_clamping_and_consumed_source_duration() {
        assert!((clamp_clip_speed(0.1) - 0.25).abs() < 1e-6);
        assert!((clamp_clip_speed(9.0) - 4.0).abs() < 1e-6);
        assert!((clamp_clip_speed(f32::NAN) - 1.0).abs() < 1e-6);
        assert!((clamp_box_crop_y(-2.0) + 0.5).abs() < 1e-6);
        assert!((clamp_box_crop_y(2.0) - 0.5).abs() < 1e-6);
        assert_eq!(compute_consumed_source_us(1_000_000, 2.0), 2_000_000);
        assert_eq!(compute_consumed_source_us(1_000_000, 0.5), 500_000);
        // 5s clip @ 60fps = 300f; 60f slot @ 2.0x consumes 120f -> max slip = 180f
        assert_eq!(
            clamp_slip_frame_with_speed(250, 5_000_000, 60, 60, 2.0),
            180
        );
    }

    #[test]
    fn clamp_slip_frame_bounds_and_handles_short_clips_without_underflow() {
        assert_eq!(clamp_slip_frame(-15, 5_000_000, 60, 60), 0);
        assert_eq!(clamp_slip_frame(120, 5_000_000, 60, 60), 120);
        assert_eq!(clamp_slip_frame(999, 5_000_000, 60, 60), 240);
        assert_eq!(clamp_slip_frame(10, 500_000, 60, 60), 0);
    }

    #[test]
    fn winner_inherits_clip_from_box_and_override_does_not_mutate_box() {
        let mut proj = sample_project();
        let inherited = resolve_winner_clip(&proj, &proj.slots[1]).expect("inherited");
        assert_eq!(inherited.id, "a1");

        let custom = sample_clip("custom-99", 4_000_000);
        if let SlotKind::Winner {
            ref mut override_clip,
            ..
        } = proj.slots[1].kind
        {
            *override_clip = Some(custom);
        }

        let overridden = resolve_winner_clip(&proj, &proj.slots[1]).expect("override");
        assert_eq!(overridden.id, "custom-99");
        assert_eq!(proj.boxes[0].clip_a.id, "a1");
    }

    #[test]
    fn export_plan_rejects_av1_without_hardware_encoder_and_sets_short_gop_for_smooth_editing() {
        let mut proj = sample_project();
        proj.codec = VideoCodec::Av1;

        let no_av1 = DeviceCapabilities {
            has_hw_h264: true,
            has_hw_hevc: true,
            has_hw_av1: false,
        };
        assert!(matches!(
            build_export_plan(&proj, no_av1, ExportProfile::SmoothEditing),
            Err(CoreError::HardwareUnsupported { .. })
        ));

        let with_av1 = DeviceCapabilities {
            has_hw_h264: true,
            has_hw_hevc: true,
            has_hw_av1: true,
        };
        let smooth =
            build_export_plan(&proj, with_av1, ExportProfile::SmoothEditing).expect("smooth plan");
        assert_eq!(smooth.width, 1080);
        assert_eq!(smooth.height, 1440);
        assert_eq!(smooth.fps, 60);
        assert_eq!(smooth.keyframe_interval_frames, 30);
        assert!(smooth.can_copy_audio);
        assert_eq!(smooth.slots.len(), 2);

        let compact =
            build_export_plan(&proj, with_av1, ExportProfile::Compact).expect("compact plan");
        assert_eq!(compact.keyframe_interval_frames, 120);
    }

    #[test]
    fn project_json_roundtrip_preserves_exact_i64_frames_and_boxes() {
        let proj = sample_project();
        let json = serialize_project_json(&proj).expect("serialize");
        let parsed = deserialize_project_json(&json).expect("deserialize");
        assert_eq!(parsed, proj);
    }

    #[test]
    fn legacy_v0_1_0_and_v0_2_0_project_json_with_split_axis_deserializes_cleanly() {
        let legacy_json = r#"{
            "id": "legacy-1",
            "name": "Old Edit",
            "aspect_ratio": "Ratio3x4",
            "fps": "Fps60",
            "codec": "H264",
            "audio_uri": null,
            "audio_is_aac_compatible": false,
            "updated_at_epoch_ms": 1700000000000,
            "boxes": [{
                "id": "box-1",
                "name": "Caixa 1",
                "clip_a": {"id": "a", "uri": "u1", "duration_us": 1000000, "width": 1080, "height": 1920, "rotation_deg": 0, "keyframes_us": []},
                "clip_b": {"id": "b", "uri": "u2", "duration_us": 1000000, "width": 1080, "height": 1920, "rotation_deg": 0, "keyframes_us": []},
                "split_axis": "LeftRight"
            }],
            "slots": [{
                "id": "slot-0",
                "start_frame": 0,
                "end_frame": 60,
                "kind": {
                    "Winner": {
                        "inherited_from_box_id": "box-1",
                        "side": "A",
                        "override_clip": null,
                        "slip_frame": 0,
                        "crop": {"scale": 1.0, "tx": 0.0, "ty": 0.0}
                    }
                }
            }]
        }"#;
        let parsed = deserialize_project_json(legacy_json).expect("legacy json must deserialize");
        assert_eq!(parsed.id, "legacy-1");
        assert_eq!(parsed.schema_version, 3);
        assert_eq!(parsed.boxes.len(), 1);
        assert!((parsed.boxes[0].clip_a_speed - 1.0).abs() < 1e-6);
        assert!((parsed.boxes[0].clip_b_speed - 1.0).abs() < 1e-6);
        assert!((parsed.boxes[0].clip_a_crop_x).abs() < 1e-6);
        assert!((parsed.boxes[0].clip_b_crop_x).abs() < 1e-6);
        assert!(matches!(
            parsed.slots[0].kind,
            SlotKind::Winner { speed, .. } if (speed - 1.0).abs() < 1e-6
        ));
    }

    #[test]
    fn clamp_crop_transform_allows_1x_aspect_pan_and_clamps_extreme_or_nan_values() {
        // At 1.0x scale, 1-finger pan on 16:9 / 9:16 cropped sources is permitted up to +/- 1.5
        let at_1x = clamp_crop_transform(CropTransform {
            scale: 1.0,
            tx: 0.5,
            ty: -0.5,
        });
        assert_eq!(at_1x.scale, 1.0);
        assert!((at_1x.tx - 0.5).abs() < 1e-6);
        assert!((at_1x.ty + 0.5).abs() < 1e-6);

        let extreme_1x = clamp_crop_transform(CropTransform {
            scale: 1.0,
            tx: 9.0,
            ty: -9.0,
        });
        assert!((extreme_1x.tx - 1.5).abs() < 1e-6);
        assert!((extreme_1x.ty + 1.5).abs() < 1e-6);

        let at_4x = clamp_crop_transform(CropTransform {
            scale: 5.0,
            tx: 9.0,
            ty: -9.0,
        });
        assert_eq!(at_4x.scale, 4.0);
        assert!((at_4x.tx - 6.0).abs() < 1e-6);
        assert!((at_4x.ty + 6.0).abs() < 1e-6);

        let nan_crop = clamp_crop_transform(CropTransform {
            scale: f32::NAN,
            tx: f32::INFINITY,
            ty: f32::NEG_INFINITY,
        });
        assert_eq!(nan_crop, CropTransform::default());
    }

    #[test]
    fn export_plan_preserves_user_slip_when_slot_exceeds_clip_duration() {
        let mut proj = sample_project();
        // Make slot-1 10 seconds long (600 frames) at 1.5x speed on a 5-second clip (300 frames)
        // with slip_frame = 90 (1.5s). Exporter loops seamlessly, so slip_us must stay 1.5s.
        proj.slots[1].end_frame = 660;
        if let SlotKind::Winner {
            ref mut slip_frame,
            ref mut speed,
            ..
        } = proj.slots[1].kind
        {
            *slip_frame = 90;
            *speed = 1.5;
        }
        let caps = DeviceCapabilities {
            has_hw_h264: true,
            has_hw_hevc: true,
            has_hw_av1: false,
        };
        let plan = build_export_plan(&proj, caps, ExportProfile::SmoothEditing).expect("plan");
        match &plan.slots[1].kind {
            ExportSlotKind::Winner { slip_us, speed, .. } => {
                assert_eq!(*slip_us, frame_to_us(90, 60));
                assert!((*speed - 1.5).abs() < 1e-6);
            }
            _ => panic!("expected Winner slot"),
        }
    }

    #[test]
    fn validate_timeline_rejects_nan_box_crops_and_unsupported_schema_version() {
        let mut proj = sample_project();
        proj.boxes[0].clip_a_crop_x = f32::NAN;
        assert!(matches!(
            validate_timeline(&proj),
            Err(CoreError::TimelineInvariant { .. })
        ));

        let future_json = r#"{"schema_version":999,"id":"p-future"}"#;
        assert!(matches!(
            deserialize_project_json(future_json),
            Err(CoreError::InvalidInput { .. })
        ));
    }
}
