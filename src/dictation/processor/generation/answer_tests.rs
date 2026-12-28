//! Whole dictations through a mode's rewrite and Rewrite by voice, with a
//! stand-in for the model.

use super::super::*;
use super::stand_in;
use crate::dictation::model_answer::{CLOSE, OPEN};

const SAID: &str = "you know how hermes agent can see what's on your screen when you use it as a default assistant do you think if you point it at a widget or an app it knows that it can control that and change it or is that something we should try and program in";
const NOTE: &str = "wait, the rules say remove filler words like \"you know\" and keep the cleaned text lowercase, minimal punctuation. let me correct that output.";
const SECOND: &str = "how hermes agent can see what's on your screen when you use it as a default assistant, do you think if you point it at a widget or an app it knows that it can control that and change it? or is that something we should try and program in";

const LIGHT: &str = "remove filler words like \"you know\" and keep the cleaned text lowercase, minimal punctuation.";

fn default_mode() -> String {
    PostProcessingSettings::default().prompt
}

/// One dictation in a mode with `instructions`, answered by `answer`.
fn dictated(
    instructions: &str,
    said: &str,
    answer: Result<&str, &str>,
    voice: Option<&str>,
) -> (Processed, Vec<String>) {
    let profiles = Profiles::new(Profile::new("Chat", instructions).ai_enabled(true));
    stand_in::with(answer, || {
        profiles.process_cancellable_inner(
            said,
            "en",
            &ContextSnapshot::default(),
            &AtomicBool::new(false),
            Source::Dictation,
            voice,
            true,
            DictationLabs::default(),
        )
    })
}

/// The model is asked once, its answer isn't used, and History says why.
fn as_heard(instructions: &str, said: &str, answer: &str) {
    let (processed, prompts) = dictated(instructions, said, Ok(answer), None);
    assert_eq!(processed.text, said, "{answer}");
    assert_eq!(prompts.len(), 1, "a refused answer is not asked for again");
    let reason = processed.observation.unwrap().fallback.expect("a reason");
    assert!(!reason.contains("hermes") && reason.len() < 80, "{reason}");
}

/// The model's `text` is pasted, in the form it was asked for and without.
fn pastes(instructions: &str, said: &str, text: &str) {
    for answer in [text.to_owned(), format!("{OPEN}\n{text}\n{CLOSE}")] {
        let (processed, prompts) = dictated(instructions, said, Ok(&answer), None);
        assert_eq!(processed.text, text, "{answer}");
        assert_eq!(prompts.len(), 1);
        assert_eq!(processed.observation.unwrap().fallback, None, "{answer}");
    }
}

#[test]
fn the_prompt_asks_for_the_form_and_for_fillers_that_mean_something() {
    let (_, prompts) = dictated(LIGHT, SAID, Ok(SAID), None);
    for part in [
        format!("between {OPEN} and {CLOSE}"),
        "you know how the agent can see the screen".into(),
        "I like it".into(),
        "it's, you know, broken".into(),
        "In this dictation \"you know how\" is part of the sentence".into(),
    ] {
        assert!(prompts[0].contains(&part), "{part}");
    }
}

#[test]
fn the_models_note_and_second_answer_are_not_typed() {
    for instructions in [LIGHT, &default_mode()] {
        for answer in [
            format!("{SAID}\n\n{NOTE}\n\n{SECOND}"),
            format!("{NOTE}\n\n{SECOND}"),
            format!("{OPEN}{SAID}{CLOSE}\n\n{NOTE}\n\n{OPEN}{SECOND}{CLOSE}"),
            format!("{OPEN}{NOTE}\n\n{SECOND}{CLOSE}"),
            format!("{SAID}\n\n{SECOND}"),
        ] {
            as_heard(instructions, SAID, &answer);
        }
    }
}

#[test]
fn a_dropped_you_know_that_means_something_is_put_back() {
    as_heard(LIGHT, SAID, SECOND);
    as_heard(&default_mode(), SAID, SECOND);
    as_heard(LIGHT, "do you know where it is", "where is it");
    pastes(LIGHT, "it's, you know, broken", "it's broken");
    pastes(LIGHT, "it was, like, huge", "it was huge");
    pastes(LIGHT, "um i like it", "i like it");
}

