#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <stddef.h>
#include "quickjs.h"

typedef struct {
    JSRuntime *rt;
    JSContext *ctx;
    JSValue dispatch;
    JNIEnv *env;
    jobject host;
    jmethodID invoke;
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

// Only UTF-8 data crosses JNI. No native pointers, JNI objects or evaluation
// functions are exposed to package code.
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
        fields[i] = (*env)->NewByteArray(env, size);
        if (fields[i]) (*env)->SetByteArrayRegion(env, fields[i], 0, size, (const jbyte *)data);
        JS_FreeCString(ctx, data);
        if ((*env)->ExceptionCheck(env)) goto done;
    }
    jbyteArray out = (*env)->CallObjectMethod(env, d->host, d->invoke, fields[0], fields[1], fields[2], fields[3]);
    if ((*env)->ExceptionCheck(env)) goto done;
    if (!out) goto bad;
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

static void destroy(Driver *d) {
    if (d->ctx) {
        JS_FreeValue(d->ctx, d->dispatch);
        JS_FreeContext(d->ctx);
    }
    if (d->rt) JS_FreeRuntime(d->rt);
    free(d);
}

#define JNI_FN(name) Java_com_Fusion_Btremix_driver_QuickJsVm_##name
JNIEXPORT jlong JNICALL JNI_FN(create)(JNIEnv *env, jobject host, jint heap) {
    Driver *d = calloc(1, sizeof(*d));
    if (!d) return 0;
    d->dispatch = JS_UNDEFINED;
    d->invoke = (*env)->GetMethodID(env, (*env)->GetObjectClass(env, host), "invoke", "([B[B[B[B)[B");
    if (!d->invoke || !(d->rt = JS_NewRuntime2(&allocator, d))) goto fail;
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
    (*env)->GetByteArrayRegion(env, input, 0, n, (jbyte *)data);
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
            JSValue fn = JS_NewCFunction(ctx, host_call, "call", 4);
            d->dispatch = JS_Call(ctx, result, JS_UNDEFINED, 1, &fn);
            JS_FreeValue(ctx, fn);
        }
    } else {
        result = JS_ThrowTypeError(ctx, "unknown evaluation kind");
    }
    free(data);
    int fault = JS_IsException(result) || JS_IsException(d->dispatch);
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

JNIEXPORT void JNICALL JNI_FN(dispose)(JNIEnv *env, jobject host, jlong ptr) {
    destroy((Driver *)(intptr_t)ptr);
}
