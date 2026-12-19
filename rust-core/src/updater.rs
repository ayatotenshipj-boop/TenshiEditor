use std::fs::File;
use std::io::Read;

use serde::Deserialize;
use sha2::{Digest, Sha256};

use crate::error::CoreError;

const MAX_RELEASE_JSON_BYTES: usize = 2 * 1024 * 1024;
const HASH_CHUNK_BYTES: usize = 64 * 1024;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct UpdateInfo {
    pub version: String,
    pub apk_url: String,
    pub sha256_url: String,
    pub release_notes: String,
}

#[derive(Debug, Deserialize)]
struct GitHubReleaseDto {
    tag_name: String,
    #[serde(default)]
    body: String,
    #[serde(default)]
    assets: Vec<GitHubAssetDto>,
}

#[derive(Debug, Deserialize)]
struct GitHubAssetDto {
    name: String,
    browser_download_url: String,
}

/// Parses a GitHub Releases API JSON response, compares semver against `current_version`,
/// and strictly validates that both APK and `.sha256` URLs belong to `https://github.com/{expected_repo}/releases/download/`.
pub fn parse_github_release(
    json: &str,
    current_version: &str,
    expected_repo: &str,
) -> Result<Option<UpdateInfo>, CoreError> {
    if json.len() > MAX_RELEASE_JSON_BYTES {
        return Err(CoreError::SecurityLimitExceeded {
            detail: "GitHub release JSON exceeds maximum allowed size".to_string(),
        });
    }
    validate_expected_repo(expected_repo)?;

    let dto: GitHubReleaseDto =
        serde_json::from_str(json).map_err(|err| CoreError::UpdateValidation {
            detail: format!("invalid GitHub release JSON: {err}"),
        })?;

    let tag_trimmed = dto.tag_name.trim();
    let tag_no_v = tag_trimmed.strip_prefix('v').unwrap_or(tag_trimmed);
    // Ignore prerelease tags (e.g. -alpha, -beta, -rc1) when checking for stable updates.
    if tag_no_v.contains('-') {
        return Ok(None);
    }

    let remote_ver = parse_semver_tuple(&dto.tag_name)?;
    let local_ver = parse_semver_tuple(current_version)?;

    if remote_ver <= local_ver {
        return Ok(None);
    }

    let apk_candidates: Vec<&GitHubAssetDto> = dto
        .assets
        .iter()
        .filter(|a| a.name.to_ascii_lowercase().ends_with(".apk"))
        .collect();
    // Prefer arm64-v8a / release APK if multiple APKs are present, otherwise take the first.
    let selected_apk = apk_candidates
        .iter()
        .copied()
        .find(|a| {
            let l = a.name.to_ascii_lowercase();
            l.contains("arm64") || l.contains("release")
        })
        .or_else(|| apk_candidates.first().copied())
        .ok_or_else(|| CoreError::UpdateValidation {
            detail: "release does not contain an .apk asset".to_string(),
        })?;
    validate_github_release_url(&selected_apk.browser_download_url, expected_repo)?;

    let expected_sha_name = format!("{}.sha256", selected_apk.name).to_ascii_lowercase();
    let selected_sha = dto
        .assets
        .iter()
        .find(|a| a.name.to_ascii_lowercase() == expected_sha_name)
        .ok_or_else(|| CoreError::UpdateValidation {
            detail: format!(
                "release does not contain matching checksum asset '{expected_sha_name}'"
            ),
        })?;
    validate_github_release_url(&selected_sha.browser_download_url, expected_repo)?;

    let apk_url = selected_apk.browser_download_url.clone();
    let sha256_url = selected_sha.browser_download_url.clone();

    let clean_version = dto
        .tag_name
        .trim()
        .strip_prefix('v')
        .unwrap_or(dto.tag_name.trim())
        .to_string();

    Ok(Some(UpdateInfo {
        version: clean_version,
        apk_url,
        sha256_url,
        release_notes: dto.body,
    }))
}

/// Parses a standard `sha256sum` text file (`"<64 hex>  filename"`) and returns lowercase 64-char hex.
pub fn parse_sha256_checksum_file(text: &str) -> Result<String, CoreError> {
    let token = text
        .split_whitespace()
        .next()
        .ok_or_else(|| CoreError::UpdateValidation {
            detail: "checksum file is empty".to_string(),
        })?;
    let normalized = token.to_ascii_lowercase();
    decode_hex_32(&normalized)?;
    Ok(normalized)
}

