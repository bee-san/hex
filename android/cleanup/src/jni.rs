//! What the app calls (`ly.anoma.hex.speech.Cleanup`): clean a dictation, warm the model, free it.
use jni::JNIEnv;
use jni::objects::{JClass, JObjectArray, JString};
use jni::sys::{jboolean, jint, jstring};

use crate::app_settings::DictationStyle;
use crate::dictation::cleanup;
use crate::transcription::models::TranscriptionModelId;

/// Points the tagger at the folder the app unpacked the model into. The folder is the same for the whole process.
fn use_folder(env: &mut JNIEnv, folder: &JString) {
    static SET: std::sync::Once = std::sync::Once::new();
    let Ok(folder) = env.get_string(folder).map(String::from) else { return };
    // SAFETY: set once, before the tagger's thread first reads it.
    SET.call_once(|| unsafe { std::env::set_var("HEX_CLEANUP_MODEL_DIR", folder) });
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ly_anoma_hex_speech_Cleanup_warm(mut env: JNIEnv, _: JClass, folder: JString) {
    use_folder(&mut env, &folder);
    let _ = std::panic::catch_unwind(cleanup::warm);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_ly_anoma_hex_speech_Cleanup_release(_: JNIEnv, _: JClass) {
    let _ = std::panic::catch_unwind(cleanup::release);
}

/// The dictation cleaned, or exactly as heard when the model is missing, late or fails. [model]: 0 Cohere Transcribe 2
/// Nano, 1 Parakeet, 2 Whisper.
#[unsafe(no_mangle)]
pub extern "system" fn Java_ly_anoma_hex_speech_Cleanup_clean<'a>(
    mut env: JNIEnv<'a>,
    _: JClass,
    folder: JString,
    text: JString,
    words: JObjectArray,
    casual: jboolean,
    model: jint,
) -> jstring {
    use_folder(&mut env, &folder);
    let Ok(heard) = env.get_string(&text).map(String::from) else { return std::ptr::null_mut() };
    let mut terms = Vec::new();
    if let Ok(count) = env.get_array_length(&words) {
        for i in 0..count {
            let Ok(item) = env.get_object_array_element(&words, i) else { continue };
            if let Ok(term) = env.get_string(&JString::from(item)) {
                terms.push(String::from(term));
            }
        }
    }
    let model = match model {
        0 => TranscriptionModelId::CohereTranscribe2Nano,
        1 => TranscriptionModelId::ParakeetV2,
        _ => TranscriptionModelId::Whisper,
    };
    let style = if casual != 0 { DictationStyle::Casual } else { DictationStyle::Polished };
    let cleaned = std::panic::catch_unwind(|| cleanup::clean(&heard, model, style, &terms).0).unwrap_or(heard);
    env.new_string(cleaned).map(|s| s.into_raw()).unwrap_or(std::ptr::null_mut())
}
