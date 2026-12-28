//! What a language model's answer may paste.
//!
//! A model asked to clean up a dictation sometimes thinks aloud, comments on
//! its rules, or answers twice, and all of that used to be typed. Both
//! prompts now ask for the text once between [`OPEN`] and [`CLOSE`], and the
//! answer is checked here whether or not the model kept to that form.
//!
//! A rewrite ([`mode`], [`voice`]) has the dictation to compare with and to
//! fall back to, so a doubtful answer is refused with a reason for History. A
//! remote model that heard the audio itself ([`transcription`]) leaves nothing
//! to fall back to, so there only what is surely not the speaker's goes and
//! everything else is typed as it came.
//!
//! Everything here is pure, and no text ever reaches a log or a reason.

use std::borrow::Cow;
use std::collections::{HashMap, HashSet};

use crate::dictation::processor::ProcessingObservation;

mod light;

use light::{is_light, lost_meaning, meant, strayed};

/// The form both prompts ask for.
pub(crate) const OPEN: &str = "<paste>";
pub(crate) const CLOSE: &str = "</paste>";

const EMPTY: &str = "the rewrite was empty";
const CUT_OFF: &str = "the rewrite was cut off";
const SEVERAL: &str = "the model answered more than once";
const NOTE: &str = "the model added a note of its own";
const TWICE: &str = "the rewrite had the same text twice";
const MEANING: &str = "the rewrite dropped words that carry meaning";

/// What the model was asked to do, with the mode's own instructions.
#[derive(Clone, Copy)]
enum Job<'a> {
    /// A mode's rewrite of the dictation.
    Mode(&'a str),
    /// Labs › Rewrite by voice: the answer may be new text, and may repeat
    /// itself when that is what was asked.
    Voice(&'a str),
}

/// One generation's result: its text, when there is one, and what History
/// records about it.
type Generation = (Option<String>, ProcessingObservation);

/// A mode's instructions for `said`. Models told to remove "you know" remove
/// it from "you know how it works" too, unless they are told about that very
/// one.
pub(crate) fn instructions<'a>(instructions: &'a str, said: &str) -> Cow<'a, str> {
    match meant(said).first() {
        Some(words) => Cow::Owned(format!(
            "{instructions}\n\nIn this dictation \"{words}\" is part of the sentence, not a filler."
        )),
        None => Cow::Borrowed(instructions),
    }
}

/// A mode's rewrite of `said`, checked: a refused answer becomes no text, with
/// the reason as the observation's fallback.
pub(crate) fn mode(generation: Generation, said: &str, instructions: &str) -> Generation {
    checked(generation, said, Job::Mode(instructions))
}

/// [`mode`] for Labs › Rewrite by voice, whose `said` holds the request too.
pub(crate) fn voice(generation: Generation, said: &str, instructions: &str) -> Generation {
    checked(generation, said, Job::Voice(instructions))
}

fn checked((text, mut observation): Generation, said: &str, job: Job<'_>) -> Generation {
    let text = text.and_then(|answer| match accept(&answer, said, job) {
        Ok(text) => Some(text),
        Err(reason) => {
            observation.fallback = Some(reason.into());
            None
        }
    });
    (text, observation)
}

