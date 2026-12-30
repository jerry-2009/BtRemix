// SPDX-License-Identifier: GPL-3.0-only
// Protocol & behavior reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors).
// Ported and modified into a BtRemix QuickJS sandbox driver (2026-12) by FusionBT; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // RoseBudsFeelMk2WireCodec. The first payload can have an LTV extension.
    const header = 5;
    const codes = { anc: 1, off: 2, ambient: 3 };
    let sequence = 0;
    function command(cmd, p) {
        const b = [255, sequence, cmd, ...p];
        sequence = (sequence + 1) & 255;
        send([...b, b.reduce((s, x) => (s + x) & 255, 0), 170]);
    }

    function battery() {
        command(30, [250, 1, 7, 8, 9, 12, 13, 14, 18, 42, 43, 44, 45, 46, 47,
            49, 50, 51, 54, 55, 56, 57, 58, 59, 60, 61, 63, 69, 70, 73]);
    }
    function noise() { battery(); }
    function write(value) { command(2, [9, value]); }

    function findFrameEnd(b, start) {
        if (b[start] !== 221) return 0;
        let sum = 0;
        for (let j = start; j < b.length - 1 && j < start + 1023; j++) {
            if (j >= start + 3 + b[start + 2] && b[j] === sum && b[j + 1] === 170) return j + 2 - start;
            sum = (sum + b[j]) & 255;
        }
        return 0;
    }

    function frameSize(b, i) {
        if (b[i] !== 221) return 0;
        const size = findFrameEnd(b, i);
        if (size > 0) return size;
        // Resync immediately if another valid frame already sits later in the buffer.
        for (let k = i + 1; k <= b.length - header; k++) {
            if (b[k] === 221 && findFrameEnd(b, k) > 0) return 0;
        }
        return b.length - i < 1024 ? 1024 : 0;
    }

    function field(p) {
        if (p[0] === 9 && p.length >= 2) {
            // 4=WIND folds into anc per SOP §4.2.
            report("noise", [null, "anc", "off", "ambient", "anc", "anc", "anc"][p[1]]);
        } else if (p[0] === 12 && p.length >= 4) {
            const data = {};
            ["left", "right", "case"].forEach((part, i) => {
                const value = p[i + 1] & 127;
                if (value <= 100) data["battery." + part] = value;
            });
            report("battery", data);
        }
    }

    function block(p, depth = 0) {
        if (depth > 4) return;
        for (let i = 0; i < p.length;) {
            const size = p[i];
            if (size < 2 || i + 1 + size > p.length) {
                i += 1;
                continue;
            }
            const entry = p.slice(i + 1, i + 1 + size);
            field(entry);
            if (entry.length >= 4) block(entry.slice(1), depth + 1);
            i += 1 + size;
        }
    }

    function decode(frame) {
        const end = 3 + frame[2];
        const p = frame.slice(3, end);
        if ((p[0] === 9 && p.length === 2) || (p[0] === 12 && p.length === 4)) field(p);
        else block(p, 0);
        block(frame.slice(end, -2), 0);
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
            noise();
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
        sequence = 0;
        battery();
        state.set("available.anc", false);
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
