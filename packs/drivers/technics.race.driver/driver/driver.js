// SPDX-License-Identifier: GPL-3.0-only
// Protocol & behavior reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors).
// Ported and modified into a BtRemix QuickJS sandbox driver (2026-12) by FusionBT; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // TechnicsRaceWireCodec. Preserve the ordered Outside Control sequence and user levels.
    const header = 6;
    const codes = { off: 0, anc: 1, ambient: 2 };
    let queue = [], pacing = null;
    let ancLevel = 100, ambientLevel = 50;

    function drain() {
        if (!queue.length) {
            pacing = null;
            return;
        }
        const frame = queue.shift();
        transport.send("default", new Uint8Array(frame));
        pacing = queue.length ? timers.setTimeout(120, drain) : null;
    }

    function enqueue(frames) {
        for (const frame of frames) queue.push(frame);
        if (pacing == null) drain();
    }

    function clearQueue() {
        queue = [];
        if (pacing != null) {
            timers.clearTimeout(pacing);
            pacing = null;
        }
    }

    const query = [5, 90, 2, 0, 10, 0];
    function battery() {
        enqueue([
            [5, 90, 3, 0, 214, 12, 0],
            [5, 90, 3, 0, 214, 12, 1],
            [5, 90, 2, 0, 64, 0],
        ]);
    }
    function noise() { enqueue([query]); }
    function write(value, nc = ancLevel, amb = ambientLevel) {
        const frames = [[5, 90, 3, 0, 104, 0, 0]];
        if (value === 2) frames.push([5, 90, 4, 0, 34, 0, 0, 0]);
        frames.push([5, 90, 5, 0, 11, 0, value, nc, amb]);
        if (value === 1) frames.push([5, 90, 4, 0, 57, 0, 32, 2]);
        frames.push(query);
        enqueue(frames);
    }

    function frameSize(b, i) {
        const size = 4 + b[i + 2] + 256 * b[i + 3];
        return b[i] === 5 && [90, 91, 92, 93].includes(b[i + 1]) && size <= 512 ? size : 0;
    }

    function decode(f) {
        if (f.length < 7 || f[6] !== 0) return;
        const id = f[4] + f[5] * 256;
        if (id === 0x0cd6 && (f[1] === 91 || f[1] === 93) && f.length >= 9 && f[7] <= 1 && f[8] <= 100) {
            report("battery", { [f[7] ? "battery.left" : "battery.right"]: f[8] });
        } else if (id === 64 && (f[1] === 91 || f[1] === 93) && f.length >= 8 && f[7] <= 100) {
            report("battery", { "battery.case": f[7] });
        } else if (id === 10 && f[1] === 91 && f.length >= 10 && f[7] <= 2 && f[8] <= 100 && f[9] <= 100) {
            ancLevel = f[8];
            ambientLevel = f[9];
            report("noise", {
                mode: ["off", "anc", "ambient"][f[7]],
                ancLevel: f[8],
                ambientLevel: f[9],
            });
        }
    }

    let buffer = [], pending = null, init = null, ready = false, enabled = false;

    function finish(error) {
        if (!pending) return;
        clearQueue();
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

    action.on("battery.refresh", () => request("battery", battery));
    action.on("anc.refresh", () => request("noise", noise));
    action.on("anc.setMode", ({ mode }) => {
        if (!enabled || typeof codes[mode] !== "number") return { ok: false, error: "unsupported" };
        return request("noise", () => {
            write(codes[mode]);
        }, info => info.mode === mode);
    });
    action.on("anc.setLevel", ({ value }) => {
        if (!enabled || typeof value !== "number" || value < 0 || value > 100) return { ok: false, error: "unsupported" };
        const level = Math.round(value);
        return request("noise", () => {
            write(codes.anc, level, ambientLevel);
        }, info => info.mode === "anc" && info.ancLevel === level);
    });
    action.on("anc.setAmbientLevel", ({ value }) => {
        if (!enabled || typeof value !== "number" || value < 0 || value > 100) return { ok: false, error: "unsupported" };
        const level = Math.round(value);
        return request("noise", () => {
            write(codes.ambient, ancLevel, level);
        }, info => info.mode === "ambient" && info.ambientLevel === level);
    });

    function reset() {
        clearQueue();
        if (init != null) { timers.clearTimeout(init); init = null; }
        finish("disconnect");
        buffer = [];
        ancLevel = 100;
        ambientLevel = 50;
        ready = enabled = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        init = timers.setTimeout(5000, () => runtime.failInit("timeout", "无有效响应"));
        state.set("available.anc", false);
        battery();
        noise();
    });

    function report(kind, data) {
        if (kind === "noise") {
            if (!data || !data.mode) return;
            enabled = true;
            state.setMany({
                "available.anc": true,
                ancMode: data.mode,
                ancLevel: data.ancLevel,
                "anc.ambientLevel": data.ambientLevel,
            });
            if (pending?.matcher && !pending.matcher(data)) return;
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
            if (size < header || size > 512) { i++; continue; }
            if (i + size > buffer.length) break;
            decode(buffer.slice(i, i + size));
            i += size;
        }
        buffer = buffer.slice(i);
    });
})();
