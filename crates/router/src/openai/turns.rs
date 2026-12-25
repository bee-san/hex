//! Prompts, and the answers to them. A prompt waits in its conversation's inbox until no
//! answer is under way there, then a thread of the host's sends the conversation to the
//! endpoint and adds what comes back.
//!
//! OpenCode takes a steering prompt into the turn under way, between the steps of its tools.
//! A chat completion has no steps, so a prompt of either kind waits for the answer to end:
//! steering ones then go together, and queued ones each get an answer of their own.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Condvar, Mutex, MutexGuard, OnceLock, PoisonError};
use std::time::{Duration, Instant};

use anyhow::{Context, Result, ensure};
use serde_json::{Value, json};

use super::client::{self, Finish};
use super::store::{Conversation, KEEP_IMAGES, Message, Role, Store};
use super::{Cancelled, Endpoint, Patience, refusal};
use crate::config::DeliveryMode;
use crate::env::log;
use crate::util::now_epoch_ms;

/// How long one answer may take in all.
const ANSWER: Duration = Duration::from_secs(10 * 60);
/// How long a send waits for the endpoint to begin answering. One that refuses or can't be
/// reached within it fails the send, so it is retried or shown like any other; a slower one
/// (a local server still loading its model) goes on by itself.
const ADMIT: Duration = Duration::from_secs(8);
/// How long an interrupt waits for the answer it stops to wind down.
const WIND_DOWN: Duration = Duration::from_millis(1500);
/// The newest messages, and characters of them, sent with each request.
const CONTEXT_MESSAGES: usize = 40;
const CONTEXT_CHARS: usize = 120_000;

const SYSTEM: &str = "You are answering in Hex, an app for dictating and for annotating the \
screen by voice. A message is something its user typed or said, or a capture of their screen: \
what they said while they drew on it, its numbered marks, and usually one contact sheet image \
of the marked frames. You can't open files, follow the paths a capture names, or run anything, \
so work from the words and images you are given, and say what is missing when they aren't \
enough.";

/// An answer under way.
#[derive(Default)]
struct Turn {
    cancelled: AtomicBool,
    /// Leave the inbox alone once this answer stops.
    hold: AtomicBool,
    ended: Mutex<bool>,
    end: Condvar,
}

type Running = HashMap<PathBuf, Arc<Turn>>;

/// The answers under way by conversation folder. Held while a conversation is changed, so a
/// prompt either joins the inbox a running answer will empty or starts its own.
fn running() -> MutexGuard<'static, Running> {
    static RUNNING: OnceLock<Mutex<Running>> = OnceLock::new();
    RUNNING
        .get_or_init(Mutex::default)
        .lock()
        .unwrap_or_else(PoisonError::into_inner)
}

/// The conversations of `store` with an answer under way.
pub(super) fn active(store: &Store) -> Vec<String> {
    running()
        .keys()
        .filter_map(|folder| {
            let id = folder.file_name()?.to_str()?;
            (store.folder(id) == *folder).then(|| id.to_owned())
        })
        .collect()
}

/// Whether a send's caller still waits to hear how its request began.
#[derive(Default)]
struct Admission {
    state: Mutex<Admit>,
    changed: Condvar,
}

#[derive(Default)]
enum Admit {
    #[default]
    Waiting,
    /// The endpoint began to answer, or the caller stopped waiting.
    Over,
    Failed(anyhow::Error),
}

impl Admission {
    fn state(&self) -> MutexGuard<'_, Admit> {
        self.state.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn wait(&self, most: Duration) -> Result<()> {
        let (mut state, _) = self
            .changed
            .wait_timeout_while(self.state(), most, |state| matches!(state, Admit::Waiting))
            .unwrap_or_else(PoisonError::into_inner);
        match std::mem::replace(&mut *state, Admit::Over) {
            Admit::Failed(error) => Err(error),
            Admit::Waiting | Admit::Over => Ok(()),
        }
    }

    fn open(&self) {
        let mut state = self.state();
        if matches!(*state, Admit::Waiting) {
            *state = Admit::Over;
            self.changed.notify_all();
        }
    }

