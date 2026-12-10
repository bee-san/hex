//! Labs › Clean up what I say on Android: desktop Hex's own cleanup tagger (`src/dictation/cleanup`), compiled
//! unchanged for the phone and reached through [`jni`]. It takes the ums, stutters and "x, wait, no, y" corrections out
//! of an English dictation and writes emails, times and the like as text. The small modules here stand in for the parts
//! of desktop Hex that code reaches for and a phone keyboard doesn't have.
#![allow(dead_code, unused_imports, clippy::all)]

pub mod jni;
#[path = "../../../src/dictation/cleanup/tidy.rs"]
mod tidy;

/// The tagger's text for [heard], then [tidy::tidy]'s; exactly as heard when the tagger fell back or failed.
fn cleaned(heard: &str, model: transcription::models::TranscriptionModelId, style: app_settings::DictationStyle, words: &[String]) -> String {
    std::panic::catch_unwind(|| {
        let (text, fallback) = dictation::cleanup::clean(heard, model, style, words);
        if fallback.is_none() { tidy::tidy(heard, &text, style == app_settings::DictationStyle::Casual) } else { text }
    })
    .unwrap_or_else(|_| heard.to_owned())
}

/// [text] cleaned with the model unpacked in [folder] (the same for the whole process), or as heard when the model is
/// missing, late or fails. The app reaches this through [jni]; examples/clean.rs runs it on a computer.
pub fn clean(folder: &str, text: &str, casual: bool, words: &[String]) -> String {
    static SET: std::sync::Once = std::sync::Once::new();
    // SAFETY: set once, before the tagger's thread first reads it.
    SET.call_once(|| unsafe { std::env::set_var("HEX_CLEANUP_MODEL_DIR", folder) });
    let style = if casual { app_settings::DictationStyle::Casual } else { app_settings::DictationStyle::Polished };
    let model = transcription::models::TranscriptionModelId::CohereTranscribe2Nano;
    cleaned(text, model, style, words)
}

mod app_settings {
    /// Labs › Dictation style, as desktop Hex has it; the phone asks for Polished or Casual.
    #[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Hash)]
    pub enum DictationStyle {
        #[default]
        Polished,
        Casual,
        Notes,
        Verbatim,
    }
}

mod labs {
    /// The phone frees the model itself when Android asks for memory, so it never times out here.
    pub fn unload_idle() -> Option<std::time::Duration> {
        None
    }
}

mod transcription {
    pub mod models {
        use std::path::{Path, PathBuf};

        /// The speech models the phone can hand the tagger text from.
        #[derive(Clone, Copy, Debug, PartialEq, Eq)]
        pub enum TranscriptionModelId {
            CohereTranscribe2Nano,
            ParakeetV2,
            Whisper,
        }

        pub struct GgufArtifact {
            pub architecture: &'static str,
        }

        pub enum ModelRuntime {
            AppleSpeech,
            Gguf(GgufArtifact),
            Whisper,
        }

        pub struct ModelDefinition {
            pub runtime: ModelRuntime,
        }

        pub fn definition(id: TranscriptionModelId) -> &'static ModelDefinition {
            static COHERE: ModelDefinition =
                ModelDefinition { runtime: ModelRuntime::Gguf(GgufArtifact { architecture: "cohere_v2" }) };
            static PARAKEET: ModelDefinition =
                ModelDefinition { runtime: ModelRuntime::Gguf(GgufArtifact { architecture: "parakeet" }) };
            static WHISPER: ModelDefinition = ModelDefinition { runtime: ModelRuntime::Whisper };
            match id {
                TranscriptionModelId::CohereTranscribe2Nano => &COHERE,
                TranscriptionModelId::ParakeetV2 => &PARAKEET,
                TranscriptionModelId::Whisper => &WHISPER,
            }
        }

        /// The phone always names the model's folder (`HEX_CLEANUP_MODEL_DIR`), so this is never the one read.
        pub fn models_dir() -> color_eyre::eyre::Result<PathBuf> {
            Err(color_eyre::eyre::eyre!("the cleanup model's folder was not given"))
        }

        pub fn sha256_hex(_path: &Path, _progress: Option<()>) -> color_eyre::eyre::Result<String> {
            Err(color_eyre::eyre::eyre!("not used on Android"))
        }
    }
}

mod dictation;