/// Computes the SHA-256 digest of a file in streaming 64 KB chunks and compares it
/// against `expected_hex` in constant time.
pub fn verify_file_sha256(file_path: &str, expected_hex: &str) -> Result<bool, CoreError> {
    let expected_bytes = decode_hex_32(expected_hex.trim())?;
    let mut file = File::open(file_path)?;
    let mut hasher = Sha256::new();
    let mut chunk = [0u8; HASH_CHUNK_BYTES];

    loop {
        let n = file.read(&mut chunk)?;
        if n == 0 {
            break;
        }
        hasher.update(&chunk[..n]);
    }

    let actual_digest = hasher.finalize();
    Ok(constant_time_eq_bytes(&actual_digest, &expected_bytes))
}

/// Constant-time equality comparison for equal-length cryptographic digests.
pub fn constant_time_eq_bytes(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff: u8 = 0;
    for (&x, &y) in a.iter().zip(b.iter()) {
        diff |= std::hint::black_box(x ^ y);
    }
    std::hint::black_box(diff) == 0
}

pub fn sha256_hex_bytes(data: &[u8]) -> String {
    let digest = Sha256::digest(data);
    let mut hex = String::with_capacity(64);
    for byte in digest {
        use std::fmt::Write as _;
        let _ = write!(&mut hex, "{byte:02x}");
    }
    hex
}

fn validate_expected_repo(expected_repo: &str) -> Result<(), CoreError> {
    let parts: Vec<&str> = expected_repo.split('/').collect();
    if parts.len() != 2
        || parts[0].is_empty()
        || parts[1].is_empty()
        || !expected_repo
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '/' | '-' | '_' | '.'))
    {
        return Err(CoreError::UpdateValidation {
            detail: format!("invalid GitHub repository identifier: {expected_repo}"),
        });
    }
    Ok(())
}

fn validate_github_release_url(url: &str, expected_repo: &str) -> Result<(), CoreError> {
    let expected_prefix = format!("https://github.com/{expected_repo}/releases/download/");
    if !url.starts_with(&expected_prefix) {
        return Err(CoreError::UpdateValidation {
            detail: format!("untrusted update URL rejected: {url}"),
        });
    }
    if url.contains("..")
        || url.contains('@')
        || url.contains('\\')
        || url.contains('?')
        || url.contains('#')
        || url.contains('%')
        || url.chars().any(|c| c.is_whitespace() || c.is_control())
    {
        return Err(CoreError::UpdateValidation {
            detail: format!("malformed update URL rejected: {url}"),
        });
    }
    Ok(())
}

fn parse_semver_tuple(raw: &str) -> Result<(u64, u64, u64), CoreError> {
    let trimmed = raw.trim();
    let without_v = trimmed.strip_prefix('v').unwrap_or(trimmed);
    let core = without_v.split(['-', '+']).next().unwrap_or(without_v);
    let parts: Vec<&str> = core.split('.').collect();
    if parts.len() != 3 {
        return Err(CoreError::UpdateValidation {
            detail: format!("invalid semantic version: {raw}"),
        });
    }
    let major = parts[0]
        .parse::<u64>()
        .map_err(|_| CoreError::UpdateValidation {
            detail: format!("invalid major version in: {raw}"),
        })?;
    let minor = parts[1]
        .parse::<u64>()
        .map_err(|_| CoreError::UpdateValidation {
            detail: format!("invalid minor version in: {raw}"),
        })?;
    let patch = parts[2]
        .parse::<u64>()
        .map_err(|_| CoreError::UpdateValidation {
            detail: format!("invalid patch version in: {raw}"),
        })?;
    Ok((major, minor, patch))
}

fn decode_hex_32(hex: &str) -> Result<[u8; 32], CoreError> {
    if hex.len() != 64 {
        return Err(CoreError::UpdateValidation {
            detail: format!(
                "expected 64-character SHA-256 hex string, got {} chars",
                hex.len()
            ),
        });
    }
    let mut out = [0u8; 32];
    let bytes = hex.as_bytes();
    for i in 0..32 {
        let hi = hex_nibble(bytes[i * 2])?;
        let lo = hex_nibble(bytes[i * 2 + 1])?;
        out[i] = (hi << 4) | lo;
    }
    Ok(out)
}