    /// Fails the send if its caller still waits, once `withdraw` has taken the prompt back;
    /// otherwise gives `error` back to be kept with the conversation.
    fn fail(&self, error: anyhow::Error, withdraw: impl FnOnce()) -> Option<anyhow::Error> {
        let mut state = self.state();
        if !matches!(*state, Admit::Waiting) {
            return Some(error);
        }
        withdraw();
        *state = Admit::Failed(error);
        self.changed.notify_all();
        None
    }
}

/// `POST /api/session/{id}/prompt`: the prompt's ID, once the endpoint begins to answer it, or
/// at once when it has to wait for an answer under way.
pub(super) fn prompt(store: &Store, id: &str, body: &Value, timeout: Duration) -> Result<String> {
    let endpoint = Endpoint::current().map_err(|error| refusal(400, format!("{error:#}")))?;
    let text = body["text"].as_str().context("A prompt needs text")?;
    let mut message = Message::new(Role::User, text);
    message.delivery = Some(match body["delivery"].as_str() {
        Some("queue") => DeliveryMode::Queue,
        _ => DeliveryMode::Steer,
    });
    let sent = message.id.clone();
    let admission = Arc::new(Admission::default());
    {
        let mut running = running();
        let mut conversation = store.get(id)?;
        for file in body["files"].as_array().into_iter().flatten() {
            attach(store, id, &mut message, file)?;
        }
        let now = now_epoch_ms();
        if conversation.created == 0 {
            conversation.created = now;
        }
        conversation.updated = now;
        // As in OpenCode, a prompt settles a revert staged before it.
        apply_revert(&mut conversation);
        conversation.inbox.push(message);
        store.save(&conversation)?;
        let folder = store.folder(id);
        if let Some(turn) = running.get(&folder) {
            // An interrupt may have asked it to leave the inbox alone; a prompt ends that.
            turn.hold.store(false, Ordering::Release);
            return Ok(sent);
        }
        let turn = Arc::new(Turn::default());
        running.insert(folder.clone(), turn.clone());
        let work = Work {
            store: store.clone(),
            id: id.to_owned(),
            endpoint,
            turn,
        };
        let first = (sent.clone(), admission.clone());
        if let Err(error) =
            crate::env::spawn_named(Some("agent-answer"), move || work.run(Some(first)))
        {
            running.remove(&folder);
            conversation.inbox.retain(|waiting| waiting.id != sent);
            store.save(&conversation)?;
            return Err(error).context("Could not start an answer");
        }
    }
    admission.wait(ADMIT.min(timeout.mul_f32(0.75)))?;
    Ok(sent)
}

/// Saves what a prompt attaches: an image from its `data:` URL. Anything else (a `file://` too
/// big to send) becomes a line that says so, since the endpoint can't open it.
fn attach(store: &Store, id: &str, message: &mut Message, file: &Value) -> Result<()> {
    let image = file["uri"]
        .as_str()
        .and_then(|uri| uri.strip_prefix("data:")?.split_once(";base64,"))
        .filter(|(mime, _)| mime.starts_with("image/"))
        .and_then(|(mime, data)| Some((mime, decode_base64(data)?)));
    match image {
        Some((mime, bytes)) => store.add_image(id, message, mime, &bytes),
        None => {
            let name = file["name"].as_str().unwrap_or("a file");
            message
                .text
                .push_str(&format!("\n[{name} was too large to attach.]"));
            Ok(())
        }
    }
}

/// `DELETE /api/session/{id}/inbox/{message}`. A message already taken is left alone, as
/// OpenCode does.
pub(super) fn withdraw(store: &Store, id: &str, message: &str) -> Result<()> {
    change(store, id, |conversation| {
        conversation.inbox.retain(|waiting| waiting.id != message);
        Ok(())
    })
}

/// `POST /api/session/{id}/interrupt`: stops the answer under way, keeping what came of it.
pub(super) fn interrupt(store: &Store, id: &str, resume: bool) -> Result<()> {
    store.get(id)?;
    let turn = {
        let running = running();
        let Some(turn) = running.get(&store.folder(id)) else {
            return Ok(());
        };
        turn.hold.store(!resume, Ordering::Release);
        turn.cancelled.store(true, Ordering::Release);
        turn.clone()
    };
    if !resume {
        let ended = turn.ended.lock().unwrap_or_else(PoisonError::into_inner);
        let _ = turn
            .end
            .wait_timeout_while(ended, WIND_DOWN, |ended| !*ended);
    }
    Ok(())
}

