//! `GET /models` and `POST /chat/completions`, streamed when the server can.

use std::borrow::Cow;
use std::collections::HashSet;

use anyhow::{Context, Result, anyhow, ensure};
use serde_json::{Value, json};

use super::http::{self, Patience, RESPONSE_LIMIT, Response};
use super::sse::Events;
use super::{Endpoint, refusal};

/// How much of a refusal is read for what it says.
const REFUSAL_LIMIT: usize = 64 * 1024;
/// How much of what a refusal says is kept.
const SAID_CHARS: usize = 300;

/// Why an answer ended.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Finish {
    Whole,
    /// The model hit its length limit partway.
    CutOff,
}

pub(super) fn models(endpoint: &Endpoint, patience: Patience<'_>) -> Result<Vec<String>> {
    let mut response = http::open(endpoint, "GET", "/models", None, patience)?;
    if !(200..300).contains(&response.status) {
        return Err(refused(endpoint, &mut response, patience).error);
    }
    let body = response.rest(RESPONSE_LIMIT, patience)?;
    let list: Value = serde_json::from_slice(&body).map_err(|_| not_an_api(endpoint))?;
    let list = list.get("data").unwrap_or(&list);
    let mut seen = HashSet::new();
    Ok(list
        .as_array()
        .ok_or_else(|| not_an_api(endpoint))?
        .iter()
        .filter_map(|model| model["id"].as_str())
        .filter(|id| can_chat(id) && seen.insert(*id))
        .map(str::to_owned)
        .collect())
}

/// Whether a model's name leaves chatting possible. OpenAI lists its embedding, speech and
/// image models beside the others and says nothing more about them than the name.
fn can_chat(id: &str) -> bool {
    let id = id.to_ascii_lowercase();
    !id.is_empty()
        && !["embed", "whisper", "tts-", "dall-e", "moderation"]
            .iter()
            .any(|other| id.contains(other))
}

/// Asks `model` to go on from `messages`, adding its answer to `text` as it arrives: what came
/// before a failure stays there. `opened` is called once, when the server has taken the request
/// and begins to answer.
///
/// A server that refuses streaming is asked for a whole answer, and a model that refuses
/// images, or a system message, is asked again without them.
pub(super) fn chat(
    endpoint: &Endpoint,
    model: &str,
    messages: &[Value],
    patience: Patience<'_>,
    text: &mut String,
    opened: &mut dyn FnMut(),
) -> Result<Finish> {
    let mut messages = Cow::Borrowed(messages);
    let mut stream = true;
    loop {
        let body = serde_json::to_vec(&json!({
            "model": model,
            "messages": messages,
            "stream": stream,
        }))?;
        let mut response =
            http::open(endpoint, "POST", "/chat/completions", Some(&body), patience)?;
        if (200..300).contains(&response.status) {
            opened();
            return read_answer(endpoint, response, patience, text);
        }
        let refused = refused(endpoint, &mut response, patience);
        let about = |words: &[&str]| words.iter().any(|word| refused.said.contains(word));
        if stream && matches!(response.status, 400 | 422 | 501) && about(&["stream"]) {
            stream = false;
        } else if about(&["image", "vision", "multimodal", "modalit"])
            && let Some(plain) = without_images(&messages)
        {
            crate::env::log("agent: the model takes no images; asking without them");
            messages = Cow::Owned(plain);
        } else if about(&["system role", "role system", "system message"])
            && let Some(folded) = without_system(&messages)
        {
            messages = Cow::Owned(folded);
        } else {
            return Err(refused.error);
        }
    }
}

struct Refused {
    /// What the server said, in lower case.
    said: String,
    error: anyhow::Error,
}

fn refused(endpoint: &Endpoint, response: &mut Response, patience: Patience<'_>) -> Refused {
    let status = response.status;
    let server = endpoint.server();
    // A refusal that can't be read is still one.
    let body = response.rest(REFUSAL_LIMIT, patience).unwrap_or_default();
    let said = said(endpoint, &body).unwrap_or_default();
    let error = match (status, &endpoint.key) {
        (401 | 403, Some(_)) => refusal(status, format!("{server} refused the API key")),
        (401 | 403, None) => refusal(status, format!("{server} needs an API key")),
        _ if said.is_empty() => refusal(status, format!("{server} refused the request")),
        _ => refusal(status, format!("{server} said: {said}")),
    };
    Refused {
        // "upstream" (a gateway's own provider) says nothing about streaming.
        said: said.to_lowercase().replace("upstream", ""),
        error,
    }
}

/// The message in an error body: `{"error": {"message"}}` (OpenAI), `{"error": "…"}` (Ollama),
/// `{"message"}` or `{"detail"}` (vLLM), else its first line. Never the key, should a server
/// repeat it.
fn said(endpoint: &Endpoint, body: &[u8]) -> Option<String> {
    let text = String::from_utf8_lossy(body);
    let message = match serde_json::from_str::<Value>(&text) {
        Ok(value) => error_message(&value)?,
        // An HTML error page says nothing a person can use.
        Err(_) if text.trim_start().starts_with('<') => return None,
        Err(_) => text.into_owned(),
    };
    let message = match &endpoint.key {
        Some(key) => message.replace(key.expose(), "[key]"),
        None => message,
    };
    let line = message.trim().lines().next()?.trim();
    (!line.is_empty()).then(|| line.chars().take(SAID_CHARS).collect())
}

