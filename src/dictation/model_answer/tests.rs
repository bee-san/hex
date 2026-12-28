use super::*;

const SAID: &str = "you know how hermes agent can see what's on your screen when you use it as a default assistant do you think if you point it at a widget or an app it knows that it can control that and change it or is that something we should try and program in";
const NOTED: &str = "wait, the rules say remove filler words like \"you know\" and keep the cleaned text lowercase, minimal punctuation. let me correct that output.";
const SECOND: &str = "how hermes agent can see what's on your screen when you use it as a default assistant, do you think if you point it at a widget or an app it knows that it can control that and change it? or is that something we should try and program in";

const DEFAULT: &str = "Rewrite the transcript into clear, natural text while preserving the speaker's intended meaning.";
const LIGHT_MODE: &str = "Remove filler words like \"you know\" and keep the cleaned text lowercase, minimal punctuation.";
const TRANSLATE: &str = "Translate the dictation into English.";

fn rewrite(answer: &str, said: &str, instructions: &str) -> Result<String, &'static str> {
    accept(answer, said, Job::Mode(instructions))
}

fn pasted(text: &str) -> String {
    format!("{OPEN}\n{text}\n{CLOSE}")
}

/// Every mode takes `answer` for `said` as it is, in the form and out of it.
fn survives(said: &str, answer: &str, instructions: &str) {
    for form in [answer.to_owned(), pasted(answer)] {
        assert_eq!(rewrite(&form, said, instructions).as_deref(), Ok(answer));
    }
}

#[test]
fn one_block_is_taken_and_what_is_around_it_is_not() {
    let text = "You know how it works.";
    let said = "you know how it works";
    for answer in [
        pasted(text),
        format!("Here you go!\n{}\nI kept it short.", pasted(text)),
        format!("{NOTED}\n\n{}", pasted(text)),
        format!("```\n{}\n```", pasted(text)),
        format!("<PASTE>{text}</Paste>"),
    ] {
        assert_eq!(
            rewrite(&answer, said, DEFAULT).as_deref(),
            Ok(text),
            "{answer}"
        );
        assert_eq!(transcription(&answer), text, "{answer}");
    }
    assert_eq!(rewrite(text, said, DEFAULT).as_deref(), Ok(text));
}

#[test]
fn a_rewrite_with_more_or_less_than_one_block_is_refused() {
    let said = "ship it on friday";
    let one = pasted("Ship it on Friday.");
    for (answer, reason) in [
        (format!("{one}\n{one}"), SEVERAL),
        (format!("{one}\nwait\n{}", pasted("Ship it.")), SEVERAL),
        (format!("{OPEN}Ship it on"), CUT_OFF),
        (format!("{one}{OPEN}Ship"), CUT_OFF),
        (format!("Ship it.{CLOSE}"), CUT_OFF),
        (format!("{OPEN}{one}"), CUT_OFF),
        (pasted(" "), EMPTY),
    ] {
        assert_eq!(rewrite(&answer, said, DEFAULT), Err(reason), "{answer}");
    }
}

#[test]
fn a_dictation_may_name_the_markers_and_the_thinking_tags() {
    let said = "put it between <paste> and </paste> after the <think> tag";
    let text = "Put it between <paste> and </paste>, after the <think> tag.";
    survives(said, text, DEFAULT);
    let text = "Wrap it in <think></think> and send it.";
    survives("wrap it in think tags and send it", text, DEFAULT);
    assert_eq!(transcription(text), text);
}

