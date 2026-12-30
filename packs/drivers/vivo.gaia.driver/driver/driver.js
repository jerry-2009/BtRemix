// SPDX-License-Identifier: GPL-3.0-only
// Protocol & behavior reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors) — VivoTwsProtocol and VivoEarbudAdapter.
// Ported and modified into a BtRemix QuickJS sandbox driver (2026-12) by FusionBT; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, runtime, timers, state, config, action } = btremix;
    const modes = ["anc", "off", "ambient"];
    const version = config.profile === "family" ? 4 : 3;
    const suffix = version === 4 ? [3, 1] : config.profile === "3e" ? [3] : [4, 0];
    const maxFrameSize = 65544;
    let buffer = [], pending = null, initTimer = null, ready = false, canWrite = false;

    function send(v, vendor, command, payload = []) {
        transport.send("default", new Uint8Array([
            255, v, 0, payload.length, 0, vendor, command >> 8, command & 255, ...payload
        ]));
    }

    function queryNoise() {
        send(version, 27, 0x0230, version === 4 ? [0] : []);
    }

    function queryBattery() {
        send(4, 27, 0x0207);
    }

    function finish(error) {
        if (!pending) return;
        timers.clearTimeout(pending.timer);
        pending.resolve(error ? { ok: false, error } : { ok: true });
        pending = null;
    }

    function request(response, transmit, mode) {
        if (!ready || pending) return { ok: false, error: "busy" };
        return new Promise(resolve => {
            pending = { response, mode, resolve, timer: timers.setTimeout(1800, () => finish("timeout")) };
            transmit();
        });
    }

    action.on("battery.refresh", () => request(0x8207, queryBattery));
    action.on("anc.refresh", () => request(0x8230, queryNoise));
    action.on("anc.setMode", params => {
        const mode = modes.indexOf(params.mode);
        if (!canWrite || mode < 0) return { ok: false, error: "unsupported_mode" };
        return request(0x8130, () => send(version, 27, 0x0130, [mode, ...suffix]), mode);
    });

    function reset() {
        if (initTimer != null) {
            timers.clearTimeout(initTimer);
            initTimer = null;
        }
        finish("disconnected");
        buffer = [];
        ready = canWrite = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        state.set("available.anc", false);
        initTimer = timers.setTimeout(5000, () => runtime.failInit("timeout", "GAIA 无有效响应"));
        send(4, 10, 0x0300);
        queryNoise();
        queryBattery();
    });

    function receive(vendor, cmd, p) {
        const matching = pending && pending.response === cmd && vendor === 27;
        const matchingNotifyMode = pending && pending.response === 0x8130 && vendor === 27 && cmd === 0x8230;
        if (p.length < 1 || p[0] !== 0) {
            if (!ready && vendor === 10 && cmd === 0x8300) {
                if (initTimer != null) {
                    timers.clearTimeout(initTimer);
                    initTimer = null;
                }
                runtime.failInit("rejected", "GAIA 握手被拒绝");
                return;
            }
            if (matching || matchingNotifyMode) finish("device_error");
            return;
        }
        if (vendor === 27 && cmd === 0x8207 && p.length >= 5) {
            ["left", "right", "case"].forEach((part, i) => {
                if (p[i + 1] <= 100) state.set("battery." + part, p[i + 1]);
                state.set("battery." + part + "Charging", !!(p[4] & (1 << i)));
            });
        } else if (vendor === 27 && (cmd === 0x8230 || cmd === 0x8130)) {
            if (cmd === 0x8130) {
                if (!matching) return;
                // Some firmware returns a 1-byte pure status ACK [0x00] followed by 0x8230 push.
                if (p.length === 1) return;
            }
            if (p.length < 2 || !modes[p[1]] || (cmd === 0x8130 && pending.mode !== p[1])) {
                if (matching) finish("invalid_mode");
                return;
            }
            canWrite = true;
            state.setMany({ "available.anc": true, ancMode: modes[p[1]] });
            if (matchingNotifyMode && pending.mode === p[1]) {
                finish();
                return;
            }
        } else if (vendor !== 10 || cmd !== 0x8300) return;
        if (!ready) {
            ready = true;
            timers.clearTimeout(initTimer);
            initTimer = null;
            runtime.markReady();
        }
        if (matching) finish();
    }

    transport.onBytes("default", chunk => {
        buffer = buffer.concat(Array.from(chunk));
        let i = 0;
        while (i < buffer.length) {
            if (buffer[i] !== 255) { i++; continue; }
            if (buffer.length - i < 4) break;
            const flags = buffer[i + 2];
            if (buffer[i + 1] < 1 || buffer[i + 1] > 4 || flags > 3) { i++; continue; }
            const h = i + (flags & 2 ? 5 : 4);
            if (h > buffer.length) break;
            const size = flags & 2 ? buffer[i + 3] * 256 + buffer[i + 4] : buffer[i + 3];
            const end = h + 4 + size;
            if (end - i + (flags & 1) > maxFrameSize) { i++; continue; }
            if (end + (flags & 1) > buffer.length) break;
            let xor = 0;
            if (flags & 1) for (let j = i; j <= end; j++) xor ^= buffer[j];
            if (xor) { i++; continue; }
            receive(buffer[h] * 256 + buffer[h + 1],
                buffer[h + 2] * 256 + buffer[h + 3], buffer.slice(h + 4, end));
            i = end + (flags & 1);
        }
        buffer = buffer.slice(i);
    });
})();
