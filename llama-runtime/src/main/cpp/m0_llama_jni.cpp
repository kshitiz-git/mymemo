// Derived from the MIT-licensed llama.cpp Android example. Copyright (c) 2023-2026
// The ggml authors. The full MIT notice is recorded in docs/05-security/LICENSE_REGISTER.md.
#include <android/log.h>
#include <jni.h>
#include <algorithm>
#include <cmath>
#include <memory>
#include <sstream>
#include <string>
#include <unistd.h>
#include <utility>
#include <vector>

#include "chat.h"
#include "common.h"
#include "ggml-backend.h"
#include "llama.h"
#include "prefix_cache.h"
#include "sampling.h"

namespace {

constexpr int kMinThreads = 2;
constexpr int kMaxThreads = 8;
constexpr int kThreadHeadroom = 0;
// The physical micro-batch decides llama.cpp's reserved compute buffer, which holds one logit row
// per micro-batch token. Gemma 3's 262,144-token vocabulary makes that 512 * 262144 * 4 B = 512 MiB
// at n_ubatch 512 — more than the model weights themselves. The value arrives from
// RuntimePolicyEngine; this is only the floor used when a caller passes nothing. n_batch (how many
// tokens one llama_decode call may take) is set equal to it, so there is no second number to keep
// in step, and prompts are decoded in chunks of llama_n_batch() read back from the context.
constexpr int kDefaultMicroBatchSize = 128;
constexpr int kMinContextSize = 256;
constexpr int kMinThreadCount = 2;
constexpr int kMaxThreadCount = 8;

const char *const kStopTags[] = {
    "<end_of_turn>", "<start_of_turn>", "<eos>", "<|im_end|>", "<|endoftext|>"
};

struct Engine {
    llama_model *model = nullptr;
    llama_context *context = nullptr;
    llama_batch batch{};
    bool batchCreated = false;
    common_chat_templates_ptr templates;
    // True for a model whose chat template has a thinking switch (Qwen3, Qwen3.5 and similar).
    // M0's answers are short and token-limited, so such a model is always asked not to think:
    // a thinking block would use up the answer's tokens and reach the reader as text.
    bool templateCanThink = false;
    common_sampler *sampler = nullptr;
    int contextSize = 0;
    // The real n_batch of the context (llama_n_batch), which llama.cpp may have clamped.
    int batchSize = 0;
    bool embeddingMode = false;
    // Streaming generation state. Generation is driven one token per call from Kotlin so the UI can
    // render partial text and stop early; the engine keeps the cursor between those calls.
    bool generating = false;
    std::string pendingUtf8;
    // Mirror of the KV cache for sequence 0: cached[i] is the token whose keys/values sit at
    // position i. It is what lets the next turn keep the prefix it shares with this one. The two
    // are only ever changed together (decodeFrom, reusePrefix, resetCache), and anything that
    // leaves them uncertain clears both.
    llama_tokens cached;
    // What the last successful nativeBeginGeneration read: prompt length, and how many of those
    // tokens were already in the cache. Both 0 until there has been one since the last load.
    int lastPromptTokens = 0;
    int lastReusedTokens = 0;
};

void throwIllegalState(JNIEnv *env, const std::string &message) {
    jclass exception = env->FindClass("java/lang/IllegalStateException");
    if (exception != nullptr) {
        env->ThrowNew(exception, message.c_str());
        env->DeleteLocalRef(exception);
    }
}

std::string jString(JNIEnv *env, jstring value) {
    if (value == nullptr) return {};
    const char *utf8 = env->GetStringUTFChars(value, nullptr);
    if (utf8 == nullptr) return {};
    std::string result(utf8);
    env->ReleaseStringUTFChars(value, utf8);
    return result;
}

void unload(Engine *engine) {
    if (engine == nullptr) return;
    if (engine->sampler != nullptr) {
        common_sampler_free(engine->sampler);
        engine->sampler = nullptr;
    }
    engine->templates.reset();
    if (engine->batchCreated) {
        llama_batch_free(engine->batch);
        engine->batchCreated = false;
    }
    if (engine->context != nullptr) {
        llama_free(engine->context);
        engine->context = nullptr;
    }
    if (engine->model != nullptr) {
        llama_model_free(engine->model);
        engine->model = nullptr;
    }
    engine->contextSize = 0;
    engine->batchSize = 0;
    engine->embeddingMode = false;
    engine->generating = false;
    engine->pendingUtf8.clear();
    engine->cached.clear();
    engine->lastPromptTokens = 0;
    engine->lastReusedTokens = 0;
}

// Empties the KV cache and its mirror together.
void resetCache(Engine *engine) {
    if (engine->context != nullptr) {
        llama_memory_clear(llama_get_memory(engine->context), false);
    }
    engine->cached.clear();
}

/**
 * A token can end in the middle of a multi-byte UTF-8 character — routine for Devanagari and for
 * emoji. Handing that fragment to `NewStringUTF` corrupts the text, so only whole characters are
 * released and the trailing fragment waits for the next token.
 */
size_t completeUtf8Length(const std::string &text) {
    const size_t length = text.size();
    for (size_t back = 0; back < 4 && back < length; ++back) {
        const auto byte = static_cast<unsigned char>(text[length - 1 - back]);
        if ((byte & 0xC0) == 0x80) continue;  // continuation byte, keep walking back
        size_t expected = 1;
        if ((byte & 0xE0) == 0xC0) expected = 2;
        else if ((byte & 0xF0) == 0xE0) expected = 3;
        else if ((byte & 0xF8) == 0xF0) expected = 4;
        return back + 1 >= expected ? length : length - back - 1;
    }
    return length;
}

// Only used when the caller passes 0. RuntimePolicyEngine owns this number on the Kotlin side,
// where the device profile and the first-run benchmark are visible.
int fallbackThreadCount() {
    return std::max(kMinThreadCount, std::min(kMaxThreadCount,
        static_cast<int>(sysconf(_SC_NPROCESSORS_ONLN)) - 1));
}

// Decodes tokens[from..] into the KV cache, which must already hold exactly tokens[0..from). Only
// the final token asks for logits: that is the one the first generated token is sampled from.
bool decodeFrom(Engine *engine, const llama_tokens &tokens, int from) {
    const int total = static_cast<int>(tokens.size());
    for (int start = from; start < total; start += engine->batchSize) {
        const int count = std::min(engine->batchSize, total - start);
        if (start + count > engine->contextSize) return false;
        common_batch_clear(engine->batch);
        for (int offset = 0; offset < count; ++offset) {
            common_batch_add(engine->batch, tokens[start + offset], start + offset, {0},
                             start + offset == total - 1);
        }
        if (llama_decode(engine->context, engine->batch) != 0) return false;
        engine->cached.insert(engine->cached.end(), tokens.begin() + start, tokens.begin() + start + count);
    }
    return true;
}

// Cuts the KV cache back to the longest prefix it shares with `prompt` and returns that length, or
// clears it and returns 0 when keeping any of it would be unsafe. At least one prompt token is
// always left to decode, because only a decode produces the logits the first answer token needs.
int reusePrefix(Engine *engine, const llama_tokens &prompt) {
    const size_t keep = prefix_cache::keepLength(engine->cached, prompt);
    if (keep == 0) {
        resetCache(engine);
        return 0;
    }

    llama_memory_t memory = llama_get_memory(engine->context);
    // The mirror must describe the cache exactly: positions 0..cached.size()-1, nothing else.
    // pos_min is non-zero only for a sliding-window cache that has already dropped old positions
    // (llama.h:793); the next token then needs the last n_swa positions before `keep`, and if they
    // are gone the only correct move is to prefill again.
    const bool consistent = memory != nullptr && prefix_cache::cacheMatches(
        llama_memory_seq_pos_min(memory, 0), llama_memory_seq_pos_max(memory, 0),
        engine->cached.size(), keep, llama_model_n_swa(engine->model));
    // llama_memory_seq_rm returns false when a partial removal is impossible (llama.h:748), as for
    // recurrent models; the tail must really be gone before decoding resumes at position `keep`.
    if (!consistent || !llama_memory_seq_rm(memory, 0, static_cast<llama_pos>(keep), -1)) {
        resetCache(engine);
        return 0;
    }
    engine->cached.resize(keep);
    return static_cast<int>(keep);
}

// Fills the KV cache with `prompt`, decoding only what the cache does not already hold. When a
// reused cache fails to decode, the failure may be the cache's fault, so the whole prompt is
// decoded once more from an empty one before giving up.
bool prefill(Engine *engine, const llama_tokens &prompt, int &reused) {
    reused = reusePrefix(engine, prompt);
    if (decodeFrom(engine, prompt, reused)) return true;
    if (reused > 0) {
        resetCache(engine);
        reused = 0;
        if (decodeFrom(engine, prompt, 0)) return true;
    }
    resetCache(engine);
    return false;
}

// Renders `messages` with the model's own Jinja template, thinking off. Some templates refuse a list
// that holds no user message yet: Qwen3.5 raises "No user query found in messages." for the
// system-prompt-only prefix rendered for every block below, so every answer failed before a token
// (2026-11-25). For such a prefix, `probed` is set and the text returned is what two renders that
// differ only in one following user message have in common: the messages so far plus the opening of
// a user turn. A system prompt is always followed by a user turn, so past + diff still equals the
// full render. Templates that accept the prefix (Qwen3) render exactly as before.
std::string renderJinja(
    Engine *engine,
    const std::vector<common_chat_msg> &messages,
    bool addGenerationPrompt,
    bool &probed
) {
    common_chat_templates_inputs inputs;
    inputs.use_jinja = true;
    inputs.enable_thinking = false;
    inputs.chat_template_kwargs["enable_thinking"] = "false";
    inputs.messages = messages;
    inputs.add_generation_prompt = addGenerationPrompt;
    probed = false;
    const bool hasUser = std::any_of(messages.begin(), messages.end(),
        [](const common_chat_msg &message) { return message.role == "user"; });
    if (hasUser) return common_chat_templates_apply(engine->templates.get(), inputs).prompt;
    try {
        return common_chat_templates_apply(engine->templates.get(), inputs).prompt;
    } catch (const std::exception &) {
        // Falls through to the probe below.
    }
    common_chat_msg probe;
    probe.role = "user";
    probe.content = "a";
    inputs.messages.push_back(probe);
    inputs.add_generation_prompt = false;
    const std::string first = common_chat_templates_apply(engine->templates.get(), inputs).prompt;
    inputs.messages.back().content = "b";
    const std::string second = common_chat_templates_apply(engine->templates.get(), inputs).prompt;
    size_t common = 0;
    while (common < first.size() && common < second.size() && first[common] == second[common]) ++common;
    probed = true;
    return first.substr(0, common);
}

std::string formatMessage(
    Engine *engine,
    std::vector<common_chat_msg> &messages,
    const std::string &role,
    const std::string &content
) {
    common_chat_msg message;
    message.role = role;
    message.content = content;
    const bool userTurn = role == "user";
    std::string formatted;
    if (engine->templateCanThink) {
        // The same diff common_chat_format_single takes, rendered with the model's own Jinja
        // template and thinking off; the legacy renderer has no thinking switch.
        std::string past;
        bool pastProbed = false;
        if (!messages.empty()) past = renderJinja(engine, messages, false, pastProbed);
        std::vector<common_chat_msg> withMessage = messages;
        withMessage.push_back(message);
        bool fullProbed = false;
        const std::string full = renderJinja(engine, withMessage, userTurn, fullProbed);
        if (full.compare(0, past.size(), past) != 0) {
            // Qwen3 renders the last assistant turn with an empty think block and drops it once a
            // user turn follows, so a history block can differ from the full render. Kept as before
            // (cut at the old length); logged so the case is visible. Counts only, never text.
            __android_log_print(ANDROID_LOG_WARN, "M0Llama",
                "M0 template: block does not extend the earlier turns (past=%d full=%d)",
                static_cast<int>(past.size()), static_cast<int>(full.size()));
        }
        // The extra newline mirrors common_chat_format_single for a past that ends a turn; a probed
        // past ends inside the opening of the user turn, where a newline would change the message.
        if (userTurn && !pastProbed && !past.empty() && past.back() == '\n') formatted = "\n";
        formatted += full.substr(past.size());
    } else {
        formatted = common_chat_format_single(
            engine->templates.get(), messages, message, userTurn, false
        );
    }
    messages.push_back(message);
    return formatted;
}

struct Turn {
    std::string role;
    std::string text;
};

// The tokens the model reads for one conversation: the system prompt, the earlier turns, then the
// user's message. Every block is tokenized on its own and the pieces are joined, so the sequence
// compared with the cache is the sequence the model would have seen with a cleared cache. Throws
// when the model's chat template rejects the role order.
llama_tokens conversationTokens(
    Engine *engine,
    const std::string &system,
    const std::vector<Turn> &turns,
    const std::string &user
) {
    std::vector<common_chat_msg> messages;
    const bool useTemplate = common_chat_templates_was_explicit(engine->templates.get());
    std::vector<std::string> blocks;
    blocks.push_back(useTemplate ? formatMessage(engine, messages, "system", system) : system);
    for (const Turn &turn : turns) {
        blocks.push_back(useTemplate ? formatMessage(engine, messages, turn.role, turn.text) : turn.text);
    }
    blocks.push_back(useTemplate ? formatMessage(engine, messages, "user", user) : user);

    // Only the first block may take the model's start-of-sequence token. Tokenizing every block with
    // add_special put a BOS before each turn (Gemma and LFM2 set add_bos): with Gemma's template the
    // system block is empty, so every prompt began with two BOS tokens.
    llama_tokens prompt;
    for (size_t index = 0; index < blocks.size(); ++index) {
        const llama_tokens part =
            common_tokenize(engine->context, blocks[index], useTemplate && index == 0, useTemplate);
        prompt.insert(prompt.end(), part.begin(), part.end());
    }
    return prompt;
}

}  // namespace