fn error_message(value: &Value) -> Option<String> {
    let error = value.get("error").unwrap_or(value);
    error
        .as_str()
        .or_else(|| {
            ["message", "detail"]
                .iter()
                .find_map(|name| error.get(name)?.as_str())
        })
        .map(str::to_owned)
}

fn not_an_api(endpoint: &Endpoint) -> anyhow::Error {
    anyhow!(
        "{} doesn't answer like an OpenAI-compatible API; check the URL's path",
        endpoint.server()
    )
}

/// Reads a streamed answer, or the whole one a server that ignores `stream` sends.
fn read_answer(
    endpoint: &Endpoint,
    mut response: Response,
    patience: Patience<'_>,
    text: &mut String,
) -> Result<Finish> {
    let mut first = Vec::new();
    while first.trim_ascii_start().is_empty() {
        match response.next(patience)? {
            Some(bytes) => first.extend_from_slice(&bytes),
            None => return Err(not_an_api(endpoint)),
        }
    }
    if first.trim_ascii_start().starts_with(b"{") {
        first.extend(response.rest(RESPONSE_LIMIT, patience)?);
        let answer: Value = serde_json::from_slice(&first).map_err(|_| not_an_api(endpoint))?;
        fail_on_error(endpoint, &answer)?;
        let choice = answer
            .pointer("/choices/0")
            .ok_or_else(|| not_an_api(endpoint))?;
        push_content(&choice["message"]["content"], text);
        return Ok(finish(&choice["finish_reason"]).unwrap_or(Finish::Whole));
    }
    let mut events = Events::default();
    let mut finished = None;
    let mut each = |data: &str| -> Result<()> {
        let event: Value = serde_json::from_str(data).context("Invalid event")?;
        fail_on_error(endpoint, &event)?;
        // The usage event has no choices.
        if let Some(choice) = event.pointer("/choices/0") {
            push_content(&choice["delta"]["content"], text);
            finished = finish(&choice["finish_reason"]).or(finished);
        }
        Ok(())
    };
    let mut next = Some(first);
    while let Some(bytes) = next {
        events.feed(&bytes, &mut each)?;
        if events.done() {
            break;
        }
        next = response.next(patience)?;
    }
    events.finish(&mut each)?;
    if let Some(finished) = finished {
        return Ok(finished);
    }
    if events.done() {
        return Ok(Finish::Whole);
    }
    // Neither a reason nor `[DONE]`: part of an answer must not pass for all of it.
    ensure!(!text.is_empty(), not_an_api(endpoint));
    Err(anyhow!(
        "{} stopped partway through its answer",
        endpoint.server()
    ))
}

/// An error a server reports inside a 200 answer, once it had begun.
fn fail_on_error(endpoint: &Endpoint, answer: &Value) -> Result<()> {
    if answer.get("error").is_none_or(Value::is_null) {
        return Ok(());
    }
    let said = said(endpoint, answer.to_string().as_bytes());
    let said = said.as_deref().unwrap_or("the answer failed");
    Err(anyhow!("{} said: {said}", endpoint.server()))
}

fn finish(reason: &Value) -> Option<Finish> {
    match reason.as_str()? {
        "" => None,
        "length" => Some(Finish::CutOff),
        _ => Some(Finish::Whole),
    }
}

/// `content` is text, or a list of parts of which some are.
fn push_content(content: &Value, text: &mut String) {
    match content {
        Value::String(part) => text.push_str(part),
        Value::Array(parts) => {
            for part in parts {
                text.push_str(part["text"].as_str().unwrap_or_default());
            }
        }
        _ => {}
    }
}

/// `messages` with each image replaced by a word that one was there, or `None` when none was.
fn without_images(messages: &[Value]) -> Option<Vec<Value>> {
    let mut found = false;
    let messages = messages
        .iter()
        .map(|message| {
            let Some(parts) = message["content"].as_array() else {
                return message.clone();
            };
            let text: Vec<&str> = parts
                .iter()
                .map(|part| {
                    part["text"].as_str().unwrap_or_else(|| {
                        found = true;
                        "[An image was attached that you can't see.]"
                    })
                })
                .collect();
            json!({ "role": message["role"], "content": text.join("\n\n") })
        })
        .collect();
    found.then_some(messages)
}

/// `messages` with a leading system message put before what the next one says, for the chat
/// templates that have none (Gemma's), or `None` when there isn't one.
fn without_system(messages: &[Value]) -> Option<Vec<Value>> {
    let (system, rest) = messages.split_first()?;
    let (next, rest) = rest.split_first()?;
    let system = (system["role"] == "system").then(|| system["content"].as_str())??;
    let content = match &next["content"] {
        Value::Array(parts) => {
            let mut parts = parts.clone();
            parts.insert(0, json!({ "type": "text", "text": system }));
            Value::Array(parts)
        }
        content => format!("{system}\n\n{}", content.as_str().unwrap_or_default()).into(),
    };
    let mut messages = vec![json!({ "role": next["role"], "content": content })];
    messages.extend_from_slice(rest);
    Some(messages)
}

/// An answer without the `<think>…</think>` some local servers leave ahead of it.
pub(super) fn without_thinking(text: &str) -> &str {
    let text = text.trim();
    match text.strip_prefix("<think>") {
        Some(rest) => rest
            .split_once("</think>")
            .map_or("", |(_, answer)| answer.trim()),
        None => text,
    }
}
