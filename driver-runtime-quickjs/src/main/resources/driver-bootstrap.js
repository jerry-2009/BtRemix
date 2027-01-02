(function (native, nativeBinary) {
    "use strict";
    const call = (op, a = "", b = "", c = "") => native(op, String(a), String(b), String(c));
    const EMPTY_BYTES = new Uint8Array(0);
    const ensureBytes = value => {
        if (!(value instanceof Uint8Array)) throw new TypeError("expected Uint8Array");
        return value;
    };
    const hex = value => {
        const buf = ensureBytes(value);
        let result = "";
        for (let i = 0; i < buf.length; ++i) result += buf[i].toString(16).padStart(2, "0");
        return result;
    };
    const bytes = s => {
        const result = new Uint8Array(s.length / 2);
        for (let i = 0; i < result.length; ++i) result[i] = parseInt(s.slice(i * 2, i * 2 + 2), 16);
        return result;
    };
    const asciiNumber = ab => {
        const u = new Uint8Array(ab);
        let s = "";
        for (let i = 0; i < u.length; ++i) s += String.fromCharCode(u[i]);
        return Number(s);
    };
    const decode = x => x !== null && typeof x === "object" ? bytes(x.hex) : x;
    const deepFreeze = (value, seen = new WeakSet()) => {
        if (value === null || (typeof value !== "object" && typeof value !== "function")) return value;
        if (ArrayBuffer.isView(value) || value instanceof ArrayBuffer) return value;
        if (seen.has(value)) return value;
        seen.add(value);
        for (const key of Reflect.ownKeys(value)) {
            const desc = Object.getOwnPropertyDescriptor(value, key);
            if (desc && "value" in desc) deepFreeze(desc.value, seen);
        }
        return Object.freeze(value);
    };
    const actions = new Map(), receivers = new Map(), interceptors = new Map(), timers = new Map();
    const connectListeners = [], disconnectListeners = [];
    let next = 0, state = Object.create(null);
    let phase = "init", config = deepFreeze({}), baseExports = deepFreeze({}), exportedObj = null, hasExported = false;
    const set = (key, value) => {
        const binary = value instanceof Uint8Array;
        const tag = binary ? "bytes" : typeof value;
        if (!["bytes", "string", "boolean", "number"].includes(tag)) throw new TypeError("invalid state");
        if (binary) {
            nativeBinary("SET", String(key), value, "bytes");
        } else {
            call("SET", key, value, tag);
        }
        state[key] = binary ? value.slice() : value;
    };
    const crypto = {
        randomBytes: n => new Uint8Array(nativeBinary("crypto.randomBytes", "", EMPTY_BYTES, String(n))),
        sha256: data => new Uint8Array(nativeBinary("crypto.sha256", "", ensureBytes(data), EMPTY_BYTES)),
        hmacSha256: (key, data) => new Uint8Array(nativeBinary("crypto.hmacSha256", "", ensureBytes(data), ensureBytes(key))),
        crc32: data => asciiNumber(nativeBinary("crypto.crc32", "", ensureBytes(data), EMPTY_BYTES))
    };
    for (const width of [8, 16]) {
        crypto["crc" + width] = (data, poly = width === 8 ? 7 : 0x1021, init = 0, xor = 0, reflect = false) =>
            asciiNumber(nativeBinary("crypto.crc" + width, "", ensureBytes(data), [poly, init, xor, +reflect].join(",")));
    }
    for (const suffix of ["Encrypt", "Decrypt"]) {
        const ecb = "aesEcb" + suffix, cbc = "aesCbc" + suffix;
        crypto[ecb] = (key, data, pad = false) =>
            new Uint8Array(nativeBinary("crypto." + ecb, String(+pad), ensureBytes(data), ensureBytes(key)));
        crypto[cbc] = (key, iv, data, pad = false) =>
            new Uint8Array(nativeBinary("crypto." + cbc, String(+pad) + hex(ensureBytes(iv)), ensureBytes(data), ensureBytes(key)));
    }
    const api = {
        get config() { return config; },
        driver: Object.freeze({
            export: exportsObj => {
                if (phase !== "base") throw new Error("btremix.driver.export() is only allowed while loading base driver");
                if (hasExported) throw new Error("btremix.driver.export() already called");
                if (exportsObj === null || typeof exportsObj !== "object" || Array.isArray(exportsObj)) {
                    throw new TypeError("expected exports object");
                }
                hasExported = true;
                exportedObj = exportsObj;
                baseExports = deepFreeze(exportsObj);
            },
            get base() { return baseExports; }
        }),
        transport: Object.freeze({
            send: (channel, data) => { nativeBinary("SEND", String(channel), ensureBytes(data), ""); },
            onBytes: (channel, fn) => {
                if (typeof fn !== "function") throw new TypeError("expected bytes handler");
                receivers.set(channel, fn);
            },
            interceptBytes: (channel, interceptor) => {
                if (phase !== "base" && phase !== "overlay") {
                    throw new Error("transport.interceptBytes() is only allowed during driver loading");
                }
                if (typeof channel !== "string" || !channel) throw new TypeError("expected channel name");
                if (typeof interceptor !== "function") throw new TypeError("expected bytes interceptor");
                let list = interceptors.get(channel);
                if (!list) {
                    list = [];
                    interceptors.set(channel, list);
                }
                list.push(interceptor);
            },
            onConnected: fn => {
                if (typeof fn !== "function") throw new TypeError("expected connect handler");
                connectListeners.push(fn);
            },
            onDisconnected: fn => {
                if (typeof fn !== "function") throw new TypeError("expected disconnect handler");
                disconnectListeners.push(fn);
            }
        }),
        runtime: Object.freeze({
            markReady: () => { call("READY"); },
            failInit: (code, message) => { call("FAIL", code, message); }
        }),
        state: Object.freeze({
            set,
            setMany: values => Object.entries(values).forEach(([key, value]) => set(key, value)),
            get: key => {
                const value = state[key];
                return value instanceof Uint8Array ? value.slice() : value ?? null;
            }
        }),
        action: Object.freeze({
            on: (id, fn) => {
                if (typeof fn !== "function") throw new TypeError("expected action handler");
                actions.set(id, fn);
                call("REGISTER", id);
            },
            override: (id, handler) => {
                if (phase !== "base" && phase !== "overlay") {
                    throw new Error("action.override() is only allowed during driver loading");
                }
                if (typeof id !== "string" || !id) throw new TypeError("expected action id");
                if (typeof handler !== "function") throw new TypeError("expected action override handler");
                const prev = actions.get(id);
                actions.set(id, params => {
                    let called = false;
                    const next = (...args) => {
                        if (called) throw new Error("next() called multiple times");
                        called = true;
                        if (!prev) throw new Error("No base handler registered for action: " + id);
                        const effective = (args.length === 0 || args[0] === undefined) ? params : args[0];
                        try {
                            return Promise.resolve(prev(effective));
                        } catch (error) {
                            return Promise.reject(error);
                        }
                    };
                    return handler(params, next);
                });
                if (!prev) call("REGISTER", id);
            }
        }),
        timers: Object.freeze({
            setTimeout: (ms, fn) => {
                if (timers.size >= 16 || !Number.isSafeInteger(ms) || ms < 0 || typeof fn !== "function")
                    throw new RangeError("invalid timer");
                timers.set(++next, fn);
                call("TIMER", next, ms);
                return next;
            },
            clearTimeout: id => { if (timers.delete(id)) call("CANCEL", id); }
        }),
        crypto: Object.freeze(crypto),
        log: Object.freeze(Object.fromEntries(["debug", "info", "warn"].map(level =>
            [level, message => { call("LOG", level, String(message).slice(0, 512)); }])))
    };
    Object.defineProperty(globalThis, "btremix", { value: Object.freeze(api) });
    for (const fn of [function(){}, async function(){}, function*(){}, async function*(){}]) {
        Object.defineProperty(Object.getPrototypeOf(fn), "constructor", {value: undefined, writable: false, configurable: false});
    }
    for (const key of ["eval", "Function", "SharedArrayBuffer", "Atomics", "WebAssembly"]) delete globalThis[key];

    const dispatchBytes = (channel, payload) => {
        const list = interceptors.get(channel);
        const receiver = receivers.get(channel);
        if (!list || list.length === 0) {
            receiver?.(payload);
            return;
        }
        let dispatchChain = current => {
            receiver?.(current);
        };
        for (let i = 0; i < list.length; ++i) {
            const interceptor = list[i];
            const downstream = dispatchChain;
            dispatchChain = current => {
                let called = false;
                const next = (...args) => {
                    if (called) throw new Error("next() called multiple times");
                    called = true;
                    const forwarded = (args.length === 0 || args[0] === undefined) ? current : args[0];
                    if (!(forwarded instanceof Uint8Array)) throw new TypeError("expected Uint8Array");
                    downstream(forwarded);
                };
                interceptor(current, next);
            };
        }
        dispatchChain(payload);
    };

    const loadState = rawState => {
        state = Object.create(null);
        for (const [k, v] of Object.entries(rawState || {})) state[k] = decode(v);
    };

    const dispatchAction = (id, token, rawParams) => {
        const handler = actions.get(id);
        if (!handler) throw new Error("unregistered action");
        const params = Object.create(null);
        for (const [k, v] of Object.entries(rawParams || {})) params[k] = decode(v);
        Promise.resolve(handler(params)).then(result => {
            if (result?.ok === false) call("RESULT", token, result.error || "action failed", "error");
            else call("RESULT", token, "", "ok");
        }, error => call("RESULT", token, String(error), "error"));
    };

    const dispatch = input => {
        const event = JSON.parse(input);
        switch (event.kind) {
            case "__init_config": {
                if (phase !== "init") throw new Error("unexpected __init_config in phase " + phase);
                if (event.config === null || typeof event.config !== "object" || Array.isArray(event.config)) {
                    throw new TypeError("driver config must be a JSON object");
                }
                config = deepFreeze(event.config);
                phase = "base";
                return;
            }
            case "__enter_overlay": {
                if (phase !== "base") throw new Error("unexpected __enter_overlay in phase " + phase);
                baseExports = deepFreeze(exportedObj || {});
                phase = "overlay";
                return;
            }
            case "__finish_load": {
                if (phase !== "base" && phase !== "overlay") {
                    throw new Error("unexpected __finish_load in phase " + phase);
                }
                if (phase === "base") baseExports = deepFreeze(exportedObj || {});
                phase = "runtime";
                return;
            }
        }
        if (typeof event.kind === "string" && event.kind.startsWith("__")) {
            throw new Error("unexpected internal event: " + event.kind);
        }
        loadState(event.state);
        switch (event.kind) {
            case "connect":
                for (let i = 0; i < connectListeners.length; ++i) connectListeners[i]({ deviceName: event.name });
                break;
            case "disconnect":
                for (let i = 0; i < disconnectListeners.length; ++i) disconnectListeners[i](event.reason);
                break;
            case "bytes":
                dispatchBytes(event.channel, bytes(event.hex));
                break;
            case "timer": {
                const handler = timers.get(event.id);
                timers.delete(event.id);
                handler?.();
                break;
            }
            case "action":
                dispatchAction(event.id, event.token, event.params);
                break;
        }
    };

    // Binary fast-path: payload arrives directly as a raw ArrayBuffer (zero hex decoding).
    dispatch.binary = (kindCode, channel, arrayBuffer, metaJson) => {
        const meta = metaJson ? JSON.parse(metaJson) : {};
        loadState(meta.state);
        switch (kindCode) {
            case 1: // CONNECT
                for (let i = 0; i < connectListeners.length; ++i) connectListeners[i]({ deviceName: meta.name });
                break;
            case 2: // DISCONNECT
                for (let i = 0; i < disconnectListeners.length; ++i) disconnectListeners[i](meta.reason);
                break;
            case 3: // BYTES
                dispatchBytes(channel, new Uint8Array(arrayBuffer));
                break;
            case 4: { // TIMER
                const handler = timers.get(meta.id);
                timers.delete(meta.id);
                handler?.();
                break;
            }
            case 5: // ACTION
                dispatchAction(meta.id, meta.token, meta.params);
                break;
            default:
                throw new Error("unknown binary event kind: " + kindCode);
        }
    };

    return dispatch;
})
