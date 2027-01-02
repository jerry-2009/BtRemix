#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <stddef.h>
#include "quickjs.h"

#define MAX_BINARY_FIELD_BYTES (384 * 1024)

typedef struct {
    JSRuntime *rt;
    JSContext *ctx;
    JSValue dispatch;
    JSValue dispatch_binary;
    JNIEnv *env;
    jobject host;
    jmethodID invoke;
    jmethodID invoke_binary;
    jmethodID take_error;
    int64_t deadline;
    int timeout, oom, rejected;
} Driver;

static int64_t now_ns(void) {
    struct timespec ts;
    // Do not charge other sessions or Android scheduling stalls to the script.
    clock_gettime(CLOCK_THREAD_CPUTIME_ID, &ts);
    return (int64_t)ts.tv_sec * 1000000000 + ts.tv_nsec;
}

static int interrupted(JSRuntime *rt, void *opaque) {
    Driver *d = opaque;
    if (now_ns() >= d->deadline) d->timeout = 1;
    return d->timeout || d->oom;
}

// Count backing allocations, including headers. Record denied allocations even
// when JS catches the engine's exception. Never inspect untrusted error objects.
typedef union { max_align_t align; size_t bytes; } Header;
static size_t capacity(const void *p) { return p ? ((Header *)p)[-1].bytes - sizeof(Header) : 0; }
static void release(JSMallocState *s, void *p) {
    if (!p) return;
    Header *h = (Header *)p - 1;
    s->malloc_size -= h->bytes;
    s->malloc_count--;
    free(h);
}
static void *resize(JSMallocState *s, void *p, size_t n) {
    if (!n) { release(s, p); return NULL; }
    Header *old = p ? (Header *)p - 1 : NULL;
    size_t rest = s->malloc_size - (old ? old->bytes : 0);
    Header *h = NULL;
    if (n <= SIZE_MAX - sizeof(Header) && n + sizeof(Header) <= s->malloc_limit - rest)
        h = realloc(old, n + sizeof(Header));
    if (!h) { ((Driver *)s->opaque)->oom = 1; return NULL; }
    if (!p) s->malloc_count++;
    h->bytes = n + sizeof(Header);
    s->malloc_size = rest + h->bytes;
    return h + 1;
}
static void *allocate(JSMallocState *s, size_t n) { return resize(s, NULL, n); }
static const JSMallocFunctions allocator = { allocate, release, resize, capacity };

static void rejection(JSContext *ctx, JSValueConst promise, JSValueConst reason,
                      JS_BOOL handled, void *opaque) {
    Driver *d = opaque;
    d->rejected += handled ? -1 : 1;
}

static JSValue throw_host_error(Driver *d, JSContext *ctx) {
    JNIEnv *env = d->env;
    if (d->take_error) {
        jstring msg = (jstring)(*env)->CallObjectMethod(env, d->host, d->take_error);
        if (!(*env)->ExceptionCheck(env) && msg) {
            const char *utf = (*env)->GetStringUTFChars(env, msg, NULL);
            if (utf) {
                JSValue err = JS_ThrowTypeError(ctx, "%s", utf);
                (*env)->ReleaseStringUTFChars(env, msg, utf);
                return err;
            }
        }
    }
    return JS_ThrowTypeError(ctx, "invalid driver operation");
}

