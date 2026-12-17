use std::io::{Cursor, Read};

use quick_xml::events::{BytesStart, Event};
use quick_xml::{Reader, XmlVersion};
use zip::ZipArchive;

use crate::error::CoreError;

pub const MAX_XML_BYTES: usize = 8 * 1024 * 1024;
pub const MAX_XML_DEPTH: usize = 64;
pub const MAX_BEAT_MARKERS: usize = 50_000;
pub const MAX_TIMESTAMP_US: i64 = 12 * 3_600 * 1_000_000;
pub const MAX_AMPROJ_UNCOMPRESSED_BYTES: u64 = 16 * 1024 * 1024;
pub const MAX_AMPROJ_ENTRIES: usize = 64;
pub const MAX_COMPRESSION_RATIO: u64 = 100;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ParsedBeatSheet {
    pub timestamps_us: Vec<i64>,
    pub snapped_frames: Vec<i64>,
    pub fps: u32,
}

/// Snaps a non-negative microsecond timestamp to the nearest integer frame index
/// using exact `i128` arithmetic (no floating-point drift).
pub fn snap_us_to_frame(timestamp_us: i64, fps: u32) -> i64 {
    if timestamp_us <= 0 || fps == 0 {
        return 0;
    }
    let numerator = i128::from(timestamp_us) * i128::from(fps) + 500_000;
    (numerator / 1_000_000) as i64
}

pub fn parse_beat_xml(xml_bytes: &[u8], fps: u32) -> Result<ParsedBeatSheet, CoreError> {
    if fps == 0 || fps > 240 {
        return Err(CoreError::InvalidInput {
            detail: format!("unsupported fps: {fps}"),
        });
    }
    if xml_bytes.len() > MAX_XML_BYTES {
        return Err(CoreError::SecurityLimitExceeded {
            detail: format!(
                "XML size {} bytes exceeds maximum {} bytes",
                xml_bytes.len(),
                MAX_XML_BYTES
            ),
        });
    }

    let mut reader = Reader::from_reader(xml_bytes);
    reader.config_mut().trim_text(true);
    let mut buf = Vec::with_capacity(1024);
    let mut depth: usize = 0;
    let mut raw_timestamps_us: Vec<i64> = Vec::new();

    loop {
        buf.clear();
        match reader.read_event_into(&mut buf) {
            Ok(Event::DocType(_)) => {
                return Err(CoreError::SecurityLimitExceeded {
                    detail: "XML DOCTYPE/entity declarations are forbidden".to_string(),
                });
            }
            Ok(Event::Start(ref e)) => {
                depth = depth.saturating_add(1);
                if depth > MAX_XML_DEPTH {
                    return Err(CoreError::SecurityLimitExceeded {
                        detail: format!("XML nesting depth exceeded limit of {MAX_XML_DEPTH}"),
                    });
                }
                if let Some(us) = extract_marker_timestamp_us(e)? {
                    if (0..=MAX_TIMESTAMP_US).contains(&us) {
                        if raw_timestamps_us.len() >= MAX_BEAT_MARKERS {
                            return Err(CoreError::SecurityLimitExceeded {
                                detail: format!(
                                    "beat marker count exceeded limit of {MAX_BEAT_MARKERS}"
                                ),
                            });
                        }
                        raw_timestamps_us.push(us);
                    }
                }
            }
            Ok(Event::Empty(ref e)) => {
                if depth.saturating_add(1) > MAX_XML_DEPTH {
                    return Err(CoreError::SecurityLimitExceeded {
                        detail: format!("XML nesting depth exceeded limit of {MAX_XML_DEPTH}"),
                    });
                }
                if let Some(us) = extract_marker_timestamp_us(e)? {
                    if (0..=MAX_TIMESTAMP_US).contains(&us) {
                        if raw_timestamps_us.len() >= MAX_BEAT_MARKERS {
                            return Err(CoreError::SecurityLimitExceeded {
                                detail: format!(
                                    "beat marker count exceeded limit of {MAX_BEAT_MARKERS}"
                                ),
                            });
                        }
                        raw_timestamps_us.push(us);
                    }
                }
            }
            Ok(Event::End(_)) => {
                depth = depth.saturating_sub(1);
            }
            Ok(Event::Eof) => break,
            Ok(_) => {}
            Err(err) => {
                return Err(CoreError::XmlParse {
                    detail: err.to_string(),
                });
            }
        }
    }

    Ok(finalize_beat_sheet(raw_timestamps_us, fps))
}

