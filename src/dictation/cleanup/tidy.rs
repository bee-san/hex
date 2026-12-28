//! What Clean up what I say does after the tagger, on desktop and Android alike, for four things it leaves in: a small
//! word said twice ("the the"), "you know" and "like" said between commas as fillers, the "make it" of a correction it
//! took apart ("for two, actually make it three" came out "for make it three"), and a small word it capitalises
//! mid-sentence ("So The results"). Only on a dictation the tagger cleaned, so one it couldn't clean still goes out
//! exactly as heard.

/// Small words nobody means to say twice in a row. "that that", "had had" and "is is" can be meant, so they aren't here.
const NEVER_TWICE: &[&str] = &[
    "a", "an", "the", "to", "of", "and", "or", "but", "in", "on", "at", "for", "with", "from",
    "by", "my", "your", "our", "their", "his", "her", "its", "i", "we", "you", "he", "she", "they",
    "it", "this", "these", "those", "are", "was", "were", "be", "will", "can", "if", "so",
];

/// Small words written with a capital only at the start of a sentence (or in a title, which the speech model writes).
const SMALL: &[&str] = &[
    "the", "a", "an", "and", "but", "or", "so", "to", "of", "in", "on", "at", "for", "with", "it",
    "this", "that", "these", "those", "we", "you", "they", "he", "she", "my", "our", "your",
    "their", "is", "are", "was", "were", "there", "then",
];

/// [cleaned], the tagger's text for [heard], tidied. [casual] keeps "you know" and "like", as Casual keeps the
/// speaker's way of talking.
pub(crate) fn tidy(heard: &str, cleaned: &str, casual: bool) -> String {
    let mut text = corrected(&said_once(cleaned));
    if !casual {
        text = without_fillers(&text);
    }
    small_after_capitals(heard, &text)
}

/// The text with a [NEVER_TWICE] word said twice in a row, with nothing between but spaces, written once.
fn said_once(text: &str) -> String {
    let mut out: Vec<&str> = Vec::new();
    for word in text.split(' ') {
        if let Some(last) = out.last()
            && !word.is_empty()
            && word.eq_ignore_ascii_case(last)
            && NEVER_TWICE.contains(&word.to_ascii_lowercase().as_str())
        {
            continue;
        }
        out.push(word);
    }
    out.join(" ")
}

/// The text without "like, you know," "you know" or "like" set off by commas in the middle of a sentence ("It's, you
/// know, broken", "It was, like, huge"). Without the commas they're words ("You know the answer", "I like it").
fn without_fillers(text: &str) -> String {
    let mut text = text.to_owned();
    for filler in [
        " like, you know, ",
        ", like, you know, ",
        ", you know, ",
        ", like, ",
    ] {
        while let Some(at) = find_ignoring_case(&text, filler) {
            text.replace_range(at..at + filler.len(), " ");
        }
    }
    text
}

/// The text without the "make it" a correction left after a word it can't follow ("for make it three"). "to make it"
/// and "will make it" are ordinary English, so they stay.
fn corrected(text: &str) -> String {
    let mut text = text.to_owned();
    for before in ["for", "at", "on", "by", "in", "of", "with", "from"] {
        let left = format!(" {before} make it ");
        while let Some(at) = find_ignoring_case(&text, &left) {
            text.replace_range(at + before.len() + 2..at + left.len(), "");
        }
    }
    text
}

fn find_ignoring_case(text: &str, needle: &str) -> Option<usize> {
    text.to_ascii_lowercase().find(needle)
}

/// The text with a [SMALL] word written in lower case where the tagger gave it a capital mid-sentence ("So The
/// results"), unless [heard] had it with a capital mid-sentence too, as in a title.
fn small_after_capitals(heard: &str, text: &str) -> String {
    let capitalised_in_heard = mid_sentence_capitals(heard);
    let mut out = String::with_capacity(text.len());
    let mut sentence_start = true;
    for (i, word) in text.split(' ').enumerate() {
        if i > 0 {
            out.push(' ');
        }
        let bare = word.trim_end_matches(|c: char| !c.is_alphanumeric());
        let title = bare.len() > 1
            && bare.chars().next().is_some_and(|c| c.is_ascii_uppercase())
            && bare.chars().skip(1).all(|c| c.is_ascii_lowercase());
        if !sentence_start
            && title
            && SMALL.contains(&bare.to_ascii_lowercase().as_str())
            && !capitalised_in_heard.contains(&bare)
        {
            out.push_str(&word[..1].to_ascii_lowercase());
            out.push_str(&word[1..]);
        } else {
            out.push_str(word);
        }
        if !word.is_empty() {
            sentence_start = word.ends_with(['.', '!', '?', ':', '"', '\n']);
        }
    }
    out
}

