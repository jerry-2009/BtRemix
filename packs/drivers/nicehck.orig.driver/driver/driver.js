// SPDX-License-Identifier: GPL-3.0-only
// Protocol & behavior reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors).
// Ported and modified into a BtRemix QuickJS sandbox driver (2026-12) by FusionBT; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // NiceHckWireCodec: 4E, little-endian length, reserved byte, LE opcode.
    const header = 6;
    const retryDelays = [120, 250, 400];
    const codes = { off: 0, ambient: 1, anc: 2 };
    function battery() { send([78, 3, 0, 0, 5, 0]); }
    function noise() { send([78, 3, 0, 0, 1, 1]); }
    function write(value) { send([78, 5, 0, 0, 1, 2, value, 0]); }
    function frameSize(b, i) { return b[i] === 78 ? b[i + 1] + b[i + 2] * 256 + 3 : 0; }

    function decode(frame) {
        const opcode = frame[4] + frame[5] * 256;
        if (opcode === 257 && frame.length >= 7) {
            // 0x11 (17) is wind-noise mode; fold into anc per SOP §4.2.
            report("noise", ({ 0: "off", 1: "ambient", 2: "anc", 3: "anc", 16: "anc", 17: "anc" })[frame[6]]);
        } else if (opcode === 5 && frame.length >= 9) {
            const data = {};
            ["left", "right", "case"].forEach((part, i) => {
                const value = frame[6 + i];
                if (value > 0 && value <= 100) data["battery." + part] = value;
            });
            report("battery", data);
        }
    }

    let buffer = [], pending = null, readbackTimer = null, init = null, ready = false, enabled = false;
    function send(bytes) { transport.send("default", new Uint8Array(bytes)); }

    function clearReadback() {
        if (readbackTimer != null) {
            timers.clearTimeout(readbackTimer);
            readbackTimer = null;
        }
    }

    function scheduleReadback(step) {
        clearReadback();
        if (step >= retryDelays.length || !pending || pending.cmd !== "noise") return;
        readbackTimer = timers.setTimeout(retryDelays[step], () => {
            readbackTimer = null;
            if (!pending || pending.cmd !== "noise") return;
            noise();
            scheduleReadback(step + 1);
        });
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
            scheduleReadback(0);
        }, mode);
    });

    function reset() {
        if (init != null) { timers.clearTimeout(init); init = null; }
        finish("disconnect");
        buffer = [];
        ready = enabled = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        init = timers.setTimeout(5000, () => runtime.failInit("timeout", "无有效响应"));
        battery();
        state.set("available.anc", false);
        noise();
    });

    function report(kind, data) {
        if (kind === "noise") {
            if (!data) return;
            enabled = true;
            state.setMany({ "available.anc": true, ancMode: data });
            if (pending?.target && pending.target !== data) return;
        } else {
            if (!Object.keys(data).length) return;
            state.setMany(data);
        }
        if (!ready) {
            ready = true;
            timers.clearTimeout(init);
            init = null;
            runtime.markReady();
        }
        if (pending?.cmd === kind) finish();
    }

    transport.onBytes("default", chunk => {
        buffer = buffer.concat(Array.from(chunk));
        let i = 0;
        while (buffer.length - i >= header) {
            const size = frameSize(buffer, i);
            if (size < header || size > 1024) { i++; continue; }
            if (i + size > buffer.length) break;
            decode(buffer.slice(i, i + size));
            i += size;
        }
        buffer = buffer.slice(i);
    });
})();