#[test]
fn thinking_goes_wherever_it_is() {
    let said = "we ship on friday and then rest";
    let text = "We ship on Friday\n and then rest.";
    for answer in [
        format!("<think>They said Friday.</think>{text}"),
        "We ship on Friday\n<thinking>\nIs that right? {paste}\n</thinking> and then rest.".into(),
        format!("They said Friday, I think.\n</think>\n{text}"),
        format!(
            "<think>\nA draft: {}\n</think>\n{}",
            pasted("Ship."),
            pasted(text)
        ),
    ] {
        assert_eq!(
            rewrite(&answer, said, DEFAULT).as_deref(),
            Ok(text),
            "{answer}"
        );
        assert_eq!(transcription(&answer), text, "{answer}");
    }
    let inline = "We ship on <think>which day was it</think>Friday.";
    assert_eq!(
        rewrite(inline, said, DEFAULT).as_deref(),
        Ok("We ship on Friday.")
    );
    assert_eq!(rewrite("<think>They said", said, DEFAULT), Err(CUT_OFF));
    assert_eq!(rewrite("<think>Hm.</think>", said, DEFAULT), Err(EMPTY));
}

#[test]
fn her_report_is_refused_in_both_readings() {
    for instructions in [DEFAULT, LIGHT_MODE, TRANSLATE] {
        for answer in [
            format!("{SAID}\n\n{NOTED}\n\n{SECOND}"),
            format!("{NOTED}\n\n{SECOND}"),
            format!("{SECOND}\n\n{NOTED}"),
        ] {
            assert_eq!(rewrite(&answer, SAID, instructions), Err(NOTE));
            assert_eq!(rewrite(&pasted(&answer), SAID, instructions), Err(NOTE));
        }
        assert_eq!(
            rewrite(&format!("{SAID}\n\n{SECOND}"), SAID, instructions),
            Err(TWICE)
        );
    }
}

/// The note is found in a long dictation too, whose words cover most of any
/// sentence's.
#[test]
fn a_note_in_a_long_dictation_is_refused() {
    let said = format!("{SAID} the text you say to remove and keep like words. ").repeat(12);
    assert_eq!(
        rewrite(&format!("{NOTED}\n\n{said}"), &said, DEFAULT),
        Err(NOTE)
    );
}

#[test]
fn notes_about_the_work_are_refused() {
    let said = "um send the report to sarah before the meeting on monday";
    let text = "Send the report to Sarah before the meeting on Monday.";
    for note in [
        "I removed the filler words.",
        "Note: I kept the original text as it was.",
        "Here is the corrected version without filler words.",
        "According to the instructions, only the text is returned.",
        "The user wants lowercase.",
        "Hmm, the output should not have a full stop.",
    ] {
        for answer in [format!("{text}\n\n{note}"), format!("{note} {text}")] {
            assert_eq!(rewrite(&answer, said, DEFAULT), Err(NOTE), "{answer}");
        }
    }
}

#[test]
fn a_preamble_goes_unless_it_was_dictated() {
    let said = "ship it on friday";
    for preamble in [
        "Here is the cleaned text:\n\n",
        "Here's the cleaned text:\n",
        "Sure! Here is the corrected transcript:\n",
        "**Cleaned text:**\n",
    ] {
        let answer = format!("{preamble}Ship it on Friday.");
        assert_eq!(
            rewrite(&answer, said, DEFAULT).as_deref(),
            Ok("Ship it on Friday."),
            "{answer}"
        );
        assert_eq!(transcription(&answer), "Ship it on Friday.", "{answer}");
    }
    assert_eq!(
        rewrite("Here is the cleaned text: Ship it.", said, DEFAULT).as_deref(),
        Ok("Ship it.")
    );
    survives(
        "here is the transcript colon we ship on friday",
        "Here is the transcript: we ship on Friday.",
        DEFAULT,
    );
    let inline = "Here is the transcript: we ship on Friday.";
    assert_eq!(transcription(inline), inline);
    survives(
        "groceries colon milk and eggs",
        "Groceries:\nmilk and eggs",
        DEFAULT,
    );
}

