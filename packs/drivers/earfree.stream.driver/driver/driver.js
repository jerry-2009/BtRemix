// SPDX-License-Identifier: GPL-3.0-only
// Protocol & behavior reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors).
// Ported and modified into a BtRemix QuickJS sandbox driver (2026-12) by FusionBT; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // StarRingWireCodec and RoseEarfreeI5WireCodec.
    const header = 10;
    const codes = { anc: 0, off: 1, ambient: 3 };
    function battery() { send([8, 238, 0, 0, 0, 1, 1, 10, 0, 2]); }
    function noise() { send([8, 238, 0, 0, 0, 6, 2, 10, 0, 8]); }
    function sum(b) { return b.reduce((s, v) => (s + v) & 255, 0); }
    function write(value) {
        const frame = [8, 238, 0, 0, 0, 6, 130, 14, 0, 0, 0, 0, 0];
        frame[9 + value] = 1;
        send([...frame, sum(frame)]);
    }

    function frameSize(b, i) { return b[i] === 9 && b[i + 1] === 255 ? b[i + 7] : 0; }

    function validSum(b, i, size) {
        let total = 0;
        for (let j = i; j < i + size - 1; j++) total = (total + b[j]) & 255;
        return total === b[i + size - 1];
    }

    function decode(frame) {
        frame.pop();
        if (frame[5] === 6 && frame[6] === 2 && frame.length >= 13) {
            const bits = frame.slice(9, 13);
            if (sum(bits) === 1 && bits.every(v => v <= 1)) {
                // [0, 0, 1, 0] is wind-noise reduction; fold into anc per SOP §4.2.
                report("noise", ["anc", "off", "anc", "ambient"][bits.indexOf(1)]);
            }
        } else if (frame[5] === 1 && frame[6] === 1 && frame.length >= 16) {
            const data = {};
            ["left", "right", "case"].forEach((part, i) => {
                const value = frame[[11, 12, 15][i]];
                if (value <= 100) data["battery." + part] = value;
                if (btremix.config.charging && i < 2) data["battery." + part + "Charging"] = frame[13 + i] === 1;
            });
            report("battery", data);
        }
    }

    let buffer = [], pending = null, init = null, ready = false, enabled = false;
    function send(bytes) { transport.send("default", new Uint8Array(bytes)); }

    function finish(error) {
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
        }, mode);
    });

    function reset() {
        if (init != null) {
            timers.clearTimeout(init);
            init = null;
        }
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
            if (!validSum(buffer, i, size)) { i++; continue; }
            decode(buffer.slice(i, i + size));
            i += size;
        }
        buffer = buffer.slice(i);
    });
})();
