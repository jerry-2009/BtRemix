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
    const actions = new Map(), receivers = new Map(), timers = new Map();
    let connect, disconnect, next = 0, state = Object.create(null);
    const set = (key, value) => {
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
        transport: {
            send: (channel, data) => { call("SEND", channel, hex(data)); },
            onBytes: (channel, fn) => { receivers.set(channel, fn); },
            onConnected: fn => { connect = fn; },
            onDisconnected: fn => { disconnect = fn; }
        },
        runtime: {
            markReady: () => { call("READY"); },
            failInit: (code, message) => { call("FAIL", code, message); }
        },
        state: {
            set, setMany: values => Object.entries(values).forEach(([key, value]) => set(key, value)),
            get: key => {
                const value = state[key];
                return value instanceof Uint8Array ? value.slice() : value ?? null;
            }
        },
        action: { on: (id, fn) => {
            if (typeof fn !== "function") throw new TypeError("expected action handler");
            actions.set(id, fn);
            call("REGISTER", id);
        } },
        timers: {
            setTimeout: (ms, fn) => {
                if (timers.size >= 16 || !Number.isSafeInteger(ms) || ms < 0 || typeof fn !== "function")
                    throw new RangeError("invalid timer");
                timers.set(++next, fn);
                call("TIMER", next, ms);
                return next;
            },
            clearTimeout: id => { if (timers.delete(id)) call("CANCEL", id); }
        },
        crypto,
        log: Object.fromEntries(["debug", "info", "warn"].map(level =>
            [level, message => { call("LOG", level, String(message).slice(0, 512)); }]))
    };
    for (const group of Object.values(api)) Object.freeze(group);
    Object.defineProperty(globalThis, "btremix", {value: Object.freeze(api)});
    for (const fn of [function(){}, async function(){}, function*(){}, async function*(){}]) {
        Object.defineProperty(Object.getPrototypeOf(fn), "constructor", {value: undefined, writable: false, configurable: false});
    }
    for (const key of ["eval", "Function", "SharedArrayBuffer", "Atomics", "WebAssembly"]) delete globalThis[key];

    return input => {
        const event = JSON.parse(input);
        state = Object.create(null);
        for (const [k, v] of Object.entries(event.state || {})) state[k] = decode(v);
        switch (event.kind) {
            case "connect": connect?.({deviceName: event.name}); break;
            case "disconnect": disconnect?.(event.reason); break;
            case "bytes": receivers.get(event.channel)?.(bytes(event.hex)); break;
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
        }
    };
})