#[test]
fn quotes_and_fences_around_the_whole_answer_go_unless_asked_for() {
    let said = "ship it on friday";
    for answer in [
        "\"Ship it on Friday.\"",
        "\u{201c}Ship it on Friday.\u{201d}",
        "```\nShip it on Friday.\n```",
        "```text\nShip it on Friday.\n```",
    ] {
        for form in [answer.to_owned(), pasted(answer)] {
            assert_eq!(
                rewrite(&form, said, DEFAULT).as_deref(),
                Ok("Ship it on Friday."),
                "{form}"
            );
        }
    }
    survives("quote ship it unquote", "\"Ship it.\"", DEFAULT);
    survives("\"ship it\"", "\"Ship it.\"", DEFAULT);
    survives("say yes and no", "\"Yes\" and \"no\"", DEFAULT);
    survives("ship it", "\"Ship it.\"", "Put the text in quotes.");
    let code = "```rust\nfn main() {}\n```";
    survives("f n main", code, "Write Rust in a code block.");
    survives("run cargo test", "Run `cargo test`.", DEFAULT);
    // Without the dictation, quotes may be the speaker's.
    assert_eq!(transcription("\"Ship it.\""), "\"Ship it.\"");
    assert_eq!(transcription("```\nShip it.\n```"), "Ship it.");
}

#[test]
fn the_same_text_twice_is_refused_unless_it_was_said_twice() {
    assert_eq!(
        rewrite("Ship it.\n\nShip it.", "ship it", DEFAULT),
        Err(TWICE)
    );
    let once = "The build is green, so we can ship it on Friday.";
    assert_eq!(
        rewrite(
            &format!("{once}\n{once}"),
            "the build is green so we can ship it on friday",
            DEFAULT
        ),
        Err(TWICE)
    );
    let said = "do not touch the server. i repeat, do not touch the server";
    survives(
        said,
        "Do not touch the server. I repeat, do not touch the server.",
        DEFAULT,
    );
    survives("bye bye", "Bye bye.", DEFAULT);
    survives(
        "fass den server nicht an. fass den server nicht an",
        "Do not touch the server. Do not touch the server.",
        TRANSLATE,
    );
}

/// Real dictations about these very things.
#[test]
fn a_dictation_about_rules_and_output_survives() {
    let cases = [
        (
            "send it tuesday wait let me correct that send it wednesday",
            "Send it Tuesday. Wait, let me correct that: send it Wednesday.",
        ),
        (
            "the rules say the output should be lowercase but the transcript has capitals let me fix that",
            "The rules say the output should be lowercase, but the transcript has capitals. Let me fix that.",
        ),
        (
            "wait the instructions say to remove filler words so let me rewrite the prompt",
            "Wait, the instructions say to remove filler words, so let me rewrite the prompt.",
        ),
        (
            "wait for the instructions before you start",
            "Wait for the instructions before you start.",
        ),
    ];
    for (said, text) in cases {
        for instructions in [DEFAULT, LIGHT_MODE] {
            survives(said, text, instructions);
        }
        assert_eq!(transcription(text), text);
        assert_eq!(transcription(&pasted(text)), text);
    }
}

#[test]
fn a_mode_may_translate_shorten_list_or_write_formally() {
    survives(
        "lass mich die ausgabe korrigieren die regeln verlangen kleinbuchstaben",
        "Let me correct the output. The rules require lowercase.",
        TRANSLATE,
    );
    survives(
        "kannst du mir bis freitag den bericht schicken",
        "Can you send me the report by Friday?",
        TRANSLATE,
    );
    survives(
        "我们明天早上九点开会",
        "We have a meeting at 9 tomorrow morning.",
        TRANSLATE,
    );
    survives(
        "so i was thinking maybe we could possibly push the launch by a week because the build is broken",
        "Push launch one week: build broken.",
        "Shorten to one line.",
    );
    survives(
        "tell bob i can't come",
        "Dear Bob,\n\nI regret to inform you that I am unable to attend.\n\nKind regards",
        "Write a formal email.",
    );
    let list = "Shopping:\n1. Milk\n2. Twelve eggs\n3. Bread";
    for instructions in [DEFAULT, LIGHT_MODE] {
        survives(
            "shopping number one milk number two twelve eggs number three bread",
            list,
            instructions,
        );
    }
    survives(
        "shopping number 1 milk number 2 bread and butter",
        "Shopping:\n1. Milk\n2. Bread and butter",
        LIGHT_MODE,
    );
    survives("call me at five thirty", "Call me at 5:30.", LIGHT_MODE);
    survives(
        "um it was like huge you know and it broke",
        "It was huge and it broke.",
        DEFAULT,
    );
}