pub fn parse_amproj_bytes(zip_bytes: &[u8], fps: u32) -> Result<ParsedBeatSheet, CoreError> {
    if fps == 0 || fps > 240 {
        return Err(CoreError::InvalidInput {
            detail: format!("unsupported fps: {fps}"),
        });
    }
    if zip_bytes.len() as u64 > MAX_AMPROJ_UNCOMPRESSED_BYTES {
        return Err(CoreError::SecurityLimitExceeded {
            detail: "amproj archive exceeds maximum allowed size".to_string(),
        });
    }

    let mut archive =
        ZipArchive::new(Cursor::new(zip_bytes)).map_err(|err| CoreError::ZipError {
            detail: err.to_string(),
        })?;

    if archive.len() > MAX_AMPROJ_ENTRIES {
        return Err(CoreError::SecurityLimitExceeded {
            detail: format!(
                "amproj contains {} entries, exceeding maximum {}",
                archive.len(),
                MAX_AMPROJ_ENTRIES
            ),
        });
    }

    let mut total_declared_uncompressed: u64 = 0;
    let mut xml_candidates: Vec<(usize, String, u64)> = Vec::new();

    for i in 0..archive.len() {
        let entry = archive.by_index(i).map_err(|err| CoreError::ZipError {
            detail: err.to_string(),
        })?;

        let entry_name = entry.name().map_err(|err| CoreError::ZipError {
            detail: err.to_string(),
        })?;
        validate_zip_entry_path(entry_name.as_ref())?;

        let uncompressed = entry.size();
        let compressed = entry.compressed_size();

        total_declared_uncompressed = total_declared_uncompressed.saturating_add(uncompressed);
        if total_declared_uncompressed > MAX_AMPROJ_UNCOMPRESSED_BYTES {
            return Err(CoreError::SecurityLimitExceeded {
                detail: "amproj uncompressed size exceeds security limit".to_string(),
            });
        }
        check_compression_ratio(compressed, uncompressed)?;

        let lower = entry_name.to_ascii_lowercase();
        if !entry.is_dir() && lower.ends_with(".xml") {
            xml_candidates.push((i, lower, uncompressed));
        }
    }

    let idx = select_amproj_xml_candidate(&xml_candidates).ok_or_else(|| CoreError::ZipError {
        detail: "amproj archive does not contain an XML project file".to_string(),
    })?;

    let entry = archive.by_index(idx).map_err(|err| CoreError::ZipError {
        detail: err.to_string(),
    })?;
    let compressed = entry.compressed_size();

    let cap = (MAX_XML_BYTES + 1) as u64;
    let mut xml_bytes = Vec::new();
    entry
        .take(cap)
        .read_to_end(&mut xml_bytes)
        .map_err(|err| CoreError::ZipError {
            detail: err.to_string(),
        })?;

    if xml_bytes.len() > MAX_XML_BYTES {
        return Err(CoreError::SecurityLimitExceeded {
            detail: "extracted XML exceeds maximum allowed size".to_string(),
        });
    }
    check_compression_ratio(compressed, xml_bytes.len() as u64)?;

    parse_beat_xml(&xml_bytes, fps)
}

fn select_amproj_xml_candidate(candidates: &[(usize, String, u64)]) -> Option<usize> {
    if candidates.is_empty() {
        return None;
    }
    let score = |name: &str| -> u8 {
        let base = name.rsplit('/').next().unwrap_or(name);
        if base == "project.xml" || base == "scene.xml" {
            3
        } else if base == "manifest.xml" || base == "metadata.xml" {
            0
        } else {
            2
        }
    };
    candidates
        .iter()
        .max_by_key(|(_, name, size)| (score(name), *size))
        .map(|(idx, _, _)| *idx)
}

fn validate_zip_entry_path(name: &str) -> Result<(), CoreError> {
    if name.is_empty()
        || name.starts_with('/')
        || name.starts_with('\\')
        || name.contains('\\')
        || name.contains('\0')
        || name.contains(':')
    {
        return Err(CoreError::SecurityLimitExceeded {
            detail: format!("unsafe archive entry path: {name}"),
        });
    }
    for segment in name.split('/') {
        if segment == ".." {
            return Err(CoreError::SecurityLimitExceeded {
                detail: format!("path traversal detected in archive entry: {name}"),
            });
        }
    }
    Ok(())
}

fn check_compression_ratio(compressed: u64, uncompressed: u64) -> Result<(), CoreError> {
    if uncompressed > 4096 && (compressed == 0 || uncompressed / compressed > MAX_COMPRESSION_RATIO)
    {
        return Err(CoreError::SecurityLimitExceeded {
            detail: "suspicious compression ratio (possible zip bomb)".to_string(),
        });
    }
    Ok(())
}

