#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include <memory>
#include <mutex>
#include <algorithm>
#include <functional>
#include <csignal>
#include <cstring>
#include <cstdio>
#include <cstdlib>
#include <atomic>
#include <fcntl.h>
#include <unistd.h>
#ifdef __ANDROID__
#include <unwind.h>
#endif
#include "llama.h"

#define TAG "AI-Nucleus-Native"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

// ============================================================================
// سجل الأعطال الأصلية: عند أي SIGSEGV/SIGABRT/SIGBUS تُكتب تفاصيل العطل
// إلى ملف يمكن مشاركته من شاشة الإعدادات — لا مزيد من الانهيارات الصامتة.
// ============================================================================
static char g_crash_log_path[512] = "/data/data/com.ainucleus.studio/files/crash_native.log";

extern "C" JNIEXPORT void JNICALL
Java_com_ainucleus_studio_engine_native_1_NativeLlama_nativeSetCrashLogPath(JNIEnv* env, jclass, jstring jpath) {
    if (!jpath) return;
    const char* c = env->GetStringUTFChars(jpath, nullptr);
    if (c) { snprintf(g_crash_log_path, sizeof(g_crash_log_path), "%s/crash_native.log", c); env->ReleaseStringUTFChars(jpath, c); }
}

#ifdef __ANDROID__
struct BtCtx { void* frames[32]; int n; };
static _Unwind_Reason_Code bt_cb(struct _Unwind_Context* ctx, void* arg) {
    BtCtx* b = (BtCtx*)arg;
    if (b->n < 32) b->frames[b->n++] = (void*)_Unwind_GetIP(ctx);
    return _URC_NO_REASON;
}

static void crash_handler(int sig, siginfo_t* info, void* /*ucontext*/) {
    char buf[2048];
    int off = 0;
    off += snprintf(buf + off, sizeof(buf) - off,
        "\n===== NATIVE CRASH =====\nsignal=%d addr=%p code=%d\nbuild=v2.9.3 llama.cpp=b3600\nbacktrace:\n",
        sig, info ? info->si_addr : nullptr, info ? info->si_code : 0);
    BtCtx bt; bt.n = 0;
    _Unwind_Backtrace(bt_cb, &bt);
    for (int i = 0; i < bt.n && off < (int)sizeof(buf) - 24; i++) {
        off += snprintf(buf + off, sizeof(buf) - off, "  #%d %p\n", i, bt.frames[i]);
    }
    off += snprintf(buf + off, sizeof(buf) - off, "===== END =====\n");
    int fd = open(g_crash_log_path, O_WRONLY | O_CREAT | O_APPEND, 0644);
    if (fd >= 0) { ssize_t ignored = write(fd, buf, off); (void)ignored; close(fd); }

    // أعد رفع الإشارة بالإعداد الافتراضي ليُكمل النظام تسجيل الانهيار
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_handler = SIG_DFL;
    sigaction(sig, &sa, nullptr);
    raise(sig);
}

static void install_crash_handlers() {
    struct sigaction sa;
    memset(&sa, 0, sizeof(sa));
    sa.sa_sigaction = crash_handler;
    sa.sa_flags = SA_SIGINFO;
    const int sigs[] = { SIGSEGV, SIGABRT, SIGBUS, SIGILL, SIGFPE };
    for (int s : sigs) sigaction(s, &sa, nullptr);
}
#else
static void install_crash_handlers() {}
#endif

namespace {
    struct ModelState {
        llama_model* model = nullptr;
        llama_context* ctx_gen = nullptr;   // سياق التوليد — embeddings=false ليعمل مخزن logits
        llama_context* ctx_embd = nullptr;  // سياق التمثيلات — embeddings=true، يُنشأ عند الحاجة
        bool initialized = false;
        int n_ctx = 2048;
        int n_threads = 4;
        int n_batch = 512;
    };
    std::unique_ptr<ModelState> g_state;
    std::mutex g_mutex; // يمنع التزامن (توليد + فهرسة) الذي كان يسبب انهيار SIGSEGV
    std::atomic<bool> g_stop_requested{false}; // إلغاء تعاوني للتوليد الجاري من زر الإيقاف

