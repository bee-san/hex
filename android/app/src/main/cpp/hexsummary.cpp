#include <jni.h>

#include <atomic>
#include <string>
#include <vector>

#include "llama.h"

// "Compact this": Gemma 4 E2B through llama.cpp, on the CPU only, from the file ModelStore verified, writes a
// dictation as the shorter message its speaker would send (the prompt is CompactPrompt.kt). The library is loaded the
// first time a dictation asks for one.

// The summary the person discarded, by MicCapture's job number, as in hexspeech.cpp.
static std::atomic<jlong> abandoned{0};

struct Summariser {
    llama_model *model = nullptr;
    int threads = 4;
};

extern "C" JNIEXPORT jlong JNICALL
Java_ly_anoma_hex_speech_Summary_load(JNIEnv *env, jobject, jstring file, jint threads) {
    static const bool quiet = [] { llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr); llama_backend_init(); return true; }();
    (void) quiet;
    const char *path = env->GetStringUTFChars(file, nullptr);
    if (!path) return 0;
    llama_model_params params = llama_model_default_params();
    params.n_gpu_layers = 0;
    llama_model *model = llama_model_load_from_file(path, params);
    env->ReleaseStringUTFChars(file, path);
    if (!model) return 0;
    auto *s = new Summariser{model, threads};
    return reinterpret_cast<jlong>(s);
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_Summary_free(JNIEnv *, jobject, jlong handle) {
    auto *s = reinterpret_cast<Summariser *>(handle);
    if (!s) return;
    llama_model_free(s->model);
    delete s;
}

extern "C" JNIEXPORT void JNICALL
Java_ly_anoma_hex_speech_Summary_abort(JNIEnv *, jobject, jlong job) { abandoned.store(job); }

static std::string piece(const llama_vocab *vocab, llama_token token) {
    char buffer[256];
    const int n = llama_token_to_piece(vocab, token, buffer, sizeof(buffer), 0, false);
    return n > 0 ? std::string(buffer, n) : std::string();
}

// The answer to [prompt], written as Gemma's own turn (UTF-8 bytes), or null when it failed or was discarded.
extern "C" JNIEXPORT jbyteArray JNICALL
Java_ly_anoma_hex_speech_Summary_generate(JNIEnv *env, jobject, jlong handle, jbyteArray prompt, jint most, jlong job) {
    auto *s = reinterpret_cast<Summariser *>(handle);
    if (!s || !prompt) return nullptr;
    const jsize length = env->GetArrayLength(prompt);
    std::string text(static_cast<size_t>(length), '\0');
    env->GetByteArrayRegion(prompt, 0, length, reinterpret_cast<jbyte *>(text.data()));

    const llama_vocab *vocab = llama_model_get_vocab(s->model);
    const int needed = -llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), nullptr, 0, true, true);
    if (needed <= 0) return nullptr;
    std::vector<llama_token> tokens(static_cast<size_t>(needed));
    if (llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), tokens.data(), needed, true, true) < 0) return nullptr;

    llama_context_params params = llama_context_default_params();
    params.n_ctx = static_cast<uint32_t>(needed + most + 16);
    params.n_batch = static_cast<uint32_t>(needed);
    params.n_threads = s->threads;
    params.n_threads_batch = s->threads;
    params.no_perf = true;
    llama_context *ctx = llama_init_from_model(s->model, params);
    if (!ctx) return nullptr;
    llama_set_abort_callback(ctx, [](void *mine) { return abandoned.load() == *static_cast<const jlong *>(mine); }, &job);
    llama_sampler *sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(sampler, llama_sampler_init_greedy());

    std::string answer;
    bool ok = true;
    llama_token next = 0;
    llama_batch batch = llama_batch_get_one(tokens.data(), static_cast<int32_t>(tokens.size()));
    for (int i = 0; i < most; i++) {
        if (llama_decode(ctx, batch) != 0) { ok = false; break; }
        next = llama_sampler_sample(sampler, ctx, -1);
        if (llama_vocab_is_eog(vocab, next)) break;
        answer += piece(vocab, next);
        batch = llama_batch_get_one(&next, 1);
    }
    llama_sampler_free(sampler);
    llama_free(ctx);
    if (!ok || abandoned.load() == job) return nullptr;
    jbyteArray out = env->NewByteArray(static_cast<jsize>(answer.size()));
    if (out) env->SetByteArrayRegion(out, 0, static_cast<jsize>(answer.size()), reinterpret_cast<const jbyte *>(answer.data()));
    return out;
}