fn extract_marker_timestamp_us(element: &BytesStart<'_>) -> Result<Option<i64>, CoreError> {
    let local = element.local_name();
    let tag = std::str::from_utf8(local.as_ref()).map_err(|err| CoreError::XmlParse {
        detail: err.to_string(),
    })?;

    if !matches!(
        tag.to_ascii_lowercase().as_str(),
        "bookmark" | "marker" | "beat"
    ) {
        return Ok(None);
    }

    for attr in element.attributes() {
        let attr = attr.map_err(|err| CoreError::XmlParse {
            detail: err.to_string(),
        })?;
        let key = std::str::from_utf8(attr.key.as_ref()).map_err(|err| CoreError::XmlParse {
            detail: err.to_string(),
        })?;
        let raw_val = attr
            .normalized_value(XmlVersion::default())
            .map_err(|err| CoreError::XmlParse {
                detail: err.to_string(),
            })?;
        let val = raw_val.trim();

        match key.to_ascii_lowercase().as_str() {
            "time_us" => {
                if let Some(us) = parse_decimal_scaled(val, 1) {
                    return Ok(Some(us));
                }
            }
            "t" | "time_ms" => {
                // Alight Motion bookmarks store milliseconds in `t` (with optional `ms`, `us`, or `s` suffix).
                let lower = val.to_ascii_lowercase();
                if let Some(stripped) = lower.strip_suffix("ms") {
                    if let Some(us) = parse_decimal_scaled(stripped, 1_000) {
                        return Ok(Some(us));
                    }
                } else if let Some(stripped) = lower.strip_suffix("us") {
                    if let Some(us) = parse_decimal_scaled(stripped, 1) {
                        return Ok(Some(us));
                    }
                } else if let Some(stripped) = lower.strip_suffix('s') {
                    if let Some(us) = parse_decimal_scaled(stripped, 1_000_000) {
                        return Ok(Some(us));
                    }
                } else if let Some(us) = parse_decimal_scaled(val, 1_000) {
                    return Ok(Some(us));
                }
            }
            "time_s" | "sec" | "seconds" => {
                if let Some(us) = parse_decimal_scaled(val, 1_000_000) {
                    return Ok(Some(us));
                }
            }
            _ => {}
        }
    }

    Ok(None)
}

/// Parses a finite numeric string and multiplies by `scale` using `f64` only at the
/// input boundary, then immediately converts to exact `i64` microseconds.
fn parse_decimal_scaled(raw: &str, scale: i64) -> Option<i64> {
    let trimmed = raw.trim();
    if let Ok(int_val) = trimmed.parse::<i64>() {
        return int_val.checked_mul(scale);
    }
    let float_val = trimmed.parse::<f64>().ok()?;
    if !float_val.is_finite() {
        return None;
    }
    let scaled = (float_val * scale as f64).round();
    if scaled < i64::MIN as f64 || scaled > i64::MAX as f64 {
        return None;
    }
    Some(scaled as i64)
}