    // سجل آخر التوكنات لعقوبة التكرار
    std::vector<llama_token> g_last_tokens;

    std::string jstr_to_std(JNIEnv* env, jstring jstr) {
        if (!jstr) return "";
        const char* c = env->GetStringUTFChars(jstr, nullptr);
        std::string s(c ? c : "");
        if (c) env->ReleaseStringUTFChars(jstr, c);
        return s;
    }

    std::string token_to_piece(llama_model* model, llama_token token) {
        char buf[256];
        int n = llama_token_to_piece(model, token, buf, sizeof(buf), 0, false);
        if (n < 0) return "";
        return std::string(buf, n < (int)sizeof(buf) ? n : (int)sizeof(buf));
    }

    // ===== Tokenization helper =====
    std::vector<llama_token> tokenize_text(llama_model* model, const std::string& text, bool add_special, int max_tokens) {
        if (max_tokens <= 0) return {}; // حماية: سياق أصغر من الميزانية → لا resize سالب
        std::vector<llama_token> tokens(1024);
        int n = llama_tokenize(model, text.c_str(), text.size(), tokens.data(), (int)tokens.size(), add_special, true);
        if (n < 0) {
            if (-n > 65536) return {}; // حماية من تخصيصات ضخمة
            tokens.resize(-n);
            n = llama_tokenize(model, text.c_str(), text.size(), tokens.data(), (int)tokens.size(), add_special, true);
        }
        if (n <= 0) return {};
        tokens.resize(n);
        if ((int)tokens.size() > max_tokens) tokens.resize(max_tokens);
        return tokens;
    }

    // ===== Decode a token vector in chunks of <= 256 with sequential positions =====
    bool decode_chunked(llama_context* ctx, const llama_token* tokens, int n_tokens, llama_pos start_pos) {
        const int CHUNK = 256;
        llama_pos pos = start_pos;
        for (int off = 0; off < n_tokens; off += CHUNK) {
            int n = std::min(CHUNK, n_tokens - off);
            llama_batch batch = llama_batch_get_one(const_cast<llama_token*>(tokens + off), n, pos, 0);
            if (llama_decode(ctx, batch) != 0) {
                LOGE("decode failed at offset %d (n=%d, pos=%d)", off, n, (int)pos);
                return false;
            }
            pos += n;
        }
        return true;
    }

    // ===== Proper sampling: repetition penalty -> top_k -> top_p -> temp -> sample =====
    llama_token sample_next(llama_context* ctx, llama_model* model, float temperature, float top_p,
                            const std::vector<llama_token>& last_tokens) {
        const int n_vocab = llama_n_vocab(model);
        float* logits = llama_get_logits(ctx);
        if (!logits) {
            // مع بذرة b3600: لا مخزن logits إذا كانت embeddings=true في هذا السياق.
            // سياق التوليد يُنشأ دائماً بـ embeddings=false — هذا مسار دفاعي فقط.
            LOGE("llama_get_logits returned null — generation context misconfigured");
            return -1;
        }

        llama_token_data_array candidates;
        candidates.data = new llama_token_data[n_vocab];
        candidates.size = n_vocab;
        candidates.sorted = false;
        for (int i = 0; i < n_vocab; i++) {
            candidates.data[i].id = i;
            candidates.data[i].logit = logits[i];
            candidates.data[i].p = 0.0f;
        }

        const int PENALTY_N = 64;
        float penalty_repeat = 1.15f;
        if (!last_tokens.empty()) {
            std::vector<llama_token> recent(last_tokens.end() - std::min((size_t)PENALTY_N, last_tokens.size()), last_tokens.end());
            llama_sample_repetition_penalties(ctx, &candidates, recent.data(), recent.size(), penalty_repeat, 0.0f, 0.0f);
        }

        llama_sample_top_k(ctx, &candidates, 40, 1);
        llama_sample_top_p(ctx, &candidates, top_p > 0.01f ? top_p : 0.95f, 1);

        llama_token tok;
        if (temperature < 0.02f) {
            tok = llama_sample_token_greedy(ctx, &candidates);
        } else {
            llama_sample_temp(ctx, &candidates, temperature);
            tok = llama_sample_token(ctx, &candidates);
        }
        delete[] candidates.data;
        return tok;
    }