extern "C"
JNIEXPORT jlong JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeCreate(
    JNIEnv *env,
    jobject,
    jstring nativeLibDirectory
) {
    const std::string directory = jString(env, nativeLibDirectory);
    if (directory.empty()) {
        throwIllegalState(env, "Android did not provide a native library directory.");
        return 0;
    }
    auto *engine = new Engine();
    // Map each ggml level to its Android level (as llama.cpp's own Android example does) and drop
    // DEBUG: a model load prints one DEBUG line per tensor (~650 for both models), which pushed the
    // app over the vendor's per-process log quota and dropped the app's own lines with them.
    // CONT continues the previous line, so it keeps that line's level.
    llama_log_set([](ggml_log_level level, const char *text, void *) {
        static thread_local ggml_log_level last = GGML_LOG_LEVEL_INFO;
        if (level == GGML_LOG_LEVEL_CONT) level = last; else last = level;
        int priority;
        switch (level) {
            case GGML_LOG_LEVEL_ERROR: priority = ANDROID_LOG_ERROR; break;
            case GGML_LOG_LEVEL_WARN:  priority = ANDROID_LOG_WARN;  break;
            case GGML_LOG_LEVEL_INFO:  priority = ANDROID_LOG_INFO;  break;
            default: return; // DEBUG and NONE
        }
        __android_log_write(priority, "M0Llama", text);
    }, nullptr);
    if (!directory.empty()) {
        ggml_backend_load_all_from_path(directory.c_str());
    }
    if (ggml_backend_reg_count() == 0) {
        ggml_backend_load("libggml-cpu.so");
    }
    llama_backend_init();
    return reinterpret_cast<jlong>(engine);
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeLoad(
    JNIEnv *env,
    jobject,
    jlong handle,
    jstring modelPath,
    jint requestedContextSize,
    jint requestedMicroBatch,
    jint requestedThreads,
    jint requestedBatchThreads,
    jboolean embeddingMode,
    jboolean rankPooling,
    jfloat temperature
) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr) {
        throwIllegalState(env, "The local model engine has been closed.");
        return JNI_FALSE;
    }
    const std::string path = jString(env, modelPath);
    if (path.empty()) {
        throwIllegalState(env, "A local model file path is required.");
        return JNI_FALSE;
    }

    unload(engine);
    llama_model_params modelParams = llama_model_default_params();
    engine->model = llama_model_load_from_file(path.c_str(), modelParams);
    if (engine->model == nullptr) return JNI_FALSE;

    const int trainedContext = static_cast<int>(llama_model_n_ctx_train(engine->model));
    engine->contextSize = std::min(std::max(kMinContextSize, static_cast<int>(requestedContextSize)), trainedContext);
    llama_context_params contextParams = llama_context_default_params();
    contextParams.n_ctx = engine->contextSize;
    // A micro-batch larger than the context could never be filled. n_batch equals it (see
    // kDefaultMicroBatchSize); a non-causal embedding model additionally needs the whole input in
    // one micro-batch, which is why the embedder asks for its full input length here.
    const int microBatch = std::min(
        requestedMicroBatch > 0 ? static_cast<int>(requestedMicroBatch) : kDefaultMicroBatchSize,
        engine->contextSize);
    const int threads = requestedThreads > 0
        ? std::max(kMinThreadCount, std::min(static_cast<int>(requestedThreads), kMaxThreadCount))
        : fallbackThreadCount();
    contextParams.n_batch = microBatch;
    contextParams.n_ubatch = microBatch;
    // Prompt reading (batch) is compute-bound and can use more cores than token-by-token decoding,
    // which is memory-bound; 0 means "same as decoding".
    const int batchThreads = requestedBatchThreads > 0
        ? std::max(kMinThreadCount, std::min(static_cast<int>(requestedBatchThreads), kMaxThreadCount))
        : threads;
    contextParams.n_threads = threads;
    contextParams.n_threads_batch = batchThreads;
    contextParams.embeddings = embeddingMode == JNI_TRUE;
    // A cross-encoder reranker needs RANK pooling (one relevance score per pair). BERT-style reranker
    // GGUFs (bge-reranker-v2-m3, jina-reranker) carry no pooling key, so llama.cpp fell back to NONE
    // and nativeRerank refused them; llama-server forces RANK for --reranking the same way.
    if (rankPooling == JNI_TRUE) contextParams.pooling_type = LLAMA_POOLING_TYPE_RANK;
    engine->context = llama_init_from_model(engine->model, contextParams);
    if (engine->context == nullptr) {
        unload(engine);
        return JNI_FALSE;
    }

    // llama.cpp may clamp what was requested; the context knows what it really uses.
    engine->batchSize = static_cast<int>(llama_n_batch(engine->context));
    __android_log_print(ANDROID_LOG_INFO, "M0Llama",
        "M0 runtime: ctx=%d batch=%d ubatch=%d threads=%d embedding=%d temp=%.2f",
        engine->contextSize, engine->batchSize, static_cast<int>(llama_n_ubatch(engine->context)),
        threads, embeddingMode == JNI_TRUE ? 1 : 0, temperature);
    engine->batch = llama_batch_init(engine->batchSize, 0, 1);
    engine->batchCreated = true;
    engine->embeddingMode = embeddingMode == JNI_TRUE;
    if (!engine->embeddingMode) {
        engine->templates = common_chat_templates_init(engine->model, "");
        try {
            engine->templateCanThink = common_chat_templates_was_explicit(engine->templates.get())
                && common_chat_templates_support_enable_thinking(engine->templates.get());
        } catch (const std::exception &) {
            engine->templateCanThink = false;
        }
        if (engine->templateCanThink) {
            __android_log_print(ANDROID_LOG_INFO, "M0Llama", "M0 runtime: template has a thinking switch; thinking off");
        }
        common_params_sampling sampling;
        // Zero means the caller expressed no preference, so llama.cpp's own default stays.
        if (temperature > 0.0f) sampling.temp = temperature;
        engine->sampler = common_sampler_init(engine->model, sampling);
        if (engine->sampler == nullptr) {
            unload(engine);
            return JNI_FALSE;
        }
    }
    return JNI_TRUE;
}

