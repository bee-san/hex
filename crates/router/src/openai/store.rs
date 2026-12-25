//! The conversations the `openai` backend keeps, since its endpoint keeps none: a folder each,
//! `<id>/session.json` (0600) beside the images sent into it (`files/`). Only the running host
//! changes one ([`super::turns`]); a reader (`hex agent`) sees each write whole or not at all.

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use anyhow::{Context, Result, ensure};
use serde::{Deserialize, Serialize};

use super::refusal;
use crate::config::DeliveryMode;
use crate::util::now_epoch_ms;

/// The conversation there always is, so a first capture has somewhere to go.
pub const DEFAULT_SESSION: &str = "ses_hex";
const DEFAULT_TITLE: &str = "Hex";
const FILE: &str = "session.json";
const FILES: &str = "files";
/// Messages kept of one conversation; the oldest go first.
const KEEP_MESSAGES: usize = 1000;
/// The newest messages whose images are kept, to be sent again with what follows them.
pub(super) const KEEP_IMAGES: usize = 4;

/// One conversation, as saved.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Conversation {
    pub id: String,
    pub title: String,
    /// The project folder it is about, which routing matches a capture's page or terminal to.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub directory: Option<String>,
    /// Epoch ms, as every time here.
    pub created: u64,
    pub updated: u64,
    /// The message a revert is staged to; the next prompt or a commit removes it and all after.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub revert: Option<String>,
    /// Prompts waiting for the answer under way to end.
    pub inbox: Vec<Message>,
    pub messages: Vec<Message>,
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Role {
    #[default]
    User,
    Assistant,
    /// Not said by anyone: an answer ended here, so what follows begins a turn of its own.
    Idle,
}

impl Role {
    pub fn label(self) -> &'static str {
        match self {
            Self::User => "user",
            Self::Assistant => "assistant",
            Self::Idle => "idle",
        }
    }
}

#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Message {
    pub id: String,
    pub role: Role,
    pub text: String,
    pub at: u64,
    /// How a prompt was sent.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub delivery: Option<DeliveryMode>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub images: Vec<Image>,
    /// The model that answered.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub model: Option<String>,
    /// Why an answer is missing or stops short.
    #[serde(skip_serializing_if = "Option::is_none")]
    pub error: Option<String>,
}

impl Message {
    pub(super) fn new(role: Role, text: impl Into<String>) -> Self {
        Self {
            id: unique("msg"),
            role,
            text: text.into(),
            at: now_epoch_ms(),
            ..Self::default()
        }
    }
}

/// An image in a conversation's `files` folder. Only the newest are kept there.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct Image {
    pub file: String,
    pub mime: String,
}

/// `<prefix>_<ms><pid><n>`: later ones sort later within a process.
fn unique(prefix: &str) -> String {
    static COUNT: AtomicU64 = AtomicU64::new(0);
    let n = COUNT.fetch_add(1, Ordering::Relaxed) & 0xffff;
    format!(
        "{prefix}_{:011x}{:x}{n:04x}",
        now_epoch_ms(),
        std::process::id()
    )
}

/// A session ID that is safe as a folder's name.
fn valid_id(id: &str) -> bool {
    id.len() <= 96
        && id.strip_prefix("ses_").is_some_and(|rest| {
            !rest.is_empty()
                && rest
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
        })
}

/// The folder of conversations.
#[derive(Clone, Debug)]
pub struct Store {
    root: PathBuf,
}

impl Store {
    pub fn new(root: PathBuf) -> Self {
        Self { root }
    }

    /// The store of the router in force on this thread.
    pub(super) fn current() -> Result<Self> {
        crate::env::get()
            .dirs
            .sessions
            .clone()
            .map(Self::new)
            .context("no folder for conversations")
    }

    pub(super) fn folder(&self, id: &str) -> PathBuf {
        self.root.join(id)
    }

