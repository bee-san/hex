//! The `openai` agent backend: any endpoint that speaks OpenAI's `GET /models` and
//! `POST /chat/completions` (OpenAI, OpenRouter, Ollama, llama.cpp, vLLM, LM Studio, …) in
//! place of an OpenCode service.
//!
//! Such an endpoint keeps nothing between requests, so the conversations live here: a
//! [`store`] of them in the host's folder ([`RouterDirs::sessions`](crate::RouterDirs)), and
//! [`turns`] that send one's messages and add the answer. [`session_request`] answers the
//! part of OpenCode's session API the router uses from those two, which is how routing,
//! sending and undoing work unchanged with either backend. `docs/agent-backends.md` has the
//! whole mapping.

mod client;
mod http;
mod sse;
pub mod store;
mod turns;

use std::time::Duration;

use anyhow::{Context, Result, anyhow, ensure};
use serde_json::{Value, json};

use crate::config::{AgentBackend, RouterConfig, Secret};
use crate::env::HttpsOpen;
use crate::routing::WebUrl;

pub use http::{Cancelled, Patience};
use store::{Conversation, Message, Role, Store};

/// Whether the router in force on this thread uses this backend.
pub fn selected() -> bool {
    crate::env::get().config.agent_backend == AgentBackend::OpenAi
}

/// A refusal with an HTTP status: the endpoint's own answer, or this backend's where OpenCode
/// would have refused (404 for a conversation that isn't there).
#[derive(Debug)]
pub struct ApiStatus(pub u16);

impl std::fmt::Display for ApiStatus {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "status {}", self.0)
    }
}

impl std::error::Error for ApiStatus {}

/// The status of a request this backend or its endpoint refused.
pub fn api_status(err: &anyhow::Error) -> Option<u16> {
    err.downcast_ref::<ApiStatus>().map(|status| status.0)
}

/// `why`, as a refusal with `status` that [`crate::opencode::http_status`] reads.
fn refusal(status: u16, why: impl std::fmt::Display + Send + Sync + 'static) -> anyhow::Error {
    anyhow::Error::new(ApiStatus(status)).context(why)
}

/// Where the API is, and what goes with a request to it.
#[derive(Clone, Debug)]
pub struct Endpoint {
    /// The base URL, without a trailing slash: `http://localhost:11434/v1`.
    base: String,
    address: WebUrl,
    /// The host as errors name it, with the port when the URL gives one.
    server: String,
    key: Option<Secret>,
    model: Option<String>,
    https: Option<HttpsOpen>,
}

impl Endpoint {
    /// The endpoint `config` names, its key read with `get` when it is in a variable. `https`
    /// is how the host reaches `https://`.
    pub fn from_config(
        config: &RouterConfig,
        get: impl Fn(&str) -> Option<String>,
        https: Option<HttpsOpen>,
    ) -> Result<Self> {
        let url = config
            .agent_api_base_url
            .as_deref()
            .map(str::trim)
            .filter(|url| !url.is_empty())
            .context("no agent API URL is set (agent_api_base_url)")?;
        let (base, address) = base_url(url)?;
        let key = config.resolve_api_key(get)?;
        ensure!(
            key.as_ref()
                .is_none_or(|key| key.expose().bytes().all(|byte| byte.is_ascii_graphic())),
            "the agent API key has a space or another character a key can't have"
        );
        let host = address.origin();
        let server = host.split_once("://").map_or(&*host, |(_, host)| host);
        Ok(Self {
            server: server.to_owned(),
            base,
            address,
            key,
            model: config
                .agent_model
                .as_deref()
                .map(str::trim)
                .filter(|model| !model.is_empty())
                .map(str::to_owned),
            https,
        })
    }

    /// The endpoint of the router in force on this thread.
    fn current() -> Result<Self> {
        let env = crate::env::get();
        Self::from_config(&env.config, |name| std::env::var(name).ok(), env.https_open)
    }

    /// `localhost:11434`, for errors and logs.
    pub fn server(&self) -> &str {
        &self.server
    }

    /// The model asked when nothing names another (`agent_model`).
    pub fn model(&self) -> Option<&str> {
        self.model.as_deref()
    }

