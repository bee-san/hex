//! Desktop Hex's cleanup tagger: its files as they are, but the download and the dictation step, which the app does
//! in Kotlin.
#[path = "../../../../../src/dictation/cleanup/guard.rs"]
mod guard;
#[path = "../../../../../src/dictation/cleanup/tagger.rs"]
mod tagger;
#[path = "../../../../../src/dictation/cleanup/v2/mod.rs"]
mod v2;

use crate::app_settings::DictationStyle;
use crate::dictation::vocabulary::VocabularyEntry;
use crate::transcription::models::TranscriptionModelId;

mod stage {
    /// Why a dictation kept its words as heard, as desktop Hex's stage.rs says it.
    #[derive(Clone, Debug, PartialEq, Eq)]
    pub(crate) enum Skip {
        Late,
        ModelMissing,
        NotInstalled,
        Failed(String),
    }

    impl Skip {
        pub(super) fn reason(&self) -> String {
            match self {
                Self::Late => "the cleanup exceeded its time budget".into(),
                Self::ModelMissing => "the cleanup model is still downloading".into(),
                Self::NotInstalled => "the cleanup model is not installed".into(),
                Self::Failed(why) => why.clone(),
            }
        }
    }
}

mod model {
    use std::path::Path;

    /// The archive the app downloads and unpacks (HexCleanupTagger-3-onnx.zip, from anomalyco/hex's
    /// model-cleanup-tagger-3 release); only its hash is read here.
    pub(super) struct Artifact {
        pub(super) sha256: &'static str,
    }

    pub(super) const TAGGER_V3_ONNX: Artifact =
        Artifact { sha256: "e8e468e3e36b45a0c62f6aab136a49ecb0de451e43690f02bffe5303140c42ce" };

    pub(super) fn pin_matches(folder: &Path, artifact: &Artifact) -> bool {
        std::fs::read_to_string(folder.join(".pin")).is_ok_and(|pin| pin.trim() == artifact.sha256)
    }

    /// The app downloads the model; the tagger never starts one.
    pub(super) fn start_install() {}
}

/// Loads the model in the background, so the next dictation finds it ready.
pub(crate) fn warm() {
    v2::warm();
}

/// Frees the model.
pub(crate) fn release() {
    v2::release();
}

/// [text] cleaned, or as heard with the reason it was kept (the model missing, late or failing).
pub(crate) fn clean(text: &str, model: TranscriptionModelId, style: DictationStyle, words: &[String]) -> (String, Option<String>) {
    let vocabulary: Vec<VocabularyEntry> =
        words.iter().map(|term| VocabularyEntry { term: term.clone(), sounds_like: Vec::new() }).collect();
    let (cleaned, observation) = v2::clean(text, Some(model), Some(style), &vocabulary, &[]);
    (cleaned, observation.and_then(|o| o.fallback))
}
