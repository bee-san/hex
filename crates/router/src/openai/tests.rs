//! The backend against a server in this process: no network, no real key.

use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{Receiver, channel};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use super::store::DEFAULT_SESSION;
use super::*;
use crate::config::{DeliveryMode, RouterDirs};
use crate::env::Env;
use crate::opencode::{self, Posted};

const KEY: &str = "sk-test-not-a-key";

/// One request as the server read it.
#[derive(Clone, Debug)]
struct Seen {
    line: String,
    head: String,
    body: Value,
}

impl Seen {
    fn header(&self, name: &str) -> Option<&str> {
        self.head
            .lines()
            .filter_map(|line| line.split_once(':'))
            .find(|(have, _)| have.eq_ignore_ascii_case(name))
            .map(|(_, value)| value.trim())
    }

    fn messages(&self) -> &[Value] {
        self.body["messages"].as_array().map_or(&[], Vec::as_slice)
    }
}

type Answer = Box<dyn Fn(&Seen, &mut TcpStream) + Send>;

/// Answers each connection with the next of `answers`, then stops listening.
struct Server {
    url: String,
    seen: Receiver<Seen>,
}

impl Server {
    fn new(answers: Vec<Answer>) -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let url = format!("http://{}/v1", listener.local_addr().unwrap());
        let (tx, seen) = channel();
        std::thread::spawn(move || {
            for answer in answers {
                let Ok((mut stream, _)) = listener.accept() else {
                    return;
                };
                let request = read_request(&mut stream);
                let _ = tx.send(request.clone());
                answer(&request, &mut stream);
            }
        });
        Self { url, seen }
    }

    fn next(&self) -> Seen {
        self.seen.recv_timeout(Duration::from_secs(5)).unwrap()
    }
}

fn read_request(stream: &mut TcpStream) -> Seen {
    let mut bytes = Vec::new();
    let mut buffer = [0; 4096];
    loop {
        let read = stream.read(&mut buffer).unwrap();
        bytes.extend_from_slice(&buffer[..read]);
        let Some(end) = bytes.windows(4).position(|w| w == b"\r\n\r\n") else {
            assert!(read > 0, "a request without an end");
            continue;
        };
        let head = String::from_utf8(bytes[..end].to_vec()).unwrap();
        let length = head
            .lines()
            .filter_map(|line| line.split_once(':'))
            .find(|(name, _)| name.eq_ignore_ascii_case("content-length"))
            .map_or(0, |(_, value)| value.trim().parse::<usize>().unwrap());
        if bytes.len() < end + 4 + length {
            assert!(read > 0, "a request cut short");
            continue;
        }
        let (line, head) = head.split_once("\r\n").unwrap();
        return Seen {
            line: line.to_owned(),
            head: head.to_owned(),
            body: serde_json::from_slice(&bytes[end + 4..]).unwrap_or_default(),
        };
    }
}

fn respond(status: u16, body: impl Into<String>) -> Answer {
    let body = body.into();
    Box::new(move |_, stream| {
        let _ = write!(
            stream,
            "HTTP/1.1 {status} X\r\nContent-Type: application/json\r\nContent-Length: {}\r\n\r\n{body}",
            body.len()
        );
    })
}

/// `body` as a chunked event stream, `size` bytes to a chunk and a write.
fn stream_in(size: usize, body: impl Into<String>) -> Answer {
    let body = body.into();
    Box::new(move |_, stream| {
        let _ = stream.set_nodelay(true);
        let _ = write!(
            stream,
            "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n"
        );
        for piece in body.as_bytes().chunks(size) {
            let _ = write!(stream, "{:x}\r\n", piece.len());
            let _ = stream.write_all(piece);
            let _ = stream.write_all(b"\r\n");
        }
        let _ = stream.write_all(b"0\r\n\r\n");
    })
}

fn event(text: &str) -> String {
    let event = json!({ "choices": [{ "delta": { "content": text }, "finish_reason": null }] });
    format!("data: {event}\n\n")
}

const STOP: &str = "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n";
const DONE: &str = "data: [DONE]\n\n";