    fn base_path(&self) -> &str {
        let after = self.base.find("://").map_or(0, |at| at + 3);
        self.base[after..]
            .find('/')
            .map_or("", |at| &self.base[after + at..])
    }

    /// The models the endpoint lists that can chat, as it orders them.
    pub fn models(&self, patience: Patience<'_>) -> Result<Vec<String>> {
        client::models(self, patience)
    }

    /// The model to ask when nothing names one: the configured model, else the only one the
    /// endpoint lists (as llama.cpp and vLLM do).
    pub fn default_model(&self, patience: Patience<'_>) -> Result<String> {
        if let Some(model) = &self.model {
            return Ok(model.clone());
        }
        match <[String; 1]>::try_from(self.models(patience)?) {
            Ok([only]) => Ok(only),
            Err(models) => Err(refusal(
                400,
                format!(
                    "no agent model is set (agent_model), and {} lists {}",
                    self.server,
                    models.len()
                ),
            )),
        }
    }

    /// One answer to `prompt` on its own, from `model`.
    pub fn generate(&self, model: &str, prompt: &str, patience: Patience<'_>) -> Result<String> {
        let messages = [json!({ "role": "user", "content": prompt })];
        let mut text = String::new();
        let finish = client::chat(self, model, &messages, patience, &mut text, &mut || ())?;
        ensure!(
            finish == client::Finish::Whole,
            "{model} ran out of room before it finished"
        );
        Ok(client::without_thinking(&text).to_owned())
    }
}

/// `url` as a base for `/models` and `/chat/completions`. A URL with no path gets `/v1`, where
/// every server above serves them, and one pasted with an endpoint's path loses it.
fn base_url(url: &str) -> Result<(String, WebUrl)> {
    let unusable = || anyhow!("the agent API URL isn't an http:// or https:// address");
    let address = crate::routing::parse_url(url).ok_or_else(unusable)?;
    let (_, rest) = url.split_once("://").ok_or_else(unusable)?;
    let (authority, path) = rest.split_at(rest.find('/').unwrap_or(rest.len()));
    ensure!(
        !authority.contains('@'),
        "the agent API URL has a sign-in in it; set the key on its own"
    );
    ensure!(
        !url.contains(['?', '#']) && path.bytes().all(|byte| byte.is_ascii_graphic()),
        "the agent API URL must end with its path, such as /v1"
    );
    let path = path.trim_end_matches('/');
    let path = ["/chat/completions", "/models"]
        .iter()
        .find_map(|end| path.strip_suffix(end))
        .unwrap_or(path);
    let path = if path.is_empty() { "/v1" } else { path };
    Ok((format!("{}{path}", address.origin()), address))
}

/// Whether `url` can be an agent API's base; why not otherwise, without repeating it.
pub fn check_base_url(url: &str) -> Result<()> {
    base_url(url.trim()).map(drop)
}

