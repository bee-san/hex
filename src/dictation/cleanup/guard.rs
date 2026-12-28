//! What a cleanup may not take out: the person's vocabulary, for the schema-2
//! and schema-3 safety kernels, and a "you know" the sentence needs, for them
//! and for the check of a model's rewrite.
use std::collections::HashSet;
use unicode_normalization::UnicodeNormalization;

/// Custom vocabulary and learned terms, held word by word the way the guard
/// compares words. Only a correction or a repeat removes one.
#[derive(Clone, Debug, Default)]
pub(crate) struct ProtectedTerms(HashSet<String>);

impl ProtectedTerms {
    pub(crate) fn contains(&self, word: &str) -> bool {
        self.0.contains(&bare(word))
    }

    /// Terms as the person wrote them. A term of several words protects
    /// each of them, and a single letter protects nothing.
    pub(crate) fn new<'a>(terms: impl IntoIterator<Item = &'a str>) -> Self {
        Self(
            terms
                .into_iter()
                .flat_map(str::split_whitespace)
                .map(bare)
                .filter(|word| word.chars().count() >= 2)
                .collect(),
        )
    }
}

/// The word after a "you know" that asks about or tells something ("you know
/// how it works", "do you know where it is"), in lower case, when `words`
/// starts with one. "It's, you know, broken" and "you know what" hold none.
pub(crate) fn after_you_know(words: &[&str]) -> Option<String> {
    let [you, know, next, ..] = words else {
        return None;
    };
    let next = next.to_lowercase();
    let next = next.trim_end_matches(|c: char| !c.is_alphanumeric());
    (you.to_lowercase().ends_with("you")
        && know.to_lowercase() == "know"
        && matches!(
            next,
            "how" | "where" | "when" | "why" | "who" | "which" | "whether" | "if"
        ))
    .then(|| next.to_owned())
}

/// A word as it is compared: lowercased and composed, without leading
/// punctuation (but "$", "#") or trailing punctuation (but "%").
fn bare(word: &str) -> String {
    let lowered: String = word.to_lowercase().nfc().collect();
    lowered
        .trim_start_matches(|ch| !(is_word_character(ch) || ch == '$' || ch == '#'))
        .trim_end_matches(|ch| !(is_word_character(ch) || ch == '%'))
        .to_owned()
}

fn is_word_character(ch: char) -> bool {
    ch.is_alphabetic() || ch.is_numeric() || ch == '_'
}
