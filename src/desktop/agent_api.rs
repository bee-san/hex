//! The agent API: any OpenAI-compatible endpoint in OpenCode's place, when
//! `capture.routing.agent_backend` is `openai` (docs/agent-backends.md).
//! Annotate's router reaches it through `scrawl_router::openai`; mode
//! rewrites, meeting notes, and the model pickers through here.
//!
//! The window's words were written for OpenCode. [`named`] puts the
//! endpoint's host in its place, a name every language's text can hold, so
//! nothing says OpenCode where a transcript goes somewhere else.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::atomic::AtomicBool;
use std::sync::{Mutex, OnceLock, PoisonError};
use std::time::{Duration, Instant};

use color_eyre::eyre::{Result, WrapErr, eyre};
use scrawl_capture::env::{HttpsBody, HttpsCall};
use scrawl_capture::openai::{Endpoint, Patience, api_status};
use scrawl_capture::{AgentBackend, RouterConfig, Secret};

use crate::app_settings::CaptureSettings;
use crate::dictation::processor::{Generated, Model, ModelCatalog, ModelChoice};

/// The provider half of a model key (`agent-api/qwen3:8b`) that names one of
/// the endpoint's models rather than OpenCode's.
pub(crate) const PROVIDER: &str = "agent-api";
const CATALOG_DEADLINE: Duration = Duration::from_secs(10);

/// Whether the agent API stands in for OpenCode now.
pub(crate) fn on() -> bool {
    static ENV: OnceLock<Option<AgentBackend>> = OnceLock::new();
    let env = ENV.get_or_init(|| {
        let name = scrawl_capture::config::HEX_AGENT_BACKEND_ENV;
        if cfg!(test) {
            return None;
        }
        AgentBackend::parse(&std::env::var(name).ok()?)
    });
    env.unwrap_or_else(crate::app_settings::capture_agent_backend) == AgentBackend::OpenAi
}

/// The router's settings in force: `capture.routing`, then the environment
/// over it, then the key `hex agent key` saved.
pub(crate) fn router_config(settings: &CaptureSettings) -> RouterConfig {
    if cfg!(test) {
        return settings.routing.config().clone();
    }
    let mut config = settings
        .routing
        .effective_config_with(None, |name| std::env::var(name).ok());
    if config.agent_backend == AgentBackend::OpenAi && config.agent_api_key.is_none() {
        config.agent_api_key = saved_key();
    }
    config
}

/// The endpoint `config` names, or why it can't be used.
pub(crate) fn endpoint_of(config: &RouterConfig) -> Result<Endpoint> {
    Endpoint::from_config(config, |name| std::env::var(name).ok(), Some(https_open))
        .map_err(|error| eyre!("{error:#}"))
}

fn endpoint() -> Result<Endpoint> {
    endpoint_of(&router_config(&crate::app_settings::capture_settings()))
}

/// Whether the settings name an endpoint; why not otherwise. Asks nothing of
/// it.
pub(crate) fn ready() -> Result<(), String> {
    endpoint()
        .map(drop)
        .map_err(|error| capitalized(&format!("{error:#}")))
}

fn capitalized(text: &str) -> String {
    let mut chars = text.chars();
    chars.next().map_or_else(String::new, |first| {
        first.to_uppercase().chain(chars).collect()
    })
}

// ---------------------------------------------------------------------------
// The key.

/// Where `hex agent key` keeps the key: a file of its own (0600), since
/// settings.json is shown by `hex settings` and often kept in dotfiles.
fn key_path() -> Result<PathBuf> {
    Ok(crate::app_paths::support_dir()?
        .join("annotation-router")
        .join("agent-key"))
}

pub(crate) fn saved_key() -> Option<Secret> {
    let text = std::fs::read_to_string(key_path().ok()?).ok()?;
    let key = text.trim();
    (!key.is_empty()).then(|| Secret::new(key))
}

/// Saves `key`, or forgets the saved one.
pub(crate) fn save_key(key: Option<&Secret>) -> Result<()> {
    let path = key_path()?;
    let Some(key) = key else {
        return match std::fs::remove_file(&path) {
            Err(error) if error.kind() != std::io::ErrorKind::NotFound => {
                Err(error).wrap_err("couldn't remove the saved key")
            }
            _ => Ok(()),
        };
    };
    if let Some(folder) = path.parent() {
        std::fs::create_dir_all(folder)?;
    }
    crate::durable::write_private(&path, key.expose().as_bytes()).wrap_err("couldn't save the key")
}

