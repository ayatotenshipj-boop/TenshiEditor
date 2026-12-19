use std::fs::File;
use std::io::{Read, Seek, SeekFrom};

use shiguredo_mp4::boxes::SampleEntry;
use shiguredo_mp4::demux::{Input, Mp4FileDemuxer};
use shiguredo_mp4::TrackKind;

use crate::error::CoreError;

const MAX_SINGLE_READ_BYTES: usize = 8 * 1024 * 1024;
const MAX_TOTAL_HEADER_BYTES: usize = 32 * 1024 * 1024;
const MAX_DEMUX_STEPS: usize = 256;
const MAX_DEMUX_SAMPLES: usize = 500_000;
const MAX_KEYFRAMES: usize = 100_000;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct Mp4Metadata {
    pub duration_us: i64,
    pub width: u32,
    pub height: u32,
    pub rotation_deg: u16,
    pub has_audio: bool,
    pub video_codec: String,
    pub audio_codec: Option<String>,
    pub keyframes_us: Vec<i64>,
}

pub fn inspect_mp4_file(path: &str) -> Result<Mp4Metadata, CoreError> {
    if path.trim().is_empty() {
        return Err(CoreError::InvalidInput {
            detail: "mp4 file path must not be empty".to_string(),
        });
    }
    let mut file = File::open(path)?;
    inspect_mp4_reader(&mut file)
}

pub fn inspect_mp4_reader<R: Read + Seek>(reader: &mut R) -> Result<Mp4Metadata, CoreError> {
    let file_len = reader.seek(SeekFrom::End(0))?;
    if file_len < 16 {
        return Err(CoreError::Mp4Inspect {
            detail: "file is too small to be a valid MP4 container".to_string(),
        });
    }
    reader.seek(SeekFrom::Start(0))?;

    let mut demuxer = Mp4FileDemuxer::new();
    let mut total_read: usize = 0;
    let mut steps: usize = 0;

    while let Some(required) = demuxer.required_input() {
        steps += 1;
        if steps > MAX_DEMUX_STEPS {
            return Err(CoreError::SecurityLimitExceeded {
                detail: "MP4 box traversal exceeded maximum step limit".to_string(),
            });
        }
        if required.position >= file_len {
            return Err(CoreError::Mp4Inspect {
                detail: format!(
                    "unexpected EOF: demuxer requested offset {} beyond file size {}",
                    required.position, file_len
                ),
            });
        }

        let remaining = usize::try_from(file_len - required.position).unwrap_or(usize::MAX);
        let to_read = required.size.unwrap_or(remaining).min(remaining);
        if to_read == 0 {
            return Err(CoreError::Mp4Inspect {
                detail: "truncated MP4 box header".to_string(),
            });
        }
        if to_read > MAX_SINGLE_READ_BYTES {
            return Err(CoreError::SecurityLimitExceeded {
                detail: format!(
                    "MP4 box read of {to_read} bytes exceeds single-read cap of {MAX_SINGLE_READ_BYTES} bytes"
                ),
            });
        }
        total_read = total_read.saturating_add(to_read);
        if total_read > MAX_TOTAL_HEADER_BYTES {
            return Err(CoreError::SecurityLimitExceeded {
                detail: "MP4 metadata headers exceed total memory cap".to_string(),
            });
        }

        reader.seek(SeekFrom::Start(required.position))?;
        let mut buf = vec![0u8; to_read];
        reader
            .read_exact(&mut buf)
            .map_err(|err| CoreError::Mp4Inspect {
                detail: format!("failed to read MP4 header bytes: {err}"),
            })?;

        demuxer.handle_input(Input {
            position: required.position,
            data: &buf,
        });
    }

    let tracks = demuxer.tracks().map_err(|err| CoreError::Mp4Inspect {
        detail: err.to_string(),
    })?;

    let mut video_track_id: Option<u32> = None;
    let mut video_duration_us: i64 = 0;
    let mut has_audio = false;

    for track in tracks {
        match track.kind {
            TrackKind::Video if video_track_id.is_none() => {
                video_track_id = Some(track.track_id);
                let ts = u64::from(track.timescale.get());
                video_duration_us = ticks_to_us(track.duration, ts);
            }
            TrackKind::Audio => {
                has_audio = true;
            }
            _ => {}
        }
    }

    let video_id = video_track_id.ok_or_else(|| CoreError::Mp4Inspect {
        detail: "MP4 file contains no video track".to_string(),
    })?;

    let mut width: u32 = 0;
    let mut height: u32 = 0;
    let mut video_codec: Option<String> = None;
    let mut audio_codec: Option<String> = None;
    let mut keyframes_us: Vec<i64> = Vec::new();
    let mut max_sample_end_us: i64 = 0;

    let mut sample_count: usize = 0;

    while let Some(sample) = demuxer.next_sample().map_err(|err| CoreError::Mp4Inspect {
        detail: err.to_string(),
    })? {
        sample_count += 1;
        if sample_count > MAX_DEMUX_SAMPLES {
            return Err(CoreError::SecurityLimitExceeded {
                detail: format!("MP4 sample table exceeded maximum limit of {MAX_DEMUX_SAMPLES}"),
            });
        }
        if sample.track.track_id == video_id {
            if let Some(entry) = sample.sample_entry {
                if width == 0 || height == 0 {
                    if let Some((w, h)) = entry.video_resolution() {
                        width = u32::from(w);
                        height = u32::from(h);
                    }
                }
                if video_codec.is_none() {
                    video_codec = Some(codec_name_from_entry(entry).to_string());
                }
            }
            let ts = u64::from(sample.track.timescale.get());
            let sample_ts_us = ticks_to_us(sample.timestamp, ts);
            let sample_end_us = ticks_to_us(
                sample.timestamp.saturating_add(u64::from(sample.duration)),
                ts,
            );
            max_sample_end_us = max_sample_end_us.max(sample_end_us);

            if sample.keyframe && keyframes_us.len() < MAX_KEYFRAMES {
                keyframes_us.push(sample_ts_us);
            }
        } else if sample.track.kind == TrackKind::Audio && audio_codec.is_none() {
            if let Some(entry) = sample.sample_entry {
                audio_codec = Some(codec_name_from_entry(entry).to_string());
            }
        }
    }

    if width == 0 || height == 0 {
        return Err(CoreError::Mp4Inspect {
            detail: "video track has invalid zero dimensions".to_string(),
        });
    }

    let duration_us = if video_duration_us > 0 {
        video_duration_us
    } else {
        max_sample_end_us
    };

    if duration_us <= 0 {
        return Err(CoreError::Mp4Inspect {
            detail: "video track has invalid zero duration".to_string(),
        });
    }

    let rotation_deg = scan_stream_for_tkhd_rotation(reader, file_len, video_id).unwrap_or(0);

    Ok(Mp4Metadata {
        duration_us,
        width,
        height,
        rotation_deg,
        has_audio,
        video_codec: video_codec.unwrap_or_else(|| "unknown".to_string()),
        audio_codec,
        keyframes_us,
    })
}