/// `POST …/revert/stage`: marks `message` and all after it for removal. Busy (409) while an
/// answer is under way.
pub(super) fn stage_revert(store: &Store, id: &str, message: &str) -> Result<()> {
    change(store, id, |conversation| {
        ensure!(
            !message.is_empty() && conversation.messages.iter().any(|m| m.id == message),
            refusal(404, "Message not found")
        );
        conversation.revert = Some(message.to_owned());
        Ok(())
    })
}

/// `POST …/revert/commit`. No file changes with it: the endpoint never touched one.
pub(super) fn commit_revert(store: &Store, id: &str) -> Result<()> {
    change(store, id, |conversation| {
        if apply_revert(conversation) {
            conversation.inbox.clear();
        }
        Ok(())
    })
}

/// `DELETE …/revert`.
pub(super) fn clear_revert(store: &Store, id: &str) -> Result<()> {
    change(store, id, |conversation| {
        conversation.revert = None;
        Ok(())
    })
}

/// Changes a saved conversation. A revert's steps are refused while an answer is under way;
/// the inbox may change at any time.
fn change(
    store: &Store,
    id: &str,
    change: impl FnOnce(&mut Conversation) -> Result<()>,
) -> Result<()> {
    let running = running();
    let mut conversation = store.get(id)?;
    let before = conversation.clone();
    change(&mut conversation)?;
    if conversation == before {
        return Ok(());
    }
    let reverts = conversation.revert != before.revert || conversation.messages != before.messages;
    ensure!(
        !(reverts && running.contains_key(&store.folder(id))),
        refusal(409, "The conversation is busy")
    );
    store.save(&conversation)?;
    store.drop_old_images(&conversation);
    Ok(())
}

/// Removes what a staged revert marks; whether there was one.
fn apply_revert(conversation: &mut Conversation) -> bool {
    let Some(message) = conversation.revert.take() else {
        return false;
    };
    if let Some(at) = conversation.messages.iter().position(|m| m.id == message) {
        conversation.messages.truncate(at);
    }
    true
}

/// The thread that empties one conversation's inbox.
struct Work {
    store: Store,
    id: String,
    endpoint: Endpoint,
    turn: Arc<Turn>,
}

impl Work {
    /// Answers what waits until nothing does. `first` is the prompt whose sender waits to hear
    /// how it began.
    fn run(self, mut first: Option<(String, Arc<Admission>)>) {
        // However this ends, a panic included, the conversation is no longer busy.
        let ended = Ended(&self);
        loop {
            match self.next() {
                Ok(Some(conversation)) => {
                    let going_on = self.answer(&conversation, first.take());
                    self.turn.cancelled.store(false, Ordering::Release);
                    if !going_on {
                        break;
                    }
                }
                Ok(None) => {
                    if let Some((_, admission)) = first.take() {
                        admission.open();
                    }
                    break;
                }
                Err(error) => {
                    log(format!("agent: {}: {error:#}", self.id));
                    if let Some((_, admission)) = first.take() {
                        admission.fail(error, || ());
                    }
                    break;
                }
            }
        }
        drop(ended);
    }

    /// Moves what goes next from the inbox to the messages, or `None` (and the turn is over,
    /// in the same step) when nothing does.
    fn next(&self) -> Result<Option<Conversation>> {
        let mut running = running();
        let folder = self.store.folder(&self.id);
        // Removed meanwhile: nothing to answer, and nothing to save it back for.
        if !self.store.saved(&self.id) {
            running.remove(&folder);
            return Ok(None);
        }
        let mut conversation = self.store.get(&self.id)?;
        if conversation.inbox.is_empty() || self.turn.hold.load(Ordering::Acquire) {
            running.remove(&folder);
            return Ok(None);
        }
        let steering = conversation
            .inbox
            .iter()
            .take_while(|message| message.delivery != Some(DeliveryMode::Queue))
            .count();
        let taken = conversation.inbox.drain(..steering.max(1));
        conversation.messages.extend(taken);
        self.store.save(&conversation)?;
        self.store.drop_old_images(&conversation);
        Ok(Some(conversation))
    }