fn hex_nibble(b: u8) -> Result<u8, CoreError> {
    match b {
        b'0'..=b'9' => Ok(b - b'0'),
        b'a'..=b'f' => Ok(b - b'a' + 10),
        b'A'..=b'F' => Ok(b - b'A' + 10),
        _ => Err(CoreError::UpdateValidation {
            detail: "SHA-256 checksum contains non-hex characters".to_string(),
        }),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::error::CoreError;
    use std::io::Write;

    fn sample_release_json(tag: &str, apk_url: &str, sha_url: &str) -> String {
        format!(
            r#"{{
                "tag_name": "{tag}",
                "body": "Performance improvements and bug fixes.",
                "assets": [
                    {{
                        "name": "TenshiEditor-{tag}.apk",
                        "browser_download_url": "{apk_url}"
                    }},
                    {{
                        "name": "TenshiEditor-{tag}.apk.sha256",
                        "browser_download_url": "{sha_url}"
                    }}
                ]
            }}"#
        )
    }

    #[test]
    fn detects_newer_semver_release_with_valid_github_https_urls() {
        let repo = "andrey/TenshiEditor";
        let json = sample_release_json(
            "v0.2.0",
            "https://github.com/andrey/TenshiEditor/releases/download/v0.2.0/TenshiEditor-v0.2.0.apk",
            "https://github.com/andrey/TenshiEditor/releases/download/v0.2.0/TenshiEditor-v0.2.0.apk.sha256",
        );

        let info = parse_github_release(&json, "0.1.0", repo)
            .expect("valid release")
            .expect("newer version available");
        assert_eq!(info.version, "0.2.0");
        assert!(info
            .apk_url
            .starts_with("https://github.com/andrey/TenshiEditor/releases/download/"));
        assert!(info.sha256_url.ends_with(".sha256"));
    }

    #[test]
    fn returns_none_when_current_version_is_up_to_date() {
        let repo = "andrey/TenshiEditor";
        let json = sample_release_json(
            "v0.1.0",
            "https://github.com/andrey/TenshiEditor/releases/download/v0.1.0/TenshiEditor-v0.1.0.apk",
            "https://github.com/andrey/TenshiEditor/releases/download/v0.1.0/TenshiEditor-v0.1.0.apk.sha256",
        );
        let info = parse_github_release(&json, "0.1.0", repo).expect("valid");
        assert!(info.is_none());
    }

    #[test]
    fn rejects_non_https_or_lookalike_or_wrong_repo_download_urls() {
        let repo = "andrey/TenshiEditor";
        let bad_urls = [
            "http://github.com/andrey/TenshiEditor/releases/download/v0.2.0/a.apk",
            "https://github.com.evil.com/andrey/TenshiEditor/releases/download/v0.2.0/a.apk",
            "https://github.com/attacker/TenshiEditor/releases/download/v0.2.0/a.apk",
            "https://github.com/andrey/TenshiEditor/releases/download/v0.2.0/../../evil.apk",
            "https://github.com/andrey/TenshiEditor/releases/download/v0.2.0/%2e%2e/evil.apk",
            "https://github.com/andrey/TenshiEditor/releases/download/v0.2.0/a.apk?redirect=evil",
        ];

        for bad in bad_urls {
            let json = sample_release_json(
                "v0.2.0",
                bad,
                "https://github.com/andrey/TenshiEditor/releases/download/v0.2.0/a.apk.sha256",
            );
            let err = parse_github_release(&json, "0.1.0", repo).unwrap_err();
            assert!(
                matches!(err, CoreError::UpdateValidation { .. }),
                "expected UpdateValidation error for URL: {bad}"
            );
        }
    }

    #[test]
    fn verifies_file_sha256_streaming_in_constant_time_and_rejects_tampered_file() {
        let temp_path = std::env::temp_dir().join("tenshi_core_sha256_test.bin");
        {
            let mut f = std::fs::File::create(&temp_path).expect("create temp");
            f.write_all(b"tenshieditor-release-payload").expect("write");
        }

        let expected_hex = sha256_hex_bytes(b"tenshieditor-release-payload");
        let path_str = temp_path.to_str().expect("utf8 path");
        assert!(verify_file_sha256(path_str, &expected_hex).expect("verify ok"));

        let wrong_hex = "0".repeat(64);
        assert!(!verify_file_sha256(path_str, &wrong_hex).expect("mismatch returns false"));

        let _ = std::fs::remove_file(&temp_path);
    }

    #[test]
    fn parses_standard_sha256sum_output_format() {
        let hex = "a".repeat(64);
        let content = format!("{hex}  TenshiEditor-v0.2.0.apk\n");
        let parsed = parse_sha256_checksum_file(&content).expect("valid sha256sum");
        assert_eq!(parsed, hex);
    }
}