/// The text to paste from a rewrite's answer, or why there is none.
fn accept(answer: &str, said: &str, job: Job<'_>) -> Result<String, &'static str> {
    let answer = without_thinking(answer, Some(said)).ok_or(CUT_OFF)?;
    let (text, marked) = match blocks(&answer, said) {
        Blocks::None => (without_preamble(&answer, Some(said)), false),
        Blocks::One { inside, .. } => (inside, true),
        Blocks::Several(_) => return Err(SEVERAL),
        Blocks::Broken => return Err(CUT_OFF),
    };
    let (Job::Mode(instructions) | Job::Voice(instructions)) = job;
    let text = without_quotes(
        without_fence(text, &[said, instructions]),
        said,
        instructions,
    );
    if text.is_empty() {
        return Err(EMPTY);
    }
    if has_note(text, said, marked, job) {
        return Err(NOTE);
    }
    if matches!(job, Job::Mode(_)) {
        if repeated(&tokens(text)) > repeated(&tokens(said)) + 0.25 {
            return Err(TWICE);
        }
        let light = is_light(instructions);
        if light && let Some(reason) = strayed(said, text) {
            return Err(reason);
        }
        // A summary or a translation may put it another way; the same words
        // without it are a broken sentence, whatever the mode asked for.
        if (light || alike(said, text, 0.8)) && lost_meaning(said, text) {
            return Err(MEANING);
        }
    }
    Ok(text.to_owned())
}

/// The text to paste from a remote model that heard the audio. Without the
/// speaker's words to compare with, a note or a second answer goes only when
/// what is left is a whole answer; in doubt everything is kept.
pub(crate) fn transcription(answer: &str) -> String {
    let answer = answer.trim();
    let thought = without_thinking(answer, None).unwrap_or(Cow::Borrowed(answer));
    let untagged;
    let text = match blocks(&thought, "") {
        Blocks::None => &thought,
        Blocks::One { inside, outside } if !inside.is_empty() || outside.is_empty() => inside,
        Blocks::Several(blocks) if blocks.windows(2).all(|pair| alike(pair[0], pair[1], 0.8)) => {
            blocks[blocks.len() - 1]
        }
        Blocks::One { .. } | Blocks::Several(_) | Blocks::Broken => {
            untagged = without_markers(&thought);
            untagged.trim()
        }
    };
    let text = without_fence(without_preamble(text, None), &[]);
    last_answer(text).unwrap_or(text).to_owned()
}

// ---------------------------------------------------------------------------
// The form.

enum Blocks<'a> {
    None,
    One {
        inside: &'a str,
        outside: String,
    },
    Several(Vec<&'a str>),
    /// An unclosed block, or markers that don't pair up.
    Broken,
}

fn blocks<'a>(answer: &'a str, said: &str) -> Blocks<'a> {
    // ASCII lowercase keeps every byte offset.
    let lower = answer.to_ascii_lowercase();
    let said = said.to_ascii_lowercase();
    if said.contains(OPEN) || said.contains(CLOSE) {
        // The dictation names the markers itself: only the outer pair counts.
        return match (lower.find(OPEN), lower.rfind(CLOSE)) {
            (Some(0), Some(end)) if end + CLOSE.len() == answer.len() && end >= OPEN.len() => {
                Blocks::One {
                    inside: answer[OPEN.len()..end].trim(),
                    outside: String::new(),
                }
            }
            _ => Blocks::None,
        };
    }
    let mut found = Vec::new();
    let mut outside = String::new();
    let mut at = 0;
    loop {
        let open = lower[at..].find(OPEN).map(|found| at + found);
        let close = lower[at..].find(CLOSE).map(|found| at + found);
        match (open, close) {
            (None, None) => break,
            (Some(open), Some(close)) if open < close => {
                let inside = &answer[open + OPEN.len()..close];
                if lower[open + OPEN.len()..close].contains(OPEN) {
                    return Blocks::Broken;
                }
                outside.push_str(&answer[at..open]);
                found.push(inside.trim());
                at = close + CLOSE.len();
            }
            _ => return Blocks::Broken,
        }
    }
    outside.push_str(&answer[at..]);
    match found.as_slice() {
        [] => Blocks::None,
        [inside] => Blocks::One {
            inside,
            outside: outside.trim().to_owned(),
        },
        _ => Blocks::Several(found),
    }
}