/**
 * Prefills the conversation and leaves the engine ready to emit tokens. `priorTurns` is a flat
 * [role, text, role, text, …] array of earlier messages in the same chat, so a follow-up question
 * is answered in context instead of from scratch.
 *
 * The KV cache is not cleared between turns. The new prompt is tokenized in full, compared with the
 * tokens already cached, and only the part after the first difference is decoded (reusePrefix).
 */
extern "C"
JNIEXPORT jboolean JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeBeginGeneration(
    JNIEnv *env,
    jobject,
    jlong handle,
    jstring systemPrompt,
    jstring userPrompt,
    jobjectArray priorTurns
) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr || engine->context == nullptr || engine->model == nullptr ||
        engine->sampler == nullptr || engine->embeddingMode) {
        throwIllegalState(env, "Load a local model before generating an answer.");
        return JNI_FALSE;
    }
    const std::string system = jString(env, systemPrompt);
    const std::string user = jString(env, userPrompt);
    if (system.empty() || user.empty()) {
        throwIllegalState(env, "A grounded system prompt and user question are required.");
        return JNI_FALSE;
    }

    engine->generating = false;
    engine->pendingUtf8.clear();
    engine->lastPromptTokens = 0;
    engine->lastReusedTokens = 0;
    common_sampler_reset(engine->sampler);

    // A model's chat template is executed here, and a template that rejects this role order throws
    // a C++ exception. Letting that cross the JNI boundary aborts the process, so it is converted
    // into an ordinary Java exception the Kotlin side already handles.
    try {
        std::vector<Turn> turns;
        const jsize turnCount = priorTurns == nullptr ? 0 : env->GetArrayLength(priorTurns);
        for (jsize index = 0; index + 1 < turnCount; index += 2) {
            auto roleValue = reinterpret_cast<jstring>(env->GetObjectArrayElement(priorTurns, index));
            auto textValue = reinterpret_cast<jstring>(env->GetObjectArrayElement(priorTurns, index + 1));
            std::string role = jString(env, roleValue);
            std::string text = jString(env, textValue);
            if (roleValue != nullptr) env->DeleteLocalRef(roleValue);
            if (textValue != nullptr) env->DeleteLocalRef(textValue);
            if (role.empty() || text.empty()) continue;
            turns.push_back({std::move(role), std::move(text)});
        }

        const llama_tokens prompt = conversationTokens(engine, system, turns, user);
        {
            // Only meaningful for a model that starts with BOS: Qwen sets no BOS, and llama.cpp's
            // stand-in id for it is the comma, which made Qwen prompts report "bos=30".
            const llama_vocab *vocab = llama_model_get_vocab(engine->model);
            const llama_token bos = llama_vocab_get_add_bos(vocab) ? llama_vocab_bos(vocab) : LLAMA_TOKEN_NULL;
            int bosCount = 0;
            for (const llama_token token : prompt) bosCount += token == bos ? 1 : 0;
            // Counts only, never text: the prompt holds the reader's question and documents.
            __android_log_print(ANDROID_LOG_INFO, "M0Llama", "M0 prompt: tokens=%d bos=%d",
                static_cast<int>(prompt.size()), bosCount);
        }
        if (prompt.empty()) {
            throwIllegalState(env, "This model could not tokenize the conversation.");
            return JNI_FALSE;
        }
        // Nothing has touched the cache yet, so this refusal leaves it valid for the next turn.
        if (static_cast<int>(prompt.size()) > engine->contextSize) {
            throwIllegalState(env, "This conversation is larger than the model's available context.");
            return JNI_FALSE;
        }

        int reused = 0;
        if (!prefill(engine, prompt, reused)) {
            throwIllegalState(env, "Local model decoding failed while reading the conversation.");
            return JNI_FALSE;
        }
        engine->lastPromptTokens = static_cast<int>(prompt.size());
        engine->lastReusedTokens = reused;
        __android_log_print(ANDROID_LOG_INFO, "M0Llama", "M0 prefill: prompt=%d reused=%d decoded=%d",
            static_cast<int>(prompt.size()), reused, static_cast<int>(prompt.size()) - reused);
    } catch (const std::exception &failure) {
        resetCache(engine);
        throwIllegalState(env, std::string("This model could not format the conversation: ") + failure.what());
        return JNI_FALSE;
    } catch (...) {
        resetCache(engine);
        throwIllegalState(env, "This model could not format the conversation.");
        return JNI_FALSE;
    }
    engine->generating = true;
    return JNI_TRUE;
}