    /// Asks for one answer and adds it. `false` ends the thread: nothing waits, or it can't be
    /// saved.
    fn answer(&self, asked: &Conversation, first: Option<(String, Arc<Admission>)>) -> bool {
        let started = Instant::now();
        let mut text = String::new();
        let mut model = None;
        let result = self.ask(asked, &mut text, &mut model, || {
            if let Some((_, admission)) = &first {
                admission.open();
            }
        });
        let stopped = result.as_ref().is_err_and(|error| error.is::<Cancelled>());
        let error = match result {
            Ok(Finish::Whole) if text.trim().is_empty() => {
                Some("the model answered with nothing".to_owned())
            }
            Ok(Finish::Whole) => None,
            Ok(Finish::CutOff) => Some("the answer reached the model's length limit".to_owned()),
            Err(_) if stopped => {
                if let Some((_, admission)) = &first {
                    admission.open();
                }
                Some("stopped".to_owned())
            }
            Err(error) => {
                let mut others_wait = false;
                let kept = match &first {
                    Some((message, admission)) => admission.fail(error, || {
                        others_wait = self.take_back(asked, message);
                    }),
                    None => Some(error),
                };
                match kept {
                    Some(error) => Some(format!("{error:#}")),
                    None => return others_wait,
                }
            }
        };
        log(format!(
            "agent: {} {} after {} ms",
            self.id,
            match &error {
                None => "answered",
                Some(_) if stopped => "was stopped",
                Some(_) => "didn't answer in full",
            },
            started.elapsed().as_millis()
        ));
        let answer = Message {
            model,
            error,
            ..Message::new(Role::Assistant, client::without_thinking(&text))
        };
        let _running = running();
        if !self.store.saved(&self.id) {
            return true;
        }
        let saved = self.store.get(&self.id).and_then(|mut conversation| {
            conversation.updated = now_epoch_ms();
            conversation.messages.push(answer);
            conversation.messages.push(Message::new(Role::Idle, ""));
            self.store.save(&conversation)
        });
        if let Err(error) = &saved {
            log(format!("agent: an answer wasn't saved: {error:#}"));
        }
        saved.is_ok()
    }

    fn ask(
        &self,
        asked: &Conversation,
        text: &mut String,
        model: &mut Option<String>,
        mut opened: impl FnMut(),
    ) -> Result<Finish> {
        let patience = Patience::new(ANSWER, &self.turn.cancelled);
        let chosen = self.endpoint.default_model(patience)?;
        let chosen = model.insert(chosen);
        let messages = context(&self.store, asked);
        client::chat(
            &self.endpoint,
            chosen,
            &messages,
            patience,
            text,
            &mut opened,
        )
    }

    /// Undoes [`Self::next`] for a send that failed: its prompt goes, and what waited with it
    /// waits again. Whether anything does; the turn is over when not.
    fn take_back(&self, asked: &Conversation, message: &str) -> bool {
        let mut running = running();
        let taken_back = self.store.get(&self.id).and_then(|mut conversation| {
            let asked: Vec<&str> = asked
                .messages
                .iter()
                .rev()
                .take_while(|m| m.role == Role::User && m.delivery.is_some())
                .map(|m| m.id.as_str())
                .collect();
            let from = conversation
                .messages
                .iter()
                .position(|m| asked.contains(&m.id.as_str()))
                .unwrap_or(conversation.messages.len());
            let mut waiting = conversation.messages.split_off(from);
            waiting.append(&mut conversation.inbox);
            waiting.retain(|m| m.id != message);
            conversation.inbox = waiting;
            self.store.save(&conversation)?;
            self.store.drop_old_images(&conversation);
            Ok(!conversation.inbox.is_empty())
        });
        let others_wait = taken_back.unwrap_or_else(|error| {
            log(format!("agent: a failed send wasn't taken back: {error:#}"));
            false
        });
        if !others_wait {
            running.remove(&self.store.folder(&self.id));
        }
        others_wait
    }
}

/// Ends a [`Turn`] when its thread does.
struct Ended<'a>(&'a Work);