// Helper: copy a JS string, TypedArray, or ArrayBuffer into a newly allocated JNI jbyteArray.
static int js_arg_to_bytes(JSContext *ctx, JNIEnv *env, JSValueConst arg, size_t max_bytes, jbyteArray *out_arr) {
    *out_arr = NULL;
    if (JS_IsString(arg)) {
        size_t size = 0;
        const char *data = JS_ToCStringLen(ctx, &size, arg);
        if (!data) return -1;
        if (size > max_bytes) { JS_FreeCString(ctx, data); return 0; }
        jbyteArray arr = (*env)->NewByteArray(env, (jsize)size);
        if (arr && size > 0) (*env)->SetByteArrayRegion(env, arr, 0, (jsize)size, (const jbyte *)data);
        JS_FreeCString(ctx, data);
        if ((*env)->ExceptionCheck(env) || !arr) return -1;
        *out_arr = arr;
        return 1;
    }
    size_t offset = 0, len = 0, bpe = 0;
    JSValue ab = JS_GetTypedArrayBuffer(ctx, arg, &offset, &len, &bpe);
    if (!JS_IsException(ab)) {
        size_t ab_size = 0;
        uint8_t *buf = JS_GetArrayBuffer(ctx, &ab_size, ab);
        int ok = 0;
        if (buf && offset + len <= ab_size && len <= max_bytes) {
            jbyteArray arr = (*env)->NewByteArray(env, (jsize)len);
            if (arr && len > 0) (*env)->SetByteArrayRegion(env, arr, 0, (jsize)len, (const jbyte *)(buf + offset));
            if (!(*env)->ExceptionCheck(env) && arr) {
                *out_arr = arr;
                ok = 1;
            } else {
                ok = -1;
            }
        }
        JS_FreeValue(ctx, ab);
        return ok;
    }
    // Clear the exception set by JS_GetTypedArrayBuffer when arg is a raw ArrayBuffer.
    JS_FreeValue(ctx, JS_GetException(ctx));
    size_t ab_size = 0;
    uint8_t *buf = JS_GetArrayBuffer(ctx, &ab_size, arg);
    if (buf) {
        if (ab_size > max_bytes) return 0;
        jbyteArray arr = (*env)->NewByteArray(env, (jsize)ab_size);
        if (arr && ab_size > 0) (*env)->SetByteArrayRegion(env, arr, 0, (jsize)ab_size, (const jbyte *)buf);
        if ((*env)->ExceptionCheck(env) || !arr) return -1;
        *out_arr = arr;
        return 1;
    }
    JS_FreeValue(ctx, JS_GetException(ctx));
    return 0;
}

// Legacy UTF-8 host call. No native pointers, JNI objects or evaluation functions are exposed.
static JSValue host_call(JSContext *ctx, JSValueConst self, int argc, JSValueConst *args) {
    Driver *d = JS_GetContextOpaque(ctx);
    JNIEnv *env = d->env;
    if (argc != 4 || interrupted(d->rt, d)) return JS_ThrowInternalError(ctx, "invalid call");
    if ((*env)->PushLocalFrame(env, 8) != 0) return JS_EXCEPTION;
    JSValue result = JS_EXCEPTION;
    jbyteArray fields[4];
    for (int i = 0; i < 4; ++i) {
        if (!JS_IsString(args[i])) goto bad;
        size_t size;
        const char *data = JS_ToCStringLen(ctx, &size, args[i]);
        if (!data) goto done;
        if (size > 65535) { JS_FreeCString(ctx, data); goto bad; }
        fields[i] = (*env)->NewByteArray(env, (jsize)size);
        if (fields[i] && size > 0) (*env)->SetByteArrayRegion(env, fields[i], 0, (jsize)size, (const jbyte *)data);
        JS_FreeCString(ctx, data);
        if ((*env)->ExceptionCheck(env)) goto done;
    }
    jbyteArray out = (*env)->CallObjectMethod(env, d->host, d->invoke, fields[0], fields[1], fields[2], fields[3]);
    if ((*env)->ExceptionCheck(env)) goto done;
    if (!out) {
        result = throw_host_error(d, ctx);
        goto done;
    }
    jsize size = (*env)->GetArrayLength(env, out);
    jbyte *bytes = (*env)->GetByteArrayElements(env, out, NULL);
    if (bytes) {
        result = JS_NewStringLen(ctx, (const char *)bytes, size);
        (*env)->ReleaseByteArrayElements(env, out, bytes, JNI_ABORT);
    }
    goto done;
bad:
    result = JS_ThrowTypeError(ctx, "invalid driver operation");
done:
    (*env)->PopLocalFrame(env, NULL);
    return result;
}

