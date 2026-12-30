// SPDX-License-Identifier: GPL-3.0-only
// Protocol & behavior reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors).
// Ported and modified into a BtRemix QuickJS sandbox driver (2026-12) by FusionBT; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // EdifierWireCodec. Checksum covers the transmitted bytes.
    const header = 6;
    const cfg = btremix.config, slot = cfg.slot;
    const codes = { anc: 1, off: slot === 16 ? 5 : 6, ambient: slot === 16 ? 4 : 5 };
    const mask = cfg.plain ? 0 : 165;
    let gameAvailable = false;
    let readbackTimer = null;
    function sum(bytes) { return bytes.reduce((s, b) => (s + b) & 255, 0); }
    function packet(cmd, ...p) {
        const b = [170, 236, cmd, 0, p.length, ...p.map(x => x ^ mask)];
        send([...b, sum(b)]);
    }
    function battery() { packet(slot === 16 ? 208 : 242); }
    function noise() { packet(204); }
    function write(value) { packet(193, slot, value); }
    function frameSize(b, i) {
        return [187, 204].includes(b[i]) && b[i + 1] === 236 ? 6 + b[i + 3] * 256 + b[i + 4] : 0;
    }
    function validChecksum(b, i, size) {
        let total = 0;
        for (let j = i; j < i + size - 1; j++) total = (total + b[j]) & 255;
        return total === b[i + size - 1];
    }
    function decode(f) {
        f.pop();
        const p = f.slice(5).map(v => v ^ mask);
        if ((f[2] === 204 || f[2] === 193) && slot && p[0] === slot && p.length >= 2) {
            const value = p[1];
            if (value === codes.off) report("noise", "off");
            else if (value === codes.ambient) report("noise", "ambient");
            else if (value >= 1 && value < codes.ambient) report("noise", "anc");
        } else if (f[2] === 208 && slot === 16 && p.length === 1 && p[0] <= 100) {
            report("battery", { "battery.left": p[0] });
        } else if (f[2] === 242 && slot !== 16 && p.length >= 5 && p[1] <= 100 && p[2] <= 100) {
            const data = {};
            if (p[1]) data["battery.left"] = p[1];
            if (p[2]) data["battery.right"] = p[2];
            if ([1, 2].includes(p[4]) && p[3] <= 100) {
                data["battery.case"] = p[3];
                data["battery.caseCharging"] = p[4] === 1;
            }
            if (Object.keys(data).length) {
                report("battery", data);
            } else if (ready && pending?.cmd === "battery") {
                finish();
            }
        } else if (cfg.game && (f[2] === 8 || f[2] === 9) && p.length === 1 && p[0] <= 1) {
            gameAvailable = true;
            const value = !!p[0];
            state.setMany({ "available.lowLatency": true, "audio.lowLatency": value });
            if (!ready) {
                ready = true;
                timers.clearTimeout(init);
                init = null;
                runtime.markReady();
            }
            if (pending?.cmd === "lowLatency" && pending.target === value) finish();
        } else if (f[2] === 216) {
            if (!ready) {
                ready = true;
                timers.clearTimeout(init);
                init = null;
                runtime.markReady();
            }
        }
    }

    let buffer = [], pending, init, ready, enabled;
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
    if (slot) action.on("anc.refresh", () => request("noise", noise));
    if (slot) action.on("anc.setMode", ({ mode }) => {
        if (!enabled || typeof codes[mode] !== "number") return { ok: false, error: "unsupported" };
        return request("noise", () => {
            write(codes[mode]);
            if (cfg.readback) {
                readbackTimer = timers.setTimeout(120, () => {
                    readbackTimer = null;
                    if (pending?.cmd === "noise") noise();
                });
            }
        }, mode);
    });

    function reset() {
        if (init != null) {
            timers.clearTimeout(init);
            init = null;
        }
        finish("disconnect");
        buffer = [];
        ready = enabled = gameAvailable = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        init = timers.setTimeout(5000, () => runtime.failInit("timeout", "无有效响应"));
        battery();
        if (slot) {
            state.set("available.anc", false);
            noise();
        }
        packet(216);
        if (cfg.game) {
            state.set("available.lowLatency", false);
            packet(8);
        }
    });

    if (cfg.game) action.on("audio.setLowLatency", ({ enabled: flag }) => {
        if (!gameAvailable || typeof flag !== "boolean") return { ok: false, error: "unsupported" };
        return request("lowLatency", () => {
            packet(9, Number(flag));
            readbackTimer = timers.setTimeout(120, () => {
                readbackTimer = null;
                if (pending?.cmd === "lowLatency") packet(8);
            });
        }, flag);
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
            if (!validChecksum(buffer, i, size)) { i++; continue; }
            decode(buffer.slice(i, i + size));
            i += size;
        }
        buffer = buffer.slice(i);
    });
})();