fn ticks_to_us(ticks: u64, timescale: u64) -> i64 {
    if timescale == 0 {
        return 0;
    }
    let numerator = i128::from(ticks) * 1_000_000;
    (numerator / i128::from(timescale)) as i64
}

fn codec_name_from_entry(entry: &SampleEntry) -> &'static str {
    match entry {
        SampleEntry::Avc1(_) => "avc1",
        SampleEntry::Hev1(_) => "hev1",
        SampleEntry::Hvc1(_) => "hvc1",
        SampleEntry::Av01(_) => "av01",
        SampleEntry::Vp08(_) => "vp08",
        SampleEntry::Vp09(_) => "vp09",
        SampleEntry::Mp4a(_) => "mp4a",
        SampleEntry::Opus(_) => "opus",
        SampleEntry::Flac(_) => "flac",
        _ => "unknown",
    }
}

/// Streaming scan directly on `reader` through top-level boxes -> `moov` -> `trak` -> `tkhd`.
/// Handles 64-bit `largesize` headers and split reads without buffering the full `moov` box in RAM.
fn read_box_header<R: Read + Seek>(
    reader: &mut R,
    offset: u64,
    limit: u64,
) -> Option<([u8; 4], u64, u64)> {
    if offset.checked_add(8).is_none_or(|end| end > limit) {
        return None;
    }
    reader.seek(SeekFrom::Start(offset)).ok()?;
    let mut hdr = [0u8; 8];
    reader.read_exact(&mut hdr).ok()?;
    let size32 = u32::from_be_bytes([hdr[0], hdr[1], hdr[2], hdr[3]]) as u64;
    let kind = [hdr[4], hdr[5], hdr[6], hdr[7]];
    let (header_len, box_size) = if size32 == 0 {
        (8u64, limit.checked_sub(offset)?)
    } else if size32 == 1 {
        if offset.checked_add(16).is_none_or(|end| end > limit) {
            return None;
        }
        let mut ext = [0u8; 8];
        reader.read_exact(&mut ext).ok()?;
        let large = u64::from_be_bytes(ext);
        if large < 16 {
            return None;
        }
        (16u64, large)
    } else {
        if size32 < 8 {
            return None;
        }
        (8u64, size32)
    };
    let payload_start = offset.checked_add(header_len)?;
    let box_end = offset.checked_add(box_size)?.min(limit);
    if box_end < payload_start {
        return None;
    }
    Some((kind, payload_start, box_end))
}

