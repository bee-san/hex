# Agent Backends

Hex asks an agent for three things: mode rewrites, meeting notes, and answers to
what Annotate and dictation send into a session. OpenCode answers them by default
([`opencode-compatibility.md`](opencode-compatibility.md)). Any endpoint that speaks
OpenAI's `POST /chat/completions` can stand in for it: OpenAI, OpenRouter, Ollama,
llama.cpp, vLLM, LM Studio, and the like.

One backend is in use at a time. Nothing falls back from one to the other, and
settings chosen for one (its host, its models) stay saved while the other is on.

## Setting it up

```sh
hex settings set capture.routing.agent_api_base_url http://localhost:11434/v1
hex settings set capture.routing.agent_model qwen3:8b
hex settings set capture.routing.agent_backend openai
hex agent status
```

`hex settings set capture.routing.agent_backend opencode` goes back.

| Server | `agent_api_base_url` | `agent_model`, for example | Key |
| --- | --- | --- | --- |
| OpenAI | `https://api.openai.com/v1` | `gpt-5.4-mini` | yes |
| OpenRouter | `https://openrouter.ai/api/v1` | `anthropic/claude-haiku-4.5` | yes |
| Ollama | `http://localhost:11434/v1` | `qwen3:8b` | no |
| LM Studio | `http://localhost:1234/v1` | as `hex agent models` lists it | no |
| llama.cpp (`llama-server`) | `http://localhost:8080/v1` | not needed: it lists one | no |
| vLLM | `http://localhost:8000/v1` | not needed: it lists one | if started with one |

A base URL without a path gets `/v1`. One pasted with `/chat/completions` or
`/models` on the end loses it.

Plain `http://` is used only for this computer and its own networks (loopback,
private, link-local, and `100.64.0.0/10`, which Tailscale uses). Anything else needs
`https://`, which goes through `src/net`: the platform's trusted roots and the
computer's proxy. Redirects are not followed, so the key goes only where it was set.

### The key

```sh
pbpaste | hex agent key        # macOS; any command that prints the key will do
hex agent key --clear
```

`hex agent key` keeps it in `annotation-router/agent-key` in Hex's application data
(0600), sent as `Authorization: Bearer`. Settings never hold a key: `hex settings`
shows them, and `settings.json` is often kept in dotfiles. To keep the key in an
environment variable instead, name it with `capture.routing.agent_api_key_env`; Hex
has to be started where that variable is set, which an app opened from the Dock or
Start menu often isn't.

Keys never reach logs, diagnostics, errors, or `hex agent status`, which says only
where the key comes from.

## Settings

| `hex settings` key | In `capture.routing` and Scrawl's `config.json` | Environment |
| --- | --- | --- |
| `capture.routing.agent_backend` (`opencode`, `openai`) | `agentBackend` | `HEX_AGENT_BACKEND` |
| `capture.routing.agent_api_base_url` | `agentApiBaseUrl` | `HEX_AGENT_API_URL` |
| `capture.routing.agent_api_key_env` | `agentApiKeyEnv` | |
| none: `hex agent key` | `agentApiKey` (Scrawl's file only; Hex drops it) | `HEX_AGENT_API_KEY` |
| `capture.routing.agent_model` | `agentModel` | `HEX_AGENT_MODEL` |

The environment wins over settings. For the key: `HEX_AGENT_API_KEY`, then the
variable `agent_api_key_env` names, then the saved one.

With no `agent_model`, the only model the endpoint lists is used. When it lists
several, Hex asks for one to be set rather than guess at a paid one. A mode or
Meetings can name another in its model picker, saved as `agent-api/<model>`.

`DisableOpenCodeProcessing` ([`admin.md`](../site/public/docs/admin.md)) turns off
this backend too.

## Conversations

An endpoint keeps nothing between requests, so Hex keeps the conversations:
`annotation-router/sessions/<id>/session.json` (0600), with the images sent into them
beside it. The router sees each as it would an OpenCode session, so routing rules,
suggestions, Send to…, and Undo work on them. There is always one, called Hex.

```sh
hex agent sessions
hex agent new "Landing page" --directory ~/code/site
hex agent show                 # the last one used; or give its id
hex agent remove <id>
```

The answers are read with `hex agent show`; the window has no place for them yet.
`--directory` is what Annotate matches a page's dev server or a terminal's folder to.

Each request carries a short system message, then the newest 40 messages (at most
120,000 characters) with the images of the newest 4 that had any. A conversation
keeps its newest 1,000 messages.

## What differs from OpenCode

| OpenCode | Here |
| --- | --- |
| An agent with tools reads the capture's folder, edits files, runs commands | The model sees the words and the contact sheet, and answers in text. It is told that it can't open paths |
| Steer: read between the steps of the turn under way | There are no steps. Steered prompts wait for the answer to end, then go together |
| Queue: each prompt gets a turn, in order | The same |
| Interrupt | Closes the connection, and keeps what had arrived, marked `stopped` |
| Undo: withdraw, or revert the turn and its file edits | Withdraws, or removes the prompt and its answer from the conversation. There are no file edits to revert |
| Child sessions | None |
| Archived and viewed sessions | None; `hex agent remove` deletes |
| Sessions on another computer (`agent_host`, over SSH) | Not used: the base URL says where the server is |
| Thinking variants | None. A `<think>` block at the head of an answer is left out |
| Hex's ranked automatic rewrite model | None: `agent_model` |
| OpenCode's history, as a hint for which session wrote a file | None |
| Labs › Voice remote's session switching | Off: it opens sessions in OpenCode's own window |

Jev routing is separate from the backend. It is off by default, and with it on still
asks OpenCode's gateway with an OpenCode key.

An answer under way when Hex quits is lost; its prompt stays in the conversation and
goes again with the next one.

## Wire contract

`crates/router/src/openai/`:

- `GET {base}/models` fills the pickers. Embedding, speech, image, and moderation
  models are left out by name, since the list says nothing else about them. It is
  optional: with `agent_model` set, a 404, 405, or 501 leaves that model alone.
- `POST {base}/chat/completions` sends `model`, `messages`, and `"stream": true`, and
  nothing else, since servers refuse parameters they don't know. The answer may be
  server-sent events, ended by `[DONE]` or a `finish_reason`, or one JSON body.
- A 400, 422, or 501 about streaming is asked again without it. A refusal about images
  is asked again without them, and one about system messages with that message joined
  to the first prompt.
- A stream that ends with neither `[DONE]` nor a `finish_reason` is an error: part of
  an answer never passes for all of it. So is `length` for a rewrite or notes; a
  conversation keeps the text and says so.
- Answers are bounded to 16 MiB. Every wait observes the caller's deadline and
  cancellation. An answer in a conversation may take 10 minutes.
- A send waits up to 8 s for the endpoint to begin answering. A refusal or an
  unreachable server within that fails the send and leaves the conversation as it was:
  400, 401, 403, and 404 for good, anything else retried as for OpenCode. A slower
  server (Ollama loading a model) goes on by itself, and a later failure is kept in the
  conversation.

`crates/router/src/openai/tests.rs` covers these against a server in the test's own
process. Keep it that way: no live endpoint and no real key.
