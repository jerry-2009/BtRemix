// SPDX-License-Identifier: GPL-3.0-only
// Protocol & behavior reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors).
// Ported and modified into a BtRemix QuickJS sandbox driver (2026-12) by FusionBT; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // BoseBmapWireCodec. Require the model's product ID before selecting a control block.
    const header = 4;
    const cfg = btremix.config;
    const anr = cfg.dialect === "anr", cnc = cfg.dialect === "cnc";
    let identified = false, previous = null, lastAudioIndex = null, modeConfigs = {};
    let buffer = [], pending = null, stepTimer = null, readbackTimer = null, init = null, ready = false, enabled = false;

    function send(bytes) { transport.send("default", new Uint8Array(bytes)); }
    function battery() { send([2, 2, 1, 0]); }
    function noise() { send(anr ? [1, 6, 1, 0] : cnc ? [1, 5, 1, 0] : [31, 3, 1, 0]); }

    function clearActionTimers() {
        if (stepTimer != null) { timers.clearTimeout(stepTimer); stepTimer = null; }
        if (readbackTimer != null) { timers.clearTimeout(readbackTimer); readbackTimer = null; }
    }

    function scheduleReadback(delayMs = 120) {
        if (readbackTimer != null) timers.clearTimeout(readbackTimer);
        readbackTimer = timers.setTimeout(delayMs, () => {
            readbackTimer = null;
            if (pending?.cmd === "noise") noise();
        });
    }

    function writeWithReadback(mode) {
        if (anr) {
            send([1, 6, 2, 1, mode === "anc" ? 1 : mode === "wind" ? 2 : 0]);
            scheduleReadback(120);
        } else if (cnc) {
            const command = [1, 5, 2, 2, mode === "ambient" ? 10 : 0, mode === "off" ? 0 : 1];
            send(command);
            if (mode === "ambient" && previous === "off") {
                stepTimer = timers.setTimeout(120, () => {
                    stepTimer = null;
                    if (pending?.cmd !== "noise") return;
                    send(command);
                    scheduleReadback(120);
                });
            } else {
                scheduleReadback(120);
            }
        } else {
            const windIndex = Object.keys(modeConfigs)
                .find(key => modeConfigs[key] === "wind");
            const index = mode === "wind" ? Number(windIndex) :
                mode === "anc" ? 0 : 1;
            send([31, 3, 5, 2, index, 0]);
            scheduleReadback(120);
        }
    }

    function frameSize(b, i) {
        if ((b[i + 2] & 15) > 7) return 0;
        return 4 + b[i + 3];
    }

    function resolveAudioMode(index) {
        if (index === 0) return "anc";
        if (index === 1) return "ambient";
        if (Array.isArray(cfg.extraAnc) && cfg.extraAnc.includes(index)) return "anc";
        return modeConfigs[index] || null;
    }

    function decode(f) {
        if ((f[2] & 15) !== 3) return;
        const id = f[0] * 256 + f[1], p = f.slice(4);
        if (!identified) {
            if (id !== 3 || p.length < 3) return;
            if (p[0] * 256 + p[1] !== cfg.product) {
                if (init != null) { timers.clearTimeout(init); init = null; }
                runtime.failInit("mismatch", "产品型号不匹配");
                return;
            }
            identified = true;
            battery();
            noise();
            if (cfg.modeConfig) send([31, 6, 5, 0]);
            return;
        }
        if (id === 514 && p.length % 4 === 0) {
            const data = {};
            for (let i = 0; i < p.length; i += 4) {
                const part = cfg.tws ? [null, "left", "right", "case"][p[i + 3]] :
                    [0, 4].includes(p[i + 3]) ? "left" : null;
                if (part && p[i] <= 100 && data["battery." + part] == null) data["battery." + part] = p[i];
            }
            report("battery", data);
            return;
        }
        if (cfg.modeConfig && id === 7942 && p.length >= 47) {
            const idx = p[0];
            modeConfigs[idx] = p[46] ? "wind" : p[42] >= 10 ? "ambient" : "anc";
            if (lastAudioIndex === idx && idx >= 2) {
                previous = modeConfigs[idx];
                report("noise", modeConfigs[idx]);
            }
            return;
        }
        let mode;
        if (anr && id === 262 && p.length >= 1) {
            // 0=off, 1=high ANC, 2=wind, 3=low ANC
            mode = ["off", "anc", "wind", "anc"][p[0]];
        }
        if (cnc && id === 261 && p.length >= 3) {
            const maxStep = Math.max(0, p[0] - 1);
            if (p[1] <= maxStep) mode = p[2] === 0 ? "off" : p[1] === maxStep ? "ambient" : "anc";
        }
        if (!anr && !cnc && id === 7939 && p.length >= 1) {
            lastAudioIndex = p[0];
            mode = resolveAudioMode(p[0]);
        }
        if (mode) {
            previous = mode;
            report("noise", mode);
        }
    }

    function finish(error) {
        clearActionTimers();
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
        const supported = anr ? ["anc", "off", "wind"] :
            cnc ? ["anc", "off", "ambient"] :
                ["anc", "ambient"].concat(mode === "wind" && Object.values(modeConfigs).includes("wind") ? ["wind"] : []);
        if (!enabled || !supported.includes(mode)) {
            return { ok: false, error: "unsupported" };
        }
        return request("noise", () => writeWithReadback(mode), mode);
    });

    function reset() {
        if (init != null) { timers.clearTimeout(init); init = null; }
        finish("disconnect");
        buffer = [];
        ready = enabled = identified = false;
        previous = lastAudioIndex = null;
        modeConfigs = {};
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        init = timers.setTimeout(2500, () => runtime.failInit("timeout", "无有效响应"));
        send([0, 1, 1, 0]);
        send([0, 3, 1, 0]);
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
            if (size < header || size > 259) { i++; continue; }
            if (i + size > buffer.length) break;
            decode(buffer.slice(i, i + size));
            i += size;
        }
        buffer = buffer.slice(i);
    });
})();