fn without_markers(text: &str) -> String {
    let lower = text.to_ascii_lowercase();
    let mut out = String::with_capacity(text.len());
    let mut at = 0;
    while at < text.len() {
        let next = [OPEN, CLOSE]
            .iter()
            .filter_map(|marker| Some((at + lower[at..].find(marker)?, marker.len())))
            .min();
        let Some((start, length)) = next else { break };
        out.push_str(&text[at..start]);
        at = start + length;
    }
    out.push_str(&text[at..]);
    out
}

/// The tags models think aloud in.
const THINKING: [&str; 4] = ["think", "thinking", "reasoning", "thought"];

/// `answer` without the model's thinking, or `None` when the thinking never
/// ended. Thinking starts a line; inside one it counts only against a
/// dictation (`said`) that has no such tag, and only when it holds a few
/// words, so "<think></think>" in a sentence stays.
fn without_thinking<'a>(answer: &'a str, said: Option<&str>) -> Option<Cow<'a, str>> {
    let mut text = Cow::Borrowed(answer.trim());
    let said = said.map(str::to_ascii_lowercase);
    for tag in THINKING {
        let (open, close) = (format!("<{tag}>"), format!("</{tag}>"));
        if !text.contains('<')
            || said
                .as_ref()
                .is_some_and(|said| said.contains(&open) || said.contains(&close))
        {
            continue;
        }
        let mut from = 0;
        loop {
            let lower = text.to_ascii_lowercase();
            let Some(start) = lower[from..].find(&open).map(|found| from + found) else {
                break;
            };
            let starts_line = starts_line(&text, start);
            let after = start + open.len();
            match lower[after..].find(&close).map(|found| after + found) {
                Some(end)
                    if starts_line || (said.is_some() && tokens(&text[after..end]).len() >= 3) =>
                {
                    let mut kept = text[..start].to_owned();
                    kept.push_str(&text[end + close.len()..]);
                    text = Cow::Owned(kept);
                    from = start;
                }
                None if starts_line => return None,
                _ => from = after,
            }
        }
        // Some servers put the opening tag in the prompt, so the answer only
        // has the closing one, on a line of its own or ending one.
        let lower = text.to_ascii_lowercase();
        if !lower.contains(&open)
            && let Some(start) = lower.find(&close)
        {
            let end = start + close.len();
            let ends_line = text[end..].starts_with(['\n', '\r']);
            if (starts_line(&text, start) || ends_line) && !text[end..].trim().is_empty() {
                text = Cow::Owned(text[end..].to_owned());
            }
        }
    }
    Some(match text {
        Cow::Borrowed(text) => Cow::Borrowed(text.trim()),
        Cow::Owned(text) => Cow::Owned(text.trim().to_owned()),
    })
}

fn starts_line(text: &str, at: usize) -> bool {
    text[..at]
        .rsplit('\n')
        .next()
        .is_none_or(|line| line.trim().is_empty())
}

/// `text` out of one Markdown fence around all of it, unless `asked` (the
/// dictation and the mode's instructions) speaks of one.
fn without_fence<'a>(text: &'a str, asked: &[&str]) -> &'a str {
    const WANTED: [&str; 5] = ["```", "fence", "code block", "markdown", "backtick"];
    let text = text.trim();
    let inner = text
        .strip_prefix("```")
        .and_then(|rest| rest.strip_suffix("```"))
        .and_then(|rest| rest.split_once('\n'))
        .filter(|(language, inner)| {
            !language.trim().contains(char::is_whitespace) && !inner.contains("```")
        })
        .map(|(_, inner)| inner.trim());
    match inner {
        Some(inner)
            if !inner.is_empty()
                && !asked.iter().any(|asked| {
                    let asked = asked.to_lowercase();
                    WANTED.iter().any(|wanted| asked.contains(wanted))
                }) =>
        {
            inner
        }
        _ => text,
    }
}