    // ===== Generation core: prompt positions tracked correctly =====
    int run_generate(llama_model* model, llama_context* ctx, const std::string& prompt,
                     int max_tokens, float temp, float top_p,
                     std::function<void(const std::string&)> on_token) {
        const int n_ctx = llama_n_ctx(ctx);
        int budget = max_tokens > 0 ? max_tokens : 256;
        if (budget > 1024) budget = 1024;
        g_stop_requested.store(false);

        // قطع البرومبت إن تجاوز سعة السياق مع الاحتفاظ ببدايته (BOS + template)
        std::vector<llama_token> tokens = tokenize_text(model, prompt, true, n_ctx - budget - 4);
        if (tokens.empty()) { LOGE("empty prompt tokens"); return 0; }

        llama_kv_cache_clear(ctx);

        if (!decode_chunked(ctx, tokens.data(), (int)tokens.size(), 0)) return 0;
        llama_pos pos = (llama_pos)tokens.size();

        g_last_tokens = tokens;

        int generated = 0;
        for (int i = 0; i < budget; i++) {
            if (g_stop_requested.load()) { g_stop_requested.store(false); break; }
            llama_token next = sample_next(ctx, model, temp, top_p, g_last_tokens);
            if (next < 0) break; // فشل آمن بدل الانهيار
            if (next == llama_token_eos(model)) break;
            std::string piece = token_to_piece(model, next);
            if (on_token) on_token(piece);
            generated++;
            g_last_tokens.push_back(next);
            if (g_last_tokens.size() > 512) g_last_tokens.erase(g_last_tokens.begin(), g_last_tokens.end() - 512);

            llama_batch next_batch = llama_batch_get_one(&next, 1, pos, 0);
            if (llama_decode(ctx, next_batch) != 0) break;
            pos++;
        }
        g_last_tokens.clear();
        return generated;
    }

    // ===== Embedding context (lazy) =====
    llama_context* ensure_embd_context(ModelState* s) {
        if (s->ctx_embd) return s->ctx_embd;
        if (!s->model) return nullptr;
        auto cparams = llama_context_default_params();
        cparams.n_ctx = 512;   // المقاطع ≤512 توكن — ذاكرة KV صغيرة جداً
        cparams.n_batch = 512;
        cparams.n_threads = s->n_threads;
        cparams.n_threads_batch = s->n_threads;
        cparams.embeddings = true; // هذا السياق للتمثيلات فقط
        s->ctx_embd = llama_new_context_with_model(s->model, cparams);
        if (!s->ctx_embd) LOGE("failed to create embedding context");
        return s->ctx_embd;
    }

    void free_contexts(ModelState* s) {
        if (s->ctx_gen) { llama_free(s->ctx_gen); s->ctx_gen = nullptr; }
        if (s->ctx_embd) { llama_free(s->ctx_embd); s->ctx_embd = nullptr; }
    }
}

