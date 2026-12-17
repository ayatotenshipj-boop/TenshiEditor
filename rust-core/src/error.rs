use thiserror::Error;

#[derive(Debug, Clone, PartialEq, Eq, Error, uniffi::Error)]
pub enum CoreError {
    #[error("Invalid input: {detail}")]
    InvalidInput { detail: String },

    #[error("Security limit exceeded: {detail}")]
    SecurityLimitExceeded { detail: String },

    #[error("XML parse error: {detail}")]
    XmlParse { detail: String },

    #[error("ZIP archive error: {detail}")]
    ZipError { detail: String },

    #[error("MP4 inspection error: {detail}")]
    Mp4Inspect { detail: String },

    #[error("Audio analysis error: {detail}")]
    AudioAnalysis { detail: String },

    #[error("Timeline invariant violated: {detail}")]
    TimelineInvariant { detail: String },

    #[error("Hardware capability unsupported: {detail}")]
    HardwareUnsupported { detail: String },

    #[error("I/O error: {detail}")]
    Io { detail: String },

    #[error("Serialization error: {detail}")]
    Serialization { detail: String },

    #[error("Update validation failed: {detail}")]
    UpdateValidation { detail: String },
}

impl From<std::io::Error> for CoreError {
    fn from(err: std::io::Error) -> Self {
        Self::Io {
            detail: err.to_string(),
        }
    }
}

impl From<serde_json::Error> for CoreError {
    fn from(err: serde_json::Error) -> Self {
        Self::Serialization {
            detail: err.to_string(),
        }
    }
}