// ---------------------------------------------------------------------------
// Models and generation.

/// Whether a saved `provider/model` belongs to the backend in use. One chosen
/// for the other stays saved, and counts as unset until it is back.
pub(crate) fn key_fits(key: &str) -> bool {
    let provider = key.split_once('/').map_or(key, |(provider, _)| provider);
    (provider == PROVIDER) == on()
}

pub(crate) fn fits(model: &Model) -> bool {
    (model.provider == PROVIDER) == on()
}

/// The endpoint's models for the pickers. Call off the UI thread.
pub(crate) fn load_catalog() -> Result<ModelCatalog> {
    allowed()?;
    catalog_of(&endpoint()?)
}

/// The organization's lock on OpenCode's generations holds these too.
fn allowed() -> Result<()> {
    let lock = crate::policy::Lock::OpenCodeProcessing;
    if crate::policy::Policy::current().locks(lock) {
        return Err(eyre!(lock.refusal()));
    }
    Ok(())
}

fn catalog_of(endpoint: &Endpoint) -> Result<ModelCatalog> {
    let never = AtomicBool::new(false);
    let mut ids = match endpoint.models(Patience::new(CATALOG_DEADLINE, &never)) {
        Ok(ids) => ids,
        // Listing is optional: a server without it still has the model named.
        Err(error)
            if endpoint.model().is_some()
                && matches!(api_status(&error), Some(404 | 405 | 501)) =>
        {
            Vec::new()
        }
        Err(error) => return Err(eyre!("{error:#}")),
    };
    let default = match (endpoint.model(), ids.as_slice()) {
        (Some(model), _) => Some(model.to_owned()),
        (None, [only]) => Some(only.clone()),
        (None, _) => None,
    };
    if let Some(default) = &default {
        ids.retain(|id| id != default);
        ids.insert(0, default.clone());
    }
    let key = |id: &str| format!("{PROVIDER}/{id}");
    Ok(ModelCatalog {
        default_key: default.as_deref().map(key),
        default_name: default,
        default_variant: None,
        models: ids
            .into_iter()
            .map(|id| ModelChoice {
                key: key(&id),
                name: id,
                provider: PROVIDER.into(),
                variants: Vec::new(),
            })
            .collect(),
    })
}

/// One answer to `prompt`, from `model` or the endpoint's default, by the
/// deadline `started` began.
pub(crate) fn generate(
    prompt: &str,
    model: Option<&Model>,
    started: Instant,
    deadline: Duration,
    cancelled: &AtomicBool,
) -> Result<Generated> {
    allowed()?;
    let left = deadline.saturating_sub(started.elapsed());
    generate_from(&endpoint()?, prompt, model, Patience::new(left, cancelled))
}

fn generate_from(
    endpoint: &Endpoint,
    prompt: &str,
    model: Option<&Model>,
    patience: Patience<'_>,
) -> Result<Generated> {
    let id = match model {
        Some(model) => model.id.clone(),
        None => endpoint
            .default_model(patience)
            .map_err(|error| eyre!("{error:#}"))?,
    };
    let text = endpoint
        .generate(&id, prompt, patience)
        .map_err(|error| eyre!("{error:#}"))?;
    Ok(Generated {
        text,
        model: Some(Model {
            provider: PROVIDER.into(),
            id,
            variant: None,
        }),
    })
}

// ---------------------------------------------------------------------------
// Words.

