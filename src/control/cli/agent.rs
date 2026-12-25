//! `hex agent`: the agent API in place of OpenCode, and the conversations it
//! leaves here since the endpoint keeps none (docs/agent-backends.md). Runs
//! in this process, with Hex running or not. A running Hex alone adds to a
//! conversation; these commands read them, start new ones, and remove them.

use std::io::{IsTerminal, Read};
use std::path::PathBuf;
use std::sync::atomic::AtomicBool;
use std::time::Duration;

use clap::Subcommand;
use color_eyre::eyre::{Result, WrapErr, ensure, eyre};
use scrawl_capture::openai::store::{Conversation, DEFAULT_SESSION, Role, Store};
use scrawl_capture::openai::{Endpoint, Patience};
use scrawl_capture::{AgentBackend, RouterConfig, Secret};
use serde_json::{Value, json};

use super::{CONTROL_VERSION, Output, report};
use crate::desktop::agent_api;

const DEADLINE: Duration = Duration::from_secs(10);

#[derive(Subcommand, Debug)]
pub enum AgentCommand {
    /// Show which agent backend is set, and whether an agent API answers.
    Status {
        #[command(flatten)]
        output: Output,
    },
    /// List the models the agent API offers.
    Models {
        #[command(flatten)]
        output: Output,
    },
    /// Save the agent API's key, read from standard input.
    ///
    /// Kept in a file only you can read, never in settings.json:
    /// `pbpaste | hex agent key`.
    Key {
        /// Forget the saved key instead.
        #[arg(long)]
        clear: bool,
    },
    /// List the conversations kept for the agent API, newest first.
    Sessions {
        #[command(flatten)]
        output: Output,
    },
    /// Print a conversation: the last one used unless given.
    Show {
        /// A session id from `hex agent sessions`.
        session: Option<String>,
        #[command(flatten)]
        output: Output,
    },
    /// Start a conversation captures and dictations can go to.
    New {
        title: String,
        /// The project folder it is about, which Annotate matches pages and
        /// terminals to.
        #[arg(long)]
        directory: Option<PathBuf>,
        #[command(flatten)]
        output: Output,
    },
    /// Delete a conversation and its images.
    Remove { session: String },
}

pub(super) fn run(command: AgentCommand) -> u8 {
    report(carry_out(command))
}

fn carry_out(command: AgentCommand) -> Result<()> {
    if let AgentCommand::Key { clear } = command {
        return key(clear);
    }
    let settings = crate::app_settings::AppSettings::read().unwrap_or_default();
    let config = agent_api::router_config(&settings.capture);
    if let AgentCommand::Status { output } = command {
        return status(&config, output);
    }
    ensure!(
        config.agent_backend == AgentBackend::OpenAi,
        "the agent backend is OpenCode, which keeps its own sessions and models; for an \
         OpenAI-compatible API, `hex settings set capture.routing.agent_backend openai`"
    );
    match command {
        AgentCommand::Models { output } => {
            let endpoint = agent_api::endpoint_of(&config)?;
            let models = models(&endpoint)?;
            if output.json {
                return print_json("models", json!(models));
            }
            for model in models {
                println!("{}", plain(&model));
            }
            Ok(())
        }
        AgentCommand::Sessions { output } => {
            let sessions = store()?.list().map_err(|error| eyre!("{error:#}"))?;
            if output.json {
                let sessions: Vec<Value> = sessions.iter().map(summary).collect();
                return print_json("sessions", json!(sessions));
            }
            for session in sessions {
                let folder = session.directory.as_deref().unwrap_or_default();
                let line = format!("{}  {}  {folder}", session.id, session.title);
                println!("{}", plain(line.trim_end()));
            }
            Ok(())
        }
        AgentCommand::Show { session, output } => {
            let store = store()?;
            let conversation = match session {
                Some(id) => store.get(&id),
                None => store.list().map(|mut all| all.swap_remove(0)),
            }
            .map_err(|error| eyre!("{error:#}"))?;
            if output.json {
                return print_json("session", serde_json::to_value(&conversation)?);
            }
            print!("{}", transcript(&conversation));
            Ok(())
        }
        AgentCommand::New {
            title,
            directory,
            output,
        } => {
            let directory = directory
                .map(|folder| {
                    ensure!(folder.is_dir(), "no folder at {}", folder.display());
                    Ok(std::path::absolute(&folder)?)
                })
                .transpose()?;
            let made = store()?
                .create(&title, directory.as_deref())
                .map_err(|error| eyre!("{error:#}"))?;
            if output.json {
                return print_json("session", summary(&made));
            }
            println!("{}", made.id);
            Ok(())
        }
        AgentCommand::Remove { session } => {
            store()?
                .remove(&session)
                .map_err(|error| eyre!("{error:#}"))?;
            println!("Removed {session}");
            Ok(())
        }
        AgentCommand::Key { .. } | AgentCommand::Status { .. } => unreachable!("handled above"),
    }
}

fn store() -> Result<Store> {
    crate::capture_host::routing::router()
        .dirs()
        .sessions
        .clone()
        .map(Store::new)
        .ok_or_else(|| eyre!("no folder for conversations"))
}

fn models(endpoint: &Endpoint) -> Result<Vec<String>> {
    let never = AtomicBool::new(false);
    endpoint
        .models(Patience::new(DEADLINE, &never))
        .map_err(|error| eyre!("{error:#}"))
}

