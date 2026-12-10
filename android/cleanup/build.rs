//! Copies `is_technical_kebab` and the word lists it reads out of desktop Hex's screen_vocabulary.rs, which the cleanup
//! step asks about hyphenated names; the rest of that file reads the screen, which a phone keyboard has no use for.
use std::{env, fs, path::PathBuf};

fn main() {
    let source = PathBuf::from("../../src/dictation/screen_vocabulary.rs");
    println!("cargo:rerun-if-changed={}", source.display());
    let text = fs::read_to_string(&source).expect("desktop Hex's screen_vocabulary.rs");
    let start = text.find("const KEBAB_PREFIX_STOPLIST").expect("KEBAB_PREFIX_STOPLIST");
    let function = text.find("pub(crate) fn is_technical_kebab").expect("is_technical_kebab");
    let end = function + text[function..].find("\n}\n").expect("is_technical_kebab's end") + 3;
    let max = text.find("const MAX_CHARS").expect("MAX_CHARS");
    let max_line = &text[max..max + text[max..].find('\n').unwrap() + 1];
    let out = PathBuf::from(env::var("OUT_DIR").unwrap()).join("kebab.rs");
    fs::write(out, format!("{max_line}{}", &text[start..end])).unwrap();
}
