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
pub const MIN_AUDIO_VOLUME: f32 = 0.0;
pub const MAX_AUDIO_VOLUME: f32 = 1.5;
pub const MIN_BOX_SCALE: f32 = 1.0;
pub const MAX_BOX_SCALE: f32 = 3.0;
pub const MIN_RAMP_INFLUENCE: f32 = 0.05;
pub const MAX_RAMP_INFLUENCE: f32 = 0.95;
pub const DEFAULT_RAMP_INFLUENCE: f32 = 0.3333;

fn default_ramp_influence() -> f32 {
    DEFAULT_RAMP_INFLUENCE
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default, Serialize, Deserialize, uniffi::Enum)]
pub enum SpeedRampPreset {
    #[default]
    None,
    EaseIn,
    EaseOut,
    Bullet,
    JumpCut,
    Montage,
    Custom,
}

#[derive(Debug, Clone, Copy, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(default)]
pub struct SpeedRampPoint {
    pub position: f32,
    pub speed: f32,
    #[serde(default = "default_ramp_influence")]
    pub in_influence: f32,
    #[serde(default = "default_ramp_influence")]
    pub out_influence: f32,
}

impl Default for SpeedRampPoint {
    fn default() -> Self {
        Self {
            position: 0.0,
            speed: default_speed(),
            in_influence: DEFAULT_RAMP_INFLUENCE,
            out_influence: DEFAULT_RAMP_INFLUENCE,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Default, Serialize, Deserialize, uniffi::Record)]
#[serde(default)]
pub struct SpeedRamp {
    pub preset: SpeedRampPreset,
    pub points: Vec<SpeedRampPoint>,
}

#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct SpeedRampStep {
    pub output_start_us: i64,
    pub output_end_us: i64,
    pub source_start_us: i64,
    pub source_end_us: i64,
    pub speed: f32,
}

fn default_speed() -> f32 {
    1.0
}

fn default_box_scale() -> f32 {
    1.0
}

fn default_volume() -> f32 {
    1.0
}

fn default_true() -> bool {
    true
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
    #[serde(default)]
    pub is_favorite: bool,
    pub clip_a: ClipRef,
    pub clip_b: ClipRef,
    pub clip_a_slip_frame: i64,
    #[serde(default = "default_speed")]
    pub clip_a_speed: f32,
    #[serde(default)]
    pub clip_a_speed_ramp: SpeedRamp,
    #[serde(default = "default_box_scale")]
    pub clip_a_scale: f32,
    #[serde(default)]
    pub clip_a_crop_x: f32,
    pub clip_a_crop_y: f32,
    #[serde(default = "default_volume")]
    pub clip_a_volume: f32,
    #[serde(default = "default_true")]
    pub clip_a_muted: bool,
    pub clip_b_slip_frame: i64,
    #[serde(default = "default_speed")]
    pub clip_b_speed: f32,
    #[serde(default)]
    pub clip_b_speed_ramp: SpeedRamp,
    #[serde(default = "default_box_scale")]
    pub clip_b_scale: f32,
    #[serde(default)]
    pub clip_b_crop_x: f32,
    pub clip_b_crop_y: f32,
    #[serde(default = "default_volume")]
    pub clip_b_volume: f32,
    #[serde(default = "default_true")]
    pub clip_b_muted: bool,
}

impl Default for ClipBox {
    fn default() -> Self {
        Self {
            id: String::new(),
            name: String::new(),
            is_favorite: false,
            clip_a: ClipRef::default(),
            clip_b: ClipRef::default(),
            clip_a_slip_frame: 0,
            clip_a_speed: default_speed(),
            clip_a_speed_ramp: SpeedRamp::default(),
            clip_a_scale: default_box_scale(),
            clip_a_crop_x: 0.0,
            clip_a_crop_y: 0.0,
            clip_a_volume: default_volume(),
            clip_a_muted: true,
            clip_b_slip_frame: 0,
            clip_b_speed: default_speed(),
            clip_b_speed_ramp: SpeedRamp::default(),
            clip_b_scale: default_box_scale(),
            clip_b_crop_x: 0.0,
            clip_b_crop_y: 0.0,
            clip_b_volume: default_volume(),
            clip_b_muted: true,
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
        #[serde(default)]
        clip_a_slip_override: Option<i64>,
        #[serde(default)]
        clip_b_slip_override: Option<i64>,
        #[serde(default)]
        clip_a_speed_override: Option<f32>,
        #[serde(default)]
        clip_b_speed_override: Option<f32>,
    },
    Winner {
        inherited_from_box_id: String,
        side: BoxSide,
        override_clip: Option<ClipRef>,
        slip_frame: i64,
        #[serde(default = "default_speed")]
        speed: f32,
        #[serde(default)]
        speed_ramp: SpeedRamp,
        crop: CropTransform,
        #[serde(default = "default_true")]
        inherit_timing: bool,
        #[serde(default = "default_volume")]
        volume: f32,
        #[serde(default = "default_true")]
        muted: bool,
    },
    Clip {
        clip: ClipRef,
        slip_frame: i64,
        #[serde(default = "default_speed")]
        speed: f32,
        #[serde(default)]
        speed_ramp: SpeedRamp,
        #[serde(default)]
        crop: CropTransform,
        #[serde(default = "default_volume")]
        volume: f32,
        #[serde(default)]
        muted: bool,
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
                clip_a_slip_override: None,
                clip_b_slip_override: None,
                clip_a_speed_override: None,
                clip_b_speed_override: None,
            },
        }
    }
}

fn default_schema_version() -> u32 {
    4
}

pub const MAX_SUPPORTED_SCHEMA_VERSION: u32 = 4;

fn default_beat_sensitivity() -> f32 {
    0.45
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(default)]
pub struct AudioSegment {
    pub id: String,
    pub start_frame: i64,
    pub end_frame: i64,
    pub source_start_us: i64,
    pub source_end_us: i64,
    #[serde(default = "default_volume")]
    pub volume: f32,
    #[serde(default)]
    pub muted: bool,
}

