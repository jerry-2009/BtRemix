(function (native) {
    "use strict";
    const call = (op, a = "", b = "", c = "") => native(op, String(a), String(b), String(c));
    const hex = bytes => {
        if (!(bytes instanceof Uint8Array)) throw new TypeError("expected Uint8Array");
        let result = "";
        for (let i = 0; i < bytes.length; ++i) result += bytes[i].toString(16).padStart(2, "0");
        return result;
    };
    const bytes = s => {
        const result = new Uint8Array(s.length / 2);
        for (let i = 0; i < result.length; ++i) result[i] = parseInt(s.slice(i * 2, i * 2 + 2), 16);
        return result;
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
    let companionResolver = null, inCompanionHook = false;
    const forbidInCompanionHook = name => {
        if (inCompanionHook) throw new Error(name + " is not allowed inside companion resolver");
    };
    const set = (key, value) => {
        forbidInCompanionHook("state.set");
        const binary = value instanceof Uint8Array;
        const tag = binary ? "bytes" : typeof value;
        if (!["bytes", "string", "boolean", "number"].includes(tag)) throw new TypeError("invalid state");
        call("SET", key, binary ? hex(value) : value, tag);
        state[key] = binary ? value.slice() : value;
    };
    const crypto = {
        randomBytes: n => bytes(call("crypto.randomBytes", n)),
        sha256: data => bytes(call("crypto.sha256", hex(data))),
        hmacSha256: (key, data) => bytes(call("crypto.hmacSha256", hex(data), hex(key))),
        crc32: data => Number(call("crypto.crc32", hex(data)))
    };
    for (const width of [8, 16]) {
        crypto["crc" + width] = (data, poly = width === 8 ? 7 : 0x1021, init = 0, xor = 0, reflect = false) =>
            Number(call("crypto.crc" + width, hex(data), "", [poly, init, xor, +reflect].join(",")));
    }
    for (const suffix of ["Encrypt", "Decrypt"]) {
        const ecb = "aesEcb" + suffix, cbc = "aesCbc" + suffix;
        crypto[ecb] = (key, data, pad = false) => bytes(call("crypto." + ecb, hex(data), hex(key), +pad));
        crypto[cbc] = (key, iv, data, pad = false) => bytes(call("crypto." + cbc, hex(data), hex(key), +pad + hex(iv)));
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
            send: (channel, data) => {
                forbidInCompanionHook("transport.send");
                call("SEND", channel, hex(data));
            },
            onBytes: (channel, fn) => {
                forbidInCompanionHook("transport.onBytes");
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
            setCompanionResolver: resolver => {
                if (phase !== "base" && phase !== "overlay") {
                    throw new Error("transport.setCompanionResolver() is only allowed during driver loading");
                }
                if (resolver === null || typeof resolver !== "object" || Array.isArray(resolver)) {
                    throw new TypeError("expected companion resolver object");
                }
                if (typeof resolver.match !== "function") {
                    throw new TypeError("companion resolver match must be a function");
                }
                if (resolver.isCompanion !== undefined && typeof resolver.isCompanion !== "function") {
                    throw new TypeError("companion resolver isCompanion must be a function");
                }
                const preferCompanion = resolver.preferCompanion === undefined ? false : resolver.preferCompanion;
                if (typeof preferCompanion !== "boolean") {
                    throw new TypeError("companion resolver preferCompanion must be a boolean");
                }
                const scanTimeoutMs = resolver.scanTimeoutMs === undefined ? 6000 : resolver.scanTimeoutMs;
                if (!Number.isSafeInteger(scanTimeoutMs) || scanTimeoutMs < 1000 || scanTimeoutMs > 30000) {
                    throw new RangeError("companion resolver scanTimeoutMs must be in 1000..30000");
                }
                const manufacturerId = resolver.manufacturerId === undefined ? null : resolver.manufacturerId;
                if (manufacturerId !== null && (!Number.isSafeInteger(manufacturerId) || manufacturerId < 0 || manufacturerId > 0xFFFF)) {
                    throw new RangeError("companion resolver manufacturerId must be null or in 0..65535");
                }
                companionResolver = {
                    preferCompanion,
                    scanTimeoutMs,
                    manufacturerId,
                    isCompanion: resolver.isCompanion || null,
                    match: resolver.match
                };
            },
            onConnected: fn => {
                forbidInCompanionHook("transport.onConnected");
                if (typeof fn !== "function") throw new TypeError("expected connect handler");
                connectListeners.push(fn);
            },
            onDisconnected: fn => {
                forbidInCompanionHook("transport.onDisconnected");
                if (typeof fn !== "function") throw new TypeError("expected disconnect handler");
                disconnectListeners.push(fn);
            }
        }),
        runtime: Object.freeze({
            markReady: () => {
                forbidInCompanionHook("runtime.markReady");
                call("READY");
            },
            failInit: (code, message) => {
                forbidInCompanionHook("runtime.failInit");
                call("FAIL", code, message);
            }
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
                forbidInCompanionHook("action.on");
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
                forbidInCompanionHook("timers.setTimeout");
                if (timers.size >= 16 || !Number.isSafeInteger(ms) || ms < 0 || typeof fn !== "function")
                    throw new RangeError("invalid timer");
                timers.set(++next, fn);
                call("TIMER", next, ms);
                return next;
            },
            clearTimeout: id => {
                forbidInCompanionHook("timers.clearTimeout");
                if (timers.delete(id)) call("CANCEL", id);
            }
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

    return input => {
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
                if (companionResolver !== null) {
                    call("COMPANION", "config", JSON.stringify({
                        preferCompanion: companionResolver.preferCompanion,
                        scanTimeoutMs: companionResolver.scanTimeoutMs,
                        manufacturerId: companionResolver.manufacturerId
                    }), "");
                }
                return;
            }
        }
        if (typeof event.kind === "string" && event.kind.startsWith("__")) {
            throw new Error("unexpected internal event: " + event.kind);
        }
        state = Object.create(null);
        for (const [k, v] of Object.entries(event.state || {})) state[k] = decode(v);
        switch (event.kind) {
            case "connect":
                for (let i = 0; i < connectListeners.length; ++i) {
                    connectListeners[i]({ deviceName: event.name });
                }
                break;
            case "disconnect":
                for (let i = 0; i < disconnectListeners.length; ++i) {
                    disconnectListeners[i](event.reason);
                }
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
            case "action": {
                const handler = actions.get(event.id);
                if (!handler) throw new Error("unregistered action");
                const params = Object.create(null);
                for (const [k, v] of Object.entries(event.params)) params[k] = decode(v);
                Promise.resolve(handler(params)).then(result => {
                    if (result?.ok === false) call("RESULT", event.token, result.error || "action failed", "error");
                    else call("RESULT", event.token, "", "ok");
                }, error => call("RESULT", event.token, String(error), "error"));
                break;
            }
            case "companion.isSelf": {
                if (!companionResolver || !companionResolver.isCompanion) {
                    call("COMPANION", "isSelf", "false", "");
                    break;
                }
                const sessionInfo = deepFreeze({
                    mac: String(event.session?.mac || ""),
                    name: event.session?.name == null ? undefined : String(event.session.name)
                });
                let matched = false;
                inCompanionHook = true;
                try {
                    matched = Boolean(companionResolver.isCompanion(sessionInfo));
                } finally {
                    inCompanionHook = false;
                }
                call("COMPANION", "isSelf", matched ? "true" : "false", "");
                break;
            }
            case "companion.match": {
                if (!companionResolver || !companionResolver.match) {
                    call("COMPANION", "match", "false", "");
                    break;
                }
                const sessionInfo = deepFreeze({
                    mac: String(event.session?.mac || ""),
                    name: event.session?.name == null ? undefined : String(event.session.name)
                });
                const rawMfg = event.candidate?.manufacturerData;
                const manufacturerData = Object.create(null);
                if (rawMfg && typeof rawMfg === "object" && !Array.isArray(rawMfg)) {
                    for (const [id, hexStr] of Object.entries(rawMfg)) {
                        if (typeof hexStr === "string" && hexStr.length % 2 === 0 && /^[0-9a-fA-F]*$/.test(hexStr)) {
                            manufacturerData[id] = bytes(hexStr);
                        }
                    }
                }
                const rawUuids = Array.isArray(event.candidate?.serviceUuids) ? event.candidate.serviceUuids : [];
                const candidateInfo = deepFreeze({
                    mac: String(event.candidate?.mac || ""),
                    name: event.candidate?.name == null ? undefined : String(event.candidate.name),
                    source: event.candidate?.source === "bonded" ? "bonded" : "scan",
                    rssi: typeof event.candidate?.rssi === "number" ? event.candidate.rssi : undefined,
                    manufacturerData,
                    serviceUuids: rawUuids.map(u => String(u))
                });
                let matched = false;
                inCompanionHook = true;
                try {
                    matched = Boolean(companionResolver.match(sessionInfo, candidateInfo));
                } finally {
                    inCompanionHook = false;
                }
                call("COMPANION", "match", matched ? "true" : "false", "");
                break;
            }
        }
    };
})