// Zero-hex binary host call: accepts String, Uint8Array, or ArrayBuffer and returns ArrayBuffer.
static JSValue host_call_binary(JSContext *ctx, JSValueConst self, int argc, JSValueConst *args) {
    Driver *d = JS_GetContextOpaque(ctx);
    JNIEnv *env = d->env;
    if (argc != 4 || interrupted(d->rt, d)) return JS_ThrowInternalError(ctx, "invalid call");
    if ((*env)->PushLocalFrame(env, 8) != 0) return JS_EXCEPTION;
    JSValue result = JS_EXCEPTION;
    jbyteArray fields[4];
    for (int i = 0; i < 4; ++i) {
        size_t cap = (i == 2 || i == 3) ? MAX_BINARY_FIELD_BYTES : 65535;
        int rc = js_arg_to_bytes(ctx, env, args[i], cap, &fields[i]);
        if (rc < 0) goto done;
        if (rc == 0) {
            result = JS_ThrowTypeError(ctx, "invalid binary driver argument");
            goto done;
        }
    }
    jbyteArray out = (*env)->CallObjectMethod(env, d->host, d->invoke_binary, fields[0], fields[1], fields[2], fields[3]);
    if ((*env)->ExceptionCheck(env)) goto done;
    if (!out) {
        result = throw_host_error(d, ctx);
        goto done;
    }
    jsize size = (*env)->GetArrayLength(env, out);
    jbyte *bytes = (*env)->GetByteArrayElements(env, out, NULL);
    if (bytes) {
        result = JS_NewArrayBufferCopy(ctx, (const uint8_t *)bytes, (size_t)size);
        (*env)->ReleaseByteArrayElements(env, out, bytes, JNI_ABORT);
    } else if (size == 0) {
        result = JS_NewArrayBufferCopy(ctx, NULL, 0);
    }
done:
    (*env)->PopLocalFrame(env, NULL);
    return result;
}

static void destroy(Driver *d) {
    if (d->ctx) {
        JS_FreeValue(d->ctx, d->dispatch_binary);
        JS_FreeValue(d->ctx, d->dispatch);
        JS_FreeContext(d->ctx);
    }
    if (d->rt) JS_FreeRuntime(d->rt);
    free(d);
}

static int drain_jobs_and_finish(Driver *d, JSContext *ctx, JSValue result, int is_dispatch) {
    int fault = JS_IsException(result) || (is_dispatch ? 0 : JS_IsException(d->dispatch));
    JS_FreeValue(ctx, result);
    while (!fault && !interrupted(d->rt, d)) {
        JSContext *job = NULL;
        int status = JS_ExecutePendingJob(d->rt, &job);
        if (status == 0) break;
        if (status < 0) fault = 1;
    }
    if (fault) JS_FreeValue(ctx, JS_GetException(ctx));
    d->host = NULL;
    d->env = NULL;
    interrupted(d->rt, d);
    return d->oom ? 2 : d->timeout ? 1 : (fault || d->rejected > 0) ? 3 : 0;
}

#define JNI_FN(name) Java_com_Fusion_Btremix_driver_QuickJsVm_##name
JNIEXPORT jlong JNICALL JNI_FN(create)(JNIEnv *env, jobject host, jint heap) {
    Driver *d = calloc(1, sizeof(*d));
    if (!d) return 0;
    d->dispatch = JS_UNDEFINED;
    d->dispatch_binary = JS_UNDEFINED;
    jclass cls = (*env)->GetObjectClass(env, host);
    d->invoke = (*env)->GetMethodID(env, cls, "invoke", "([B[B[B[B)[B");
    d->invoke_binary = (*env)->GetMethodID(env, cls, "invokeBinary", "([B[B[B[B)[B");
    d->take_error = (*env)->GetMethodID(env, cls, "takeRecoverableError", "()Ljava/lang/String;");
    if (!d->invoke || !d->invoke_binary || !d->take_error || !(d->rt = JS_NewRuntime2(&allocator, d))) goto fail;
    JS_SetMemoryLimit(d->rt, heap);
    JS_SetMaxStackSize(d->rt, 256 * 1024);
    if (!(d->ctx = JS_NewContext(d->rt))) goto fail;
    JS_SetContextOpaque(d->ctx, d);
    JS_SetInterruptHandler(d->rt, interrupted, d);
    JS_SetHostPromiseRejectionTracker(d->rt, rejection, d);
    return (jlong)(intptr_t)d;
fail:
    destroy(d);
    return 0;
}