    /// Every conversation, the one last written to first. The default one is always there; its
    /// first prompt saves it.
    pub fn list(&self) -> Result<Vec<Conversation>> {
        let entries = match std::fs::read_dir(&self.root) {
            Ok(entries) => entries,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                return Ok(vec![default_conversation()]);
            }
            Err(error) => return Err(error).context("Could not read the conversations"),
        };
        let mut found: Vec<Conversation> = entries
            .flatten()
            .filter_map(|entry| {
                let id = entry.file_name().into_string().ok()?;
                match self.read(&id) {
                    Ok(conversation) => conversation,
                    Err(error) => {
                        crate::env::log(format!("agent: skipping a conversation: {error:#}"));
                        None
                    }
                }
            })
            .collect();
        if found.iter().all(|found| found.id != DEFAULT_SESSION) {
            found.push(default_conversation());
        }
        found.sort_by(|a, b| b.updated.cmp(&a.updated).then_with(|| a.id.cmp(&b.id)));
        Ok(found)
    }

    /// The conversation `id`; a 404 when there is none.
    pub fn get(&self, id: &str) -> Result<Conversation> {
        match self.read(id)? {
            Some(conversation) => Ok(conversation),
            None if id == DEFAULT_SESSION => Ok(default_conversation()),
            None => Err(refusal(404, format!("Session not found: {id}"))),
        }
    }

    fn read(&self, id: &str) -> Result<Option<Conversation>> {
        if !valid_id(id) {
            return Ok(None);
        }
        let bytes = match std::fs::read(self.folder(id).join(FILE)) {
            Ok(bytes) => bytes,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(None),
            Err(error) => return Err(error).with_context(|| format!("Could not read {id}")),
        };
        let mut conversation: Conversation =
            serde_json::from_slice(&bytes).with_context(|| format!("{id} isn't readable"))?;
        // The folder names it, whatever a copied file says.
        id.clone_into(&mut conversation.id);
        Ok(Some(conversation))
    }

    /// Starts a conversation called `title`, about `directory` when given.
    pub fn create(&self, title: &str, directory: Option<&Path>) -> Result<Conversation> {
        let title = title.trim();
        ensure!(!title.is_empty(), "a conversation needs a title");
        let now = now_epoch_ms();
        let conversation = Conversation {
            id: unique("ses"),
            title: title.to_owned(),
            directory: directory.map(|dir| dir.display().to_string()),
            created: now,
            updated: now,
            ..Conversation::default()
        };
        self.save(&conversation)?;
        Ok(conversation)
    }

    /// Deletes the conversation `id` and its images. An answer under way for it is dropped.
    pub fn remove(&self, id: &str) -> Result<()> {
        ensure!(
            self.read(id)?.is_some(),
            refusal(404, format!("Session not found: {id}"))
        );
        std::fs::remove_dir_all(self.folder(id)).with_context(|| format!("Could not remove {id}"))
    }

    /// Whether `id` was ever saved.
    pub(super) fn saved(&self, id: &str) -> bool {
        self.folder(id).join(FILE).is_file()
    }

    pub(super) fn save(&self, conversation: &Conversation) -> Result<()> {
        let folder = self.folder(&conversation.id);
        private_folder(&self.root)?;
        private_folder(&folder)?;
        let mut kept = conversation.clone();
        let extra = kept.messages.len().saturating_sub(KEEP_MESSAGES);
        kept.messages.drain(..extra);
        crate::bundle::replace_private(&folder.join(FILE), &serde_json::to_vec_pretty(&kept)?)
            .with_context(|| format!("Could not save {}", conversation.id))
    }

    /// Saves an image sent with `message`.
    pub(super) fn add_image(
        &self,
        id: &str,
        message: &mut Message,
        mime: &str,
        bytes: &[u8],
    ) -> Result<()> {
        let folder = self.folder(id).join(FILES);
        for folder in [&self.root, &self.folder(id), &folder] {
            private_folder(folder)?;
        }
        let extension = match mime {
            "image/jpeg" => "jpg",
            "image/webp" => "webp",
            "image/gif" => "gif",
            _ => "png",
        };
        let file = format!("{}-{}.{extension}", message.id, message.images.len() + 1);
        crate::bundle::replace_private(&folder.join(&file), bytes)
            .context("Could not save an image")?;
        message.images.push(Image {
            file,
            mime: mime.to_owned(),
        });
        Ok(())
    }

    /// Where an image of `id` is kept, while it is.
    pub fn image(&self, id: &str, image: &Image) -> Option<PathBuf> {
        let name = Path::new(&image.file).file_name()?;
        Some(self.folder(id).join(FILES).join(name)).filter(|path| path.is_file())
    }

    /// Deletes the images of `conversation` that will never be sent again.
    pub(super) fn drop_old_images(&self, conversation: &Conversation) {
        let kept: Vec<&str> = conversation
            .inbox
            .iter()
            .chain(
                conversation
                    .messages
                    .iter()
                    .rev()
                    .filter(|message| !message.images.is_empty())
                    .take(KEEP_IMAGES),
            )
            .flat_map(|message| &message.images)
            .map(|image| image.file.as_str())
            .collect();
        let folder = self.folder(&conversation.id).join(FILES);
        for entry in std::fs::read_dir(folder).into_iter().flatten().flatten() {
            if !entry
                .file_name()
                .to_str()
                .is_some_and(|name| kept.contains(&name))
            {
                let _ = std::fs::remove_file(entry.path());
            }
        }
    }
}

fn default_conversation() -> Conversation {
    Conversation {
        id: DEFAULT_SESSION.to_owned(),
        title: DEFAULT_TITLE.to_owned(),
        ..Conversation::default()
    }
}

fn private_folder(path: &Path) -> Result<()> {
    let mut builder = std::fs::DirBuilder::new();
    builder.recursive(true);
    #[cfg(unix)]
    std::os::unix::fs::DirBuilderExt::mode(&mut builder, 0o700);
    builder
        .create(path)
        .context("Could not make a folder for the conversations")
}
