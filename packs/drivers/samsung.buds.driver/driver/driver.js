// SPDX-License-Identifier: GPL-3.0-only
// Protocol & behavior reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors).
// Ported and modified into a BtRemix QuickJS sandbox driver (2026-12) by FusionBT; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // SamsungBudsCodec. Wait for unsolicited status before sending manager information.
    const header = 7;
    const maxFrameSize = 1027;
    const cfg = btremix.config;
    const codes = { off: 0, anc: 1, ambient: 2 };
    function crc(b) { return btremix.crypto.crc16(new Uint8Array(b), 0x1021, 0, 0, false); }
    function packet(body) {
        const c = crc(body);
        const len = body.length + 2;
        send([253, len & 255, (len >> 8) & 3, ...body, c & 255, c >> 8, 221]);
    }
    function write(value) { packet([cfg.live ? 152 : 120, value]); }

    function frameSize(b, i) {
        return b[i] === 253 ? 4 + b[i + 1] + 256 * (b[i + 2] & 3) : 0;
    }

    function validFrame(b, i, size) {
        if (b[i + size - 1] !== 221) return false;
        const body = b.slice(i + 3, i + size - 3);
        const expected = b[i + size - 3] + 256 * b[i + size - 2];
        return crc(body) === expected;
    }

    function decode(frame) {
        const body = frame.slice(3, -3);
        const id = body[0], p = body.slice(1);
        const ext = id === 97;
        if ((id === 96 && p.length >= 7) || (ext && p.length >= 8)) {
            const data = {};
            const flags = p[ext ? cfg.extCharging : cfg.legacy ? -1 : 7];
            ["left", "right", "case"].forEach((part, i) => {
                const value = p[(ext ? 1 : 0) + [1, 2, 6][i]];
                if (value <= 100) data["battery." + part] = value;
                if (flags != null && value <= 100) data["battery." + part + "Charging"] = !!(flags & [16, 4, 1][i]);
            });
            report("battery", data);
        }
        if (ext || id === (cfg.live ? 155 : 119)) {
            const value = p[ext ? 12 : 0];
            if (value < cfg.modes) report("noise", ["off", "anc", "ambient"][value]);
        } else if (id === 66 && p.length >= 2 && p[0] === (cfg.live ? 152 : 120)) {
            const value = p[1];
            if (value < cfg.modes) report("noise", ["off", "anc", "ambient"][value]);
        }
    }

    let buffer = [], pending, init, ready, enabled;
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

    action.on("anc.setMode", ({ mode }) => {
        if (!enabled || codes[mode] >= cfg.modes || typeof codes[mode] !== "number") return { ok: false, error: "unsupported" };
        return request("noise", () => {
            write(codes[mode]);
        }, mode);
    });

    function reset() {
        if (init != null) timers.clearTimeout(init);
        finish("disconnect");
        buffer = [];
        ready = enabled = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        init = timers.setTimeout(5000, () => runtime.failInit("timeout", "无有效响应"));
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
            runtime.markReady();
            packet([136, 1, 2, 35]);
        }
        if (pending?.cmd === kind) finish();
    }

    transport.onBytes("default", chunk => {
        buffer = buffer.concat(Array.from(chunk));
        let i = 0;
        while (buffer.length - i >= header) {
            const size = frameSize(buffer, i);
            if (size < header || size > maxFrameSize) { i++; continue; }
            if (i + size > buffer.length) break;
            if (!validFrame(buffer, i, size)) { i++; continue; }
            decode(buffer.slice(i, i + size));
            i += size;
        }
        buffer = buffer.slice(i);
    });
})();
