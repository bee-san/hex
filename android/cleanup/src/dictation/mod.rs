//! The parts of desktop Hex's `dictation` module the cleanup step reads: its own folder, short_terms.rs and
//! english_casing.rs as they are, the rest standing in.
pub mod cleanup;

#[path = "../../../../src/dictation/short_terms.rs"]
pub mod short_terms;

#[allow(dead_code)]
#[path = "../../../../src/dictation/english_casing.rs"]
pub mod english_casing;

pub mod screen_vocabulary {
    include!(concat!(env!("OUT_DIR"), "/kebab.rs"));
}

pub mod processor {
    /// What one cleanup did, as desktop Hex's History shows it.
    #[derive(Clone, Debug, Default)]
    pub struct ProcessingObservation {
        pub profile: String,
        pub latency_ms: u64,
        pub model: Option<String>,
        pub fallback: Option<String>,
    }
}

pub mod vocabulary {
    /// One of the person's own words, kept as written by the cleanup.
    #[derive(Clone, Debug, Default, PartialEq, Eq)]
    pub struct VocabularyEntry {
        pub term: String,
        pub sounds_like: Vec<String>,
    }

    /// The phone passes every word with each dictation, so there is no saved list to add.
    pub(crate) fn merged(first: &[VocabularyEntry], _then: &[VocabularyEntry]) -> Vec<VocabularyEntry> {
        first.to_vec()
    }

    pub fn entries() -> Vec<VocabularyEntry> {
        Vec::new()
    }
}
