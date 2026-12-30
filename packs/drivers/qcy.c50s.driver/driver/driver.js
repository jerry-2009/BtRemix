// SPDX-License-Identifier: GPL-3.0-only
// Protocol & behavior reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors).
// Ported and modified into a BtRemix QuickJS sandbox driver (2026-12) by FusionBT; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    const cfg = btremix.config || {};
    const ancEnabled = cfg.anc !== false;
    const lowLatencyEnabled = cfg.lowLatency !== false;
    // QcyWireCodec: validate the complete block list before emitting any state.
    const minFrameSize = 4;
    const readbackDelayMs = 120;
    const codes = { off: 0, anc: 1, ambient: 3 };
    function battery() { send([255, 3, 254, 1, 47]); }
    function noise() { send([255, 3, 254, 1, 12]); }
    function write(value) { send([255, 3, 12, 1, value]); }
    function lowLatency() { send([255, 3, 254, 1, 9]); }
    function writeLowLatency(on) { send([255, 3, 9, 1, on ? 1 : 2]); }
    function frameSize(b, i) { return b[i] === 255 ? b[i + 1] + 2 : 0; }

    function decodeBatteryBytes(p) {
        const data = {};
        ["left", "right", "case"].forEach((part, i) => {
            const value = p[i] & 127;
            if (value > 100) return;
            data["battery." + part] = value;
            data["battery." + part + "Charging"] = p[i] >= 128;
        });
        return data;
    }

    function decode(frame) {
        const blocks = [];
        for (let i = 2; i < frame.length;) {
            const tag = frame[i++], size = frame[i++];
            if (size == null || i + size > frame.length) return;
            blocks.push([tag, frame.slice(i, i + size)]);
            i += size;
        }
        for (const [tag, p] of blocks) {
            if (tag === 12 && p.length === 1) {
                report("noise", ["off", "anc", "anc", "ambient"][p[0]]);
            } else if (tag === 47 && p.length >= 3) {
                report("battery", decodeBatteryBytes(p));
            } else if (tag === 9 && p.length === 1) {
                report("lowLatency", p[0] === 1);
            }
        }
    }

    let buffer = [], pending = null, readbackTimer = null, init = null, ready = false, enabled = false, lowLatencyAvailable = false;
    function send(bytes) { transport.send("default", new Uint8Array(bytes)); }

    function clearReadback() {
        if (readbackTimer != null) {
            timers.clearTimeout(readbackTimer);
            readbackTimer = null;
        }
    }

    function finish(error) {
        clearReadback();
        if (!pending) return;
        timers.clearTimeout(pending.timer);
        pending.resolve(error ? { ok: false, error } : { ok: true });
        pending = null;
    }

    function request(cmd, transmit, target) {
        if (!ready || pending) return { ok: false, error: "busy" };
        return new Promise(resolve => {
            pending = { cmd, target, resolve, timer: timers.setTimeout(1800, () => finish("timeout")) };
            transmit();
        });
    }

    action.on("battery.refresh", () => request("battery", battery));
    action.on("anc.refresh", () => request("noise", noise));
    action.on("anc.setMode", ({ mode }) => {
        if (!enabled || typeof codes[mode] !== "number") return { ok: false, error: "unsupported" };
        return request("noise", () => {
            write(codes[mode]);
            readbackTimer = timers.setTimeout(readbackDelayMs, () => {
                readbackTimer = null;
                if (pending?.cmd === "noise") noise();
            });
        }, mode);
    });
    action.on("audio.setLowLatency", ({ enabled: target }) => {
        if (!lowLatencyAvailable || typeof target !== "boolean") return { ok: false, error: "unsupported" };
        return request("lowLatency", () => {
            writeLowLatency(target);
            readbackTimer = timers.setTimeout(readbackDelayMs, () => {
                readbackTimer = null;
                if (pending?.cmd === "lowLatency") lowLatency();
            });
        }, target);
    });

    function reset() {
        if (init != null) {
            timers.clearTimeout(init);
            init = null;
        }
        finish("disconnect");
        buffer = [];
        ready = enabled = lowLatencyAvailable = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        const hasInitBattery = state.get("battery.left") != null || state.get("battery.right") != null || state.get("battery.case") != null;
        reset();
        if (ancEnabled) state.set("available.anc", false);
        if (lowLatencyEnabled) state.set("available.lowLatency", false);
        if (hasInitBattery) {
            ready = true;
            runtime.markReady();
        } else {
            init = timers.setTimeout(5000, () => runtime.failInit("timeout", "无有效响应"));
            battery();
        }
        if (lowLatencyEnabled) lowLatency();
        if (ancEnabled) noise();
    });

    function report(kind, data) {
        if (kind === "noise") {
            if (!data) return;
            enabled = true;
            state.setMany({ "available.anc": true, ancMode: data });
            if (pending?.target && pending.target !== data) return;
        } else if (kind === "lowLatency") {
            const value = Boolean(data);
            lowLatencyAvailable = true;
            state.setMany({ "available.lowLatency": true, "audio.lowLatency": value });
            if (pending?.cmd === "lowLatency" && typeof pending.target === "boolean" && pending.target !== value) return;
        } else {
            if (!Object.keys(data).length) return;
            state.setMany(data);
        }
        if (!ready) {
            ready = true;
            if (init != null) {
                timers.clearTimeout(init);
                init = null;
            }
            runtime.markReady();
        }
        if (pending?.cmd === kind) finish();
    }

    transport.onBytes("battery", chunk => {
        if (chunk.length >= 3) report("battery", decodeBatteryBytes(Array.from(chunk)));
    });

    transport.onBytes("default", chunk => {
        buffer = buffer.concat(Array.from(chunk));
        let i = 0;
        while (buffer.length - i >= 2) {
            const size = frameSize(buffer, i);
            if (size < minFrameSize || size > 1024) { i++; continue; }
            if (i + size > buffer.length) break;
            decode(buffer.slice(i, i + size));
            i += size;
        }
        buffer = buffer.slice(i);
    });
})();