/**
 * Reads the start of the system prompt that every question shares into an empty KV cache, so the
 * first question after a load decodes only what follows it. `systemPrefix` must be the leading text
 * of the real system prompt. Best effort: returns the number of tokens read, or 0 when nothing was
 * done, and never throws. A cache that already holds anything is left alone, because the next turn
 * can reuse all of it and a prewarm would cut it back to the prefix.
 */
extern "C"
JNIEXPORT jint JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativePrewarm(
    JNIEnv *env,
    jobject,
    jlong handle,
    jstring systemPrefix
) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr || engine->context == nullptr || engine->model == nullptr ||
        engine->sampler == nullptr || engine->embeddingMode || engine->generating ||
        !engine->cached.empty()) {
        return 0;
    }
    const std::string prefix = jString(env, systemPrefix);
    if (prefix.empty()) return 0;

    try {
        // The tokens a prefix decides are the ones two prompts agree on when they differ only after
        // it. That is found by tokenizing exactly as a real turn is, with two different next
        // characters, so the chat template's wrapper text is covered without knowing the template.
        const llama_tokens first = conversationTokens(engine, prefix + "A", {}, "x");
        const llama_tokens second = conversationTokens(engine, prefix + "B", {}, "x");
        const size_t shared = prefix_cache::commonLength(first, second);
        if (shared == 0 || shared > static_cast<size_t>(engine->contextSize)) return 0;
        const llama_tokens head(first.begin(), first.begin() + static_cast<std::ptrdiff_t>(shared));
        int reused = 0;
        if (!prefill(engine, head, reused)) return 0;
        __android_log_print(ANDROID_LOG_INFO, "M0Llama", "M0 prewarm: tokens=%d", static_cast<int>(shared));
        return static_cast<jint>(shared);
    } catch (...) {
        resetCache(engine);
        return 0;
    }
}

