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

uniffi::setup_scaffolding!();

#[uniffi::export]
pub fn core_version() -> String {
    env!("CARGO_PKG_VERSION").to_string()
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
