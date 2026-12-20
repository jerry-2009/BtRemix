// Reference: HyperEars 4b5ab1a.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // OppoWireCodec and OppoEarbudAdapter. 079A is shared by several product lines.
    const header = 9;
    const codes = btremix.config.swap ? { off: 2, anc: 1, ambient: 4 } : { off: 1, anc: 2, ambient: 4 };
    let subscribed = false;

    function packet(cmd, p = []) {
        send([170, 7 + p.length, 0, 0, cmd & 255, cmd >> 8, 240, p.length, 0, ...p]);
    }

    function battery() { packet(0x0106); }
    function noise() { packet(0x010c, [1, 1]); }
    function write(value) { packet(0x0404, [1, 1, value]); }
    function frameSize(b, i) {
        return b[i] === 170 && b[i + 1] === 7 + b[i + 7] && !b[i + 8] ? b[i + 1] + 2 : 0;
    }

    function mode(a, b = 0) {
        if (a === 0 && (b === 1 || b === 2)) return "ambient";
        if (a === 0 && b === 8) return "anc";
        if (b) return;
        if (a === codes.off || a === 8) return "off";
        if (a === codes.ambient) return "ambient";
        if ([codes.anc, 16, 32, 64, 128].includes(a)) return "anc";
    }

    function decode(frame) {
        const cmd = frame[4] + frame[5] * 256;
        const p = frame.slice(header);
        const active = cmd === 0x0204;
        if (cmd === 0x8200 && !subscribed && p[0] === 0 && p[1] === p.length - 2) {
            const ids = p.slice(2).filter(id => id < 240);
            subscribed = true;
            if (ids.length) packet(0x0205, [ids.length, ...ids]);
        } else if (cmd === 0x8106 || (active && p[0] === 1)) {
            if (p.length % 2 || (active && p[1] * 2 !== p.length - 2)) return;
            const data = {};
            for (let i = active ? 2 : 0; i < p.length; i += 2) {
                const key = ["left", "right", "case"][p[i] - 1];
                const value = p[i + 1] & 127;
                if (!key || value > 100) continue;
                data["battery." + key] = value;
                data["battery." + key + "Charging"] = p[i + 1] >= 128;
            }
            report("battery", data, active);
        } else if (cmd === 0x810c || (active && p[0] !== 2)) {
            for (let i = 0; i + 2 < p.length; i++) {
                if (p[i] === 1 && p[i + 1] === 1) {
                    report("noise", mode(p[i + 2], p[i + 3]), active);
                    break;
                }
            }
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
        if (init != null) timers.clearTimeout(init);
        finish("disconnect");
        buffer = [];
        ready = enabled = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        init = timers.setTimeout(5000, () => runtime.failInit("timeout", "无有效响应"));
        subscribed = false;
        packet(0x0200);
        battery();
        {
            state.set("available.anc", false);
            noise();
        }
    });

    function report(kind, data, active) {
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
        }
        if (!active && pending?.cmd === kind) finish();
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