/**
 * Writes the KV state of sequence 0 and the tokens it holds to [path], so a later load of the same
 * model and shape can restore the prewarmed prefix from disk instead of decoding it again. Only an
 * idle engine whose cache holds something is saved. Returns the token count written, 0 if none.
 */
extern "C"
JNIEXPORT jint JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeSavePrefixState(
    JNIEnv *env,
    jobject,
    jlong handle,
    jstring path
) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr || engine->context == nullptr || engine->embeddingMode || engine->generating ||
        engine->cached.empty()) {
        return 0;
    }
    const std::string file = jString(env, path);
    if (file.empty()) return 0;
    const size_t written = llama_state_seq_save_file(
        engine->context, file.c_str(), 0, engine->cached.data(), engine->cached.size());
    return written > 0 ? static_cast<jint>(engine->cached.size()) : 0;
}

/**
 * Restores a state written by nativeSavePrefixState into an empty cache: the KV entries go back into
 * sequence 0 and their tokens into the cache mirror, so the next turn reuses them like a prewarm.
 * The caller keys the file by model, shape and prefix text; anything that fails here leaves an empty
 * cache, never a half-restored one. Returns the tokens restored, 0 if none.
 */
extern "C"
JNIEXPORT jint JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeLoadPrefixState(
    JNIEnv *env,
    jobject,
    jlong handle,
    jstring path
) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr || engine->context == nullptr || engine->embeddingMode || engine->generating ||
        !engine->cached.empty() || engine->contextSize <= 0) {
        return 0;
    }
    const std::string file = jString(env, path);
    if (file.empty()) return 0;
    try {
        llama_tokens tokens(static_cast<size_t>(engine->contextSize));
        size_t count = 0;
        const size_t read = llama_state_seq_load_file(
            engine->context, file.c_str(), 0, tokens.data(), tokens.size(), &count);
        if (read == 0 || count == 0 || count > tokens.size()) {
            resetCache(engine);
            return 0;
        }
        tokens.resize(count);
        engine->cached = std::move(tokens);
        __android_log_print(ANDROID_LOG_INFO, "M0Llama", "M0 prefix state restored: tokens=%d", static_cast<int>(count));
        return static_cast<jint>(count);
    } catch (...) {
        resetCache(engine);
        return 0;
    }
}