fn scan_stream_for_tkhd_rotation<R: Read + Seek>(
    reader: &mut R,
    file_len: u64,
    target_track_id: u32,
) -> Option<u16> {
    let mut offset = 0u64;
    let mut steps = 0usize;
    while offset < file_len && steps < MAX_DEMUX_STEPS {
        steps += 1;
        let (kind, payload_start, box_end) = read_box_header(reader, offset, file_len)?;
        if &kind == b"moov" {
            let mut moov_off = payload_start;
            let mut moov_steps = 0usize;
            while moov_off < box_end && moov_steps < MAX_DEMUX_STEPS {
                moov_steps += 1;
                let (ckind, cstart, cend) = read_box_header(reader, moov_off, box_end)?;
                if &ckind == b"trak" {
                    let mut trak_off = cstart;
                    let mut trak_steps = 0usize;
                    while trak_off < cend && trak_steps < MAX_DEMUX_STEPS {
                        trak_steps += 1;
                        let (tkind, tstart, tend) = read_box_header(reader, trak_off, cend)?;
                        if &tkind == b"tkhd" {
                            let body_len = tend.checked_sub(tstart)? as usize;
                            // tkhd is tiny (<= 104 bytes); cap read safely.
                            if body_len <= 1024 {
                                reader.seek(SeekFrom::Start(tstart)).ok()?;
                                let mut body = vec![0u8; body_len];
                                if reader.read_exact(&mut body).is_ok() {
                                    if let Some(deg) = parse_tkhd_rotation(&body, target_track_id) {
                                        return Some(deg);
                                    }
                                }
                            }
                            break;
                        }
                        if tend <= trak_off {
                            break;
                        }
                        trak_off = tend;
                    }
                }
                if cend <= moov_off {
                    break;
                }
                moov_off = cend;
            }
            return None;
        }
        if box_end <= offset {
            break;
        }
        offset = box_end;
    }
    None
}