JNIEXPORT jint JNICALL JNI_FN(run)(JNIEnv *env, jobject host, jlong ptr, jint kind, jbyteArray input, jint ms) {
    Driver *d = (Driver *)(intptr_t)ptr;
    JSContext *ctx = d->ctx;
    d->env = env;
    d->host = host;
    d->deadline = now_ns() + (int64_t)ms * 1000000;
    JS_UpdateStackTop(d->rt);
    jsize n = (*env)->GetArrayLength(env, input);
    char *data = malloc((size_t)n + 1);
    if (!data) return 2;
    if (n > 0) (*env)->GetByteArrayRegion(env, input, 0, n, (jbyte *)data);
    data[n] = 0;
    JSValue result = JS_EXCEPTION;
    if (kind == 2) {
        JSValue event = JS_NewStringLen(ctx, data, n);
        result = JS_IsException(event) ? JS_EXCEPTION : JS_Call(ctx, d->dispatch, JS_UNDEFINED, 1, &event);
        JS_FreeValue(ctx, event);
    } else if (kind == 0 || kind == 1 || kind == 3) {
        const char *filename = kind == 0 ? "bootstrap.js" : (kind == 3 ? "overlay.js" : "driver.js");
        result = JS_Eval(ctx, data, n, filename, JS_EVAL_TYPE_GLOBAL);
        if (kind == 0 && !JS_IsException(result)) {
            JSValue fns[2];
            fns[0] = JS_NewCFunction(ctx, host_call, "call", 4);
            fns[1] = JS_NewCFunction(ctx, host_call_binary, "callBinary", 4);
            d->dispatch = JS_Call(ctx, result, JS_UNDEFINED, 2, fns);
            JS_FreeValue(ctx, fns[0]);
            JS_FreeValue(ctx, fns[1]);
            if (!JS_IsException(d->dispatch)) {
                d->dispatch_binary = JS_GetPropertyStr(ctx, d->dispatch, "binary");
            }
        }
    } else {
        result = JS_ThrowTypeError(ctx, "unknown evaluation kind");
    }
    free(data);
    return drain_jobs_and_finish(d, ctx, result, kind == 2);
}

JNIEXPORT jint JNICALL JNI_FN(runBinary)(
    JNIEnv *env, jobject host, jlong ptr, jint event_kind,
    jbyteArray channel, jbyteArray payload, jbyteArray meta_json, jint ms
) {
    Driver *d = (Driver *)(intptr_t)ptr;
    JSContext *ctx = d->ctx;
    d->env = env;
    d->host = host;
    d->deadline = now_ns() + (int64_t)ms * 1000000;
    JS_UpdateStackTop(d->rt);

    if (!JS_IsFunction(ctx, d->dispatch_binary)) {
        d->host = NULL;
        d->env = NULL;
        return 3;
    }

    jsize ch_len = channel ? (*env)->GetArrayLength(env, channel) : 0;
    jbyte *ch_ptr = (channel && ch_len > 0) ? (*env)->GetByteArrayElements(env, channel, NULL) : NULL;
    JSValue ch_val = JS_NewStringLen(ctx, ch_ptr ? (const char *)ch_ptr : "", (size_t)ch_len);
    if (ch_ptr) (*env)->ReleaseByteArrayElements(env, channel, ch_ptr, JNI_ABORT);

    jsize pay_len = payload ? (*env)->GetArrayLength(env, payload) : 0;
    jbyte *pay_ptr = (payload && pay_len > 0) ? (*env)->GetByteArrayElements(env, payload, NULL) : NULL;
    JSValue pay_val = JS_NewArrayBufferCopy(ctx, (const uint8_t *)pay_ptr, (size_t)pay_len);
    if (pay_ptr) (*env)->ReleaseByteArrayElements(env, payload, pay_ptr, JNI_ABORT);

    jsize meta_len = meta_json ? (*env)->GetArrayLength(env, meta_json) : 0;
    jbyte *meta_ptr = (meta_json && meta_len > 0) ? (*env)->GetByteArrayElements(env, meta_json, NULL) : NULL;
    JSValue meta_val = JS_NewStringLen(ctx, meta_ptr ? (const char *)meta_ptr : "{}", (size_t)meta_len);
    if (meta_ptr) (*env)->ReleaseByteArrayElements(env, meta_json, meta_ptr, JNI_ABORT);

    JSValue call_args[4];
    call_args[0] = JS_NewInt32(ctx, event_kind);
    call_args[1] = ch_val;
    call_args[2] = pay_val;
    call_args[3] = meta_val;

    JSValue result = JS_Call(ctx, d->dispatch_binary, JS_UNDEFINED, 4, call_args);
    for (int i = 0; i < 4; ++i) JS_FreeValue(ctx, call_args[i]);
    return drain_jobs_and_finish(d, ctx, result, 1);
}

JNIEXPORT void JNICALL JNI_FN(dispose)(JNIEnv *env, jobject host, jlong ptr) {
    destroy((Driver *)(intptr_t)ptr);
}