/// `text` out of one pair of quotes around all of it, unless the dictation
/// starts with a quote or the mode's instructions or the dictation speak of
/// quotes.
fn without_quotes<'a>(text: &'a str, said: &str, instructions: &str) -> &'a str {
    const PAIRS: [(char, char); 3] = [
        ('"', '"'),
        ('\u{201c}', '\u{201d}'),
        ('\u{2018}', '\u{2019}'),
    ];
    let wanted = said.trim_start().starts_with(['"', '\u{201c}', '\u{2018}'])
        || [said, instructions]
            .iter()
            .any(|asked| asked.to_lowercase().contains("quot"));
    PAIRS
        .iter()
        .find_map(|(open, close)| text.strip_prefix(*open)?.strip_suffix(*close))
        .map(str::trim)
        .filter(|inner| {
            !wanted
                && !inner.is_empty()
                && !inner.contains(['"', '\u{201c}', '\u{201d}', '\u{2018}'])
        })
        .unwrap_or(text)
}

/// `text` without a first line such as "Here is the cleaned text:". Without
/// the dictation to compare with, the line has to end there.
fn without_preamble<'a>(text: &'a str, said: Option<&str>) -> &'a str {
    const ABOUT: [&str; 14] = [
        "cleaned",
        "corrected",
        "revised",
        "rewritten",
        "polished",
        "edited",
        "transcript",
        "transcription",
        "transcribed",
        "translation",
        "translated",
        "rewrite",
        "output",
        "replacement",
    ];
    let text = text.trim();
    let line = text.lines().next().unwrap_or_default();
    let Some((head, rest)) = line.split_once(':') else {
        return text;
    };
    let words = tokens(head);
    let about: Vec<&String> = words
        .iter()
        .filter(|word| ABOUT.contains(&word.as_str()))
        .collect();
    let first = words.first().map(String::as_str).unwrap_or_default();
    let shaped = words.len() <= 10
        && !about.is_empty()
        && (matches!(
            first,
            "here" | "heres" | "sure" | "certainly" | "okay" | "ok"
        ) || (words.len() <= 3
            && (said.is_some() || matches!(first, "cleaned" | "corrected"))));
    let dictated = said.is_some_and(|said| {
        let said = tokens(said);
        about.iter().all(|word| said.contains(word))
    });
    if !shaped || dictated || (said.is_none() && !rest.trim_matches(['*', ' ']).is_empty()) {
        return text;
    }
    let rest = text[head.len() + 1..].trim_start_matches('*').trim();
    if rest.is_empty() { text } else { rest }
}

// ---------------------------------------------------------------------------
// Notes.

/// How a model starts a remark to itself, anywhere in a sentence.
const REMARKS: [&str; 13] = [
    "let me correct",
    "let me fix",
    "let me redo",
    "let me rewrite",
    "let me rephrase",
    "let me revise",
    "let me adjust",
    "let me clean",
    "let me try",
    "let me remove",
    "let me apply",
    "let me start over",
    "let me provide",
];

/// How a model starts a remark to itself at the start of a sentence.
const EXCLAMATIONS: [&str; 4] = ["wait", "hold on", "oops", "hmm"];

/// How a model starts a remark to the person, at the start of a sentence.
/// Text written on request may start this way too.
const COMMENTS: [&str; 18] = [
    "i need to",
    "i should",
    "i must",
    "i have to",
    "i have",
    "ive",
    "i removed",
    "i kept",
    "i corrected",
    "i fixed",
    "removed",
    "here is",
    "heres",
    "note",
    "according to",
    "as instructed",
    "as requested",
    "per the",
];

/// What such remarks are about: the rules, or the text being written.
const SUBJECTS: [&str; 24] = [
    "rule",
    "instruction",
    "output",
    "transcript",
    "transcription",
    "filler",
    "punctuation",
    "lowercase",
    "capitalization",
    "formatting",
    "cleaned text",
    "cleaned up",
    "cleaned version",
    "corrected text",
    "corrected version",
    "revised text",
    "revised version",
    "previous answer",
    "previous response",
    "my answer",
    "my response",
    "the user",
    "the speaker",
    "original text",
];