impl Default for AudioSegment {
    fn default() -> Self {
        Self {
            id: String::new(),
            start_frame: 0,
            end_frame: 0,
            source_start_us: 0,
            source_end_us: 0,
            volume: default_volume(),
            muted: false,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct FrameRange {
    pub start_frame: i64,
    pub end_frame: i64,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct AudioEditResult {
    pub segments: Vec<AudioSegment>,
    pub beat_marker_frames: Vec<i64>,
    pub total_audio_frames: i64,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct ExportAudioSegment {
    pub start_us: i64,
    pub end_us: i64,
    pub source_start_us: i64,
    pub source_end_us: i64,
    pub volume: f32,
    pub muted: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, uniffi::Record)]
#[serde(default)]
pub struct SavedCombo {
    pub id: String,
    pub label: String,
    pub clip_a: ClipRef,
    pub clip_b: ClipRef,
    pub clip_a_slip_frame: i64,
    #[serde(default = "default_speed")]
    pub clip_a_speed: f32,
    pub clip_b_slip_frame: i64,
    #[serde(default = "default_speed")]
    pub clip_b_speed: f32,
    pub used_at_epoch_ms: i64,
}

impl Default for SavedCombo {
    fn default() -> Self {
        Self {
            id: String::new(),
            label: String::new(),
            clip_a: ClipRef::default(),
            clip_b: ClipRef::default(),
            clip_a_slip_frame: 0,
            clip_a_speed: default_speed(),
            clip_b_slip_frame: 0,
            clip_b_speed: default_speed(),
            used_at_epoch_ms: 0,
        }
    }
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
    #[serde(default)]
    pub audio_display_name: Option<String>,
    pub audio_is_aac_compatible: bool,
    #[serde(default = "default_volume")]
    pub audio_volume: f32,
    #[serde(default)]
    pub audio_muted: bool,
    #[serde(default)]
    pub audio_duration_us: i64,
    #[serde(default)]
    pub audio_segments: Vec<AudioSegment>,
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
    #[serde(default)]
    pub saved_combos: Vec<SavedCombo>,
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
            audio_display_name: None,
            audio_is_aac_compatible: false,
            audio_volume: default_volume(),
            audio_muted: false,
            audio_duration_us: 0,
            audio_segments: Vec::new(),
            updated_at_epoch_ms: 0,
            boxes: Vec::new(),
            slots: Vec::new(),
            imported_clips: Vec::new(),
            beat_marker_frames: Vec::new(),
            waveform_peaks: Vec::new(),
            detected_bpm: 0.0,
            beat_sensitivity: default_beat_sensitivity(),
            cached_onsets: Vec::new(),
            saved_combos: Vec::new(),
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
        clip_a_speed_ramp: SpeedRamp,
        clip_a_scale: f32,
        clip_a_crop_x: f32,
        clip_a_crop_y: f32,
        clip_a_volume: f32,
        clip_a_muted: bool,
        clip_b_uri: String,
        clip_b_duration_us: i64,
        clip_b_slip_us: i64,
        clip_b_speed: f32,
        clip_b_speed_ramp: SpeedRamp,
        clip_b_scale: f32,
        clip_b_crop_x: f32,
        clip_b_crop_y: f32,
        clip_b_volume: f32,
        clip_b_muted: bool,
        geometry: BoxSplitGeometry,
    },
    Winner {
        clip_uri: String,
        clip_duration_us: i64,
        slip_us: i64,
        speed: f32,
        speed_ramp: SpeedRamp,
        crop: CropTransform,
        volume: f32,
        muted: bool,
    },
    Clip {
        clip_uri: String,
        clip_duration_us: i64,
        slip_us: i64,
        speed: f32,
        speed_ramp: SpeedRamp,
        crop: CropTransform,
        volume: f32,
        muted: bool,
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
    pub audio_volume: f32,
    pub audio_muted: bool,
    pub audio_segments: Vec<ExportAudioSegment>,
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

/// Clamps audio volume multiplier to `[0.0, 1.5]` (0%–150%), replacing non-finite values with `1.0`.
pub fn clamp_audio_volume(volume: f32) -> f32 {
    if volume.is_finite() {
        volume.clamp(MIN_AUDIO_VOLUME, MAX_AUDIO_VOLUME)
    } else {
        1.0
    }
}

/// Clamps framing offset inside a 50% Top/Bottom box slot to `[-1.5, 1.5]` (Alight Motion free pan).
pub fn clamp_box_crop_y(crop_y: f32) -> f32 {
    if crop_y.is_finite() {
        crop_y.clamp(-1.5, 1.5)
    } else {
        0.0
    }
}

/// Clamps zoom scale inside a 50% Top/Bottom box slot to `[1.0, 3.0]`.
pub fn clamp_box_scale(scale: f32) -> f32 {
    if scale.is_finite() {
        scale.clamp(MIN_BOX_SCALE, MAX_BOX_SCALE)
    } else {
        1.0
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

fn clamp_influence(inf: f32) -> f32 {
    if inf.is_finite() {
        inf.clamp(MIN_RAMP_INFLUENCE, MAX_RAMP_INFLUENCE)
    } else {
        DEFAULT_RAMP_INFLUENCE
    }
}

/// Returns canonical After Effects-style Speed Graph preset control points.
pub fn speed_ramp_preset_points(preset: SpeedRampPreset) -> Vec<SpeedRampPoint> {
    let pt = |position: f32, speed: f32, inf: f32| SpeedRampPoint {
        position,
        speed,
        in_influence: inf,
        out_influence: inf,
    };
    match preset {
        SpeedRampPreset::None | SpeedRampPreset::Custom => Vec::new(),
        SpeedRampPreset::EaseIn => vec![pt(0.0, 0.35, 0.45), pt(1.0, 2.60, 0.45)],
        SpeedRampPreset::EaseOut => vec![pt(0.0, 2.60, 0.45), pt(1.0, 0.35, 0.45)],
        SpeedRampPreset::Bullet => {
            vec![
                pt(0.0, 2.50, 0.40),
                pt(0.5, 0.30, 0.55),
                pt(1.0, 2.50, 0.40),
            ]
        }
        SpeedRampPreset::JumpCut => {
            vec![
                pt(0.0, 0.60, 0.40),
                pt(0.5, 3.20, 0.50),
                pt(1.0, 0.60, 0.40),
            ]
        }
        SpeedRampPreset::Montage => vec![
            pt(0.0, 1.80, 0.35),
            pt(0.32, 0.45, 0.45),
            pt(0.68, 1.00, 0.35),
            pt(1.0, 2.20, 0.40),
        ],
    }
}

pub fn is_speed_ramp_active(ramp: &SpeedRamp) -> bool {
    !matches!(ramp.preset, SpeedRampPreset::None)
        && (ramp.preset != SpeedRampPreset::Custom || ramp.points.len() >= 2)
}

/// Normalizes a `SpeedRamp` into sorted, clamped control points spanning `[0.0, 1.0]`.
pub fn normalize_speed_ramp(ramp: &SpeedRamp, fallback_speed: f32) -> Vec<SpeedRampPoint> {
    let base_speed = clamp_clip_speed(fallback_speed);
    let source = if matches!(ramp.preset, SpeedRampPreset::None) {
        vec![
            SpeedRampPoint {
                position: 0.0,
                speed: base_speed,
                in_influence: DEFAULT_RAMP_INFLUENCE,
                out_influence: DEFAULT_RAMP_INFLUENCE,
            },
            SpeedRampPoint {
                position: 1.0,
                speed: base_speed,
                in_influence: DEFAULT_RAMP_INFLUENCE,
                out_influence: DEFAULT_RAMP_INFLUENCE,
            },
        ]
    } else if !ramp.points.is_empty() {
        ramp.points.clone()
    } else {
        speed_ramp_preset_points(ramp.preset)
    };

    if source.len() < 2 {
        return vec![
            SpeedRampPoint {
                position: 0.0,
                speed: base_speed,
                in_influence: DEFAULT_RAMP_INFLUENCE,
                out_influence: DEFAULT_RAMP_INFLUENCE,
            },
            SpeedRampPoint {
                position: 1.0,
                speed: base_speed,
                in_influence: DEFAULT_RAMP_INFLUENCE,
                out_influence: DEFAULT_RAMP_INFLUENCE,
            },
        ];
    }

    let mut pts: Vec<SpeedRampPoint> = source
        .into_iter()
        .take(8)
        .map(|p| SpeedRampPoint {
            position: if p.position.is_finite() {
                p.position.clamp(0.0, 1.0)
            } else {
                0.0
            },
            speed: clamp_clip_speed(p.speed),
            in_influence: clamp_influence(p.in_influence),
            out_influence: clamp_influence(p.out_influence),
        })
        .collect();
    pts.sort_by(|a, b| a.position.total_cmp(&b.position));
    pts[0].position = 0.0;
    if let Some(last) = pts.last_mut() {
        last.position = 1.0;
    }
    pts
}

pub fn sanitize_speed_ramp(ramp: &SpeedRamp, fallback_speed: f32) -> SpeedRamp {
    if !is_speed_ramp_active(ramp) {
        return SpeedRamp::default();
    }
    SpeedRamp {
        preset: ramp.preset,
        points: normalize_speed_ramp(ramp, fallback_speed),
    }
}

fn eval_cubic_bezier_1d(p0: f64, p1: f64, p2: f64, p3: f64, u: f64) -> f64 {
    let inv = 1.0 - u;
    inv * inv * inv * p0 + 3.0 * inv * inv * u * p1 + 3.0 * inv * u * u * p2 + u * u * u * p3
}

fn eval_cubic_bezier_deriv(p0: f64, p1: f64, p2: f64, p3: f64, u: f64) -> f64 {
    let inv = 1.0 - u;
    3.0 * inv * inv * (p1 - p0) + 6.0 * inv * u * (p2 - p1) + 3.0 * u * u * (p3 - p2)
}

/// Evaluates instantaneous speed (`[0.25, 4.0]`) at normalized output time `norm_t` in `[0.0, 1.0]`
/// using horizontal-tangent cubic Bézier segments controlled by After Effects-style `influence`.
pub fn evaluate_speed_ramp(ramp: &SpeedRamp, fallback_speed: f32, norm_t: f32) -> f32 {
    if !is_speed_ramp_active(ramp) {
        return clamp_clip_speed(fallback_speed);
    }
    let pts = normalize_speed_ramp(ramp, fallback_speed);
    let t = if norm_t.is_finite() {
        f64::from(norm_t.clamp(0.0, 1.0))
    } else {
        0.0
    };
    if t <= 0.0 {
        return pts[0].speed;
    }
    if t >= 1.0 {
        return pts
            .last()
            .map_or(clamp_clip_speed(fallback_speed), |p| p.speed);
    }

    let mut seg_idx = 0;
    for i in 0..(pts.len() - 1) {
        if t <= f64::from(pts[i + 1].position) {
            seg_idx = i;
            break;
        }
    }
    let a = pts[seg_idx];
    let b = pts[seg_idx + 1];
    let t0 = f64::from(a.position);
    let t1 = f64::from(b.position);
    let dt = (t1 - t0).max(1e-6);
    let p1x = t0 + f64::from(a.out_influence) * dt;
    let p2x = t1 - f64::from(b.in_influence) * dt;

    // Invert x(u) = t with Newton-Raphson + bisection guard.
    let mut lo = 0.0_f64;
    let mut hi = 1.0_f64;
    let mut u = ((t - t0) / dt).clamp(0.0, 1.0);
    for _ in 0..8 {
        let x = eval_cubic_bezier_1d(t0, p1x, p2x, t1, u) - t;
        if x.abs() < 1e-6 {
            break;
        }
        if x < 0.0 {
            lo = u;
        } else {
            hi = u;
        }
        let dx = eval_cubic_bezier_deriv(t0, p1x, p2x, t1, u);
        if dx.abs() > 1e-6 {
            let next = u - x / dx;
            u = if next > lo && next < hi {
                next
            } else {
                0.5 * (lo + hi)
            };
        } else {
            u = 0.5 * (lo + hi);
        }
    }

    let v0 = f64::from(a.speed);
    let v1 = f64::from(b.speed);
    // Horizontal tangents (p1y = v0, p2y = v1) guarantee zero overshoot outside [min(v0,v1), max(v0,v1)].
    let speed = eval_cubic_bezier_1d(v0, v0, v1, v1, u);
    clamp_clip_speed(speed as f32)
}

/// Integrates instantaneous speed from `0` to `output_offset_us` via composite Simpson's rule.
/// Guaranteed strictly monotonically increasing since speed >= `0.25`.
pub fn compute_ramp_source_offset_us(
    ramp: &SpeedRamp,
    fallback_speed: f32,
    slot_duration_us: i64,
    output_offset_us: i64,
) -> i64 {
    if slot_duration_us <= 0 || output_offset_us <= 0 {
        return 0;
    }
    let clamped_out = output_offset_us.min(slot_duration_us);
    if !is_speed_ramp_active(ramp) {
        return compute_consumed_source_us(clamped_out, fallback_speed);
    }
    let t_end = (clamped_out as f64) / (slot_duration_us as f64);
    const SUB_INTERVALS: usize = 64;
    let h = t_end / (SUB_INTERVALS as f64);
    let mut sum = f64::from(evaluate_speed_ramp(ramp, fallback_speed, 0.0))
        + f64::from(evaluate_speed_ramp(ramp, fallback_speed, t_end as f32));
    for i in 1..SUB_INTERVALS {
        let ti = (i as f64) * h;
        let coeff = if i % 2 == 1 { 4.0 } else { 2.0 };
        sum += coeff * f64::from(evaluate_speed_ramp(ramp, fallback_speed, ti as f32));
    }
    let avg_integral = (h / 3.0) * sum;
    ((avg_integral * (slot_duration_us as f64)).round() as i64).max(0)
}

/// Computes total source microseconds consumed by a slot when a `SpeedRamp` may be active.
pub fn compute_consumed_source_us_with_ramp(
    slot_duration_us: i64,
    fallback_speed: f32,
    ramp: &SpeedRamp,
) -> i64 {
    compute_ramp_source_offset_us(ramp, fallback_speed, slot_duration_us, slot_duration_us)
}

/// Partitions `[0..slot_duration_us]` into piecewise-constant steps for Media3 `SpeedProvider`.
pub fn build_speed_ramp_steps(
    ramp: &SpeedRamp,
    fallback_speed: f32,
    slot_duration_us: i64,
    step_count: u32,
) -> Vec<SpeedRampStep> {
    if slot_duration_us <= 0 {
        return Vec::new();
    }
    if !is_speed_ramp_active(ramp) {
        let safe_speed = clamp_clip_speed(fallback_speed);
        let src_end = compute_consumed_source_us(slot_duration_us, safe_speed).max(1);
        return vec![SpeedRampStep {
            output_start_us: 0,
            output_end_us: slot_duration_us,
            source_start_us: 0,
            source_end_us: src_end,
            speed: safe_speed,
        }];
    }
    let n = step_count.clamp(1, 64) as i64;
    let mut steps = Vec::with_capacity(n as usize);
    let mut prev_src = 0_i64;
    for i in 0..n {
        let out_start = (slot_duration_us * i) / n;
        let out_end = if i == n - 1 {
            slot_duration_us
        } else {
            (slot_duration_us * (i + 1)) / n
        };
        let out_dur = (out_end - out_start).max(1);
        let raw_src_end =
            compute_ramp_source_offset_us(ramp, fallback_speed, slot_duration_us, out_end);
        let src_end = raw_src_end.max(prev_src + 1);
        let src_dur = (src_end - prev_src) as f64;
        let step_speed = clamp_clip_speed((src_dur / (out_dur as f64)) as f32);
        steps.push(SpeedRampStep {
            output_start_us: out_start,
            output_end_us: out_end,
            source_start_us: prev_src,
            source_end_us: src_end,
            speed: step_speed,
        });
        prev_src = src_end;
    }
    steps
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
                clip_a_slip_override: None,
                clip_b_slip_override: None,
                clip_a_speed_override: None,
                clip_b_speed_override: None,
            },
        });
    }

    Ok(slots)
}

/// Computes the next single beat interval `[current_end_frame .. next_beat]` (or up to `total_frames`
/// if no further beat exists). Used for progressive beat-by-beat placement so the first selection
/// occupies only the intro (`[0 .. beat[0]]`) instead of stretching across the entire audio track.
pub fn compute_next_beat_slot_range(
    beat_frames: &[i64],
    current_end_frame: i64,
    total_frames: i64,
) -> Option<FrameRange> {
    let start = current_end_frame.max(0);
    if total_frames <= 0 || start >= total_frames {
        return None;
    }
    let next_beat = beat_frames
        .iter()
        .copied()
        .filter(|&b| b > start && b < total_frames)
        .min();
    Some(FrameRange {
        start_frame: start,
        end_frame: next_beat.unwrap_or(total_frames),
    })
}

fn signed_frame_to_us(delta_frames: i64, fps: u32) -> i64 {
    if delta_frames == 0 || fps == 0 {
        return 0;
    }
    let numerator = i128::from(delta_frames) * 1_000_000;
    (numerator / i128::from(fps)) as i64
}

fn us_to_frames(us: i64, fps: u32) -> i64 {
    if us <= 0 || fps == 0 {
        return 0;
    }
    ((i128::from(us) * i128::from(fps) + 500_000) / 1_000_000) as i64
}

/// Splits an audio segment at `split_frame` into two contiguous segments with exact source microsecond
/// boundaries.
pub fn split_audio_segment_at_frame(
    segments: &[AudioSegment],
    segment_id: &str,
    split_frame: i64,
    new_segment_id: &str,
    fps: u32,
) -> Result<Vec<AudioSegment>, CoreError> {
    if fps == 0 {
        return Err(CoreError::InvalidInput {
            detail: "fps must be positive".to_string(),
        });
    }
    let idx = segments
        .iter()
        .position(|s| s.id == segment_id)
        .ok_or_else(|| CoreError::InvalidInput {
            detail: format!("audio segment '{segment_id}' not found"),
        })?;
    let seg = &segments[idx];
    if split_frame <= seg.start_frame || split_frame >= seg.end_frame {
        return Err(CoreError::InvalidInput {
            detail: format!(
                "split_frame {} must lie strictly inside audio segment [{}..{})",
                split_frame, seg.start_frame, seg.end_frame
            ),
        });
    }

    let delta_frames = split_frame - seg.start_frame;
    let delta_us = frame_to_us(delta_frames, fps);
    let max_mid = seg.source_end_us.saturating_sub(1).max(seg.source_start_us);
    let mid_source_us = seg
        .source_start_us
        .saturating_add(delta_us)
        .clamp(seg.source_start_us.saturating_add(1).min(max_mid), max_mid);

    let left = AudioSegment {
        end_frame: split_frame,
        source_end_us: mid_source_us.max(seg.source_start_us + 1),
        ..seg.clone()
    };
    let right = AudioSegment {
        id: new_segment_id.to_string(),
        start_frame: split_frame,
        end_frame: seg.end_frame,
        source_start_us: left.source_end_us,
        source_end_us: seg.source_end_us.max(left.source_end_us + 1),
        volume: seg.volume,
        muted: seg.muted,
    };

    let mut out = Vec::with_capacity(segments.len() + 1);
    out.extend_from_slice(&segments[..idx]);
    out.push(left);
    out.push(right);
    out.extend_from_slice(&segments[idx + 1..]);
    Ok(out)
}

/// Removes an audio segment and ripples all subsequent audio segments and beat markers left so
/// the audio track remains gapless from frame 0.
pub fn delete_audio_segment_ripple(
    segments: &[AudioSegment],
    beat_frames: &[i64],
    segment_id: &str,
) -> Result<AudioEditResult, CoreError> {
    let idx = segments
        .iter()
        .position(|s| s.id == segment_id)
        .ok_or_else(|| CoreError::InvalidInput {
            detail: format!("audio segment '{segment_id}' not found"),
        })?;
    let removed = &segments[idx];
    let removed_start = removed.start_frame;
    let removed_end = removed.end_frame;
    let removed_len = (removed_end - removed_start).max(0);

    let mut out = Vec::with_capacity(segments.len().saturating_sub(1));
    let mut cursor = 0i64;
    for (i, seg) in segments.iter().enumerate() {
        if i == idx {
            continue;
        }
        let len = (seg.end_frame - seg.start_frame).max(1);
        out.push(AudioSegment {
            start_frame: cursor,
            end_frame: cursor + len,
            ..seg.clone()
        });
        cursor += len;
    }

    let total_audio_frames = cursor;
    let mut next_beats: Vec<i64> = beat_frames
        .iter()
        .copied()
        .filter_map(|b| {
            if b <= removed_start {
                Some(b)
            } else if b <= removed_end {
                None
            } else {
                Some(b - removed_len)
            }
        })
        .filter(|&b| b > 0 && b < total_audio_frames)
        .collect();
    next_beats.sort_unstable();
    next_beats.dedup();

    Ok(AudioEditResult {
        segments: out,
        beat_marker_frames: next_beats,
        total_audio_frames,
    })
}

/// Trims the start (`trim_start = true`) or end (`trim_start = false`) of an audio segment and
/// ripples subsequent segments and beat markers accordingly.
pub fn trim_audio_segment_ripple(
    segments: &[AudioSegment],
    beat_frames: &[i64],
    segment_id: &str,
    trim_start: bool,
    delta_frames: i64,
    fps: u32,
    max_source_duration_us: i64,
) -> Result<AudioEditResult, CoreError> {
    if fps == 0 {
        return Err(CoreError::InvalidInput {
            detail: "fps must be positive".to_string(),
        });
    }
    let idx = segments
        .iter()
        .position(|s| s.id == segment_id)
        .ok_or_else(|| CoreError::InvalidInput {
            detail: format!("audio segment '{segment_id}' not found"),
        })?;
    let seg = &segments[idx];
    let old_len = (seg.end_frame - seg.start_frame).max(1);
    let min_len = old_len.clamp(1, MIN_EDIT_SLOT_FRAMES);

    let (new_len, new_source_start_us, new_source_end_us, shift_after, drop_start, drop_end) =
        if trim_start {
            let max_extend_left = us_to_frames(seg.source_start_us, fps);
            let max_trim_left = old_len - min_len;
            let applied = delta_frames.clamp(-max_extend_left, max_trim_left);
            let next_len = old_len - applied;
            let next_src_start = seg
                .source_start_us
                .saturating_add(signed_frame_to_us(applied, fps))
                .clamp(0, seg.source_end_us.saturating_sub(1).max(0));
            let shift = next_len - old_len;
            // Beats strictly inside the trimmed head `[seg.start .. seg.start + applied]` are dropped when trimming inward.
            let drop_lo = seg.start_frame;
            let drop_hi = if applied > 0 {
                seg.start_frame + applied
            } else {
                seg.start_frame
            };
            (
                next_len,
                next_src_start,
                seg.source_end_us.max(next_src_start + 1),
                shift,
                drop_lo,
                drop_hi,
            )
        } else {
            let source_cap = max_source_duration_us.max(seg.source_end_us);
            let max_extend_right = us_to_frames(source_cap - seg.source_end_us, fps);
            let min_delta = -(old_len - min_len);
            let applied = delta_frames.clamp(min_delta, max_extend_right);
            let next_len = old_len + applied;
            let next_src_end = seg
                .source_end_us
                .saturating_add(signed_frame_to_us(applied, fps))
                .clamp(
                    seg.source_start_us + 1,
                    source_cap.max(seg.source_start_us + 1),
                );
            let shift = applied;
            let drop_lo = if applied < 0 {
                seg.start_frame + next_len
            } else {
                seg.end_frame
            };
            let drop_hi = seg.end_frame;
            (
                next_len,
                seg.source_start_us,
                next_src_end,
                shift,
                drop_lo,
                drop_hi,
            )
        };

    let mut out = Vec::with_capacity(segments.len());
    let mut cursor = 0i64;
    for (i, s) in segments.iter().enumerate() {
        if i == idx {
            out.push(AudioSegment {
                start_frame: cursor,
                end_frame: cursor + new_len,
                source_start_us: new_source_start_us,
                source_end_us: new_source_end_us,
                ..s.clone()
            });
            cursor += new_len;
        } else {
            let len = (s.end_frame - s.start_frame).max(1);
            out.push(AudioSegment {
                start_frame: cursor,
                end_frame: cursor + len,
                ..s.clone()
            });
            cursor += len;
        }
    }

    let total_audio_frames = cursor;
    let mut next_beats: Vec<i64> = beat_frames
        .iter()
        .copied()
        .filter_map(|b| {
            if trim_start {
                if b < seg.start_frame {
                    Some(b)
                } else if b > drop_start && b <= drop_end {
                    None
                } else {
                    Some(b + shift_after)
                }
            } else if b <= drop_start {
                Some(b)
            } else if b <= drop_end {
                None
            } else {
                Some(b + shift_after)
            }
        })
        .filter(|&b| b > 0 && b < total_audio_frames)
        .collect();
    next_beats.sort_unstable();
    next_beats.dedup();

    Ok(AudioEditResult {
        segments: out,
        beat_marker_frames: next_beats,
        total_audio_frames,
    })
}

const MIN_EDIT_SLOT_FRAMES: i64 = 6;

fn advance_slip_frame(
    current_slip: i64,
    delta_timeline_frames: i64,
    speed: f32,
    clip_duration_us: i64,
    fps: u32,
) -> i64 {
    let safe_speed = clamp_clip_speed(speed);
    let delta_source = ((delta_timeline_frames as f64) * f64::from(safe_speed)).round() as i64;
    let raw = current_slip.saturating_add(delta_source).max(0);
    if clip_duration_us > 0 && fps > 0 {
        let clip_frames = ((i128::from(clip_duration_us) * i128::from(fps)) / 1_000_000) as i64;
        if clip_frames > 0 {
            return raw.rem_euclid(clip_frames);
        }
    }
    raw
}

/// Splits the target slot at `split_frame` into two contiguous slots while advancing the right
/// half's internal slip for seamless visual continuity without mutating shared `ClipBox` state.
pub fn split_slot_at_frame(
    project: &ProjectState,
    slot_id: &str,
    split_frame: i64,
    new_slot_id: &str,
) -> Result<Vec<TimelineSlot>, CoreError> {
    let idx = project
        .slots
        .iter()
        .position(|s| s.id == slot_id)
        .ok_or_else(|| CoreError::InvalidInput {
            detail: format!("slot '{slot_id}' not found"),
        })?;
    let slot = &project.slots[idx];
    if split_frame <= slot.start_frame || split_frame >= slot.end_frame {
        return Err(CoreError::InvalidInput {
            detail: format!(
                "split_frame {split_frame} must lie strictly inside slot ({}..{})",
                slot.start_frame, slot.end_frame
            ),
        });
    }
    let fps = project.fps.as_u32();
    let delta_frames = split_frame - slot.start_frame;

    let left_slot = TimelineSlot {
        id: slot.id.clone(),
        start_frame: slot.start_frame,
        end_frame: split_frame,
        kind: slot.kind.clone(),
    };

    let right_kind = match &slot.kind {
        SlotKind::BoxSplit {
            box_id,
            clip_a_slip_override,
            clip_b_slip_override,
            clip_a_speed_override,
            clip_b_speed_override,
        } => {
            let clip_box = find_box(project, box_id)?;
            let eff_slip_a = clip_a_slip_override.unwrap_or(clip_box.clip_a_slip_frame);
            let eff_speed_a = clip_a_speed_override.unwrap_or(clip_box.clip_a_speed);
            let eff_slip_b = clip_b_slip_override.unwrap_or(clip_box.clip_b_slip_frame);
            let eff_speed_b = clip_b_speed_override.unwrap_or(clip_box.clip_b_speed);
            SlotKind::BoxSplit {
                box_id: box_id.clone(),
                clip_a_slip_override: Some(advance_slip_frame(
                    eff_slip_a,
                    delta_frames,
                    eff_speed_a,
                    clip_box.clip_a.duration_us,
                    fps,
                )),
                clip_b_slip_override: Some(advance_slip_frame(
                    eff_slip_b,
                    delta_frames,
                    eff_speed_b,
                    clip_box.clip_b.duration_us,
                    fps,
                )),
                clip_a_speed_override: *clip_a_speed_override,
                clip_b_speed_override: *clip_b_speed_override,
            }
        }
        SlotKind::Winner {
            inherited_from_box_id,
            side,
            override_clip,
            slip_frame,
            speed,
            speed_ramp,
            crop,
            volume,
            muted,
            ..
        } => {
            let clip_dur = resolve_winner_clip(project, slot)
                .map(|c| c.duration_us)
                .unwrap_or(0);
            SlotKind::Winner {
                inherited_from_box_id: inherited_from_box_id.clone(),
                side: *side,
                override_clip: override_clip.clone(),
                slip_frame: advance_slip_frame(*slip_frame, delta_frames, *speed, clip_dur, fps),
                speed: *speed,
                speed_ramp: speed_ramp.clone(),
                crop: *crop,
                inherit_timing: false,
                volume: *volume,
                muted: *muted,
            }
        }
        SlotKind::Clip {
            clip,
            slip_frame,
            speed,
            speed_ramp,
            crop,
            volume,
            muted,
        } => SlotKind::Clip {
            clip: clip.clone(),
            slip_frame: advance_slip_frame(
                *slip_frame,
                delta_frames,
                *speed,
                clip.duration_us,
                fps,
            ),
            speed: *speed,
            speed_ramp: speed_ramp.clone(),
            crop: *crop,
            volume: *volume,
            muted: *muted,
        },
    };

    let right_slot = TimelineSlot {
        id: new_slot_id.to_string(),
        start_frame: split_frame,
        end_frame: slot.end_frame,
        kind: right_kind,
    };

    let mut out = Vec::with_capacity(project.slots.len() + 1);
    out.extend_from_slice(&project.slots[..idx]);
    out.push(left_slot);
    out.push(right_slot);
    out.extend_from_slice(&project.slots[idx + 1..]);
    Ok(out)
}

/// Ripple-trims either the start (`trim_start = true`) or end (`trim_start = false`) of `slot_id`,
/// shifting all following slots cleanly with zero gaps.
pub fn trim_slot_ripple(
    project: &ProjectState,
    slot_id: &str,
    trim_start: bool,
    delta_frames: i64,
) -> Result<Vec<TimelineSlot>, CoreError> {
    let idx = project
        .slots
        .iter()
        .position(|s| s.id == slot_id)
        .ok_or_else(|| CoreError::InvalidInput {
            detail: format!("slot '{slot_id}' not found"),
        })?;
    let slot = &project.slots[idx];
    let old_len = (slot.end_frame - slot.start_frame).max(1);
    let min_len = old_len.clamp(1, MIN_EDIT_SLOT_FRAMES);
    let fps = project.fps.as_u32();

    let (new_len, applied_start_shift) = if trim_start {
        // Positive delta trims from start (shortens slot & advances slip); negative extends start.
        let nl = (old_len.saturating_sub(delta_frames)).max(min_len);
        (nl, old_len - nl)
    } else {
        // Positive delta lengthens end; negative shortens end.
        let nl = (old_len.saturating_add(delta_frames)).max(min_len);
        (nl, 0)
    };
    let len_diff = new_len - old_len;

    let mut out = project.slots.clone();
    if trim_start && applied_start_shift != 0 {
        out[idx].kind = shift_slot_kind_slip(project, &out[idx], applied_start_shift, fps)?;
    }
    out[idx].end_frame = out[idx].start_frame + new_len;
    for s in &mut out[idx + 1..] {
        s.start_frame += len_diff;
        s.end_frame += len_diff;
    }
    Ok(out)
}

/// Roll-trims the shared cut boundary between `left_slot_id` and its immediate right neighbor,
/// leaving every other slot (and beat sync!) completely untouched.
pub fn trim_slot_roll(
    project: &ProjectState,
    left_slot_id: &str,
    new_boundary_frame: i64,
) -> Result<Vec<TimelineSlot>, CoreError> {
    let idx = project
        .slots
        .iter()
        .position(|s| s.id == left_slot_id)
        .ok_or_else(|| CoreError::InvalidInput {
            detail: format!("slot '{left_slot_id}' not found"),
        })?;
    if idx + 1 >= project.slots.len() {
        return Err(CoreError::InvalidInput {
            detail: "cannot roll-trim the last slot (no right neighbor)".to_string(),
        });
    }
    let left = &project.slots[idx];
    let right = &project.slots[idx + 1];
    let left_min = (left.end_frame - left.start_frame).clamp(1, MIN_EDIT_SLOT_FRAMES);
    let right_min = (right.end_frame - right.start_frame).clamp(1, MIN_EDIT_SLOT_FRAMES);
    let min_b = left.start_frame + left_min;
    let max_b = right.end_frame - right_min;
    if min_b > max_b {
        return Ok(project.slots.clone());
    }
    let clamped = new_boundary_frame.clamp(min_b, max_b);
    let delta = clamped - right.start_frame;
    if delta == 0 {
        return Ok(project.slots.clone());
    }

    let fps = project.fps.as_u32();
    let mut out = project.slots.clone();
    out[idx].end_frame = clamped;
    out[idx + 1].start_frame = clamped;
    out[idx + 1].kind = shift_slot_kind_slip(project, &out[idx + 1], delta, fps)?;
    Ok(out)
}

/// Duplicates `slot_id` immediately after itself, ripple-shifting all following slots.
pub fn duplicate_slot(
    project: &ProjectState,
    slot_id: &str,
    new_slot_id: &str,
) -> Result<Vec<TimelineSlot>, CoreError> {
    let idx = project
        .slots
        .iter()
        .position(|s| s.id == slot_id)
        .ok_or_else(|| CoreError::InvalidInput {
            detail: format!("slot '{slot_id}' not found"),
        })?;
    let src = &project.slots[idx];
    let dur = (src.end_frame - src.start_frame).max(1);
    let copy = TimelineSlot {
        id: new_slot_id.to_string(),
        start_frame: src.end_frame,
        end_frame: src.end_frame + dur,
        kind: src.kind.clone(),
    };

    let mut out = Vec::with_capacity(project.slots.len() + 1);
    out.extend_from_slice(&project.slots[..=idx]);
    out.push(copy);
    for s in &project.slots[idx + 1..] {
        let mut shifted = s.clone();
        shifted.start_frame += dur;
        shifted.end_frame += dur;
        out.push(shifted);
    }
    Ok(out)
}

/// Ripple-deletes `slot_id` and closes the gap by shifting all subsequent slots backward.
pub fn delete_slot_ripple(
    project: &ProjectState,
    slot_id: &str,
) -> Result<Vec<TimelineSlot>, CoreError> {
    let idx = project
        .slots
        .iter()
        .position(|s| s.id == slot_id)
        .ok_or_else(|| CoreError::InvalidInput {
            detail: format!("slot '{slot_id}' not found"),
        })?;
    let dur = (project.slots[idx].end_frame - project.slots[idx].start_frame).max(1);
    let mut out = Vec::with_capacity(project.slots.len().saturating_sub(1));
    out.extend_from_slice(&project.slots[..idx]);
    for s in &project.slots[idx + 1..] {
        let mut shifted = s.clone();
        shifted.start_frame -= dur;
        shifted.end_frame -= dur;
        out.push(shifted);
    }
    Ok(out)
}

/// Appends a free standalone video clip (`SlotKind::Clip`) to the end of the timeline
/// without requiring audio, XML, or a 2-clip Box.
pub fn append_free_clip_slot(
    project: &ProjectState,
    clip: ClipRef,
    slot_id: &str,
) -> Vec<TimelineSlot> {
    let fps = project.fps.as_u32();
    let raw_frames = if clip.duration_us > 0 {
        crate::beat_parser::snap_us_to_frame(clip.duration_us, fps)
    } else {
        i64::from(fps) * 3
    };
    let clip_frames = raw_frames.clamp(15, i64::from(fps) * 600);
    let start_frame = project.slots.last().map_or(0, |s| s.end_frame);
    let mut out = project.slots.clone();
    out.push(TimelineSlot {
        id: slot_id.to_string(),
        start_frame,
        end_frame: start_frame + clip_frames,
        kind: SlotKind::Clip {
            clip,
            slip_frame: 0,
            speed: 1.0,
            speed_ramp: SpeedRamp::default(),
            crop: CropTransform::default(),
            volume: default_volume(),
            muted: false,
        },
    });
    out
}

fn shift_slot_kind_slip(
    project: &ProjectState,
    slot: &TimelineSlot,
    delta_frames: i64,
    fps: u32,
) -> Result<SlotKind, CoreError> {
    Ok(match &slot.kind {
        SlotKind::BoxSplit {
            box_id,
            clip_a_slip_override,
            clip_b_slip_override,
            clip_a_speed_override,
            clip_b_speed_override,
        } => {
            let clip_box = find_box(project, box_id)?;
            let slip_a = clip_a_slip_override.unwrap_or(clip_box.clip_a_slip_frame);
            let speed_a = clip_a_speed_override.unwrap_or(clip_box.clip_a_speed);
            let slip_b = clip_b_slip_override.unwrap_or(clip_box.clip_b_slip_frame);
            let speed_b = clip_b_speed_override.unwrap_or(clip_box.clip_b_speed);
            SlotKind::BoxSplit {
                box_id: box_id.clone(),
                clip_a_slip_override: Some(advance_slip_frame(
                    slip_a,
                    delta_frames,
                    speed_a,
                    clip_box.clip_a.duration_us,
                    fps,
                )),
                clip_b_slip_override: Some(advance_slip_frame(
                    slip_b,
                    delta_frames,
                    speed_b,
                    clip_box.clip_b.duration_us,
                    fps,
                )),
                clip_a_speed_override: *clip_a_speed_override,
                clip_b_speed_override: *clip_b_speed_override,
            }
        }
        SlotKind::Winner {
            inherited_from_box_id,
            side,
            override_clip,
            slip_frame,
            speed,
            speed_ramp,
            crop,
            volume,
            muted,
            ..
        } => {
            let dur = resolve_winner_clip(project, slot)
                .map(|c| c.duration_us)
                .unwrap_or(0);
            SlotKind::Winner {
                inherited_from_box_id: inherited_from_box_id.clone(),
                side: *side,
                override_clip: override_clip.clone(),
                slip_frame: advance_slip_frame(*slip_frame, delta_frames, *speed, dur, fps),
                speed: *speed,
                speed_ramp: speed_ramp.clone(),
                crop: *crop,
                inherit_timing: false,
                volume: *volume,
                muted: *muted,
            }
        }
        SlotKind::Clip {
            clip,
            slip_frame,
            speed,
            speed_ramp,
            crop,
            volume,
            muted,
        } => SlotKind::Clip {
            clip: clip.clone(),
            slip_frame: advance_slip_frame(
                *slip_frame,
                delta_frames,
                *speed,
                clip.duration_us,
                fps,
            ),
            speed: *speed,
            speed_ramp: speed_ramp.clone(),
            crop: *crop,
            volume: *volume,
            muted: *muted,
        },
    })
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
            SlotKind::BoxSplit {
                box_id,
                clip_a_speed_override,
                clip_b_speed_override,
                ..
            } => {
                let clip_box = find_box(project, box_id)?;
                let eff_speed_a = clip_a_speed_override.unwrap_or(clip_box.clip_a_speed);
                let eff_speed_b = clip_b_speed_override.unwrap_or(clip_box.clip_b_speed);
                if !eff_speed_a.is_finite()
                    || eff_speed_a < MIN_CLIP_SPEED
                    || eff_speed_a > MAX_CLIP_SPEED
                    || !eff_speed_b.is_finite()
                    || eff_speed_b < MIN_CLIP_SPEED
                    || eff_speed_b > MAX_CLIP_SPEED
                {
                    return Err(CoreError::TimelineInvariant {
                        detail: format!("box '{}' contains out-of-range speed", clip_box.id),
                    });
                }
                if !clip_box.clip_a_scale.is_finite()
                    || clip_box.clip_a_scale < MIN_BOX_SCALE
                    || clip_box.clip_a_scale > MAX_BOX_SCALE
                    || !clip_box.clip_b_scale.is_finite()
                    || clip_box.clip_b_scale < MIN_BOX_SCALE
                    || clip_box.clip_b_scale > MAX_BOX_SCALE
                {
                    return Err(CoreError::TimelineInvariant {
                        detail: format!("box '{}' contains out-of-range zoom scale", clip_box.id),
                    });
                }
                if !clip_box.clip_a_crop_x.is_finite()
                    || clip_box.clip_a_crop_x < -1.5
                    || clip_box.clip_a_crop_x > 1.5
                    || !clip_box.clip_a_crop_y.is_finite()
                    || clip_box.clip_a_crop_y < -1.5
                    || clip_box.clip_a_crop_y > 1.5
                    || !clip_box.clip_b_crop_x.is_finite()
                    || clip_box.clip_b_crop_x < -1.5
                    || clip_box.clip_b_crop_x > 1.5
                    || !clip_box.clip_b_crop_y.is_finite()
                    || clip_box.clip_b_crop_y < -1.5
                    || clip_box.clip_b_crop_y > 1.5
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
            SlotKind::Clip {
                clip, speed, crop, ..
            } => {
                if clip.uri.trim().is_empty() {
                    return Err(CoreError::TimelineInvariant {
                        detail: format!("clip slot '{}' has empty media URI", slot.id),
                    });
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

    let mut prev_audio_end: i64 = 0;
    for (idx, seg) in project.audio_segments.iter().enumerate() {
        if seg.start_frame < 0 || seg.end_frame <= seg.start_frame {
            return Err(CoreError::TimelineInvariant {
                detail: format!("audio segment '{}' has invalid frame range", seg.id),
            });
        }
        if idx > 0 && seg.start_frame < prev_audio_end {
            return Err(CoreError::TimelineInvariant {
                detail: format!(
                    "audio segment '{}' overlaps or precedes previous segment (start {} < prev end {})",
                    seg.id, seg.start_frame, prev_audio_end
                ),
            });
        }
        prev_audio_end = seg.end_frame;
        if seg.source_start_us < 0 || seg.source_end_us <= seg.source_start_us {
            return Err(CoreError::TimelineInvariant {
                detail: format!("audio segment '{}' has invalid source range", seg.id),
            });
        }
        if !seg.volume.is_finite() || seg.volume < MIN_AUDIO_VOLUME || seg.volume > MAX_AUDIO_VOLUME
        {
            return Err(CoreError::TimelineInvariant {
                detail: format!("audio segment '{}' has invalid volume", seg.id),
            });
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
        SlotKind::BoxSplit { .. } | SlotKind::Clip { .. } => Err(CoreError::InvalidInput {
            detail: format!("slot '{}' is not a Winner", slot.id),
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
            SlotKind::BoxSplit {
                box_id,
                clip_a_slip_override,
                clip_b_slip_override,
                clip_a_speed_override,
                clip_b_speed_override,
            } => {
                let clip_box = find_box(project, box_id)?;
                let geometry = compute_box_split_rects(width, height)?;
                let speed_a =
                    clamp_clip_speed(clip_a_speed_override.unwrap_or(clip_box.clip_a_speed));
                let speed_b =
                    clamp_clip_speed(clip_b_speed_override.unwrap_or(clip_box.clip_b_speed));
                let raw_slip_a = clip_a_slip_override.unwrap_or(clip_box.clip_a_slip_frame);
                let raw_slip_b = clip_b_slip_override.unwrap_or(clip_box.clip_b_slip_frame);
                let safe_slip_a = clamp_slip_frame_with_speed(
                    raw_slip_a,
                    clip_box.clip_a.duration_us,
                    1,
                    fps,
                    1.0,
                );
                let safe_slip_b = clamp_slip_frame_with_speed(
                    raw_slip_b,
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
                    clip_a_speed_ramp: sanitize_speed_ramp(&clip_box.clip_a_speed_ramp, speed_a),
                    clip_a_scale: clamp_box_scale(clip_box.clip_a_scale),
                    clip_a_crop_x: clamp_box_crop_y(clip_box.clip_a_crop_x),
                    clip_a_crop_y: clamp_box_crop_y(clip_box.clip_a_crop_y),
                    clip_a_volume: clamp_audio_volume(clip_box.clip_a_volume),
                    clip_a_muted: clip_box.clip_a_muted,
                    clip_b_uri: clip_box.clip_b.uri.clone(),
                    clip_b_duration_us: clip_box.clip_b.duration_us,
                    clip_b_slip_us: frame_to_us(safe_slip_b, fps),
                    clip_b_speed: speed_b,
                    clip_b_speed_ramp: sanitize_speed_ramp(&clip_box.clip_b_speed_ramp, speed_b),
                    clip_b_scale: clamp_box_scale(clip_box.clip_b_scale),
                    clip_b_crop_x: clamp_box_crop_y(clip_box.clip_b_crop_x),
                    clip_b_crop_y: clamp_box_crop_y(clip_box.clip_b_crop_y),
                    clip_b_volume: clamp_audio_volume(clip_box.clip_b_volume),
                    clip_b_muted: clip_box.clip_b_muted,
                    geometry,
                }
            }
            SlotKind::Winner {
                slip_frame,
                speed,
                speed_ramp,
                crop,
                volume,
                muted,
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
                    speed_ramp: sanitize_speed_ramp(speed_ramp, safe_speed),
                    crop: clamp_crop_transform(*crop),
                    volume: clamp_audio_volume(*volume),
                    muted: *muted,
                }
            }
            SlotKind::Clip {
                clip,
                slip_frame,
                speed,
                speed_ramp,
                crop,
                volume,
                muted,
            } => {
                let safe_speed = clamp_clip_speed(*speed);
                let safe_slip =
                    clamp_slip_frame_with_speed(*slip_frame, clip.duration_us, 1, fps, 1.0);
                ExportSlotKind::Clip {
                    clip_uri: clip.uri.clone(),
                    clip_duration_us: clip.duration_us,
                    slip_us: frame_to_us(safe_slip, fps),
                    speed: safe_speed,
                    speed_ramp: sanitize_speed_ramp(speed_ramp, safe_speed),
                    crop: clamp_crop_transform(*crop),
                    volume: clamp_audio_volume(*volume),
                    muted: *muted,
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
    let safe_audio_volume = clamp_audio_volume(project.audio_volume);
    let any_clip_audio_active = export_slots.iter().any(|s| match &s.kind {
        ExportSlotKind::BoxSplit {
            clip_a_muted,
            clip_a_volume,
            clip_b_muted,
            clip_b_volume,
            ..
        } => (!clip_a_muted && *clip_a_volume > 0.001) || (!clip_b_muted && *clip_b_volume > 0.001),
        ExportSlotKind::Winner { muted, volume, .. }
        | ExportSlotKind::Clip { muted, volume, .. } => !muted && *volume > 0.001,
    });

    let export_audio_segments: Vec<ExportAudioSegment> = if project.audio_uri.is_some() {
        if project.audio_segments.is_empty() {
            if total_duration_us > 0 {
                let clamped_source_end_us = if project.audio_duration_us > 0 {
                    total_duration_us.min(project.audio_duration_us).max(1)
                } else {
                    total_duration_us
                };
                vec![ExportAudioSegment {
                    start_us: 0,
                    end_us: total_duration_us,
                    source_start_us: 0,
                    source_end_us: clamped_source_end_us,
                    volume: safe_audio_volume,
                    muted: project.audio_muted,
                }]
            } else {
                Vec::new()
            }
        } else {
            project
                .audio_segments
                .iter()
                .filter_map(|seg| {
                    let start_us = frame_to_us(seg.start_frame, fps);
                    let raw_end_us = frame_to_us(seg.end_frame, fps);
                    if start_us >= total_duration_us || raw_end_us <= start_us {
                        return None;
                    }
                    let end_us = raw_end_us.min(total_duration_us);
                    let clipped_dur = end_us - start_us;
                    let src_start = seg.source_start_us.max(0);
                    let src_end = seg
                        .source_start_us
                        .saturating_add(clipped_dur)
                        .min(seg.source_end_us)
                        .max(src_start + 1);
                    let eff_vol =
                        clamp_audio_volume(safe_audio_volume * clamp_audio_volume(seg.volume));
                    let eff_muted = project.audio_muted || seg.muted || eff_vol <= 0.001;
                    Some(ExportAudioSegment {
                        start_us,
                        end_us,
                        source_start_us: src_start,
                        source_end_us: src_end,
                        volume: eff_vol,
                        muted: eff_muted,
                    })
                })
                .collect()
        }
    } else {
        Vec::new()
    };

    let single_untouched_audio = export_audio_segments.len() == 1
        && export_audio_segments[0].start_us == 0
        && export_audio_segments[0].source_start_us == 0
        && !export_audio_segments[0].muted
        && (export_audio_segments[0].volume - 1.0).abs() < 0.01;

    Ok(ExportPlan {
        width,
        height,
        fps,
        codec: project.codec,
        keyframe_interval_frames,
        can_copy_audio: project.audio_uri.is_some()
            && project.audio_is_aac_compatible
            && single_untouched_audio
            && !any_clip_audio_active,
        audio_uri: project.audio_uri.clone(),
        audio_volume: safe_audio_volume,
        audio_muted: project.audio_muted,
        audio_segments: export_audio_segments,
        total_frames,
        total_duration_us,
        slots: export_slots,
    })
}

pub fn serialize_project_json(project: &ProjectState) -> Result<String, CoreError> {
    Ok(serde_json::to_string(project)?)
}

/// Migrates legacy project schemas (v1/v2/v3) cleanly forward to schema v4.
fn migrate_project_schema(project: &mut ProjectState) {
    if project.schema_version < 4 {
        project.schema_version = 4;
    }
}

/// Normalizes non-finite floats, clamps volume/crop ranges, and sorts/trims overlapping
/// audio segments on load so mildly damaged saves remain editable while `validate_timeline`
/// stays strict for export.
fn sanitize_project_state(project: &mut ProjectState) {
    if !project.audio_volume.is_finite() {
        project.audio_volume = default_volume();
    } else {
        project.audio_volume = project
            .audio_volume
            .clamp(MIN_AUDIO_VOLUME, MAX_AUDIO_VOLUME);
    }

    if !project.beat_sensitivity.is_finite() {
        project.beat_sensitivity = default_beat_sensitivity();
    } else {
        project.beat_sensitivity = project.beat_sensitivity.clamp(0.0, 1.0);
    }

    for clip_box in &mut project.boxes {
        for (scale, crop_x, crop_y, volume) in [
            (
                &mut clip_box.clip_a_scale,
                &mut clip_box.clip_a_crop_x,
                &mut clip_box.clip_a_crop_y,
                &mut clip_box.clip_a_volume,
            ),
            (
                &mut clip_box.clip_b_scale,
                &mut clip_box.clip_b_crop_x,
                &mut clip_box.clip_b_crop_y,
                &mut clip_box.clip_b_volume,
            ),
        ] {
            *scale = if scale.is_finite() {
                scale.clamp(1.0, 4.0)
            } else {
                1.0
            };
            if !crop_x.is_finite() {
                *crop_x = 0.0;
            }
            if !crop_y.is_finite() {
                *crop_y = 0.0;
            }
            *volume = if volume.is_finite() {
                volume.clamp(MIN_AUDIO_VOLUME, MAX_AUDIO_VOLUME)
            } else {
                default_volume()
            };
        }
    }

    for slot in &mut project.slots {
        match &mut slot.kind {
            SlotKind::BoxSplit { .. } => {}
            SlotKind::Winner { crop, .. } | SlotKind::Clip { crop, .. } => {
                crop.scale = if crop.scale.is_finite() {
                    crop.scale.clamp(1.0, 4.0)
                } else {
                    1.0
                };
                crop.tx = if crop.tx.is_finite() { crop.tx } else { 0.0 };
                crop.ty = if crop.ty.is_finite() { crop.ty } else { 0.0 };
            }
        }
    }

    // Sort and remove degenerate/overlapping audio segments.
    project.audio_segments.retain(|s| {
        s.start_frame >= 0 && s.end_frame > s.start_frame && s.source_end_us > s.source_start_us
    });
    project
        .audio_segments
        .sort_by_key(|s| (s.start_frame, s.end_frame));
    let mut cursor = 0i64;
    let mut cleaned = Vec::with_capacity(project.audio_segments.len());
    for mut seg in project.audio_segments.drain(..) {
        seg.volume = if seg.volume.is_finite() {
            seg.volume.clamp(MIN_AUDIO_VOLUME, MAX_AUDIO_VOLUME)
        } else {
            default_volume()
        };
        if seg.start_frame < cursor {
            seg.start_frame = cursor;
        }
        if seg.end_frame > seg.start_frame {
            cursor = seg.end_frame;
            cleaned.push(seg);
        }
    }
    project.audio_segments = cleaned;

    for combo in &mut project.saved_combos {
        combo.clip_a_speed = if combo.clip_a_speed.is_finite() {
            combo.clip_a_speed.clamp(0.25, 4.0)
        } else {
            default_speed()
        };
        combo.clip_b_speed = if combo.clip_b_speed.is_finite() {
            combo.clip_b_speed.clamp(0.25, 4.0)
        } else {
            default_speed()
        };
    }
}

pub fn deserialize_project_json(json: &str) -> Result<ProjectState, CoreError> {
    if json.len() > 8 * 1024 * 1024 {
        return Err(CoreError::SecurityLimitExceeded {
            detail: "project JSON exceeds maximum allowed size".to_string(),
        });
    }
    let mut project: ProjectState = serde_json::from_str(json)?;
    if project.schema_version == 0 || project.schema_version > MAX_SUPPORTED_SCHEMA_VERSION {
        return Err(CoreError::InvalidInput {
            detail: format!(
                "unsupported project schema_version: {}",
                project.schema_version
            ),
        });
    }
    migrate_project_schema(&mut project);
    sanitize_project_state(&mut project);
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
            is_favorite: false,
            clip_a,
            clip_b,
            clip_a_slip_frame: 12,
            clip_a_speed: 1.5,
            clip_a_speed_ramp: SpeedRamp::default(),
            clip_a_scale: 1.0,
            clip_a_crop_x: 0.15,
            clip_a_crop_y: -0.1,
            clip_a_volume: 1.0,
            clip_a_muted: true,
            clip_b_slip_frame: 0,
            clip_b_speed: 1.0,
            clip_b_speed_ramp: SpeedRamp::default(),
            clip_b_scale: 1.0,
            clip_b_crop_x: -0.25,
            clip_b_crop_y: 0.2,
            clip_b_volume: 1.0,
            clip_b_muted: true,
        };
        ProjectState {
            schema_version: 4,
            id: "proj-1".to_string(),
            name: "Goku vs Saitama".to_string(),
            aspect_ratio: AspectRatio::Ratio3x4,
            fps: Fps::Fps60,
            codec: VideoCodec::H264,
            audio_uri: Some("content://media/external/audio/1".to_string()),
            audio_display_name: None,
            audio_is_aac_compatible: true,
            audio_volume: 1.0,
            audio_muted: false,
            audio_duration_us: 0,
            audio_segments: Vec::new(),
            updated_at_epoch_ms: 1_700_000_000_000,
            boxes: vec![box1],
            slots: vec![
                TimelineSlot {
                    id: "slot-0".to_string(),
                    start_frame: 0,
                    end_frame: 60,
                    kind: SlotKind::BoxSplit {
                        box_id: "box-1".to_string(),
                        clip_a_slip_override: None,
                        clip_b_slip_override: None,
                        clip_a_speed_override: None,
                        clip_b_speed_override: None,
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
                        speed_ramp: SpeedRamp::default(),
                        crop: CropTransform {
                            scale: 1.2,
                            tx: 0.05,
                            ty: -0.02,
                        },
                        inherit_timing: true,
                        volume: 1.0,
                        muted: true,
                    },
                },
            ],
            imported_clips: vec![sample_clip("a1", 5_000_000), sample_clip("b1", 5_000_000)],
            beat_marker_frames: vec![60],
            waveform_peaks: vec![0.2, 0.8, 0.4],
            detected_bpm: 120.0,
            beat_sensitivity: 0.45,
            cached_onsets: Vec::new(),
            saved_combos: Vec::new(),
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
        assert!((clamp_box_crop_y(-2.0) + 1.5).abs() < 1e-6);
        assert!((clamp_box_crop_y(2.0) - 1.5).abs() < 1e-6);
        assert!((clamp_box_crop_y(0.85) - 0.85).abs() < 1e-6);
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
        assert_eq!(parsed.schema_version, 4);
        assert!(parsed.audio_display_name.is_none());
        assert!(parsed.saved_combos.is_empty());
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

    #[test]
    fn split_slot_preserves_contiguity_and_advances_slip_without_mutating_shared_box() {
        let proj = sample_project();
        let next_slots = split_slot_at_frame(&proj, "slot-0", 30, "slot-0b").expect("split ok");
        assert_eq!(next_slots.len(), 3);
        assert_eq!(next_slots[0].start_frame, 0);
        assert_eq!(next_slots[0].end_frame, 30);
        assert_eq!(next_slots[1].id, "slot-0b");
        assert_eq!(next_slots[1].start_frame, 30);
        assert_eq!(next_slots[1].end_frame, 60);
        assert_eq!(next_slots[2].start_frame, 60);
        assert_eq!(next_slots[2].end_frame, 120);

        // BoxSplit right half gets per-slot slip override: 12 + round(30 * 1.5) = 57
        match &next_slots[1].kind {
            SlotKind::BoxSplit {
                clip_a_slip_override,
                clip_b_slip_override,
                ..
            } => {
                assert_eq!(*clip_a_slip_override, Some(57));
                assert_eq!(*clip_b_slip_override, Some(30));
            }
            _ => panic!("expected BoxSplit"),
        }
        let mut updated = proj.clone();
        updated.slots = next_slots;
        validate_timeline(&updated).expect("timeline valid after split");
    }

    #[test]
    fn trim_ripple_roll_duplicate_and_delete_keep_zero_gaps() {
        let mut proj = sample_project();
        // Append a free video Clip slot
        let free_clip = sample_clip("free1", 2_000_000); // 120 frames @ 60fps
        proj.slots = append_free_clip_slot(&proj, free_clip, "slot-free");
        assert_eq!(proj.slots.len(), 3);
        assert_eq!(proj.slots[2].start_frame, 120);
        assert_eq!(proj.slots[2].end_frame, 240);
        validate_timeline(&proj).expect("valid after free clip append");

        // Ripple trim right edge of slot-0 by +30 frames (60 -> 90)
        proj.slots = trim_slot_ripple(&proj, "slot-0", false, 30).expect("ripple trim ok");
        assert_eq!(proj.slots[0].end_frame, 90);
        assert_eq!(proj.slots[1].start_frame, 90);
        assert_eq!(proj.slots[1].end_frame, 150);
        assert_eq!(proj.slots[2].start_frame, 150);
        assert_eq!(proj.slots[2].end_frame, 270);
        validate_timeline(&proj).expect("valid after ripple trim");

        // Roll boundary between slot-0 and slot-1 from 90 to 75 (total duration unchanged!)
        proj.slots = trim_slot_roll(&proj, "slot-0", 75).expect("roll trim ok");
        assert_eq!(proj.slots[0].end_frame, 75);
        assert_eq!(proj.slots[1].start_frame, 75);
        assert_eq!(proj.slots[1].end_frame, 150);
        assert_eq!(proj.slots[2].end_frame, 270);
        validate_timeline(&proj).expect("valid after roll trim");

        // Duplicate slot-free
        proj.slots = duplicate_slot(&proj, "slot-free", "slot-free-copy").expect("dup ok");
        assert_eq!(proj.slots.len(), 4);
        assert_eq!(proj.slots[3].id, "slot-free-copy");
        assert_eq!(proj.slots[3].start_frame, 270);
        assert_eq!(proj.slots[3].end_frame, 390);
        validate_timeline(&proj).expect("valid after duplicate");

        // Ripple delete slot-1
        proj.slots = delete_slot_ripple(&proj, "slot-1").expect("delete ok");
        assert_eq!(proj.slots.len(), 3);
        assert_eq!(proj.slots[0].end_frame, 75);
        assert_eq!(proj.slots[1].start_frame, 75);
        assert_eq!(proj.slots[2].end_frame, 315);
        validate_timeline(&proj).expect("valid after ripple delete");
    }

    #[test]
    fn box_scale_validation_and_export_plan_propagation() {
        let mut proj = sample_project();
        proj.boxes[0].is_favorite = true;
        proj.boxes[0].clip_a_scale = 2.25;
        proj.boxes[0].clip_b_scale = 1.5;

        let json = serialize_project_json(&proj).expect("serialize");
        let parsed = deserialize_project_json(&json).expect("deserialize");
        assert!(parsed.boxes[0].is_favorite);
        assert!((parsed.boxes[0].clip_a_scale - 2.25).abs() < 1e-5);
        assert!((parsed.boxes[0].clip_b_scale - 1.5).abs() < 1e-5);

        let caps = DeviceCapabilities {
            has_hw_h264: true,
            has_hw_hevc: true,
            has_hw_av1: false,
        };
        let plan = build_export_plan(&parsed, caps, ExportProfile::SmoothEditing).expect("plan");
        match &plan.slots[0].kind {
            ExportSlotKind::BoxSplit {
                clip_a_scale,
                clip_b_scale,
                ..
            } => {
                assert!((*clip_a_scale - 2.25).abs() < 1e-5);
                assert!((*clip_b_scale - 1.5).abs() < 1e-5);
            }
            _ => panic!("expected BoxSplit"),
        }

        // Out-of-range scale must be rejected by validate_timeline
        proj.boxes[0].clip_a_scale = 4.5;
        assert!(validate_timeline(&proj).is_err());
        proj.boxes[0].clip_a_scale = f32::NAN;
        assert!(validate_timeline(&proj).is_err());
    }

    #[test]
    fn compute_next_beat_slot_range_advances_progressively_intro_first() {
        let beats = vec![120, 240, 360];
        assert_eq!(
            compute_next_beat_slot_range(&beats, 0, 600),
            Some(FrameRange {
                start_frame: 0,
                end_frame: 120
            })
        );
        assert_eq!(
            compute_next_beat_slot_range(&beats, 120, 600),
            Some(FrameRange {
                start_frame: 120,
                end_frame: 240
            })
        );
        assert_eq!(
            compute_next_beat_slot_range(&beats, 360, 600),
            Some(FrameRange {
                start_frame: 360,
                end_frame: 600
            })
        );
        assert_eq!(compute_next_beat_slot_range(&beats, 600, 600), None);
        // No beats -> single full range
        assert_eq!(
            compute_next_beat_slot_range(&[], 0, 600),
            Some(FrameRange {
                start_frame: 0,
                end_frame: 600
            })
        );
    }

    #[test]
    fn audio_segment_split_delete_ripple_trim_and_legacy_export_plan() {
        let initial = vec![AudioSegment {
            id: "aud-0".to_string(),
            start_frame: 0,
            end_frame: 360,
            source_start_us: 0,
            source_end_us: 6_000_000,
            volume: 1.0,
            muted: false,
        }];
        // Split at frame 120 (2.0s @ 60fps)
        let split =
            split_audio_segment_at_frame(&initial, "aud-0", 120, "aud-1", 60).expect("split");
        assert_eq!(split.len(), 2);
        assert_eq!(split[0].start_frame, 0);
        assert_eq!(split[0].end_frame, 120);
        assert_eq!(split[0].source_end_us, 2_000_000);
        assert_eq!(split[1].start_frame, 120);
        assert_eq!(split[1].end_frame, 360);
        assert_eq!(split[1].source_start_us, 2_000_000);
        assert_eq!(split[1].source_end_us, 6_000_000);

        // Delete first segment [0..120] -> ripple shifts second to [0..240] and beats left by 120
        let beats = vec![60, 120, 180, 300];
        let deleted = delete_audio_segment_ripple(&split, &beats, "aud-0").expect("delete");
        assert_eq!(deleted.segments.len(), 1);
        assert_eq!(deleted.segments[0].start_frame, 0);
        assert_eq!(deleted.segments[0].end_frame, 240);
        assert_eq!(deleted.segments[0].source_start_us, 2_000_000);
        assert_eq!(deleted.total_audio_frames, 240);
        assert_eq!(deleted.beat_marker_frames, vec![60, 180]);

        // Trim start of remaining segment by +60 frames (1s) -> source_start advances to 3s, beats shift left
        let trimmed = trim_audio_segment_ripple(
            &deleted.segments,
            &deleted.beat_marker_frames,
            "aud-1",
            true,
            60,
            60,
            6_000_000,
        )
        .expect("trim start");
        assert_eq!(trimmed.segments[0].start_frame, 0);
        assert_eq!(trimmed.segments[0].end_frame, 180);
        assert_eq!(trimmed.segments[0].source_start_us, 3_000_000);
        assert_eq!(trimmed.beat_marker_frames, vec![120]);

        // Export plan: legacy project (empty audio_segments) gets 1 implicit continuous segment
        let mut proj = sample_project();
        proj.audio_uri = Some("content://audio/song.m4a".to_string());
        proj.audio_is_aac_compatible = true;
        let caps = DeviceCapabilities {
            has_hw_h264: true,
            has_hw_hevc: true,
            has_hw_av1: false,
        };
        let legacy_plan =
            build_export_plan(&proj, caps, ExportProfile::SmoothEditing).expect("legacy");
        assert_eq!(legacy_plan.audio_segments.len(), 1);
        assert_eq!(legacy_plan.audio_segments[0].source_start_us, 0);
        assert!(legacy_plan.can_copy_audio);

        // Export plan with cut audio segments inside video duration disables raw copy and emits both segments
        proj.slots[1].end_frame = 360;
        proj.audio_segments = split;
        let cut_plan = build_export_plan(&proj, caps, ExportProfile::SmoothEditing).expect("cut");
        assert!(!cut_plan.can_copy_audio);
        assert_eq!(cut_plan.audio_segments.len(), 2);
        assert_eq!(cut_plan.audio_segments[1].source_start_us, 2_000_000);
    }

    #[test]
    fn legacy_v3_project_json_migrates_to_v4_with_default_combos_and_audio_name() {
        let mut proj = sample_project();
        proj.schema_version = 3;
        proj.audio_display_name = None;
        proj.saved_combos.clear();

        let v3_json = serialize_project_json(&proj)
            .expect("serialize v3")
            .replace(r#""audio_display_name":null,"#, "")
            .replace(r#","saved_combos":[]"#, "");
        let migrated = deserialize_project_json(&v3_json).expect("v3 must migrate cleanly to v4");
        assert_eq!(migrated.schema_version, 4);
        assert!(migrated.audio_display_name.is_none());
        assert!(migrated.saved_combos.is_empty());

        let mut with_combos = migrated;
        with_combos.audio_display_name = Some("Phonk Beat.m4a".to_string());
        with_combos.saved_combos.push(SavedCombo {
            id: "combo-1".to_string(),
            label: "Goku vs Saitama".to_string(),
            clip_a: sample_clip("a1", 5_000_000),
            clip_b: sample_clip("b1", 5_000_000),
            clip_a_slip_frame: 5,
            clip_a_speed: 1.5,
            clip_b_slip_frame: 2,
            clip_b_speed: 0.75,
            used_at_epoch_ms: 1_700_000_123_456,
        });
        let roundtrip_json = serialize_project_json(&with_combos).expect("serialize v4");
        let parsed = deserialize_project_json(&roundtrip_json).expect("deserialize v4");
        assert_eq!(parsed, with_combos);
    }

    #[test]
    fn export_plan_clamps_default_audio_segment_to_audio_duration_us() {
        let mut proj = sample_project();
        proj.audio_uri = Some("content://audio/short.m4a".to_string());
        proj.audio_is_aac_compatible = true;
        proj.audio_duration_us = 4_000_000;
        proj.audio_segments.clear();
        // Make total timeline duration 10s (600 frames @ 60fps), longer than the 4s audio clip.
        proj.slots[1].end_frame = 600;
        let caps = DeviceCapabilities {
            has_hw_h264: true,
            has_hw_hevc: false,
            has_hw_av1: false,
        };
        let plan = build_export_plan(&proj, caps, ExportProfile::Compact).expect("export plan");
        assert_eq!(plan.audio_segments.len(), 1);
        assert_eq!(plan.audio_segments[0].source_start_us, 0);
        assert_eq!(plan.audio_segments[0].source_end_us, 4_000_000);
    }

    #[test]
    fn speed_ramp_json_backward_compat_v4() {
        let proj = sample_project();
        let legacy_json = serialize_project_json(&proj)
            .expect("serialize")
            .replace(r#""clip_a_speed_ramp":{"preset":"None","points":[]},"#, "")
            .replace(r#""clip_b_speed_ramp":{"preset":"None","points":[]},"#, "")
            .replace(r#""speed_ramp":{"preset":"None","points":[]},"#, "");
        let parsed = deserialize_project_json(&legacy_json).expect("backward compat v4");
        assert_eq!(parsed.boxes[0].clip_a_speed_ramp, SpeedRamp::default());
        assert_eq!(parsed.boxes[0].clip_b_speed_ramp, SpeedRamp::default());
    }

    #[test]
    fn speed_ramp_bezier_bounds_and_monotonicity() {
        let presets = [
            SpeedRampPreset::EaseIn,
            SpeedRampPreset::EaseOut,
            SpeedRampPreset::Bullet,
            SpeedRampPreset::JumpCut,
            SpeedRampPreset::Montage,
        ];
        for preset in presets {
            let ramp = SpeedRamp {
                preset,
                points: Vec::new(),
            };
            let mut prev_src = 0_i64;
            for step in 0..=20 {
                let t = (step as f32) / 20.0;
                let v = evaluate_speed_ramp(&ramp, 1.0, t);
                assert!(
                    (MIN_CLIP_SPEED..=MAX_CLIP_SPEED).contains(&v),
                    "speed {v} out of range for {preset:?} at t={t}"
                );
                let out_us = ((step as i64) * 1_000_000) / 20;
                let src = compute_ramp_source_offset_us(&ramp, 1.0, 1_000_000, out_us);
                assert!(
                    src >= prev_src,
                    "integral must be monotonic for {preset:?}: {src} < {prev_src}"
                );
                prev_src = src;
            }
            let steps = build_speed_ramp_steps(&ramp, 1.0, 1_000_000, 24);
            assert_eq!(steps.len(), 24);
            assert_eq!(steps.first().unwrap().output_start_us, 0);
            assert_eq!(steps.last().unwrap().output_end_us, 1_000_000);
        }

        // Inactive ramp matches exact constant speed.
        let inactive = SpeedRamp::default();
        assert_eq!(
            compute_consumed_source_us_with_ramp(1_000_000, 1.0, &inactive),
            1_000_000
        );
        assert_eq!(
            compute_consumed_source_us_with_ramp(1_000_000, 2.0, &inactive),
            2_000_000
        );
    }

    #[test]
    fn speed_ramp_export_plan_propagates_and_preserves_zero_gaps() {
        let mut proj = sample_project();
        let bullet = SpeedRamp {
            preset: SpeedRampPreset::Bullet,
            points: Vec::new(),
        };
        proj.boxes[0].clip_a_speed_ramp = bullet.clone();
        if let SlotKind::Winner { speed_ramp, .. } = &mut proj.slots[1].kind {
            *speed_ramp = SpeedRamp {
                preset: SpeedRampPreset::EaseIn,
                points: Vec::new(),
            };
        }
        let caps = DeviceCapabilities {
            has_hw_h264: true,
            has_hw_hevc: false,
            has_hw_av1: false,
        };
        let plan = build_export_plan(&proj, caps, ExportProfile::Compact).expect("export plan");
        assert_eq!(plan.slots[0].end_us, plan.slots[1].start_us);
        match &plan.slots[0].kind {
            ExportSlotKind::BoxSplit {
                clip_a_speed_ramp, ..
            } => {
                assert_eq!(clip_a_speed_ramp.preset, SpeedRampPreset::Bullet);
                assert_eq!(clip_a_speed_ramp.points.len(), 3);
            }
            _ => panic!("expected BoxSplit"),
        }
        match &plan.slots[1].kind {
            ExportSlotKind::Winner { speed_ramp, .. } => {
                assert_eq!(speed_ramp.preset, SpeedRampPreset::EaseIn);
                assert_eq!(speed_ramp.points.len(), 2);
            }
            _ => panic!("expected Winner"),
        }
    }
}