/** [prompt tokens, tokens reused from the cache] of the last nativeBeginGeneration, or null if none. */
extern "C"
JNIEXPORT jintArray JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeLastPrefill(JNIEnv *env, jobject, jlong handle) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr || engine->lastPromptTokens <= 0) return nullptr;
    const jint values[2] = {engine->lastPromptTokens, engine->lastReusedTokens};
    jintArray output = env->NewIntArray(2);
    if (output != nullptr) env->SetIntArrayRegion(output, 0, 2, values);
    return output;
}

/**
 * Returns the next piece of the answer, or null once the model has stopped. An empty string means
 * the token completed no whole character yet and the caller should ask again.
 */
extern "C"
JNIEXPORT jstring JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeNextToken(JNIEnv *env, jobject, jlong handle) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr || !engine->generating || engine->context == nullptr ||
        engine->model == nullptr || engine->sampler == nullptr) {
        return nullptr;
    }
    const int position = static_cast<int>(engine->cached.size());
    if (position >= engine->contextSize) {
        engine->generating = false;
        return nullptr;
    }

    const llama_vocab *vocab = llama_model_get_vocab(engine->model);
    const llama_token token = common_sampler_sample(engine->sampler, engine->context, -1);
    common_sampler_accept(engine->sampler, token, true);
    if (llama_vocab_is_eog(vocab, token) ||
        (token != LLAMA_TOKEN_NULL && token == llama_vocab_eot(vocab)) ||
        (token != LLAMA_TOKEN_NULL && token == llama_vocab_eos(vocab))) {
        engine->generating = false;
        return nullptr;
    }

    const std::string piece = common_token_to_piece(engine->context, token);
    for (const char *tag : kStopTags) {
        if (piece.find(tag) != std::string::npos) {
            engine->generating = false;
            return nullptr;
        }
    }

    common_batch_clear(engine->batch);
    common_batch_add(engine->batch, token, position, {0}, true);
    if (llama_decode(engine->context, engine->batch) != 0) {
        engine->generating = false;
        // A failed decode may have left part of the batch in the cache; nothing about it can be trusted.
        resetCache(engine);
        throwIllegalState(env, "Local model decoding failed while generating an answer.");
        return nullptr;
    }
    // The cache now holds this token too. A stopped answer therefore leaves a cache that matches
    // `cached` exactly, and the next turn may reuse it as far as the prompts agree.
    engine->cached.push_back(token);

    engine->pendingUtf8 += piece;
    const size_t ready = completeUtf8Length(engine->pendingUtf8);
    const std::string emitted = engine->pendingUtf8.substr(0, ready);
    engine->pendingUtf8.erase(0, ready);
    return env->NewStringUTF(emitted.c_str());
}

extern "C"
JNIEXPORT void JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeStopGeneration(JNIEnv *, jobject, jlong handle) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr) return;
    engine->generating = false;
    engine->pendingUtf8.clear();
}