extern "C" {

// CORRECT JNI names: package com.ainucleus.studio.engine.native_ -> native_1_

JNIEXPORT jboolean JNICALL
Java_com_ainucleus_studio_engine_native_1_NativeLlama_nativeInit(JNIEnv*, jclass) {
    if (g_state && g_state->initialized) return JNI_TRUE;
    try {
        g_state = std::make_unique<ModelState>();
        llama_backend_init();
        g_state->initialized = true;
        install_crash_handlers();
        LOGI("llama backend initialized: %s", llama_print_system_info());
        return JNI_TRUE;
    } catch (const std::exception& e) {
        LOGE("init failed: %s", e.what());
        return JNI_FALSE;
    } catch (...) {
        LOGE("init failed: unknown exception");
        return JNI_FALSE;
    }
}

JNIEXPORT jboolean JNICALL
Java_com_ainucleus_studio_engine_native_1_NativeLlama_nativeLoad(JNIEnv* env, jclass, jstring path, jint ctx_len, jint threads) {
    if (!g_state || !g_state->initialized) {
        if (!Java_com_ainucleus_studio_engine_native_1_NativeLlama_nativeInit(env, nullptr)) return JNI_FALSE;
    }
    std::lock_guard<std::mutex> lock(g_mutex);
    try {
        free_contexts(g_state.get());
        if (g_state->model) { llama_free_model(g_state->model); g_state->model = nullptr; }

        std::string model_path = jstr_to_std(env, path);
        g_state->n_ctx = ctx_len > 0 ? ctx_len : 2048;
        g_state->n_threads = threads > 0 ? threads : 4;

        LOGI("loading model: %s (ctx=%d, threads=%d)", model_path.c_str(), g_state->n_ctx, g_state->n_threads);

        auto mparams = llama_model_default_params();
        mparams.n_gpu_layers = 0;
        g_state->model = llama_load_model_from_file(model_path.c_str(), mparams);
        if (!g_state->model) {
            LOGE("failed to load model: %s", model_path.c_str());
            return JNI_FALSE;
        }

        auto cparams = llama_context_default_params();
        cparams.n_ctx = g_state->n_ctx;
        cparams.n_batch = 512;
        cparams.n_threads = g_state->n_threads;
        cparams.n_threads_batch = g_state->n_threads;
        // حاسم: سياق التوليد يجب أن يبقى embeddings=false — في llama.cpp b3600
        // تفعيل embeddings يلغي مخزن logits بالكامل (has_logits = !embeddings)
        // وكان ذلك سبب انهيار SIGSEGV عند كل توليد (المحادثة/الباك تست/المعلم)
        cparams.embeddings = false;
        g_state->ctx_gen = llama_new_context_with_model(g_state->model, cparams);
        if (!g_state->ctx_gen) {
            LOGE("failed to create generation context");
            llama_free_model(g_state->model);
            g_state->model = nullptr;
            return JNI_FALSE;
        }
        // سياق التمثيلات يُنشأ عند أول استخدام (ensure_embd_context)

        g_last_tokens.clear();
        LOGI("model loaded successfully (ctx=%d)", llama_n_ctx(g_state->ctx_gen));
        return JNI_TRUE;
    } catch (const std::exception& e) {
        LOGE("nativeLoad exception: %s", e.what());
        return JNI_FALSE;
    } catch (...) {
        LOGE("nativeLoad unknown exception");
        return JNI_FALSE;
    }
}

// ===== apply the model's own chat template (ChatML for Qwen2.5) =====
JNIEXPORT jstring JNICALL
Java_com_ainucleus_studio_engine_native_1_NativeLlama_nativeApplyChatTemplate(JNIEnv* env, jclass, jstring jmessages) {
    if (!g_state || !g_state->model) return env->NewStringUTF("");
    std::lock_guard<std::mutex> lock(g_mutex);
    try {
        std::string json = jstr_to_std(env, jmessages);

        std::vector<llama_chat_message> msgs;
        size_t i = 0;
        while (i < json.size()) {
            size_t obj_start = json.find('{', i);
            if (obj_start == std::string::npos) break;
            size_t obj_end = json.find('}', obj_start);
            if (obj_end == std::string::npos) break;
            std::string obj = json.substr(obj_start, obj_end - obj_start + 1);

            auto extract = [&](const char* key) -> std::string {
                std::string k = std::string("\"") + key + "\"";
                size_t kp = obj.find(k);
                if (kp == std::string::npos) return "";
                size_t colon = obj.find(':', kp + k.size());
                if (colon == std::string::npos) return "";
                size_t q1 = obj.find('"', colon + 1);
                if (q1 == std::string::npos) return "";
                std::string out;
                for (size_t j = q1 + 1; j < obj.size() && obj[j] != '"'; j++) {
                    if (obj[j] == '\\' && j + 1 < obj.size()) { j++; out += obj[j]; }
                    else out += obj[j];
                }
                return out;
            };

            std::string role = extract("role");
            std::string content = extract("content");
            if (!role.empty() || !content.empty()) {
                msgs.push_back({strdup(role.c_str()), strdup(content.c_str())});
            }
            i = obj_end + 1;
        }

        if (msgs.empty()) return env->NewStringUTF("");

        int needed = llama_chat_apply_template(g_state->model, nullptr, msgs.data(), msgs.size(), true, nullptr, 0);
        std::string result;
        if (needed > 0) {
            std::vector<char> buf(needed + 1);
            int written = llama_chat_apply_template(g_state->model, nullptr, msgs.data(), msgs.size(), true, buf.data(), (int32_t)buf.size());
            if (written > 0) result.assign(buf.data(), written);
        }
        for (auto& m : msgs) { free((void*)m.role); free((void*)m.content); }
        return env->NewStringUTF(result.c_str());
    } catch (const std::exception& e) {
        LOGE("applyChatTemplate exception: %s", e.what());
        return env->NewStringUTF("");
    } catch (...) {
        return env->NewStringUTF("");
    }
}

JNIEXPORT jstring JNICALL
Java_com_ainucleus_studio_engine_native_1_NativeLlama_nativeGenerate(JNIEnv* env, jclass, jstring jprompt, jint max_tokens, jfloat temp, jfloat top_p) {
    if (!g_state || !g_state->ctx_gen || !g_state->model) return env->NewStringUTF("[not loaded]");
    std::string prompt = jstr_to_std(env, jprompt);
    std::string output;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        run_generate(g_state->model, g_state->ctx_gen, prompt, max_tokens, temp, top_p, [&output](const std::string& piece) { output += piece; });
    } catch (const std::exception& e) {
        LOGE("generate exception: %s", e.what());
        return env->NewStringUTF(("[خطأ أصلي: " + std::string(e.what()) + "]").c_str());
    } catch (...) {
        LOGE("generate unknown exception");
        return env->NewStringUTF("[خطأ أصلي غير معروف]");
    }
    return env->NewStringUTF(output.c_str());
}