#[test]
fn only_known_light_instructions_get_the_word_check() {
    for instructions in [
        LIGHT_MODE,
        "Fix punctuation and typos. Do not change my words.",
        "Clean up the transcript and remove \"um\", \"uh\", and \"basically\".",
    ] {
        assert!(is_light(instructions), "{instructions}");
    }
    for instructions in [
        "",
        DEFAULT,
        TRANSLATE,
        "Remove fillers and keep it short.",
        "Clean this up and make it sound like a pirate.",
        "Do not translate. Fix punctuation.",
        "Keep the text.",
    ] {
        assert!(!is_light(instructions), "{instructions}");
    }
}

#[test]
fn a_light_cleanup_keeps_the_speakers_words() {
    let refused = [
        ("what time is the meeting", "The meeting is at 3 PM."),
        (
            "can you explain how the cache works",
            "Sure, the cache stores recent results so they load faster.",
        ),
        ("call me at 555 0100", "call me at 555 0101"),
        (SAID, SECOND),
        ("do you know where it is", "where is it"),
    ];
    for (said, answer) in refused {
        assert!(rewrite(answer, said, LIGHT_MODE).is_err(), "{answer}");
        assert!(
            rewrite(&pasted(answer), said, LIGHT_MODE).is_err(),
            "{answer}"
        );
    }
    // A sentence left whole but for its "you know" is broken in any mode.
    for instructions in [LIGHT_MODE, DEFAULT] {
        assert_eq!(rewrite(SECOND, SAID, instructions), Err(MEANING));
    }
    for (said, text) in [
        ("it's, you know, broken", "it's broken"),
        ("it was, like, huge", "it was huge"),
        ("you know what let's go home now", "let's go home now"),
        ("do you know where it is", "do you know where it is"),
        ("um i like it", "i like it"),
        ("what time is the meeting", "what time is the meeting?"),
    ] {
        survives(said, text, LIGHT_MODE);
    }
}

#[test]
fn the_model_is_told_which_you_know_to_keep() {
    for (said, kept) in [
        (SAID, "\"you know how\""),
        ("so do you know where, exactly, it is", "\"you know where\""),
    ] {
        let told = instructions(LIGHT_MODE, said);
        assert!(
            told.starts_with(LIGHT_MODE) && told.contains(kept),
            "{told}"
        );
    }
    for said in [
        "it's, you know, how it is",
        "you know what",
        "it works you know",
    ] {
        assert_eq!(instructions(LIGHT_MODE, said), LIGHT_MODE, "{said}");
    }
}

#[test]
fn a_voice_request_may_write_new_text() {
    let request = |answer: &str, said: &str| accept(answer, said, Job::Voice(LIGHT_MODE));
    for (said, text) in [
        (
            "rewrite this write an apology to the team",
            "Hi team,\n\nI should have sent the instructions earlier. Here is the transcript.\n\nLet me know if you need the output.",
        ),
        (
            "rewrite this write I will be on time three times",
            "I will be on time.\nI will be on time.\nI will be on time.",
        ),
        ("rewrite this what is two plus two", "4"),
    ] {
        assert_eq!(request(text, said).as_deref(), Ok(text));
        assert_eq!(request(&pasted(text), said).as_deref(), Ok(text));
    }
    let said = "we ship friday rewrite this make it formal";
    assert_eq!(
        request(
            "We ship on Friday.\n\nWait, the output should be formal. Let me rewrite the output.\n\nWe shall release on Friday.",
            said
        ),
        Err(NOTE)
    );
    assert_eq!(
        request(&format!("{}{}", pasted("One."), pasted("Two.")), said),
        Err(SEVERAL)
    );
}