extern "C"
JNIEXPORT jfloatArray JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeEmbed(
    JNIEnv *env,
    jobject,
    jlong handle,
    jstring text
) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr || engine->context == nullptr || engine->model == nullptr || !engine->embeddingMode) {
        throwIllegalState(env, "Load an embedding GGUF before creating semantic vectors.");
        return nullptr;
    }
    const std::string source = jString(env, text);
    llama_tokens tokens = common_tokenize(engine->context, source, true, true);
    if (tokens.empty()) {
        throwIllegalState(env, "The local embedding model could not tokenize this text.");
        return nullptr;
    }
    // llama.cpp aborts the whole process (GGML_ASSERT, llama-context.cpp "non-causal attention
    // requires n_ubatch >= n_tokens") when one input is longer than a micro-batch, and a pooled
    // embedding cannot be split across micro-batches anyway. A longer text is embedded from its
    // first tokens, which is how embedding models are normally fed; the alternative is no vector.
    const size_t capacity = std::min(llama_n_ubatch(engine->context), llama_n_batch(engine->context));
    if (tokens.size() > capacity) {
        __android_log_print(ANDROID_LOG_WARN, "M0Llama", "M0 embed: truncating %d tokens to %d",
            static_cast<int>(tokens.size()), static_cast<int>(capacity));
        tokens.resize(capacity);
    }

    // Each text is embedded on its own, and bidirectional attention means no prefix could be shared
    // between two of them, so the cache is emptied every time. A model with no memory returns a
    // null handle here, which llama_memory_clear ignores.
    llama_memory_clear(llama_get_memory(engine->context), false);
    llama_batch batch = llama_batch_init(static_cast<int32_t>(tokens.size()), 0, 1);
    for (int index = 0; index < static_cast<int>(tokens.size()); ++index) {
        common_batch_add(batch, tokens[index], index, {0}, true);
    }
    const int result = llama_model_has_encoder(engine->model)
        ? llama_encode(engine->context, batch)
        : llama_decode(engine->context, batch);
    llama_batch_free(batch);
    if (result != 0) {
        throwIllegalState(env, "The local embedding model could not process this text.");
        return nullptr;
    }

    const float *embedding = llama_get_embeddings_seq(engine->context, 0);
    if (embedding == nullptr) {
        embedding = llama_get_embeddings_ith(engine->context, static_cast<int32_t>(tokens.size()) - 1);
    }
    const int dimension = llama_model_n_embd(engine->model);
    if (embedding == nullptr || dimension <= 0) {
        throwIllegalState(env, "The selected GGUF does not expose a usable semantic embedding.");
        return nullptr;
    }
    std::vector<float> normalized(embedding, embedding + dimension);
    float squaredNorm = 0.0f;
    for (const float value : normalized) squaredNorm += value * value;
    if (squaredNorm <= 0.0f) {
        throwIllegalState(env, "The selected GGUF returned an invalid semantic embedding.");
        return nullptr;
    }
    const float inverseNorm = 1.0f / std::sqrt(squaredNorm);
    for (float &value : normalized) value *= inverseNorm;

    jfloatArray output = env->NewFloatArray(dimension);
    if (output != nullptr) {
        env->SetFloatArrayRegion(output, 0, dimension, normalized.data());
    }
    return output;
}

extern "C"
JNIEXPORT jint JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeEmbeddingDimension(
    JNIEnv *env,
    jobject,
    jlong handle
) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr || engine->model == nullptr || !engine->embeddingMode) {
        throwIllegalState(env, "Load an embedding GGUF before reading its vector dimension.");
        return 0;
    }
    return static_cast<jint>(llama_model_n_embd(engine->model));
}

/**
 * Scores each of [documents] against [query] with a cross-encoder reranker GGUF (a BERT-style model
 * whose metadata says pooling type RANK, e.g. jina-reranker-v1-tiny-en, bge-reranker-v2-m3). The
 * file must have been loaded with embeddingMode enabled, which is how a model with a ranking head
 * is opened. Returns one raw score per document, in order; higher means more relevant. The score
 * is the head's logit, so only the order and the gaps carry meaning. Never touches the generation
 * state of the engine: a reranker file is loaded into its own engine.
 *
 * Each pair is read as one sequence laid out the way llama.cpp's own server does it for a model
 * with no "rerank" chat template (tools/server/server-common.cpp, format_prompt_rerank):
 * [BOS] query [EOS] [SEP] document [EOS], each special token only if the vocabulary asks for it.
 * A pair longer than one micro-batch has its document cut (the query is cut first to half the room
 * when it alone is too long), because a non-causal model needs the whole pair in one micro-batch.
 * A model whose ranking head has more than one output, or that needs a chat template, is refused.
 */