impl Drop for Ended<'_> {
    fn drop(&mut self) {
        let Work {
            store, id, turn, ..
        } = self.0;
        let mut running = running();
        let folder = store.folder(id);
        // A later prompt may have started the next one already.
        if running
            .get(&folder)
            .is_some_and(|now| Arc::ptr_eq(now, turn))
        {
            running.remove(&folder);
        }
        drop(running);
        *turn.ended.lock().unwrap_or_else(PoisonError::into_inner) = true;
        turn.end.notify_all();
    }
}

/// What a request says: who is asking, then the newest of the conversation that fits. Some
/// servers' chat templates refuse two messages in a row from one side, so those are joined.
fn context(store: &Store, conversation: &Conversation) -> Vec<Value> {
    let said: Vec<&Message> = conversation
        .messages
        .iter()
        .filter(|m| m.role != Role::Idle && !(m.role == Role::Assistant && m.text.is_empty()))
        .collect();
    let mut chars = 0;
    let mut from = said.len();
    for (at, message) in said.iter().enumerate().rev().take(CONTEXT_MESSAGES) {
        chars += message.text.len();
        // The newest always goes, however long.
        if chars > CONTEXT_CHARS && from < said.len() {
            break;
        }
        from = at;
    }
    // Nor may the first be an answer.
    let said = said[from..]
        .iter()
        .skip_while(|message| message.role == Role::Assistant);
    let pictured: Vec<&str> = conversation
        .messages
        .iter()
        .rev()
        .filter(|message| !message.images.is_empty())
        .take(KEEP_IMAGES)
        .map(|message| message.id.as_str())
        .collect();
    let mut turns: Vec<(Role, String, Vec<Value>)> = Vec::new();
    for message in said {
        let mut text = message.text.clone();
        let mut images = Vec::new();
        for image in &message.images {
            let url = pictured
                .contains(&message.id.as_str())
                .then(|| store.image(&conversation.id, image))
                .flatten()
                .and_then(|path| std::fs::read(path).ok())
                .map(|bytes| {
                    let data = crate::opencode::base64(&bytes);
                    format!("data:{};base64,{data}", image.mime)
                });
            match url {
                Some(url) => {
                    images.push(json!({ "type": "image_url", "image_url": { "url": url } }));
                }
                None => text.push_str("\n[An image was attached here earlier.]"),
            }
        }
        match turns.last_mut().filter(|(role, ..)| *role == message.role) {
            Some((_, before, earlier)) => {
                before.push_str("\n\n");
                before.push_str(&text);
                earlier.append(&mut images);
            }
            None => turns.push((message.role, text, images)),
        }
    }
    let mut messages = vec![json!({ "role": "system", "content": SYSTEM })];
    messages.extend(turns.into_iter().map(|(role, text, mut images)| {
        // Plain text where it will do: not every server takes a list of parts.
        let content = if images.is_empty() {
            Value::String(text)
        } else {
            images.insert(0, json!({ "type": "text", "text": text }));
            Value::Array(images)
        };
        json!({ "role": role.label(), "content": content })
    }));
    messages
}

fn decode_base64(text: &str) -> Option<Vec<u8>> {
    let text = text.trim_end_matches('=').as_bytes();
    let mut out = Vec::with_capacity(text.len() / 4 * 3 + 2);
    for group in text.chunks(4) {
        let mut bits = 0_u32;
        for &byte in group {
            let value = match byte {
                b'A'..=b'Z' => byte - b'A',
                b'a'..=b'z' => byte - b'a' + 26,
                b'0'..=b'9' => byte - b'0' + 52,
                b'+' => 62,
                b'/' => 63,
                _ => return None,
            };
            bits = bits << 6 | u32::from(value);
        }
        bits <<= 6 * (4 - group.len());
        let whole = match group.len() {
            4 => 3,
            3 => 2,
            2 => 1,
            _ => return None,
        };
        out.extend_from_slice(&bits.to_be_bytes()[1..=whole]);
    }
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base64_round_trips() {
        for length in 0..9 {
            let bytes: Vec<u8> = (0..length).map(|n: u8| n.wrapping_mul(61) ^ 0xf3).collect();
            assert_eq!(
                decode_base64(&crate::opencode::base64(&bytes)).unwrap(),
                bytes
            );
        }
        assert_eq!(decode_base64("a"), None);
        assert_eq!(decode_base64("a*bc"), None);
    }
}