/// An answer saying `text`, streamed whole.
fn say(text: &str) -> Answer {
    stream_in(4096, format!("{}{STOP}{DONE}", event(text)))
}

/// Begins an answer, then says the rest once `go` is set.
fn say_after(go: &Arc<AtomicBool>, text: &str) -> Answer {
    let (go, rest) = (go.clone(), format!("{}{STOP}{DONE}", event(text)));
    Box::new(move |_, stream| {
        let _ = write!(
            stream,
            "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\n{}",
            event("One moment. ")
        );
        let until = Instant::now() + Duration::from_secs(10);
        while !go.load(Ordering::Acquire) && Instant::now() < until {
            std::thread::sleep(Duration::from_millis(5));
        }
        let _ = stream.write_all(rest.as_bytes());
    })
}

fn config(url: &str) -> RouterConfig {
    RouterConfig {
        agent_backend: AgentBackend::OpenAi,
        agent_api_base_url: Some(url.to_owned()),
        agent_api_key: Some(Secret::new(KEY)),
        agent_model: Some("test-model".into()),
        ..RouterConfig::default()
    }
}

fn endpoint(url: &str) -> Endpoint {
    Endpoint::from_config(&config(url), |_| None, None).unwrap()
}

static NEVER: AtomicBool = AtomicBool::new(false);

fn patience() -> Patience<'static> {
    Patience::new(Duration::from_secs(5), &NEVER)
}

fn generate(server: &Server) -> Result<String> {
    endpoint(&server.url).generate("test-model", "Fix this", patience())
}

// MARK: Requests

#[test]
fn a_generation_is_one_streamed_chat_completion_with_the_key_as_bearer() {
    let server = Server::new(vec![say("Fixed.")]);
    assert_eq!(generate(&server).unwrap(), "Fixed.");
    let seen = server.next();
    assert_eq!(seen.line, "POST /v1/chat/completions HTTP/1.1");
    assert_eq!(
        seen.header("authorization"),
        Some(format!("Bearer {KEY}").as_str())
    );
    assert_eq!(seen.header("content-type"), Some("application/json"));
    assert_eq!(
        seen.body,
        json!({
            "model": "test-model",
            "messages": [{ "role": "user", "content": "Fix this" }],
            "stream": true,
        })
    );
}

#[test]
fn a_server_that_needs_no_key_is_sent_none() {
    let server = Server::new(vec![say("ok")]);
    let mut config = config(&server.url);
    config.agent_api_key = None;
    let endpoint = Endpoint::from_config(&config, |_| None, None).unwrap();
    assert_eq!(endpoint.generate("m", "x", patience()).unwrap(), "ok");
    assert_eq!(server.next().header("authorization"), None);
}

#[test]
fn an_answer_reads_the_same_however_it_is_split() {
    let body = format!(
        ": keep-alive\n\n{}{}{STOP}{DONE}",
        event("Größe: "),
        event("5 µm…")
    );
    for size in [1, 2, 3, 7, 64, 4096] {
        let server = Server::new(vec![stream_in(size, body.clone())]);
        assert_eq!(generate(&server).unwrap(), "Größe: 5 µm…", "{size}");
    }
}