fn parse_tkhd_rotation(body: &[u8], target_track_id: u32) -> Option<u16> {
    if body.is_empty() {
        return None;
    }
    let version = body[0];
    // track_id offset inside tkhd fullbox payload:
    // v0: 4 (ver/flags) + 4 (creation) + 4 (modification) = 12
    // v1: 4 (ver/flags) + 8 (creation) + 8 (modification) = 20
    let track_id_offset = if version == 1 { 20 } else { 12 };
    if track_id_offset + 4 > body.len() {
        return None;
    }
    let track_id = u32::from_be_bytes(body[track_id_offset..track_id_offset + 4].try_into().ok()?);
    if track_id != target_track_id {
        return None;
    }

    // Offset of 3x3 matrix inside tkhd fullbox payload:
    // v0: 4 (ver/flags) + 4+4+4+4+4 (times/id/res/dur) + 8+2+2+2+2 = 40
    // v1: 4 + 8+8+4+4+8 + 8+2+2+2+2 = 52
    let matrix_offset = if version == 1 { 52 } else { 40 };
    if matrix_offset + 16 <= body.len() {
        let a = i32::from_be_bytes(body[matrix_offset..matrix_offset + 4].try_into().ok()?);
        let b = i32::from_be_bytes(body[matrix_offset + 4..matrix_offset + 8].try_into().ok()?);
        let c = i32::from_be_bytes(
            body[matrix_offset + 12..matrix_offset + 16]
                .try_into()
                .ok()?,
        );
        let deg = match (a.signum(), b.signum(), c.signum()) {
            (0, 1, -1) => 90,
            (-1, 0, 0) => 180,
            (0, -1, 1) => 270,
            _ => 0,
        };
        return Some(deg);
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::error::CoreError;
    use shiguredo_mp4::boxes::{Avc1Box, AvccBox, SampleEntry, VisualSampleEntryFields};
    use shiguredo_mp4::mux::{Mp4FileMuxer, Sample};
    use shiguredo_mp4::{TrackKind, Uint};
    use std::io::{Cursor, Seek, SeekFrom, Write};
    use std::num::NonZeroU32;

    fn build_synthetic_mp4(width: u16, height: u16, fps: u32, frame_count: usize) -> Vec<u8> {
        let mut muxer = Mp4FileMuxer::new().expect("muxer");
        let mut buf = Cursor::new(Vec::new());
        let initial = muxer.initial_boxes_bytes();
        buf.write_all(initial).expect("write initial");

        let sample_entry = SampleEntry::Avc1(Avc1Box {
            visual: VisualSampleEntryFields {
                data_reference_index: VisualSampleEntryFields::DEFAULT_DATA_REFERENCE_INDEX,
                width,
                height,
                horizresolution: VisualSampleEntryFields::DEFAULT_HORIZRESOLUTION,
                vertresolution: VisualSampleEntryFields::DEFAULT_VERTRESOLUTION,
                frame_count: VisualSampleEntryFields::DEFAULT_FRAME_COUNT,
                compressorname: VisualSampleEntryFields::NULL_COMPRESSORNAME,
                depth: VisualSampleEntryFields::DEFAULT_DEPTH,
            },
            avcc_box: AvccBox {
                avc_profile_indication: 66,
                profile_compatibility: 0,
                avc_level_indication: 31,
                length_size_minus_one: Uint::new(3),
                sps_list: vec![vec![0x67, 0x42, 0x00, 0x1f]],
                pps_list: vec![vec![0x68, 0xce, 0x3c, 0x80]],
                chroma_format: None,
                bit_depth_luma_minus8: None,
                bit_depth_chroma_minus8: None,
                sps_ext_list: vec![],
            },
            unknown_boxes: vec![],
        });

        let payload = [0u8; 32];
        let timescale = NonZeroU32::new(fps).expect("fps > 0");
        for i in 0..frame_count {
            let offset = buf.position();
            buf.write_all(&payload).expect("write sample");
            let sample = Sample {
                track_kind: TrackKind::Video,
                sample_entry: if i == 0 {
                    Some(sample_entry.clone())
                } else {
                    None
                },
                keyframe: i % 30 == 0,
                timescale,
                duration: 1,
                composition_time_offset: None,
                data_offset: offset,
                data_size: payload.len(),
            };
            muxer.append_sample(&sample).expect("append sample");
        }

        let finalized = muxer.finalize().expect("finalize");
        for (offset, bytes) in finalized.offset_and_bytes_pairs() {
            buf.seek(SeekFrom::Start(offset)).expect("seek");
            buf.write_all(bytes).expect("write finalized");
        }

        buf.into_inner()
    }

    #[test]
    fn inspects_valid_mp4_extracting_dimensions_duration_codecs_and_keyframes() {
        let mp4_bytes = build_synthetic_mp4(1080, 1920, 30, 60);
        let mut cursor = Cursor::new(mp4_bytes);
        let meta = inspect_mp4_reader(&mut cursor).expect("valid mp4");

        assert_eq!(meta.width, 1080);
        assert_eq!(meta.height, 1920);
        assert_eq!(meta.duration_us, 2_000_000);
        assert_eq!(meta.rotation_deg, 0);
        assert!(!meta.has_audio);
        assert_eq!(meta.video_codec, "avc1");
        assert_eq!(meta.audio_codec, None);
        assert_eq!(meta.keyframes_us, vec![0, 1_000_000]);
    }

    #[test]
    fn rejects_truncated_and_non_mp4_inputs_without_panicking() {
        let mut empty = Cursor::new(Vec::<u8>::new());
        assert!(matches!(
            inspect_mp4_reader(&mut empty),
            Err(CoreError::Mp4Inspect { .. })
        ));

        let mut garbage = Cursor::new(b"not an mp4 file at all 1234567890".to_vec());
        assert!(matches!(
            inspect_mp4_reader(&mut garbage),
            Err(CoreError::Mp4Inspect { .. })
        ));

        let full = build_synthetic_mp4(720, 1280, 30, 30);
        let mut truncated = Cursor::new(full[..24].to_vec());
        assert!(matches!(
            inspect_mp4_reader(&mut truncated),
            Err(CoreError::Mp4Inspect { .. })
        ));
    }

    #[test]
    fn extracts_rotation_from_matching_video_track_when_audio_precedes_video() {
        fn build_trak_box(track_id: u32, matrix_a: i32, matrix_b: i32, matrix_c: i32) -> Vec<u8> {
            let mut tkhd_body = vec![0u8; 84];
            tkhd_body[12..16].copy_from_slice(&track_id.to_be_bytes());
            tkhd_body[40..44].copy_from_slice(&matrix_a.to_be_bytes());
            tkhd_body[44..48].copy_from_slice(&matrix_b.to_be_bytes());
            tkhd_body[52..56].copy_from_slice(&matrix_c.to_be_bytes());

            let tkhd_size = (8 + tkhd_body.len()) as u32;
            let mut trak = Vec::new();
            let trak_size = 8 + tkhd_size;
            trak.extend_from_slice(&trak_size.to_be_bytes());
            trak.extend_from_slice(b"trak");
            trak.extend_from_slice(&tkhd_size.to_be_bytes());
            trak.extend_from_slice(b"tkhd");
            trak.extend_from_slice(&tkhd_body);
            trak
        }

        let audio_trak = build_trak_box(1, 0x0001_0000, 0, 0); // identity 0 deg
        let video_trak = build_trak_box(2, 0, 0x0001_0000, -0x0001_0000); // 90 deg
        let moov_size = (8 + audio_trak.len() + video_trak.len()) as u32;
        let mut moov = Vec::new();
        moov.extend_from_slice(&moov_size.to_be_bytes());
        moov.extend_from_slice(b"moov");
        moov.extend_from_slice(&audio_trak);
        moov.extend_from_slice(&video_trak);

        let len = moov.len() as u64;
        let mut cursor = Cursor::new(moov);
        assert_eq!(scan_stream_for_tkhd_rotation(&mut cursor, len, 2), Some(90));
        assert_eq!(scan_stream_for_tkhd_rotation(&mut cursor, len, 1), Some(0));
    }

    #[test]
    fn finds_moov_box_inside_combined_ftyp_and_moov_buffer() {
        let mut ftyp = Vec::new();
        ftyp.extend_from_slice(&20u32.to_be_bytes());
        ftyp.extend_from_slice(b"ftyp");
        ftyp.extend_from_slice(b"isom\0\0\0\x02isom");

        let mut tkhd_body = vec![0u8; 84];
        tkhd_body[12..16].copy_from_slice(&1u32.to_be_bytes());
        tkhd_body[40..44].copy_from_slice(&0i32.to_be_bytes());
        tkhd_body[44..48].copy_from_slice(&0x0001_0000i32.to_be_bytes());
        tkhd_body[52..56].copy_from_slice(&(-0x0001_0000i32).to_be_bytes());

        let tkhd_size = (8 + tkhd_body.len()) as u32;
        let trak_size = 8 + tkhd_size;
        let moov_size = 8 + trak_size;

        let mut combined = ftyp;
        combined.extend_from_slice(&moov_size.to_be_bytes());
        combined.extend_from_slice(b"moov");
        combined.extend_from_slice(&trak_size.to_be_bytes());
        combined.extend_from_slice(b"trak");
        combined.extend_from_slice(&tkhd_size.to_be_bytes());
        combined.extend_from_slice(b"tkhd");
        combined.extend_from_slice(&tkhd_body);

        let len = combined.len() as u64;
        let mut cursor = Cursor::new(combined);
        assert_eq!(scan_stream_for_tkhd_rotation(&mut cursor, len, 1), Some(90));
    }
}