/// `text` with the endpoint's host where it says OpenCode, while the agent
/// API is on.
pub(crate) fn named(text: &'static str) -> &'static str {
    if !on() {
        return text;
    }
    let config = router_config_without_key();
    match Endpoint::from_config(&config, |_| None, None) {
        Ok(endpoint) => interned(text, endpoint.server()),
        Err(_) => interned(text, "Agent API"),
    }
}

/// What [`named`] needs of the settings: the URL alone.
fn router_config_without_key() -> RouterConfig {
    static ENV: OnceLock<Option<String>> = OnceLock::new();
    let env = ENV.get_or_init(|| {
        let name = scrawl_capture::config::HEX_AGENT_API_URL_ENV;
        std::env::var(name)
            .ok()
            .filter(|url| !cfg!(test) && !url.trim().is_empty())
    });
    RouterConfig {
        agent_api_base_url: env
            .clone()
            .or_else(crate::app_settings::capture_agent_api_base_url),
        ..RouterConfig::default()
    }
}

/// `text` naming `server`, kept for the life of the process like the text it
/// comes from. There are few of either.
fn interned(text: &'static str, server: &str) -> &'static str {
    type Named = HashMap<(&'static str, String), &'static str>;
    static NAMED: OnceLock<Mutex<Named>> = OnceLock::new();
    if !text.contains("OpenCode") {
        return text;
    }
    let mut named = NAMED
        .get_or_init(Mutex::default)
        .lock()
        .unwrap_or_else(PoisonError::into_inner);
    named
        .entry((text, server.to_owned()))
        .or_insert_with(|| Box::leak(text.replace("OpenCode", server).into_boxed_str()))
}

// ---------------------------------------------------------------------------
// HTTPS.

/// One request through Hex's own HTTPS ([`crate::net`]: the platform's roots
/// and the computer's proxy), its answer read as it arrives. A redirect is
/// answered, not followed, so the key goes nowhere but where it was set.
pub(crate) fn https_open(call: &HttpsCall<'_>) -> anyhow::Result<HttpsBody> {
    let agent = crate::net::agent(call.url, |config| {
        config
            .timeout_global(Some(call.timeout))
            .timeout_connect(Some(call.timeout.min(Duration::from_secs(10))))
            .http_status_as_error(false)
            .max_redirects(0)
            .max_redirects_will_error(false)
    });
    let mut request = ureq::http::Request::builder()
        .method(call.method)
        .uri(call.url)
        .header("Accept", "application/json, text/event-stream")
        .header("User-Agent", call.user_agent);
    if let Some(key) = call.bearer_key {
        request = request.header("Authorization", format!("Bearer {key}"));
    }
    let answer = match call.body {
        Some(body) => agent.run(
            request
                .header("Content-Type", "application/json")
                .body(body)?,
        ),
        None => agent.run(request.body(())?),
    };
    let answer =
        answer.map_err(|error| anyhow::anyhow!("{}", crate::net::unreachable(call.url, &error)))?;
    Ok(HttpsBody {
        status: answer.status().as_u16(),
        body: Box::new(answer.into_body().into_reader()),
    })
}

#[cfg(test)]
mod tests {
    use std::io::{Read, Write};
    use std::net::TcpListener;
    use std::sync::mpsc::{Receiver, channel};

    use super::*;

    const KEY: &str = "sk-test-not-a-key";

    /// Answers each connection with the next of `answers`; the requests come
    /// back through the channel.
    fn serve(answers: Vec<(u16, &'static str)>) -> (String, Receiver<String>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/v1", listener.local_addr().unwrap());
        let (tx, rx) = channel();
        std::thread::spawn(move || {
            for (status, body) in answers {
                let (mut stream, _) = listener.accept().unwrap();
                let mut request = Vec::new();
                let mut buffer = [0; 4096];
                loop {
                    let read = stream.read(&mut buffer).unwrap();
                    request.extend_from_slice(&buffer[..read]);
                    let text = String::from_utf8_lossy(&request).to_string();
                    let whole = text.split_once("\r\n\r\n").is_some_and(|(head, body)| {
                        head.lines()
                            .filter_map(|line| line.split_once(':'))
                            .find(|(name, _)| name.eq_ignore_ascii_case("content-length"))
                            .is_none_or(|(_, length)| {
                                body.len() >= length.trim().parse::<usize>().unwrap()
                            })
                    });
                    if whole || read == 0 {
                        let _ = tx.send(text);
                        break;
                    }
                }
                let _ = write!(
                    stream,
                    "HTTP/1.1 {status} X\r\nLocation: /elsewhere\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                    body.len()
                );
            }
        });
        (url, rx)
    }

    fn endpoint(url: &str, model: Option<&str>) -> Endpoint {
        endpoint_of(&RouterConfig {
            agent_backend: AgentBackend::OpenAi,
            agent_api_base_url: Some(url.into()),
            agent_api_key: Some(Secret::new(KEY)),
            agent_model: model.map(str::to_owned),
            ..RouterConfig::default()
        })
        .unwrap()
    }

    const MODELS: &str = r#"{"data":[{"id":"a/one"},{"id":"two"}]}"#;

    #[test]
    fn the_catalog_lists_the_endpoints_models_with_the_set_one_first() {
        let (url, _requests) = serve(vec![(200, MODELS), (200, MODELS), (404, "")]);
        let keys = |catalog: &ModelCatalog| -> Vec<String> {
            catalog.models.iter().map(|m| m.key.clone()).collect()
        };
        let catalog = catalog_of(&endpoint(&url, Some("two"))).unwrap();
        assert_eq!(keys(&catalog), ["agent-api/two", "agent-api/a/one"]);
        assert_eq!(catalog.default_key.as_deref(), Some("agent-api/two"));
        // None is guessed at, and never by Hex's own ranking.
        let catalog = catalog_of(&endpoint(&url, None)).unwrap();
        assert_eq!(catalog.default_key, None);
        assert!(!catalog.automatic_default());
        // A server that lists nothing still has the one that is set.
        let catalog = catalog_of(&endpoint(&url, Some("two"))).unwrap();
        assert_eq!(keys(&catalog), ["agent-api/two"]);
    }

    #[test]
    fn a_rewrite_asks_the_model_named_else_the_set_one() {
        const ANSWER: &str =
            r#"{"choices":[{"message":{"content":"Tidy."},"finish_reason":"stop"}]}"#;
        let (url, requests) = serve(vec![(200, ANSWER), (200, ANSWER)]);
        let endpoint = endpoint(&url, Some("set"));
        let never = AtomicBool::new(false);
        let patience = Patience::new(Duration::from_secs(5), &never);
        let named = Model {
            provider: PROVIDER.into(),
            id: "a/one".into(),
            variant: None,
        };
        for (model, id) in [(Some(&named), "a/one"), (None, "set")] {
            let generated = generate_from(&endpoint, "tidy this", model, patience).unwrap();
            assert_eq!(generated.text, "Tidy.");
            assert_eq!(generated.model.unwrap().id, id);
            let request = requests.recv().unwrap();
            assert!(
                request.contains(&format!("\"model\":\"{id}\"")),
                "{request}"
            );
        }
    }

    #[test]
    fn hexs_https_client_streams_an_answer_and_follows_no_redirect() {
        let (url, requests) = serve(vec![(200, "data: [DONE]\n\n"), (302, "")]);
        let call = HttpsCall {
            method: "POST",
            url: &url,
            bearer_key: Some(KEY),
            user_agent: "hex",
            body: Some(b"{}"),
            timeout: Duration::from_secs(5),
        };
        let mut answer = https_open(&call).unwrap();
        assert_eq!(answer.status, 200);
        let mut body = String::new();
        answer.body.read_to_string(&mut body).unwrap();
        assert_eq!(body, "data: [DONE]\n\n");
        let request = requests.recv().unwrap().to_lowercase();
        assert!(request.starts_with("post /v1 http/1.1"), "{request}");
        assert!(request.contains(&format!("authorization: bearer {KEY}")));
        let call = HttpsCall {
            method: "GET",
            body: None,
            ..call
        };
        assert_eq!(https_open(&call).unwrap().status, 302);
    }

    #[test]
    fn words_name_the_endpoint_only_when_it_is_on() {
        assert_eq!(named("OpenCode isn't running"), "OpenCode isn't running");
        let said = interned("OpenCode isn't running", "localhost:11434");
        assert_eq!(said, "localhost:11434 isn't running");
        let again = interned("OpenCode isn't running", "localhost:11434");
        assert!(std::ptr::eq(said, again));
        assert_eq!(interned("Refresh", "localhost:11434"), "Refresh");
    }

    #[test]
    fn a_model_chosen_for_the_other_backend_counts_as_unset() {
        assert!(key_fits("anthropic/claude-haiku-4-5"));
        assert!(!key_fits("agent-api/two"));
    }
}