#[test]
fn a_refusal_replaces_the_text_with_a_reason_and_nothing_else() {
    let observation = ProcessingObservation {
        profile: "Chat".into(),
        latency_ms: 12,
        model: Some("a/b".into()),
        fallback: None,
    };
    let answer = Some(format!("{NOTED}\n\n{SECOND}"));
    let (text, refused) = mode((answer, observation.clone()), SAID, DEFAULT);
    assert_eq!(text, None);
    assert_eq!(refused.fallback.as_deref(), Some(NOTE));
    assert_eq!(
        (refused.latency_ms, refused.model),
        (12, Some("a/b".into()))
    );
    // A failed call keeps its own reason.
    let failed = ProcessingObservation {
        fallback: Some("timeout".into()),
        ..observation
    };
    assert_eq!(mode((None, failed.clone()), SAID, DEFAULT), (None, failed));
}

#[test]
fn a_transcription_loses_only_what_surely_is_not_the_speakers() {
    for (answer, text) in [
        // Two versions around a note, and in two blocks.
        (format!("{SAID}\n\n{NOTED}\n\n{SECOND}"), SECOND),
        (format!("{SAID}\n{NOTED}\n{SECOND}"), SECOND),
        (
            format!("{}\n{NOTED}\n{}", pasted(SAID), pasted(SECOND)),
            SECOND,
        ),
        (pasted(&format!("{SAID}\n\n{NOTED}\n\n{SECOND}")), SECOND),
        (format!("{SAID}\n\n{SECOND}"), SECOND),
        (format!("{NOTED}\n\n{}", pasted(SECOND)), SECOND),
        // A cut-off answer and an empty one.
        (format!("{OPEN}Ship it on"), "Ship it on"),
        ("  ".into(), ""),
        (pasted(""), ""),
        ("<think>Silence.</think>".into(), ""),
    ] {
        assert_eq!(transcription(&answer), text, "{answer}");
    }
    // In doubt the whole answer is typed.
    for answer in [
        format!("{NOTED}\n\n{SECOND}"),
        format!("First we talk about the garden.\n\n{NOTED}\n\nThen about something else."),
        "Do not touch the server. Do not touch the server.".into(),
        "Do not touch it.\n\nDo not touch it.".into(),
        "Use `cargo test` and say \"done\".".into(),
        "<think>The speaker said".into(),
    ] {
        assert_eq!(transcription(&answer), answer);
    }
    assert_eq!(
        transcription(&format!(
            "{}\n{}",
            pasted("First part."),
            pasted("Second one here.")
        )),
        "First part.\n\n\nSecond one here."
    );
}

/// How long the check takes: `cargo test --release model_answer -- --ignored --nocapture`.
#[test]
#[ignore = "a measurement"]
fn the_check_is_quick() {
    let long: String = (0..1000)
        .map(|n| format!("word{} ", n * 7919 % 613))
        .collect();
    for (name, said) in [("short", SAID.to_owned()), ("1,000 words", long)] {
        for instructions in [DEFAULT, LIGHT_MODE] {
            let answer = pasted(&said);
            let started = std::time::Instant::now();
            for _ in 0..200 {
                assert!(std::hint::black_box(rewrite(&answer, &said, instructions)).is_ok());
            }
            println!(
                "{name}, light {}: {:?}",
                is_light(instructions),
                started.elapsed() / 200
            );
        }
        let answer = pasted(&said);
        let started = std::time::Instant::now();
        for _ in 0..200 {
            std::hint::black_box(transcription(&answer));
        }
        println!("{name}, transcription: {:?}", started.elapsed() / 200);
    }
}