JNIEXPORT void JNICALL
Java_com_ainucleus_studio_engine_native_1_NativeLlama_nativeRequestStop(JNIEnv*, jclass) {
    g_stop_requested.store(true);
}

JNIEXPORT jint JNICALL
Java_com_ainucleus_studio_engine_native_1_NativeLlama_nativeGenerateStream(JNIEnv* env, jclass, jstring jprompt, jint max_tokens, jfloat temp, jfloat top_p, jobject callback) {
    if (!g_state || !g_state->ctx_gen || !g_state->model) return 0;
    std::string prompt = jstr_to_std(env, jprompt);
    jclass cb_class = env->GetObjectClass(callback);
    jmethodID cb_invoke = env->GetMethodID(cb_class, "invoke", "(Ljava/lang/Object;)Ljava/lang/Object;");
    int generated = 0;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        // تجميع بايتات UTF-8 غير المكتملة قبل إرسالها إلى Java (تقطيع التوكنات يقطع الحروف العربية/الرموز)
        std::string pending;
        auto flush_pending = [&](bool force) {
            if (pending.empty()) return;
            size_t valid = pending.size();
            {
                size_t i = pending.size();
                while (i > 0 && (((unsigned char)pending[i - 1] & 0xC0) == 0x80)) i--;
                if (i > 0) {
                    unsigned char lead = (unsigned char)pending[i - 1];
                    size_t need = 1;
                    if (lead >= 0xF0) need = 4;
                    else if (lead >= 0xE0) need = 3;
                    else if (lead >= 0xC0) need = 2;
                    size_t have = pending.size() - (i - 1);
                    if (have < need) valid = i - 1;
                } else {
                    valid = 0;
                }
            }
            if (valid == 0) {
                if (force) pending.clear();
                return;
            }
            std::string chunk = pending.substr(0, valid);
            pending.erase(0, valid);
            jstring jpiece = env->NewStringUTF(chunk.c_str());
            if (jpiece) {
                env->CallObjectMethod(callback, cb_invoke, jpiece);
                env->DeleteLocalRef(jpiece);
            }
        };
        generated = run_generate(g_state->model, g_state->ctx_gen, prompt, max_tokens, temp, top_p,
            [&](const std::string& piece) {
                pending += piece;
                flush_pending(false);
            });
        flush_pending(true);
    } catch (const std::exception& e) {
        LOGE("generateStream exception: %s", e.what());
    } catch (...) {
        LOGE("generateStream unknown exception");
    }
    env->DeleteLocalRef(cb_class);
    return generated;
}