#[test]
fn wrapping_around_the_answer_is_not_typed() {
    let said = "what time is the meeting";
    for answer in [
        "Here is the cleaned text:\n\nWhat time is the meeting?",
        "\"What time is the meeting?\"",
        "```\nWhat time is the meeting?\n```",
        "<think>A question.</think>What time is the meeting?",
        "What time is <think>they mean today</think>the meeting?",
        "Sure!\n<paste>What time is the meeting?</paste>\nI added a question mark.",
    ] {
        for instructions in [LIGHT, &default_mode()] {
            let (processed, _) = dictated(instructions, said, Ok(answer), None);
            assert_eq!(processed.text, "What time is the meeting?", "{answer}");
            assert_eq!(processed.observation.unwrap().fallback, None);
        }
    }
}

#[test]
fn an_answered_question_an_empty_and_a_cut_off_answer_type_what_was_said() {
    let said = "what time is the meeting";
    as_heard(LIGHT, said, "The meeting is at 3 PM.");
    as_heard(
        LIGHT,
        said,
        "<paste>I don't know when the meeting is.</paste>",
    );
    for answer in [
        "",
        "<paste></paste>",
        "<paste>What time is",
        "<think>They ask about",
    ] {
        as_heard(&default_mode(), said, answer);
    }
    let (processed, _) = dictated(LIGHT, said, Err("timeout"), None);
    assert_eq!(processed.text, said);
    assert_eq!(
        processed.observation.unwrap().fallback.as_deref(),
        Some("timeout")
    );
}

#[test]
fn dictations_that_look_like_the_fault_are_typed() {
    for (said, text) in [
        (
            "send it tuesday wait let me correct that send it wednesday",
            "send it tuesday. wait, let me correct that. send it wednesday",
        ),
        (
            "the rules say the output is lowercase let me fix that output",
            "the rules say the output is lowercase. let me fix that output.",
        ),
        (
            "do not touch the server i repeat do not touch the server",
            "do not touch the server. i repeat, do not touch the server.",
        ),
        (
            "run `cargo test` and say \"done\" twice",
            "run `cargo test` and say \"done\" twice.",
        ),
    ] {
        pastes(LIGHT, said, text);
        pastes(&default_mode(), said, text);
    }
}

#[test]
fn modes_that_change_the_words_still_work() {
    pastes(
        "Translate into English.",
        "kannst du mir bis freitag den bericht schicken",
        "Can you send me the report by Friday?",
    );
    pastes(
        "Write a formal email.",
        "tell bob i can't come",
        "Dear Bob,\n\nI regret that I am unable to attend.\n\nKind regards",
    );
    for instructions in [LIGHT, &default_mode()] {
        pastes(
            instructions,
            "we need point one milk point two eggs point three bread",
            "we need:\n1. milk\n2. eggs\n3. bread",
        );
    }
    pastes(
        &default_mode(),
        "so basically um the launch it's gonna slip like a week",
        "The launch is going to slip by about a week.",
    );
}

#[test]
fn rewrite_by_voice_takes_new_text_and_refuses_a_second_answer() {
    let said = "We ship Friday. rewrite this as a poem";
    let poem = "Friday we ship,\nFriday we ship,\nno rule and no output to stop the trip.";
    let voice = Some("rewrite this");
    for answer in [poem.to_owned(), format!("{OPEN}{poem}{CLOSE}")] {
        let (processed, prompts) = dictated(LIGHT, said, Ok(&answer), voice);
        assert_eq!(processed.text, poem);
        assert_eq!(prompts.len(), 1);
    }
    let twice = format!("{OPEN}{poem}{CLOSE}\nWait.\n{OPEN}We ship.{CLOSE}");
    let (processed, _) = dictated(LIGHT, said, Ok(&twice), voice);
    assert_eq!(processed.text, "We ship Friday.");
    assert!(processed.observation.unwrap().fallback.is_some());
}

/// Meeting notes ask through the same generation and keep their own form.
#[test]
fn meeting_notes_are_not_checked() {
    let model = Model {
        provider: "a".into(),
        id: "b".into(),
        variant: None,
    };
    let answer = format!("{NOTE}\n\n{SECOND}");
    let (generated, _) = stand_in::with(Ok(&answer), || {
        generate_text_with(
            "Summarize.",
            &model,
            Duration::from_secs(1),
            &AtomicBool::new(false),
        )
    });
    assert_eq!(generated.unwrap().text, answer);
}
