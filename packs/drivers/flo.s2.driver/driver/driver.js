// SPDX-License-Identifier: GPL-3.0-only
// Protocol & behavior reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors).
// Ported and modified into a BtRemix QuickJS sandbox driver (2026-12) by FusionBT; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // FloS2WireCodec. EQ ACK has no preset, read the full state to confirm.
    const header = 6;
    const names = ["standard", "swim", "voice", "boost"];
    const codes = { standard: 0, swim: 1, voice: 2, boost: 3 };
    function crc(b) { return btremix.crypto.crc16(new Uint8Array(b), 0x1021, 65535, 0, false); }
    function battery() { send([174, 102, 255, 0, 216, 230]); }
    function write(value) {
        const body = [174, 103, 3, 1, value];
        const c = crc(body);
        send([...body, c & 255, c >> 8]);
    }

    function frameSize(b, i) { return b[i] === 174 ? b[i + 3] + 6 : 0; }
    function validCrc(b, i, size) {
        const expected = b[i + size - 2] + b[i + size - 1] * 256;
        return crc(b.slice(i, i + size - 2)) === expected;
    }

    function decode(f) {
        if (f[1] === 103 && f[2] === 131 && f[3] === 1 && pending?.target) {
            clearFallbackReadback();
            if (f[4]) finish("eq_error");
            else battery();
        }
        if (f[1] !== 102) return;
        if (f[2] === 224 && f[3] >= 1) {
            const data = { "battery.left": Math.min(100, f[4]) };
            if (f[3] >= 2 && f[5] <= 2) data["battery.leftCharging"] = f[5] === 1;
            report("push", data);
        } else if (f[2] === 255 && f[3] === 72) {
            const percent = f[29] + f[30] * 256;
            if (percent <= 100) report("battery", { "battery.left": percent });
            report("preset", names[f[53]]);
        }
    }

    let buffer = [], pending = null, fallbackTimer = null, init = null, ready = false, enabled = false;
    function send(bytes) { transport.send("default", new Uint8Array(bytes)); }

    function clearFallbackReadback() {
        if (fallbackTimer != null) {
            timers.clearTimeout(fallbackTimer);
            fallbackTimer = null;
        }
    }

    function finish(error) {
        clearFallbackReadback();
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
    action.on("eq.setPreset", ({ preset: mode }) => {
        if (!enabled || typeof codes[mode] !== "number") return { ok: false, error: "unsupported" };
        return request("preset", () => {
            write(codes[mode]);
            fallbackTimer = timers.setTimeout(300, () => {
                fallbackTimer = null;
                if (pending?.cmd === "preset") battery();
            });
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
        state.set("available.eq", false);
    });

    function report(kind, data) {
        if (kind === "preset") {
            if (!data) return;
            enabled = true;
            state.setMany({ "available.eq": true, "eq.preset": data });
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
            if (!validCrc(buffer, i, size)) { i++; continue; }
            decode(buffer.slice(i, i + size));
            i += size;
        }
        buffer = buffer.slice(i);
    });
})();