// Embedding: يُشغَّل على سياق التمثيلات المستقل (embeddings=true) —
// لا يعطل سياق التوليد إطلاقاً (قيود b3600: المخزنان لا يتواجدان في سياق واحد)
JNIEXPORT jfloatArray JNICALL
Java_com_ainucleus_studio_engine_native_1_NativeLlama_nativeEmbed(JNIEnv* env, jclass, jstring jtext) {
    if (!g_state || !g_state->model) return nullptr;
    std::string text = jstr_to_std(env, jtext);
    if (text.empty()) return nullptr;

    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        llama_context* ectx = ensure_embd_context(g_state.get());
        if (!ectx) return nullptr;

        std::vector<llama_token> tokens = tokenize_text(g_state->model, text, true, 512);
        if (tokens.empty()) return nullptr;

        llama_kv_cache_clear(ectx);
        if (!decode_chunked(ectx, tokens.data(), (int)tokens.size(), 0)) return nullptr;

        const int n_embd = llama_n_embd(g_state->model);
        float* embd = llama_get_embeddings(ectx);
        if (!embd || n_embd <= 0) return nullptr;
        jfloatArray result = env->NewFloatArray(n_embd);
        if (!result) return nullptr;
        env->SetFloatArrayRegion(result, 0, n_embd, embd);
        return result;
    } catch (const std::exception& e) {
        LOGE("embed exception: %s", e.what());
        return nullptr;
    } catch (...) {
        LOGE("embed unknown exception");
        return nullptr;
    }
}

JNIEXPORT jint JNICALL
Java_com_ainucleus_studio_engine_native_1_NativeLlama_nativeCountTokens(JNIEnv* env, jclass, jstring jtext) {
    std::string text = jstr_to_std(env, jtext);
    if (!g_state || !g_state->model) return (int)(text.size() / 4) + 1;
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        std::vector<llama_token> tokens = tokenize_text(g_state->model, text, true, 8192);
        return (int)tokens.size();
    } catch (...) {
        return (int)(text.size() / 4) + 1;
    }
}

JNIEXPORT void JNICALL
Java_com_ainucleus_studio_engine_native_1_NativeLlama_nativeUnload(JNIEnv*, jclass) {
    if (g_state) {
        std::lock_guard<std::mutex> lock(g_mutex);
        free_contexts(g_state.get());
        if (g_state->model) { llama_free_model(g_state->model); g_state->model = nullptr; }
    }
    LOGI("model unloaded");
}

JNIEXPORT jlong JNICALL
Java_com_ainucleus_studio_engine_native_1_NativeLlama_nativeMemoryMB(JNIEnv*, jclass) {
    if (!g_state || !g_state->model) return 0L;
    return (jlong)(llama_model_size(g_state->model) / (1024 * 1024));
}

}