fn key(clear: bool) -> Result<()> {
    if clear {
        agent_api::save_key(None)?;
        println!("Forgot the agent API key");
        return Ok(());
    }
    let mut stdin = std::io::stdin().lock();
    ensure!(
        !stdin.is_terminal(),
        "pipe the key in, so it stays out of the shell's history: `pbpaste | hex agent key`"
    );
    let mut text = String::new();
    stdin
        .by_ref()
        .take(16 * 1024)
        .read_to_string(&mut text)
        .wrap_err("couldn't read the key")?;
    let text = text.trim();
    ensure!(
        !text.is_empty() && text.bytes().all(|byte| byte.is_ascii_graphic()),
        "expected one key and nothing else"
    );
    agent_api::save_key(Some(&Secret::new(text)))?;
    println!("Saved the agent API key");
    Ok(())
}

fn status(config: &RouterConfig, output: Output) -> Result<()> {
    if config.agent_backend == AgentBackend::OpenCode {
        if output.json {
            return print_json("agent", json!({ "backend": "opencode" }));
        }
        println!("OpenCode");
        return Ok(());
    }
    // Where the key comes from, never the key.
    let key = match (&config.agent_api_key_env, &config.agent_api_key) {
        (Some(name), _) if std::env::var_os(name).is_some_and(|key| !key.is_empty()) => {
            format!("from {name}")
        }
        (_, Some(_)) => "set".to_owned(),
        (Some(name), None) => format!("{name} isn't set"),
        (None, None) => "none".to_owned(),
    };
    let models = agent_api::endpoint_of(config).and_then(|endpoint| models(&endpoint));
    let answers = match &models {
        Ok(models) => format!("yes, with {} models", models.len()),
        Err(error) => format!("no: {error:#}"),
    };
    if output.json {
        return print_json(
            "agent",
            json!({
                "backend": "openai",
                "baseUrl": config.agent_api_base_url,
                "model": config.agent_model,
                "key": key,
                "answers": models.is_ok(),
                "error": models.err().map(|error| format!("{error:#}")),
            }),
        );
    }
    let or_none = |text: &Option<String>| text.clone().unwrap_or_else(|| "none".into());
    println!("OpenAI-compatible API");
    println!("URL      {}", or_none(&config.agent_api_base_url));
    println!("Model    {}", or_none(&config.agent_model));
    println!("Key      {key}");
    println!("Answers  {}", plain(&answers));
    Ok(())
}

fn summary(conversation: &Conversation) -> Value {
    json!({
        "id": conversation.id,
        "title": conversation.title,
        "directory": conversation.directory,
        "updated": conversation.updated,
        "messages": conversation.messages.iter().filter(|m| m.role != Role::Idle).count(),
        "waiting": conversation.inbox.len(),
        "default": conversation.id == DEFAULT_SESSION,
    })
}

fn transcript(conversation: &Conversation) -> String {
    let mut text = format!("{} ({})\n", plain(&conversation.title), conversation.id);
    let waiting = conversation.inbox.iter().map(|message| (message, true));
    let said = conversation.messages.iter().map(|message| (message, false));
    for (message, waits) in said.chain(waiting) {
        let who = match message.role {
            Role::User if waits => "You (waiting)",
            Role::User => "You",
            Role::Assistant => message.model.as_deref().unwrap_or("Agent"),
            Role::Idle => continue,
        };
        text.push_str(&format!("\n{}:\n", plain(who)));
        if !message.text.is_empty() {
            text.push_str(&format!("{}\n", plain(&message.text)));
        }
        if !message.images.is_empty() {
            text.push_str(&format!("[images: {}]\n", message.images.len()));
        }
        if let Some(error) = &message.error {
            text.push_str(&format!("[{}]\n", plain(error)));
        }
    }
    text
}

/// `text` without the control characters a model could steer a terminal with.
fn plain(text: &str) -> String {
    text.chars()
        .filter(|c| !c.is_control() || matches!(c, '\n' | '\t'))
        .collect()
}

fn print_json(name: &str, value: Value) -> Result<()> {
    let body = json!({ "version": CONTROL_VERSION, name: value });
    println!("{}", serde_json::to_string_pretty(&body)?);
    Ok(())
}

#[cfg(test)]
mod tests {
    use scrawl_capture::openai::store::Message;

    use super::*;

    #[test]
    fn a_conversation_prints_who_said_what_and_no_escapes() {
        let message = |role, text: &str| Message {
            role,
            text: text.into(),
            ..Message::default()
        };
        let conversation = Conversation {
            id: DEFAULT_SESSION.into(),
            title: "Hex".into(),
            messages: vec![
                message(Role::User, "Hi"),
                Message {
                    model: Some("qwen3:8b".into()),
                    error: Some("stopped".into()),
                    ..message(Role::Assistant, "Hello\u{1b}[2J\nthere")
                },
                message(Role::Idle, ""),
            ],
            inbox: vec![message(Role::User, "Next")],
            ..Conversation::default()
        };
        assert_eq!(
            transcript(&conversation),
            "Hex (ses_hex)\n\nYou:\nHi\n\nqwen3:8b:\nHello[2J\nthere\n[stopped]\n\nYou (waiting):\nNext\n"
        );
        assert_eq!(summary(&conversation)["messages"], 2);
    }
}
