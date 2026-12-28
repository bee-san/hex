//! What a chat model that heard the audio may add to its transcription, read
//! from whole response bodies.

use super::response::parse_response;
use super::{INSTRUCTION, SYSTEM_PROMPT};
use crate::dictation::model_answer::{CLOSE, OPEN};

const FIRST: &str = "you know how hermes agent can see what's on your screen when you use it as a default assistant do you think if you point it at a widget or an app it knows that it can control that and change it or is that something we should try and program in";
const NOTE: &str = "wait, the rules say remove filler words like \"you know\" and keep the cleaned text lowercase, minimal punctuation. let me correct that output.";
const SECOND: &str = "how hermes agent can see what's on your screen when you use it as a default assistant, do you think if you point it at a widget or an app it knows that it can control that and change it? or is that something we should try and program in";

fn heard(content: &str, finish: &str) -> String {
    let body = serde_json::json!({
        "choices": [{ "message": { "content": content }, "finish_reason": finish }]
    });
    parse_response(body.to_string().as_bytes()).unwrap()
}

#[test]
fn both_prompts_ask_for_the_form_that_is_read() {
    let form = format!("between {OPEN} and {CLOSE}");
    assert!(INSTRUCTION.contains(&form));
    assert!(SYSTEM_PROMPT.contains(&form));
}

#[test]
fn a_first_try_and_a_note_are_not_typed() {
    for answer in [
        format!("{FIRST}\n\n{NOTE}\n\n{SECOND}"),
        format!("{OPEN}{FIRST}{CLOSE}\n\n{NOTE}\n\n{OPEN}{SECOND}{CLOSE}"),
        format!("{NOTE}\n\n{OPEN}{SECOND}{CLOSE}"),
        format!("{FIRST}\n\n{SECOND}"),
    ] {
        assert_eq!(heard(&answer, "stop"), SECOND);
    }
}

#[test]
fn a_preamble_a_fence_and_thinking_are_not_typed() {
    for answer in [
        "Here is the cleaned text:\n\nWhat time is it?",
        "```\nWhat time is it?\n```",
        "<think>\nA question.\n</think>\nWhat time is it?",
        "What time\n<think>\nA question.\n</think>\n is it?",
        "<paste>What time is it?</paste>\nThe time is 3 PM.",
    ] {
        let text = heard(answer, "stop").replace('\n', "");
        assert_eq!(text, "What time is it?", "{answer}");
    }
}

/// Nothing else has the speaker's words, so an answer that can't be told
/// apart from them is typed whole.
#[test]
fn a_doubtful_answer_is_typed_as_it_came() {
    let only_a_note_and_an_answer = format!("{NOTE}\n\n{SECOND}");
    for answer in [
        only_a_note_and_an_answer.as_str(),
        "Send it Tuesday. Wait, let me correct that: send it Wednesday.",
        "The rules say the output should be lowercase. Let me fix that output.",
        "Do not touch the server. Do not touch the server.",
        "Run `cargo test` and tell me \"done\".",
        "\"Ship it.\"",
        "",
    ] {
        assert_eq!(heard(answer, "stop"), answer);
    }
    assert_eq!(heard("<paste>We ship on Fri", "length"), "We ship on Fri");
    assert_eq!(heard("We ship on Fri", "length"), "We ship on Fri");
}