/// The words [text] writes with a capital in the middle of a sentence.
fn mid_sentence_capitals(text: &str) -> Vec<&str> {
    let mut found = Vec::new();
    let mut sentence_start = true;
    for word in text.split_whitespace() {
        let bare = word.trim_end_matches(|c: char| !c.is_alphanumeric());
        if !sentence_start && bare.chars().next().is_some_and(|c| c.is_uppercase()) {
            found.push(bare);
        }
        sentence_start = word.ends_with(['.', '!', '?', ':', '"']);
    }
    found
}

#[cfg(test)]
mod tests {
    use super::tidy;

    #[test]
    fn a_small_word_said_twice_is_written_once() {
        assert_eq!(
            tidy("", "I think the the report is done.", false),
            "I think the report is done."
        );
        assert_eq!(
            tidy("", "Send it to to Jane and and Bob.", false),
            "Send it to Jane and Bob."
        );
        assert_eq!(tidy("", "The The report.", false), "The report.");
    }

    #[test]
    fn words_that_can_be_meant_twice_stay() {
        for said in [
            "That that is is that that is not is not.",
            "Buffalo buffalo Buffalo buffalo buffalo buffalo Buffalo buffalo.",
            "He had had enough.",
            "What it is is a mess.",
            "I said no, no more.",
            "The, the one on the left.",
        ] {
            assert_eq!(tidy(said, said, false), said);
        }
    }

    #[test]
    fn you_know_and_like_between_commas_go() {
        assert_eq!(
            tidy("", "It's like, you know, kind of broken.", false),
            "It's kind of broken."
        );
        assert_eq!(tidy("", "It's, you know, broken.", false), "It's broken.");
        assert_eq!(tidy("", "It was, like, huge.", false), "It was huge.");
        // Casual keeps the way you talk.
        assert_eq!(
            tidy("", "It's like, you know, kind of broken.", true),
            "It's like, you know, kind of broken."
        );
    }

    #[test]
    fn you_know_and_like_as_words_stay() {
        for said in [
            "You know the answer better than I do.",
            "You know how Hermes Agent can see what's on your screen when you use it as a default assistant?",
            "Do you know where it is?",
            "I like it.",
            "He was like a brother to me.",
            "I like the way you explained that.",
            "Do you know, by any chance, where it is?",
            "I like, and always have liked, jazz.",
        ] {
            assert_eq!(tidy(said, said, false), said);
        }
    }

    #[test]
    fn a_corrections_make_it_goes() {
        assert_eq!(
            tidy("", "Book a table for make it three, at 7 pm.", false),
            "Book a table for three, at 7 pm."
        );
        assert_eq!(tidy("", "Meet at make it six.", false), "Meet at six.");
        for said in [
            "We need to make it work.",
            "You will make it on time.",
            "I can make it for you.",
        ] {
            assert_eq!(tidy(said, said, false), said);
        }
    }

    #[test]
    fn a_small_word_mid_sentence_loses_the_taggers_capital() {
        let heard = "So the results show a clear improvement.";
        assert_eq!(
            tidy(heard, "So The results show a clear improvement.", false),
            "So the results show a clear improvement."
        );
        assert_eq!(tidy("", "Okay, So We go.", false), "Okay, so we go.");
    }

    #[test]
    fn capitals_that_belong_stay() {
        // A sentence's first word, names, "I", and a title the speech model wrote with capitals.
        for (heard, cleaned) in [
            ("The meeting. The end.", "The meeting. The end."),
            ("call jane at noon", "Call Jane at noon."),
            ("i think so", "I think so."),
            ("I read The Hobbit again.", "I read The Hobbit again."),
            ("He said: \"The end.\"", "He said: \"The end.\""),
            (
                "Please review PR 42 before Friday.",
                "Please review PR 42 before Friday.",
            ),
        ] {
            assert_eq!(tidy(heard, cleaned, false), cleaned);
        }
    }
}
