// SPDX-License-Identifier: GPL-3.0-only
// Protocol & behavior reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors).
// Ported and modified into a BtRemix QuickJS sandbox driver (2026-12) by FusionBT; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // SennheiserGaiaWireCodec: 001D core version then 0495 telemetry.
    const header = 8;
    const maxPayloadLen = 512;
    const retryDelays = [150, 300, 500];
    const master = btremix.config.master;
    const batteryComponents = btremix.config.battery === "multiple";
    let started = false, anc, ambient, wind, received = 0;
    let buffer = [], pending = null, readbackTimer = null, init = null, ready = false, enabled = false;

    function send(bytes) { transport.send("default", new Uint8Array(bytes)); }
    function packet(cmd, ...p) {
        send([255, 3, (p.length >> 8) & 255, p.length & 255, 4, 149, cmd >> 8, cmd & 255, ...p]);
    }
    function battery() {
        packet(0x0603);
        packet(0x0602);
    }
    function noise() {
        received = 0;
        packet(0x1a05);
        packet(0x1805);
        if (master) packet(0x1a01);
    }
    function write(mode) {
        const cmds = [];
        if (master) {
            if (mode === "off") {
                cmds.push([0x1a04, 0]);
            } else if (mode === "ambient") {
                if (!anc) cmds.push([0x1a04, 1]);
                if (!anc || ambient !== true) cmds.push([0x1804, 1]);
                if (!cmds.length) cmds.push([0x1804, 1]);
            } else if (mode === "wind") {
                if (!anc) cmds.push([0x1a04, 1]);
                if (!anc || ambient !== false || wind !== 2) cmds.push([0x1a00, 1, 2]);
                if (!cmds.length) cmds.push([0x1a00, 1, 2]);
            } else {
                if (!anc) cmds.push([0x1a04, 1]);
                if (anc && ambient !== false) cmds.push([0x1804, 0]);
                if (wind !== 0) cmds.push([0x1a00, 1, 0]);
                if (!cmds.length) cmds.push([0x1a04, 1]);
            }
        } else {
            const wantAnc = mode === "anc" ? 1 : 0;
            const wantAmb = mode === "ambient" ? 1 : 0;
            if (anc !== wantAnc) cmds.push([0x1a04, wantAnc]);
            if (ambient !== wantAmb) cmds.push([0x1804, wantAmb]);
            if (!cmds.length) cmds.push([mode === "ambient" ? 0x1804 : 0x1a04, mode === "off" ? 0 : 1]);
        }
        cmds.forEach(([cmd, ...args]) => packet(cmd, ...args));
    }

    function projectedMode() {
        if (master) {
            if (!anc) return "off";
            if (ambient) return "ambient";
            if (wind) return "wind";
            return "anc";
        }
        return ambient ? "ambient" : anc ? "anc" : "off";
    }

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

    function frameSize(b, i) {
        if (b[i] !== 255 || b[i + 1] !== 3) return 0;
        const len = (b[i + 2] << 8) | b[i + 3];
        return len <= maxPayloadLen ? header + len : 0;
    }

    function decode(f) {
        const cmd = f[6] * 256 + f[7], vendor = f[4] * 256 + f[5], p = f.slice(8);
        if (!started && vendor === 29 && cmd === 256) {
            if (p.length !== 2 || p[0] !== 3) {
                if (init != null) { timers.clearTimeout(init); init = null; }
                runtime.failInit("unsupported_version", "GAIA 主版本非 v3");
                return;
            }
            started = true;
            battery();
            packet(7, 3);
            noise();
            packet(7, 13);
            packet(7, 12);
            return;
        }
        if (!started || vendor !== 0x0495) return;
        if (cmd === 0x0703 || cmd === 0x0683) {
            const data = {};
            [["left", 0], ["right", 1], ["case", 2]].forEach(([part, index]) => {
                if ((batteryComponents || index === 0) && p[index] <= 100) data["battery." + part] = p[index];
            });
            if (Object.keys(data).length) report("battery", data, cmd === 0x0683);
            return;
        }
        if (cmd === 0x0702 || cmd === 0x0682) {
            const data = {};
            [["left", 0], ["right", 1], ["case", 2]].forEach(([part, index]) => {
                if ((batteryComponents || index === 0) && p[index] <= 1) data["battery." + part + "Charging"] = p[index] === 1;
            });
            if (Object.keys(data).length) report("battery", data, cmd === 0x0682);
            return;
        }
        const notify = (cmd & 128) !== 0;
        if ((cmd === 0x1b05 || cmd === 0x1a85) && p.length === 1 && p[0] <= 1) {
            anc = p[0];
            received |= 1;
        } else if ((cmd === 0x1905 || cmd === 0x1885) && p.length === 1 && p[0] <= 1) {
            ambient = p[0];
            received |= 2;
        } else if (master && (cmd === 0x1b01 || cmd === 0x1a81) && p.length === 6) {
            const matches = [0, 2, 4].filter(idx => p[idx] === 1);
            if (matches.length !== 1 || p[matches[0] + 1] > 2) return;
            wind = p[matches[0] + 1];
            received |= 4;
        } else return;
        if (received === (master ? 7 : 3)) {
            report("noise", projectedMode(), notify);
        } else if (notify && pending?.cmd === "noise" && pending.target &&
                   anc != null && ambient != null && (!master || wind != null)) {
            const mode = projectedMode();
            if (mode === pending.target) report("noise", mode, notify);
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
    action.on("anc.refresh", () => request("noise", noise));
    action.on("anc.setMode", ({ mode }) => {
        const supported = ["off", "anc", "ambient"].includes(mode) || (master && mode === "wind");
        if (!enabled || !supported) return { ok: false, error: "unsupported" };
        return request("noise", () => {
            write(mode);
            scheduleReadback(0);
        }, mode);
    });

    function reset() {
        if (init != null) {
            timers.clearTimeout(init);
            init = null;
        }
        finish("disconnect");
        buffer = [];
        ready = enabled = started = false;
        anc = ambient = wind = undefined;
        received = 0;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        init = timers.setTimeout(5000, () => runtime.failInit("timeout", "无有效响应"));
        send([255, 3, 0, 0, 0, 29, 0, 0]);
        state.set("available.anc", false);
    });

    function report(kind, data, notify) {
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
        if (pending?.cmd === kind && (!notify || (pending.target && pending.target === data))) finish();
    }

    transport.onBytes("default", chunk => {
        buffer = buffer.concat(Array.from(chunk));
        let i = 0;
        while (buffer.length - i >= header) {
            const size = frameSize(buffer, i);
            if (size < header || size > header + maxPayloadLen) { i++; continue; }
            if (i + size > buffer.length) break;
            decode(buffer.slice(i, i + size));
            i += size;
        }
        buffer = buffer.slice(i);
    });
})();