/// OpenCode's session API as far as the router uses it, answered from the conversations kept
/// here. A refusal carries the status OpenCode would have answered.
pub(crate) fn session_request(
    method: &str,
    path: &str,
    body: Option<&[u8]>,
    timeout: Duration,
) -> Result<Vec<u8>> {
    let store = Store::current()?;
    let body = match body {
        Some(body) => serde_json::from_slice(body).context("Invalid request")?,
        None => Value::Null,
    };
    let (route, query) = path.split_once('?').unwrap_or((path, ""));
    let query = Query::parse(query);
    let parts: Vec<String> = route
        .trim_matches('/')
        .split('/')
        .map(crate::util::percent_decode)
        .collect();
    let parts: Vec<&str> = parts.iter().map(String::as_str).collect();
    let answer = match (method, parts.as_slice()) {
        ("GET", ["api", "session"]) => {
            let directory = query.get("directory");
            let sessions: Vec<Value> = store
                .list()?
                .iter()
                .filter(|c| directory.is_none_or(|d| c.directory.as_deref() == Some(d)))
                .map(session_json)
                .collect();
            query.page(&sessions)
        }
        ("GET", ["api", "session", "active"]) => {
            let active: serde_json::Map<String, Value> = turns::active(&store)
                .into_iter()
                .map(|id| (id, json!({ "type": "running" })))
                .collect();
            json!({ "data": active })
        }
        ("GET", ["api", "session", id]) => json!({ "data": session_json(&store.get(id)?) }),
        ("GET", ["api", "session", id, "message"]) => {
            let kind = query.get("type");
            let mut messages: Vec<Value> = store
                .get(id)?
                .messages
                .iter()
                .filter(|m| kind.is_none_or(|kind| m.role.label() == kind))
                .map(message_json)
                .collect();
            if query.get("order") != Some("asc") {
                messages.reverse();
            }
            query.page(&messages)
        }
        ("GET", ["api", "session", id, "inbox"]) => {
            let waiting: Vec<Value> = store.get(id)?.inbox.iter().map(message_json).collect();
            json!({ "data": waiting })
        }
        ("DELETE", ["api", "session", id, "inbox", message]) => {
            turns::withdraw(&store, id, message)?;
            Value::Null
        }
        ("POST", ["api", "session", id, "prompt"]) => {
            let posted = turns::prompt(&store, id, &body, timeout)?;
            json!({ "data": { "id": posted } })
        }
        ("POST", ["api", "session", id, "interrupt"]) => {
            turns::interrupt(&store, id, query.get("resume") != Some("false"))?;
            Value::Null
        }
        ("POST", ["api", "session", id, "revert", "stage"]) => {
            let message = body["messageID"].as_str().unwrap_or_default();
            turns::stage_revert(&store, id, message)?;
            Value::Null
        }
        ("POST", ["api", "session", id, "revert", "commit"]) => {
            turns::commit_revert(&store, id)?;
            Value::Null
        }
        ("DELETE", ["api", "session", id, "revert"]) => {
            turns::clear_revert(&store, id)?;
            Value::Null
        }
        _ => return Err(refusal(404, "the openai backend has no such request")),
    };
    Ok(serde_json::to_vec(&answer)?)
}

/// A query's parameters. A cursor holds the ones of the page before it, as OpenCode's does.
struct Query(Vec<(String, String)>);

impl Query {
    const PAGE: usize = 50;

    fn parse(query: &str) -> Self {
        let pairs = |query: &str| -> Vec<(String, String)> {
            query
                .split('&')
                .filter_map(|pair| pair.split_once('='))
                .map(|(name, value)| (name.to_owned(), crate::util::percent_decode(value)))
                .collect()
        };
        let mut all = pairs(query);
        let cursor = all.iter().position(|(name, _)| name == "cursor");
        if let Some(at) = cursor {
            let (_, cursor) = all.remove(at);
            all.extend(pairs(&cursor));
        }
        Self(all)
    }

    fn get(&self, name: &str) -> Option<&str> {
        self.0
            .iter()
            .find(|(have, _)| have == name)
            .map(|(_, value)| value.as_str())
    }

    fn page(&self, items: &[Value]) -> Value {
        let number = |name: &str| self.get(name).and_then(|n| n.parse::<usize>().ok());
        let offset = number("offset").unwrap_or(0).min(items.len());
        let limit = number("limit").unwrap_or(Self::PAGE).max(1);
        let end = offset.saturating_add(limit).min(items.len());
        let next = (end < items.len()).then(|| {
            let mut cursor = format!("offset={end}");
            for name in ["directory", "order", "type"] {
                if let Some(value) = self.get(name) {
                    let value = crate::opencode::query_escape(value);
                    cursor.push_str(&format!("&{name}={value}"));
                }
            }
            cursor
        });
        json!({ "data": items[offset..end], "cursor": { "next": next } })
    }
}

fn session_json(conversation: &Conversation) -> Value {
    json!({
        "id": conversation.id,
        "title": conversation.title,
        "time": { "created": conversation.created, "updated": conversation.updated },
        "location": { "directory": conversation.directory },
    })
}

fn message_json(message: &Message) -> Value {
    let mut value = json!({
        "id": message.id,
        "type": message.role.label(),
        "time": { "created": message.at },
    });
    match message.role {
        Role::User => value["text"] = message.text.as_str().into(),
        Role::Assistant => {
            value["content"] = json!([{ "type": "text", "text": message.text }]);
            if let Some(error) = &message.error {
                value["error"] = json!({ "message": error });
            }
        }
        Role::Idle => {}
    }
    value
}

#[cfg(test)]
mod tests;