#[test]
fn a_whole_answer_is_read_when_the_server_does_not_stream() {
    let whole = json!({
        "choices": [{ "message": { "content": "Whole." }, "finish_reason": "stop" }],
    });
    let server = Server::new(vec![respond(200, whole.to_string())]);
    assert_eq!(generate(&server).unwrap(), "Whole.");

    // And asked for, when it refuses to.
    let server = Server::new(vec![
        respond(400, r#"{"error":{"message":"stream is not supported"}}"#),
        respond(200, whole.to_string()),
    ]);
    assert_eq!(generate(&server).unwrap(), "Whole.");
    assert_eq!(server.next().body["stream"], true);
    assert_eq!(server.next().body["stream"], false);
}

#[test]
fn part_of_an_answer_never_passes_for_all_of_it() {
    // Closed with neither a reason nor `[DONE]`.
    let server = Server::new(vec![stream_in(4096, event("Half an"))]);
    let error = format!("{:#}", generate(&server).unwrap_err());
    assert!(error.contains("stopped partway"), "{error}");

    let server = Server::new(vec![Box::new(|_, stream| {
        let _ = write!(
            stream,
            "HTTP/1.1 200 OK\r\nContent-Length: 500\r\n\r\n{}",
            event("Half an")
        );
    })]);
    let error = format!("{:#}", generate(&server).unwrap_err());
    assert!(error.contains("stopped partway"), "{error}");

    let cut = "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"length\"}]}\n\n";
    let server = Server::new(vec![stream_in(
        4096,
        format!("{}{cut}{DONE}", event("Half")),
    )]);
    let error = format!("{:#}", generate(&server).unwrap_err());
    assert!(error.contains("ran out of room"), "{error}");

    let failed = "data: {\"error\":{\"message\":\"the provider went away\"}}\n\n";
    let server = Server::new(vec![stream_in(4096, format!("{}{failed}", event("Half")))]);
    let error = format!("{:#}", generate(&server).unwrap_err());
    assert!(error.contains("the provider went away"), "{error}");
}

#[test]
fn refusals_keep_their_status_and_words_but_never_the_key() {
    for (status, body, expected) in [
        (401, r#"{"error":{"message":"no"}}"#, "refused the API key"),
        (
            404,
            r#"{"error":{"message":"model 'x' not found"}}"#,
            "said: model 'x' not found",
        ),
        (429, r#"{"error":"slow down"}"#, "said: slow down"),
        (422, r#"{"detail":"bad field"}"#, "said: bad field"),
        (502, "<html>Bad gateway</html>", "refused the request"),
        (500, "", "refused the request"),
    ] {
        let server = Server::new(vec![respond(status, body)]);
        let error = generate(&server).unwrap_err();
        assert_eq!(opencode::http_status(&error), Some(status));
        let text = format!("{error:#}");
        assert!(text.contains(expected), "{text}");
        assert!(!text.contains("html"), "{text}");
        assert_eq!(
            crate::delivery::permanent_error(&error),
            matches!(status, 401 | 404),
            "{status}"
        );
    }
    let echo = json!({ "error": { "message": format!("Incorrect key: {KEY}") } });
    let server = Server::new(vec![respond(400, echo.to_string())]);
    let error = format!("{:?}", generate(&server).unwrap_err());
    assert!(!error.contains(KEY), "{error}");
}

#[test]
fn a_deadline_and_a_cancel_end_a_stalled_answer() {
    let never = Arc::new(AtomicBool::new(false));
    let server = Server::new(vec![say_after(&never, ""), say_after(&never, "")]);
    let endpoint = endpoint(&server.url);
    let started = Instant::now();
    let soon = Patience::new(Duration::from_millis(200), &NEVER);
    let error = endpoint.generate("m", "x", soon).unwrap_err();
    assert!(format!("{error:#}").contains("took too long"), "{error:#}");
    assert!(started.elapsed() < Duration::from_secs(3));
    never.store(true, Ordering::Release);

    let hold = Arc::new(AtomicBool::new(false));
    let server = Server::new(vec![say_after(&hold, "")]);
    let endpoint = self::endpoint(&server.url);
    let cancelled = AtomicBool::new(false);
    let started = Instant::now();
    let error = std::thread::scope(|scope| {
        scope.spawn(|| {
            std::thread::sleep(Duration::from_millis(200));
            cancelled.store(true, Ordering::Release);
        });
        let patience = Patience::new(Duration::from_secs(30), &cancelled);
        endpoint.generate("m", "x", patience).unwrap_err()
    });
    assert!(error.is::<Cancelled>(), "{error:#}");
    assert!(started.elapsed() < Duration::from_secs(3));
    hold.store(true, Ordering::Release);
}

#[test]
fn an_answer_past_the_limit_is_refused() {
    let server = Server::new(vec![Box::new(|_, stream| {
        let _ = write!(
            stream,
            "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\n\r\n"
        );
        let line = event(&"x".repeat(64 * 1024));
        // Ends when the reader hangs up.
        while stream.write_all(line.as_bytes()).is_ok() {}
    })]);
    let patience = Patience::new(Duration::from_secs(60), &NEVER);
    let error = endpoint(&server.url)
        .generate("m", "x", patience)
        .unwrap_err();
    assert!(
        format!("{error:#}").contains("more than 16 MiB"),
        "{error:#}"
    );
}

#[test]
fn models_that_cannot_chat_are_left_out() {
    let list = json!({ "object": "list", "data": [
        { "id": "gpt-5" }, { "id": "text-embedding-3-small" }, { "id": "whisper-1" },
        { "id": "gpt-5" }, { "id": "qwen3:8b" },
    ]});
    let server = Server::new(vec![respond(200, list.to_string())]);
    let models = endpoint(&server.url).models(patience()).unwrap();
    assert_eq!(models, ["gpt-5", "qwen3:8b"]);
    let seen = server.next();
    assert_eq!(seen.line, "GET /v1/models HTTP/1.1");
    assert!(seen.header("authorization").is_some());

    let server = Server::new(vec![respond(200, "<html>")]);
    let error = endpoint(&server.url).models(patience()).unwrap_err();
    assert!(format!("{error:#}").contains("check the URL's path"));
}

#[test]
fn the_only_model_listed_needs_no_setting() {
    let one = r#"{"data":[{"id":"local.gguf"}]}"#;
    let two = r#"{"data":[{"id":"a"},{"id":"b"}]}"#;
    let server = Server::new(vec![respond(200, one), respond(200, two)]);
    let mut config = config(&server.url);
    config.agent_model = None;
    let endpoint = Endpoint::from_config(&config, |_| None, None).unwrap();
    assert_eq!(endpoint.default_model(patience()).unwrap(), "local.gguf");
    let error = endpoint.default_model(patience()).unwrap_err();
    assert!(format!("{error:#}").contains("no agent model is set"));
}

#[test]
fn a_base_url_is_used_as_people_paste_it() {
    for (url, base) in [
        ("http://localhost:11434", "http://localhost:11434/v1"),
        ("http://localhost:11434/", "http://localhost:11434/v1"),
        ("http://LocalHost:1234/v1/", "http://localhost:1234/v1"),
        (
            "https://openrouter.ai/api/v1",
            "https://openrouter.ai/api/v1",
        ),
        (
            "https://api.openai.com/v1/chat/completions",
            "https://api.openai.com/v1",
        ),
        ("http://[::1]:8080/v1/models", "http://[::1]:8080/v1"),
    ] {
        assert_eq!(base_url(url).unwrap().0, base, "{url}");
    }
    for url in [
        "localhost:11434",
        "ftp://x/v1",
        "http://me:secret@host/v1",
        "http://host/v1?key=secret",
        "http://host/v1\r\nX: y",
        "",
    ] {
        let error = format!("{:#}", base_url(url).unwrap_err());
        assert!(!error.contains("secret"), "{error}");
    }
}

#[test]
fn plain_http_stays_on_this_network() {
    let config = RouterConfig {
        agent_api_base_url: Some("http://203.0.113.9/v1".into()),
        ..config("")
    };
    let endpoint = Endpoint::from_config(&config, |_| None, None).unwrap();
    let error = format!("{:#}", endpoint.models(patience()).unwrap_err());
    assert!(error.contains("only uses it over https://"), "{error}");
}

#[test]
fn https_goes_through_the_hosts_client() {
    fn open(call: &crate::env::HttpsCall<'_>) -> Result<crate::env::HttpsBody> {
        assert_eq!(call.method, "POST");
        assert_eq!(call.url, "https://api.example.com/v1/chat/completions");
        assert_eq!(call.bearer_key, Some(KEY));
        assert!(call.timeout <= Duration::from_secs(5));
        let body = format!("{}{STOP}{DONE}", event("Over TLS."));
        Ok(crate::env::HttpsBody {
            status: 200,
            body: Box::new(std::io::Cursor::new(body.into_bytes())),
        })
    }
    let config = config("https://api.example.com/v1");
    let endpoint = Endpoint::from_config(&config, |_| None, Some(open)).unwrap();
    assert_eq!(
        endpoint.generate("m", "x", patience()).unwrap(),
        "Over TLS."
    );
    let endpoint = Endpoint::from_config(&config, |_| None, None).unwrap();
    assert!(endpoint.generate("m", "x", patience()).is_err());
}

#[test]
fn a_model_that_refuses_images_or_a_system_message_is_asked_without() {
    let server = Server::new(vec![
        respond(400, r#"{"error":{"message":"this model has no vision"}}"#),
        respond(400, r#"{"error":{"message":"System role not supported"}}"#),
        say("Read."),
    ]);
    let messages = [
        json!({ "role": "system", "content": "Be brief." }),
        json!({ "role": "user", "content": [
            { "type": "text", "text": "Look" },
            { "type": "image_url", "image_url": { "url": "data:image/png;base64,AA==" } },
        ]}),
    ];
    let mut text = String::new();
    client::chat(
        &endpoint(&server.url),
        "m",
        &messages,
        patience(),
        &mut text,
        &mut || (),
    )
    .unwrap();
    assert_eq!(text, "Read.");
    assert!(server.next().body.to_string().contains("base64"));
    let plain = server.next();
    assert_eq!(plain.messages().len(), 2);
    assert!(!plain.body.to_string().contains("base64"));
    let folded = server.next();
    assert_eq!(folded.messages().len(), 1);
    let said = folded.messages()[0]["content"].as_str().unwrap();
    assert!(said.starts_with("Be brief.\n\nLook"), "{said}");
}

#[test]
fn thinking_is_not_part_of_the_answer() {
    assert_eq!(
        client::without_thinking("<think>\nhm\n</think>\n\nYes"),
        "Yes"
    );
    assert_eq!(client::without_thinking("<think>never ended"), "");
    assert_eq!(client::without_thinking(" Yes <think>"), "Yes <think>");
}

// MARK: Sessions

/// A router on this backend with its own folder and log.
struct Host {
    env: Arc<Env>,
    root: PathBuf,
    log: Arc<Mutex<Vec<String>>>,
}

impl Host {
    fn new(server: &Server) -> Self {
        Self::with(config(&server.url))
    }

    fn with(config: RouterConfig) -> Self {
        let root =
            std::env::temp_dir().join(format!("hex-openai-{}", crate::util::make_bundle_id()));
        let log = Arc::new(Mutex::new(Vec::new()));
        let lines = log.clone();
        let env = Env {
            config,
            dirs: RouterDirs::under(&root, None, None),
            log: Some(Arc::new(move |line: &str| {
                lines.lock().unwrap().push(line.to_owned());
            })),
            live: true,
            ..Env::default()
        };
        Self {
            env: Arc::new(env),
            root,
            log,
        }
    }

    fn run<T>(&self, f: impl FnOnce() -> T) -> T {
        let _entered = crate::env::enter(self.env.clone());
        f()
    }

    fn send(&self, session: &str, text: &str) -> Result<Posted> {
        self.run(|| opencode::send_text_to_session(session, text))
    }

    fn store(&self) -> Store {
        self.run(|| Store::current().unwrap())
    }

    /// The conversation once no answer is under way.
    fn settled(&self, session: &str) -> Conversation {
        let store = self.store();
        let until = Instant::now() + Duration::from_secs(5);
        while turns::active(&store).iter().any(|id| id == session) {
            assert!(Instant::now() < until, "still answering");
            std::thread::sleep(Duration::from_millis(5));
        }
        store.get(session).unwrap()
    }

    fn undo(&self, session: &str, posted: &Posted) -> crate::Undone {
        self.run(|| {
            let sent = crate::routing::undo::remember(session, None, posted, Default::default());
            crate::routing::undo::undo(&sent.delivery_id, Duration::from_secs(10))
                .unwrap()
                .undone
        })
    }
}

impl Drop for Host {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.root);
    }
}

fn said(conversation: &Conversation) -> Vec<(Role, &str)> {
    conversation
        .messages
        .iter()
        .filter(|m| m.role != Role::Idle)
        .map(|m| (m.role, m.text.as_str()))
        .collect()
}

#[test]
fn a_conversation_goes_back_with_each_prompt() {
    let server = Server::new(vec![say("Hello."), say("Blue.")]);
    let host = Host::new(&server);
    let posted = host.send(DEFAULT_SESSION, "Hi").unwrap();
    assert!(posted.message_id.is_some());
    assert_eq!(posted.was_idle, Some(true));
    host.settled(DEFAULT_SESSION);
    host.send(DEFAULT_SESSION, "Which colour?").unwrap();
    let conversation = host.settled(DEFAULT_SESSION);
    assert_eq!(
        said(&conversation),
        [
            (Role::User, "Hi"),
            (Role::Assistant, "Hello."),
            (Role::User, "Which colour?"),
            (Role::Assistant, "Blue."),
        ]
    );
    assert_eq!(
        conversation.messages[1].model.as_deref(),
        Some("test-model")
    );
    assert_eq!(server.next().messages().len(), 2);
    let second = server.next();
    let roles: Vec<&str> = second
        .messages()
        .iter()
        .map(|m| m["role"].as_str().unwrap())
        .collect();
    assert_eq!(roles, ["system", "user", "assistant", "user"]);
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let file = host.store().folder(DEFAULT_SESSION).join("session.json");
        let mode = std::fs::metadata(file).unwrap().permissions().mode();
        assert_eq!(mode & 0o777, 0o600);
    }
    let log = host.log.lock().unwrap().join("\n");
    assert!(!log.contains(KEY) && !log.contains("colour"), "{log}");
}

#[test]
fn the_router_lists_and_finds_the_conversations() {
    let host = Host::with(config("http://127.0.0.1:9/v1"));
    let first = host.run(|| opencode::resolve_opencode_session(None, None));
    assert_eq!(first.unwrap(), (DEFAULT_SESSION.into(), "Hex".into()));

    let store = host.store();
    let made: Vec<Conversation> = (0..120)
        .map(|n| {
            let folder = PathBuf::from(format!("/work/p{}", n % 2));
            store
                .create(&format!("Project {n}"), Some(&folder))
                .unwrap()
        })
        .collect();
    host.run(|| {
        let mut get = opencode::api_get;
        // Past the first page, and only of one folder.
        let mut count = 0;
        opencode::find_root_session(&mut get, "&directory=%2Fwork%2Fp1", 5, |s| {
            assert_eq!(s.directory(), Some("/work/p1"));
            count += 1;
            opencode::Scan::Skip
        })
        .unwrap();
        assert_eq!(count, 60);
        let mut count = 0;
        opencode::find_root_session(&mut get, "", 5, |_| {
            count += 1;
            opencode::Scan::Skip
        })
        .unwrap();
        assert_eq!(count, 121, "the default one is always there");
        let found = opencode::get_session(&mut get, &made[7].id).unwrap();
        assert_eq!(found.title, "Project 7");
        for missing in ["ses_missing", "../../etc", "ses_..%2F"] {
            let error = opencode::get_session(&mut get, missing).unwrap_err();
            assert_eq!(opencode::http_status(&error), Some(404), "{missing}");
        }
    });
    store.remove(&made[7].id).unwrap();
    assert!(store.get(&made[7].id).is_err());
}

#[test]
fn the_last_messages_reach_routing() {
    let server = Server::new(vec![say("It is in main.rs.")]);
    let host = Host::new(&server);
    host.send(DEFAULT_SESSION, "Where is it?").unwrap();
    host.settled(DEFAULT_SESSION);
    let recent = host.run(|| {
        crate::routing::jev::read_recent(&[DEFAULT_SESSION.into()], None, Duration::from_secs(2))
    });
    assert_eq!(recent[0].user.as_deref(), Some("Where is it?"));
    assert_eq!(recent[0].assistant.as_deref(), Some("It is in main.rs."));
}

#[test]
fn a_send_the_endpoint_refuses_fails_and_leaves_nothing() {
    let server = Server::new(vec![
        respond(401, r#"{"error":{"message":"bad key"}}"#),
        say("Now."),
    ]);
    let host = Host::new(&server);
    let error = host.send(DEFAULT_SESSION, "Hi").unwrap_err();
    assert!(crate::delivery::permanent_error(&error), "{error:#}");
    let conversation = host.settled(DEFAULT_SESSION);
    assert!(conversation.messages.is_empty() && conversation.inbox.is_empty());
    host.send(DEFAULT_SESSION, "Hi").unwrap();
    assert_eq!(host.settled(DEFAULT_SESSION).messages.len(), 3);

    // Not there at all: retried, as for a stopped OpenCode.
    let host = Host::with(config("http://127.0.0.1:9/v1"));
    let error = host.send(DEFAULT_SESSION, "Hi").unwrap_err();
    assert!(!crate::delivery::permanent_error(&error));
    assert!(format!("{error:#}").contains("nothing answers there"));

    // Nor is a setting that can't work.
    let mut unset = config("");
    unset.agent_api_base_url = None;
    let error = Host::with(unset).send(DEFAULT_SESSION, "Hi").unwrap_err();
    assert!(crate::delivery::permanent_error(&error));
    let error = host.send("ses_gone", "Hi").unwrap_err();
    assert_eq!(opencode::http_status(&error), Some(404));
}

#[test]
fn an_answer_that_fails_later_says_so_in_the_conversation() {
    let failed = "data: {\"error\":{\"message\":\"out of memory\"}}\n\n";
    let server = Server::new(vec![stream_in(4096, format!("{}{failed}", event("So ")))]);
    let host = Host::new(&server);
    host.send(DEFAULT_SESSION, "Hi").unwrap();
    let conversation = host.settled(DEFAULT_SESSION);
    let answer = &conversation.messages[1];
    assert_eq!((answer.role, answer.text.as_str()), (Role::Assistant, "So"));
    assert!(answer.error.as_deref().unwrap().contains("out of memory"));
}

#[test]
fn prompts_wait_for_the_answer_under_way() {
    for (delivery, answers) in [(DeliveryMode::Steer, 2), (DeliveryMode::Queue, 3)] {
        let go = Arc::new(AtomicBool::new(false));
        let server = Server::new(vec![say_after(&go, "First."), say("Next."), say("Last.")]);
        let mut config = config(&server.url);
        config.delivery = delivery;
        let host = Host::with(config);
        host.send(DEFAULT_SESSION, "one").unwrap();
        for text in ["two", "three"] {
            let posted = host.send(DEFAULT_SESSION, text).unwrap();
            assert_eq!(posted.was_idle, Some(false));
        }
        assert_eq!(host.store().get(DEFAULT_SESSION).unwrap().inbox.len(), 2);
        go.store(true, Ordering::Release);
        let conversation = host.settled(DEFAULT_SESSION);
        assert!(conversation.inbox.is_empty());
        let answered = |c: &Conversation| {
            c.messages
                .iter()
                .filter(|m| m.role == Role::Assistant)
                .count()
        };
        assert_eq!(answered(&conversation), answers, "{delivery:?}");
        server.next();
        let next = server.next();
        let last = next.messages().last().unwrap()["content"].as_str().unwrap();
        assert_eq!(
            last,
            match delivery {
                DeliveryMode::Steer => "two\n\nthree",
                DeliveryMode::Queue => "two",
            }
        );
    }
}

#[test]
fn undo_takes_a_prompt_and_its_answer_back() {
    let server = Server::new(vec![say("Kept."), say("Gone.")]);
    let host = Host::new(&server);
    host.send(DEFAULT_SESSION, "keep").unwrap();
    host.settled(DEFAULT_SESSION);
    let posted = host.send(DEFAULT_SESSION, "undo me").unwrap();
    host.settled(DEFAULT_SESSION);
    assert_eq!(host.undo(DEFAULT_SESSION, &posted), crate::Undone::Reverted);
    let conversation = host.settled(DEFAULT_SESSION);
    assert_eq!(
        said(&conversation),
        [(Role::User, "keep"), (Role::Assistant, "Kept.")]
    );
    assert_eq!(conversation.revert, None);
}

#[test]
fn undo_stops_an_answer_under_way_and_withdraws_one_not_begun() {
    let never = Arc::new(AtomicBool::new(false));
    let server = Server::new(vec![say_after(&never, "")]);
    let host = Host::new(&server);
    let first = host.send(DEFAULT_SESSION, "long one").unwrap();
    let waiting = host.send(DEFAULT_SESSION, "waits").unwrap();
    assert_eq!(
        host.undo(DEFAULT_SESSION, &waiting),
        crate::Undone::Withdrawn
    );
    assert_eq!(host.undo(DEFAULT_SESSION, &first), crate::Undone::Reverted);
    let conversation = host.settled(DEFAULT_SESSION);
    assert!(conversation.messages.is_empty() && conversation.inbox.is_empty());
    never.store(true, Ordering::Release);
}

#[test]
fn an_image_is_sent_as_one_and_only_the_newest_are_kept() {
    let server = Server::new((0..6).map(|_| say("Seen.")).collect());
    let host = Host::new(&server);
    std::fs::create_dir_all(&host.root).unwrap();
    let png = host.root.join("shot.png");
    std::fs::write(&png, b"\x89PNG not really").unwrap();
    for n in 0..6 {
        host.run(|| opencode::send_image_to_session(DEFAULT_SESSION, &format!("shot {n}"), &png))
            .unwrap();
        host.settled(DEFAULT_SESSION);
    }
    let first = server.next();
    let parts = first.messages()[1]["content"].as_array().unwrap();
    assert_eq!(parts[0], json!({ "type": "text", "text": "shot 0" }));
    assert_eq!(
        parts[1]["image_url"]["url"],
        format!(
            "data:image/png;base64,{}",
            opencode::base64(b"\x89PNG not really")
        )
    );
    let last = std::iter::from_fn(|| server.seen.try_recv().ok())
        .last()
        .unwrap();
    let images = last.body.to_string().matches("image_url\":{").count();
    assert_eq!(images, store::KEEP_IMAGES);
    assert!(last.body.to_string().contains("attached here earlier"));
    let files = host.store().folder(DEFAULT_SESSION).join("files");
    assert_eq!(
        std::fs::read_dir(files).unwrap().count(),
        store::KEEP_IMAGES
    );
    let saved =
        std::fs::read_to_string(host.store().folder(DEFAULT_SESSION).join("session.json")).unwrap();
    assert!(!saved.contains("base64"), "images stay out of the messages");
}

#[test]
fn a_removed_conversation_stays_removed() {
    let go = Arc::new(AtomicBool::new(false));
    let server = Server::new(vec![say_after(&go, "Late.")]);
    let host = Host::new(&server);
    let made = host.store().create("Short", None).unwrap();
    host.send(&made.id, "Hi").unwrap();
    host.store().remove(&made.id).unwrap();
    go.store(true, Ordering::Release);
    let until = Instant::now() + Duration::from_secs(5);
    while !turns::active(&host.store()).is_empty() {
        assert!(Instant::now() < until);
        std::thread::sleep(Duration::from_millis(5));
    }
    assert!(!host.store().folder(&made.id).exists());
}

#[test]
fn nothing_of_this_runs_on_the_default_backend() {
    let mut config = config("http://127.0.0.1:9/v1");
    config.agent_backend = AgentBackend::default();
    config.agent_host = Some("workstation".into());
    let host = Host::with(config);
    host.run(|| {
        assert!(!selected());
        assert_eq!(opencode::agent_host().as_deref(), Some("workstation"));
    });
    // And the OpenCode computer isn't asked with this one.
    let mut openai = self::config("http://127.0.0.1:9/v1");
    openai.agent_host = Some("workstation".into());
    assert_eq!(openai.agent_host(), None);
    Host::with(openai).run(|| assert_eq!(opencode::agent_host(), None));
}