extern "C"
JNIEXPORT jfloatArray JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeRerank(
    JNIEnv *env,
    jobject,
    jlong handle,
    jstring query,
    jobjectArray documents
) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr || engine->context == nullptr || engine->model == nullptr || !engine->embeddingMode) {
        throwIllegalState(env, "Load a reranker GGUF before scoring passages.");
        return nullptr;
    }
    if (llama_pooling_type(engine->context) != LLAMA_POOLING_TYPE_RANK
        || llama_model_n_cls_out(engine->model) != 1
        || llama_model_chat_template(engine->model, "rerank") != nullptr) {
        throwIllegalState(env, "The selected GGUF is not a single-score reranker.");
        return nullptr;
    }
    const jsize count = documents == nullptr ? 0 : env->GetArrayLength(documents);
    if (count <= 0) {
        throwIllegalState(env, "Passages are required for reranking.");
        return nullptr;
    }

    const llama_vocab *vocab = llama_model_get_vocab(engine->model);
    // Same fallback as the server: a vocabulary with no EOS closes the text with SEP.
    llama_token eos = llama_vocab_eos(vocab);
    if (eos == LLAMA_TOKEN_NULL) eos = llama_vocab_sep(vocab);
    const bool addBos = llama_vocab_get_add_bos(vocab);
    const bool addEos = llama_vocab_get_add_eos(vocab);
    const bool addSep = llama_vocab_get_add_sep(vocab);
    const size_t capacity = std::min(llama_n_ubatch(engine->context), llama_n_batch(engine->context));
    // BOS, EOS, SEP and the closing EOS, at most.
    constexpr size_t kReservedTokens = 4;
    if (capacity <= kReservedTokens + 2) {
        throwIllegalState(env, "The reranker micro-batch is too small to hold a passage.");
        return nullptr;
    }

    llama_tokens queryTokens = common_tokenize(vocab, jString(env, query), false, false);
    if (queryTokens.empty()) {
        throwIllegalState(env, "The reranker could not tokenize this question.");
        return nullptr;
    }
    const size_t room = capacity - kReservedTokens;
    if (queryTokens.size() > room / 2) queryTokens.resize(room / 2);

    std::vector<float> scores(static_cast<size_t>(count));
    llama_batch batch = llama_batch_init(static_cast<int32_t>(capacity), 0, 1);
    bool failed = false;
    for (jsize index = 0; index < count && !failed; ++index) {
        auto document = reinterpret_cast<jstring>(env->GetObjectArrayElement(documents, index));
        llama_tokens docTokens = common_tokenize(vocab, jString(env, document), false, false);
        if (document != nullptr) env->DeleteLocalRef(document);

        llama_tokens pair;
        pair.reserve(capacity);
        if (addBos) pair.push_back(llama_vocab_bos(vocab));
        pair.insert(pair.end(), queryTokens.begin(), queryTokens.end());
        if (addEos) pair.push_back(eos);
        if (addSep) pair.push_back(llama_vocab_sep(vocab));
        const size_t closing = addEos ? 1 : 0;
        const size_t left = pair.size() + closing < capacity ? capacity - pair.size() - closing : 0;
        pair.insert(pair.end(), docTokens.begin(), docTokens.begin() + std::min(docTokens.size(), left));
        if (addEos) pair.push_back(eos);

        // One pair per sequence, nothing shared between pairs: empty the cache every time (a model
        // with no memory returns a null handle, which llama_memory_clear ignores).
        llama_memory_clear(llama_get_memory(engine->context), false);
        common_batch_clear(batch);
        for (int position = 0; position < static_cast<int>(pair.size()); ++position) {
            common_batch_add(batch, pair[position], position, {0}, true);
        }
        const int result = llama_model_has_encoder(engine->model)
            ? llama_encode(engine->context, batch)
            : llama_decode(engine->context, batch);
        const float *score = result == 0 ? llama_get_embeddings_seq(engine->context, 0) : nullptr;
        if (score == nullptr || !std::isfinite(score[0])) {
            failed = true;
        } else {
            scores[static_cast<size_t>(index)] = score[0];
        }
    }
    llama_batch_free(batch);
    if (failed) {
        throwIllegalState(env, "The local reranker could not score these passages.");
        return nullptr;
    }

    jfloatArray output = env->NewFloatArray(count);
    if (output != nullptr) {
        env->SetFloatArrayRegion(output, 0, count, scores.data());
    }
    return output;
}

/**
 * The four numbers that decide what this model actually costs: layers, key/value heads, head width
 * and vocabulary size. Read from the loaded GGUF rather than assumed, because the conservative
 * defaults over-estimate the KV cache by roughly 1.75x on a 1 B model — measured on 2026-09-05,
 * where a budget of 2.2 GB was reserved for a run that peaked at 1.26 GB. Over-estimating is the
 * safe direction, but it costs a small phone the context length it could actually have held.
 *
 * Returns [layers, kvHeads, headDim, vocabSize], or null when no model is loaded.
 */
extern "C"
JNIEXPORT jintArray JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeModelGeometry(JNIEnv *env, jobject, jlong handle) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    if (engine == nullptr || engine->model == nullptr) return nullptr;
    const int layers = llama_model_n_layer(engine->model);
    const int kvHeads = std::max(1, llama_model_n_head_kv(engine->model));
    const int heads = std::max(1, llama_model_n_head(engine->model));
    const int embedding = llama_model_n_embd(engine->model);
    const int headDim = embedding > 0 ? std::max(1, embedding / heads) : 0;
    const llama_vocab *vocab = llama_model_get_vocab(engine->model);
    const int vocabSize = vocab != nullptr ? llama_vocab_n_tokens(vocab) : 0;

    jint values[4] = {layers, kvHeads, headDim, vocabSize};
    jintArray output = env->NewIntArray(4);
    if (output != nullptr) env->SetIntArrayRegion(output, 0, 4, values);
    return output;
}

extern "C"
JNIEXPORT void JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeUnload(JNIEnv *, jobject, jlong handle) {
    unload(reinterpret_cast<Engine *>(handle));
}

extern "C"
JNIEXPORT void JNICALL
Java_app_m0_llama_runtime_LlamaCppEngine_nativeDestroy(JNIEnv *, jobject, jlong handle) {
    auto *engine = reinterpret_cast<Engine *>(handle);
    unload(engine);
    delete engine;
    llama_backend_free();
}
