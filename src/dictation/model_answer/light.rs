//! The word check for a mode known to ask for a light cleanup: one that keeps
//! the speaker's words.

use std::borrow::Cow;
use std::collections::HashSet;

use super::tokens;
use crate::dictation::apple_cleanup::rejection;

const NUMBER: &str = "a number changed";
pub(super) const MEANING: &str = "the rewrite dropped words that carry meaning";

/// The words instructions for a light cleanup are made of. Instructions with
/// any other word may ask for new words, so they get no word check: refusing
/// every answer of a translating mode is worse than missing one bad answer.
const LIGHT: &str = "a an the and or but not no do dont never only just any all my i me is are it its \
    this that these them in of to for with without from as if when where like such so then be have \
    remove drop delete strip take out omit fix correct clean cleaned cleanup cleaning up tidy keep \
    leave preserve change changing add use make always still please everything else rest other \
    otherwise same exact exactly original verbatim unchanged \
    text transcript transcription dictation output word words wording meaning sentence sentences \
    filler fillers hesitation hesitations um umm uh uhm er ah hmm you know stutter stutters repeat \
    repeats repeated repetition repetitions false start starts punctuation comma commas period \
    periods full stop stops capital capitals capitalization capitalisation capitalize casing case \
    lowercase lower uppercase grammar grammatical spelling typo typos mistake mistakes error errors \
    misheard minor light lightly minimal minimally small basic obvious proper \
    speaker speakers what was said say spoken speech return";

/// At least one of these has to be there.
const CLEANS: &str = "clean cleaned cleanup cleaning tidy filler fillers hesitation hesitations \
    stutter stutters punctuation grammar spelling typo typos lowercase capitalization";

/// Whether a mode's instructions are known to ask for a light cleanup, one
/// that keeps the speaker's words. Quoted examples don't count.
pub(super) fn is_light(instructions: &str) -> bool {
    let mut quoted = false;
    let unquoted: String = instructions
        .chars()
        .map(|c| match c {
            '"' | '\u{201c}' | '\u{201d}' => {
                quoted = !quoted;
                ' '
            }
            _ if quoted => ' ',
            _ => c,
        })
        .collect();
    let light: HashSet<&str> = LIGHT.split_whitespace().collect();
    let words = tokens(&unquoted);
    words.iter().all(|word| light.contains(word.as_str()))
        && CLEANS
            .split_whitespace()
            .any(|clean| words.iter().any(|word| word == clean))
}

const NUMBER_WORDS: &str = "zero oh one two three four five six seven eight nine ten eleven twelve \
    thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty thirty forty fifty sixty \
    seventy eighty ninety hundred thousand million billion half quarter double first second third \
    fourth fifth sixth seventh eighth ninth tenth";

/// Why a light cleanup's text isn't the speaker's: the Apple Intelligence
/// cleanup's rules, after allowing what the rewrite prompt asks for and that
/// one forbids: spoken numbers in digits, and numbered lists without their
/// cue words.
pub(super) fn strayed(said: &str, text: &str) -> Option<&'static str> {
    let number_words: HashSet<&str> = NUMBER_WORDS.split_whitespace().collect();
    let is_number = |word: &str| number_words.contains(word);
    let mut said = Cow::Borrowed(said);
    let mut text = Cow::Borrowed(text);
    if let Some(items) = without_list_markers(&text) {
        let heard = without_list_markers(&said).unwrap_or_else(|| said.to_string());
        let without_cues = |text: &str| {
            let mut cue = false;
            text.split_whitespace()
                .filter(|word| {
                    let word = tokens(word).concat();
                    let counted = cue && word.chars().all(char::is_numeric);
                    cue = matches!(word.as_str(), "number" | "point" | "item");
                    !(cue || counted || is_number(&word))
                })
                .collect::<Vec<_>>()
                .join(" ")
        };
        (said, text) = (
            Cow::Owned(without_cues(&heard)),
            Cow::Owned(without_cues(&items)),
        );
    }
    let digits = |text: &str| text.chars().filter(|c| c.is_numeric()).collect::<String>();
    if digits(&said) != digits(&text) {
        if !tokens(&said).iter().any(|word| is_number(word)) {
            return Some(NUMBER);
        }
        // The colon of 5:30 goes with its digits.
        let without = |text: &str| {
            text.split(char::is_numeric)
                .filter(|between| *between != ":")
                .collect::<String>()
        };
        (said, text) = (Cow::Owned(without(&said)), Cow::Owned(without(&text)));
    }
    if let Some(reason) = rejection(&said, &text) {
        return Some(reason);
    }
    // "You know how it works" asks something; "it's, you know, broken" and
    // "you know what" don't.
    let spaced = format!(
        " {} ",
        said.to_lowercase()
            .split_whitespace()
            .collect::<Vec<_>>()
            .join(" ")
    );
    let meant: usize = [
        "how", "where", "when", "why", "who", "which", "whether", "if",
    ]
    .iter()
    .map(|word| spaced.matches(&format!(" you know {word} ")).count())
    .sum();
    let kept = tokens(&text)
        .windows(2)
        .filter(|pair| pair[0] == "you" && pair[1] == "know")
        .count();
    (kept < meant).then_some(MEANING)
}

/// A numbered list of two items or more without its numbers, and without the
/// colon that introduces it.
fn without_list_markers(text: &str) -> Option<String> {
    let item = |line: &str| {
        let line = line.trim_start();
        let rest = line.trim_start_matches(|c: char| c.is_ascii_digit());
        (rest.len() < line.len())
            .then(|| rest.strip_prefix(['.', ')']))
            .flatten()
            .filter(|rest| rest.starts_with(' '))
            .map(str::to_owned)
    };
    (text.lines().filter(|line| item(line).is_some()).count() >= 2).then(|| {
        text.lines()
            .map(|line| {
                item(line).unwrap_or_else(|| line.trim_end().trim_end_matches(':').to_owned())
            })
            .collect::<Vec<_>>()
            .join("\n")
    })
}