fn finalize_beat_sheet(mut raw_timestamps_us: Vec<i64>, fps: u32) -> ParsedBeatSheet {
    raw_timestamps_us.sort_unstable();

    let mut timestamps_us = Vec::with_capacity(raw_timestamps_us.len());
    let mut snapped_frames = Vec::with_capacity(raw_timestamps_us.len());

    for us in raw_timestamps_us {
        let frame = snap_us_to_frame(us, fps);
        if snapped_frames.last().copied() != Some(frame) {
            timestamps_us.push(us);
            snapped_frames.push(frame);
        }
    }

    ParsedBeatSheet {
        timestamps_us,
        snapped_frames,
        fps,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::error::CoreError;
    use std::io::Write;
    use zip::write::SimpleFileOptions;
    use zip::{CompressionMethod, ZipWriter};

    fn make_zip_bytes(entries: &[(&str, &[u8], CompressionMethod)]) -> Vec<u8> {
        let mut cursor = std::io::Cursor::new(Vec::new());
        {
            let mut writer = ZipWriter::new(&mut cursor);
            for (name, data, method) in entries {
                let opts = SimpleFileOptions::default().compression_method(*method);
                writer.start_file(*name, opts).expect("start_file");
                writer.write_all(data).expect("write_all");
            }
            writer.finish().expect("finish zip");
        }
        cursor.into_inner()
    }

    #[test]
    fn parses_alight_motion_bookmarks_sorted_and_deduplicated() {
        let xml = br#"<?xml version="1.0" encoding="UTF-8"?>
        <scene>
            <bookmark t="1000" />
            <bookmark t="500" />
            <bookmark t="500.1" />
            <marker time_us="250000" />
            <bookmark t="-10" />
        </scene>"#;

        let sheet = parse_beat_xml(xml, 60).expect("valid xml");
        assert_eq!(sheet.fps, 60);
        assert_eq!(sheet.snapped_frames, vec![15, 30, 60]);
        assert_eq!(sheet.timestamps_us.len(), 3);
    }

    #[test]
    fn rejects_doctype_entity_expansion() {
        let xxe = br#"<?xml version="1.0"?>
        <!DOCTYPE lolz [ <!ENTITY lol "lol"> ]>
        <scene><bookmark t="500"/></scene>"#;
        let err = parse_beat_xml(xxe, 60).unwrap_err();
        assert!(matches!(err, CoreError::SecurityLimitExceeded { .. }));
    }

    #[test]
    fn rejects_excessive_xml_depth() {
        let mut xml = String::new();
        for _ in 0..=MAX_XML_DEPTH + 2 {
            xml.push_str("<a>");
        }
        for _ in 0..=MAX_XML_DEPTH + 2 {
            xml.push_str("</a>");
        }
        let err = parse_beat_xml(xml.as_bytes(), 60).unwrap_err();
        assert!(matches!(err, CoreError::SecurityLimitExceeded { .. }));
    }

    #[test]
    fn rejects_oversized_xml() {
        let huge = vec![b' '; MAX_XML_BYTES + 1];
        let err = parse_beat_xml(&huge, 60).unwrap_err();
        assert!(matches!(err, CoreError::SecurityLimitExceeded { .. }));
    }

    #[test]
    fn parses_valid_amproj_zip_extracting_xml() {
        let xml = br#"<scene><bookmark t="0"/><bookmark t="500"/><bookmark t="1000"/></scene>"#;
        let zip_bytes = make_zip_bytes(&[("project.xml", xml, CompressionMethod::Deflated)]);
        let sheet = parse_amproj_bytes(&zip_bytes, 30).expect("valid amproj");
        assert_eq!(sheet.snapped_frames, vec![0, 15, 30]);
    }

    #[test]
    fn rejects_amproj_path_traversal() {
        let xml = br#"<scene><bookmark t="500"/></scene>"#;
        let zip_bytes = make_zip_bytes(&[("../evil.xml", xml, CompressionMethod::Stored)]);
        let err = parse_amproj_bytes(&zip_bytes, 60).unwrap_err();
        assert!(matches!(err, CoreError::SecurityLimitExceeded { .. }));
    }

    #[test]
    fn rejects_amproj_zip_bomb_ratio_and_size() {
        let payload = vec![b' '; 2 * 1024 * 1024];
        let zip_bytes = make_zip_bytes(&[("bomb.xml", &payload, CompressionMethod::Deflated)]);
        let err = parse_amproj_bytes(&zip_bytes, 60).unwrap_err();
        assert!(matches!(err, CoreError::SecurityLimitExceeded { .. }));
    }

    #[test]
    fn parses_ms_and_s_suffixes_accurately() {
        let xml = br#"<scene>
            <bookmark t="500ms" />
            <bookmark t="1.5s" />
            <bookmark t="2000MS" />
        </scene>"#;
        let sheet = parse_beat_xml(xml, 60).expect("valid ms/s xml");
        assert_eq!(sheet.snapped_frames, vec![30, 90, 120]);
    }

    #[test]
    fn amproj_prefers_project_xml_over_manifest_xml() {
        let manifest = br#"<manifest version="1"/>"#;
        let project = br#"<scene><bookmark t="500"/><bookmark t="1000"/></scene>"#;
        let zip_bytes = make_zip_bytes(&[
            ("manifest.xml", manifest, CompressionMethod::Stored),
            ("project.xml", project, CompressionMethod::Deflated),
        ]);
        let sheet = parse_amproj_bytes(&zip_bytes, 60).expect("should select project.xml");
        assert_eq!(sheet.snapped_frames, vec![30, 60]);
    }

    #[test]
    fn rejects_xml_exceeding_max_beat_markers() {
        let mut xml = String::from("<scene>");
        for i in 0..=50_005 {
            xml.push_str(&format!("<bookmark t=\"{i}\"/>"));
        }
        xml.push_str("</scene>");
        let err = parse_beat_xml(xml.as_bytes(), 60).unwrap_err();
        assert!(matches!(err, CoreError::SecurityLimitExceeded { .. }));
    }
}