/// Whether `text` holds a remark about the rules or the output that isn't in
/// the dictation.
fn has_note(text: &str, said: &str, marked: bool, job: Job<'_>) -> bool {
    let said = Said::new(said);
    let by_voice = matches!(job, Job::Voice(_));
    let (notes, rest): (Vec<&str>, Vec<&str>) =
        sentences(text).partition(|sentence| is_note(sentence, &said, by_voice));
    if notes.is_empty() {
        return false;
    }
    // Beside words that are the speaker's, a remark stands out. A translation
    // or text written on request shares no words with the dictation, so there
    // the same sentence may well be the answer: the form is trusted, and
    // without it only a paragraph of nothing but remarks counts.
    let rest = tokens(&rest.join(" "));
    let known = rest
        .iter()
        .filter(|word| said.words.contains(*word))
        .count();
    if !by_voice && !rest.is_empty() && known * 10 >= rest.len() * 3 {
        return true;
    }
    let paragraphs: Vec<&str> = lines(text).collect();
    !marked
        && paragraphs.len() > 1
        && paragraphs
            .iter()
            .any(|line| sentences(line).all(|sentence| is_note(sentence, &said, by_voice)))
}

/// The dictation, ready to look words up in.
struct Said {
    words: HashSet<String>,
    pairs: HashSet<[String; 2]>,
    /// Every word without a plural "s", a space on each side.
    stems: String,
}

impl Said {
    fn new(said: &str) -> Self {
        let words = tokens(said);
        Self {
            pairs: pairs(&words).collect(),
            stems: stems(&words),
            words: words.into_iter().collect(),
        }
    }
}

fn pairs(words: &[String]) -> impl Iterator<Item = [String; 2]> + '_ {
    words
        .windows(2)
        .map(|pair| [pair[0].clone(), pair[1].clone()])
}

fn stems(words: &[String]) -> String {
    let mut out = String::from(" ");
    for word in words {
        out.push_str(word.strip_suffix('s').unwrap_or(word));
        out.push(' ');
    }
    out
}

/// Whether one sentence is a remark: it starts like one and is about the
/// rules or the output, in words the speaker didn't use.
fn is_note(sentence: &str, said: &Said, by_voice: bool) -> bool {
    let words = tokens(sentence);
    if words.len() < 3 {
        return false;
    }
    let plain = format!(" {} ", words.join(" "));
    let starts = |cues: &[&str]| {
        cues.iter()
            .any(|cue| plain[1..].starts_with(&format!("{cue} ")))
    };
    let waits_for = words[0] == "wait"
        && matches!(
            words[1].as_str(),
            "for" | "until" | "till" | "to" | "a" | "here"
        );
    let remark = REMARKS.iter().any(|cue| plain.contains(&format!(" {cue}")))
        || (starts(&EXCLAMATIONS) && !waits_for)
        || (!by_voice && starts(&COMMENTS));
    let stemmed = stems(&words);
    let about = SUBJECTS
        .iter()
        .filter(|subject| {
            let subject = stems(&[(**subject).to_owned()]);
            stemmed.contains(&subject) && !said.stems.contains(&subject)
        })
        .count();
    if about == 0 || !(remark || (about >= 2 && !by_voice)) {
        return false;
    }
    let known = pairs(&words)
        .filter(|pair| said.pairs.contains(pair))
        .count();
    known * 2 < words.len() - 1
}

// ---------------------------------------------------------------------------
// The same text twice.

/// How much of `words` says again what it already said, from 0 to 1, counted
/// in runs of three words.
fn repeated(words: &[String]) -> f64 {
    let half = words.len() / 2;
    if half >= 2 && words.len().is_multiple_of(2) && words[..half] == words[half..] {
        return 0.5;
    }
    if words.len() < 8 {
        return 0.0;
    }
    let runs = words.windows(3);
    let total = runs.len();
    let distinct = runs.collect::<HashSet<_>>().len();
    1.0 - distinct as f64 / total as f64
}

