// SPDX-License-Identifier: GPL-3.0-only
// Protocol & behavior reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors).
// Ported and modified into a BtRemix QuickJS sandbox driver (2026-12) by FusionBT; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // RoseCeramicsXWireCodec. Only the noise characteristic has a known value layout.
    const header = 8;
    const readbackDelayMs = 120;
    const codes = { anc: 1, ambient: 2, off: 3 };
    function noise() { send([0, 39, 1, 0, 1, 12]); }
    function write(value) { send([0, 44, 1, 0, 1, value]); }
    function frameSize(b, i) {
        return b[i] === 0 && [39, 40].includes(b[i + 1]) && b[i + 2] === 2 &&
            b[i + 3] === 0 && b[i + 4] === 3 && b[i + 5] === 12 && b[i + 6] === 1 ? 8 : 0;
    }

    function decode(frame) {
        // 0x00=WIND folds into anc per three-state panel convention.
        report("noise", ["anc", "anc", "ambient", "off"][frame[7]], frame[1] === 40);
    }

    let buffer = [], pending, readbackTimer = null, init, ready, enabled;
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
        state.set("available.anc", false);
        noise();
    });

    function report(kind, data, active) {
        if (!data) return;
        enabled = true;
        state.setMany({ "available.anc": true, ancMode: data });
        if (pending?.target && pending.target !== data) return;
        if (!ready) {
            ready = true;
            timers.clearTimeout(init);
            init = null;
            runtime.markReady();
        }
        if (pending?.cmd === kind && (!active || (pending.target && pending.target === data))) finish();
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
