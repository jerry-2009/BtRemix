// HyperEars 4b5ab1a: HuaweiFreebudsSppCodec and HonorX5sSppCodec.
// XMODEM also reproduces the X5s query, smart ANC, bypass and off vectors.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action, crypto, config } = btremix;
    const modes = ["off", "anc", "ambient"].slice(0, config.modes);
    const pro3AncLevels = ["normal", "comfort", "ultra", "dynamic"];
    const pro3AmbientLevels = { 1: "voice_boost", 2: "normal" };
    const pro3AmbientWire = { voice_boost: 1, normal: 2 };
    const honorDepths = ["deep", "smart", "light", "medium"];
    let buffer = [], pending, readbackTimer = null, init, ready, enabled, singleEarbud = false;

    function crc(bytes) {
        return crypto.crc16(new Uint8Array(bytes), 0x1021, 0, 0, false);
    }

    function send(cmd, params) {
        const bytes = [0x5a, 0, params.length + 3, 0, cmd >> 8, cmd & 255, ...params];
        const sum = crc(bytes);
        transport.send("default", new Uint8Array([...bytes, sum >> 8, sum & 255]));
    }

    function battery() { send(0x0108, [1, 0, 2, 0, 3, 0]); }
    function noise() { send(0x2b2a, config.honor ? [1, 0] : [1, 0, 2, 0]); }

    function clearReadback() {
        if (readbackTimer != null) {
            timers.clearTimeout(readbackTimer);
            readbackTimer = null;
        }
    }

    function scheduleNoiseReadback() {
        clearReadback();
        if (config.honor) return;
        readbackTimer = timers.setTimeout(120, () => {
            readbackTimer = null;
            if (pending?.cmd === 0x2b2a) noise();
        });
    }

    function finish(error) {
        clearReadback();
        if (!pending) return;
        timers.clearTimeout(pending.timer);
        pending.resolve(error ? { ok: false, error } : { ok: true });
        pending = null;
    }

    function request(cmd, transmit, matcher) {
        if (!ready || pending) return { ok: false, error: "busy" };
        return new Promise(resolve => {
            pending = { cmd, matcher, resolve, timer: timers.setTimeout(1800, () => finish("timeout")) };
            transmit();
        });
    }

    action.on("battery.refresh", () => request(0x0108, battery));
    if (modes.length) {
        action.on("anc.refresh", () => request(0x2b2a, noise));
        action.on("anc.setMode", ({ mode }) => {
            const index = modes.indexOf(mode);
            if (!enabled || index < 0) return { ok: false, error: "unsupported" };
            return request(0x2b2a, () => {
                const level = config.honor ? Number(index === 1) : index ? 255 : 0;
                send(0x2b04, [1, 2, index, level]);
                scheduleNoiseReadback();
            }, info => info.mode === mode);
        });
    }
    if (config.pro3Level) {
        action.on("anc.setLevel", ({ value }) => {
            const wire = pro3AncLevels.indexOf(value);
            if (!enabled || wire < 0) return { ok: false, error: "unsupported" };
            return request(0x2b2a, () => {
                send(0x2b04, [1, 2, 1, wire]);
                scheduleNoiseReadback();
            }, info => info.mode === "anc" && info.ancLevel === value);
        });
        action.on("anc.setAmbientLevel", ({ value }) => {
            const wire = pro3AmbientWire[value];
            if (!enabled || typeof wire !== "number") return { ok: false, error: "unsupported" };
            return request(0x2b2a, () => {
                send(0x2b04, [1, 2, 2, wire]);
                scheduleNoiseReadback();
            }, info => info.mode === "ambient" && info.ambientLevel === value);
        });
    }
    if (config.honorDepth) {
        action.on("anc.setLevel", ({ value }) => {
            const wire = honorDepths.indexOf(value);
            if (!enabled || wire < 0) return { ok: false, error: "unsupported" };
            return request(0x2b2a, () => {
                send(0x2b04, [1, 2, 1, wire]);
            }, info => info.mode === "anc" && info.ancLevel === value);
        });
    }

    function reset() {
        if (init != null) {
            timers.clearTimeout(init);
            init = null;
        }
        finish("disconnect");
        buffer = [];
        ready = enabled = singleEarbud = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        init = timers.setTimeout(5000, () => runtime.failInit("timeout", "SPP 无有效响应"));
        battery();
        if (modes.length) {
            state.set("available.anc", false);
            if (config.pro3Level) {
                state.setMany({ "available.ancLevel": false, "available.ambientLevel": false, "available.modeLevel": false });
            }
            if (config.honorDepth) {
                state.set("available.ancLevel", false);
            }
            noise();
        }
    });

    function decodeHonorMode(x, y) {
        if (singleEarbud) {
            if (x === 1 && y === 0) return { mode: "off", depth: null };
            if (y === 1) return { mode: "anc", depth: null };
            if (y === 2) return { mode: "ambient", depth: null };
            if (x === 0 && y === 0) return { mode: "off", depth: null };
            return null;
        }
        if (x === 1) {
            if (y === 0) return { mode: "off", depth: null };
            if (y >= 0 && y <= 3) return { mode: "anc", depth: honorDepths[y] };
            return null;
        }
        if (y === 1) return { mode: "anc", depth: "deep" };
        if (y === 2) return { mode: "ambient", depth: null };
        if (y === 0) return { mode: "off", depth: null };
        return null;
    }

    function decode(frame) {
        if (frame[3] !== 0) return;
        const cmd = frame[4] * 256 + frame[5];
        const fields = {};
        for (let i = 6; i < frame.length;) {
            const tag = frame[i++], size = frame[i++];
            if (size == null || i + size > frame.length) return;
            fields[tag] = frame.slice(i, i + size);
            i += size;
        }
        let matchInfo = null;
        if (cmd === 0x0108 || cmd === 0x0127) {
            const values = fields[2];
            if (!values || values.length !== 3 || !values.some(v => v > 0 && v <= 100)) return;
            if (config.honor) singleEarbud = values[0] === 0 || values[1] === 0;
            ["left", "right", "case"].forEach((key, i) => {
                if (values[i] > 0 && values[i] <= 100) state.set("battery." + key, values[i]);
            });
            if (config.honor && fields[3]?.length === 3) state.set("battery.caseCharging", fields[3][2] === 1);
        } else if (modes.length && cmd === 0x2b2a && fields[1]?.length === 2) {
            const [x, y] = fields[1];
            let mode = null, ancLevel = null, ambientLevel = null;
            if (config.honor) {
                const decoded = decodeHonorMode(x, y);
                if (!decoded || modes.indexOf(decoded.mode) < 0) return;
                mode = decoded.mode;
                ancLevel = decoded.depth;
            } else {
                if (!modes[y]) return;
                mode = modes[y];
                if (config.pro3Level) {
                    if (mode === "anc") ancLevel = pro3AncLevels[x] || null;
                    else if (mode === "ambient") ambientLevel = pro3AmbientLevels[x] || null;
                }
            }
            enabled = true;
            const updates = { "available.anc": true, ancMode: mode };
            if (config.pro3Level) {
                updates["available.ancLevel"] = mode === "anc" && !!ancLevel;
                updates["available.ambientLevel"] = mode === "ambient" && !!ambientLevel;
                updates["available.modeLevel"] = updates["available.ancLevel"] || updates["available.ambientLevel"];
                if (ancLevel) updates.ancLevel = ancLevel;
                if (ambientLevel) updates["anc.ambientLevel"] = ambientLevel;
            } else if (config.honorDepth) {
                updates["available.ancLevel"] = mode === "anc" && !!ancLevel;
                if (ancLevel) updates.ancLevel = ancLevel;
            }
            state.setMany(updates);
            matchInfo = { mode, ancLevel, ambientLevel };
        } else {
            if (modes.length && !config.honor && cmd === 0x2b03) {
                clearReadback();
                noise();
            }
            return;
        }
        if (!ready) {
            ready = true;
            timers.clearTimeout(init);
            init = null;
            runtime.markReady();
        }
        if (pending?.cmd === cmd && (!pending.matcher || (matchInfo && pending.matcher(matchInfo)))) {
            finish();
        }
    }

    transport.onBytes("default", chunk => {
        buffer = buffer.concat(Array.from(chunk));
        let i = 0;
        while (buffer.length - i >= 4) {
            const length = buffer[i + 1] * 256 + buffer[i + 2];
            if (buffer[i] !== 90 || buffer[i + 3] !== 0 || length < 3 || length > 4091) {
                i++;
                continue;
            }
            const end = i + 3 + length;
            if (end + 2 > buffer.length) break;
            const frame = buffer.slice(i, end);
            if (crc(frame) !== buffer[end] * 256 + buffer[end + 1]) {
                i++;
                continue;
            }
            if (length >= 4) decode(frame);
            i = end + 2;
        }
        buffer = buffer.slice(i);
    });
})();