/// Whether two texts are versions of each other: at least `share` of the
/// longer one's words are in both.
fn alike(first: &str, second: &str, share: f64) -> bool {
    let (first, second) = (tokens(first), tokens(second));
    let mut left: HashMap<&str, usize> = HashMap::new();
    for word in &first {
        *left.entry(word).or_default() += 1;
    }
    let shared = second
        .iter()
        .filter(|word| match left.get_mut(word.as_str()) {
            Some(count) if *count > 0 => {
                *count -= 1;
                true
            }
            _ => false,
        })
        .count();
    shared > 0 && shared as f64 >= share * first.len().max(second.len()) as f64
}

/// The second of two versions of one text in `text`: either side of a remark,
/// or two long halves with a blank line between them. A sentence said twice
/// is neither.
fn last_answer(text: &str) -> Option<&str> {
    let nothing_said = Said::new("");
    let offset = |part: &str| part.as_ptr() as usize - text.as_ptr() as usize;
    let all: Vec<&str> = lines(text).collect();
    let note = |line: &str| is_note_line(line, &nothing_said);
    if let (Some(first), Some(last)) = (
        all.iter().position(|line| note(line)),
        all.iter().rposition(|line| note(line)),
    ) && first > 0
        && last + 1 < all.len()
    {
        let before = text[..offset(all[first])].trim();
        let after = text[offset(all[last + 1])..].trim();
        if alike(before, after, 0.8) {
            return Some(after);
        }
    }
    text.match_indices("\n\n").find_map(|(at, _)| {
        let (before, after) = (text[..at].trim(), text[at..].trim());
        (tokens(after).len() >= 12 && alike(before, after, 0.9)).then_some(after)
    })
}

fn is_note_line(line: &str, said: &Said) -> bool {
    sentences(line).any(|sentence| is_note(sentence, said, false))
}

// ---------------------------------------------------------------------------
// Words.

/// The words of `text` in lower case, without punctuation or apostrophes.
/// Chinese and Japanese characters count one at a time.
fn tokens(text: &str) -> Vec<String> {
    let mut words = Vec::new();
    let mut word = String::new();
    for c in text.chars() {
        if matches!(c as u32, 0x3040..=0x30FF | 0x3400..=0x4DBF | 0x4E00..=0x9FFF) {
            if !word.is_empty() {
                words.push(std::mem::take(&mut word));
            }
            words.push(c.to_string());
        } else if c.is_alphanumeric() {
            word.extend(c.to_lowercase());
        } else if !matches!(c, '\'' | '\u{2019}') && !word.is_empty() {
            words.push(std::mem::take(&mut word));
        }
    }
    if !word.is_empty() {
        words.push(word);
    }
    words
}

fn lines(text: &str) -> impl Iterator<Item = &str> {
    text.lines().filter(|line| !line.trim().is_empty())
}

/// The sentences of `text`: a line break ends one, and so does a full stop,
/// question mark, or exclamation mark before a space.
fn sentences(text: &str) -> impl Iterator<Item = &str> {
    lines(text)
        .flat_map(|line| {
            line.split_inclusive(['.', '?', '!'])
                .scan((line, 0, 0), next_sentence)
        })
        .filter(|sentence| !sentence.trim().is_empty())
}

/// Joins pieces that don't end a sentence ("3.5", "opencode.ai") to the next.
fn next_sentence<'a>(
    (line, start, end): &mut (&'a str, usize, usize),
    piece: &'a str,
) -> Option<&'a str> {
    *end += piece.len();
    let rest = &line[*end..];
    if rest.is_empty() || rest.starts_with(char::is_whitespace) {
        let sentence = &line[*start..*end];
        *start = *end;
        return Some(sentence);
    }
    Some("")
}

#[cfg(test)]
mod tests;
