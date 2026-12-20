// Reference: HyperEars 4b5ab1a.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // SennheiserGaiaWireCodec: 001D core version then 0495 telemetry.
    const header = 8;
    const master = btremix.config.master;
    const codes = { off: 0, anc: 1, ambient: 2 };
    let started, anc, ambient, wind, received;
    function packet(cmd, ...p) { send([255, 3, 0, p.length, 4, 149, cmd >> 8, cmd & 255, ...p]); }
    function battery() { packet(0x0603); }
    function noise() {
        received = 0;
        packet(0x1a05);
        packet(0x1805);
        if (master) packet(0x1a01);
    }
    function write(value) {
        if (master) {
            if (!value) packet(0x1a04, 0);
            else {
                if (!anc) packet(0x1a04, 1);
                if (value === 2) packet(0x1804, 1);
                else {
                    if (anc && ambient) packet(0x1804, 0);
                    if (wind) packet(0x1a00, 1, 0);
                }
            }
        } else if (value === 2) {
            packet(0x1804, 1);
            packet(0x1a04, 0);
        } else {
            packet(0x1a04, value);
            packet(0x1804, 0);
        }
    }
    function frameSize(b, i) {
        return b[i] === 255 && b[i + 1] === 3 && !b[i + 2] ? header + b[i + 3] : 0;
    }
    function decode(f) {
        const cmd = f[6] * 256 + f[7], vendor = f[4] * 256 + f[5], p = f.slice(8);
        if (!started && vendor === 29 && cmd === 256 && p.length >= 2) {
            started = true;
            battery();
            packet(7, 3);
            noise();
            packet(7, 13);
            packet(7, 12);
            return;
        }
        if (!started || vendor !== 0x0495) return;
        if ((cmd === 0x0703 || cmd === 0x0683) && p.length === 1 && p[0] <= 100) {
            report("battery", { "battery.left": p[0] }, cmd === 0x0683);
            return;
        }
        const notify = (cmd & 128) !== 0;
        if (notify && pending?.cmd === "noise") return;
        if ((cmd === 0x1b05 || cmd === 0x1a85) && p.length === 1 && p[0] <= 1) {
            anc = p[0];
            received |= 1;
        } else if ((cmd === 0x1905 || cmd === 0x1885) && p.length === 1 && p[0] <= 1) {
            ambient = p[0];
            received |= 2;
        } else if (master && (cmd === 0x1b01 || cmd === 0x1a81) && p.length === 6) {
            const i = [0, 2, 4].find(i => p[i] === 1);
            if (i == null || p[i + 1] > 2) return;
            wind = p[i + 1];
            received |= 4;
        } else return;
        if (received === (master ? 7 : 3)) {
            const mode = master && !anc ? "off" : ambient ? "ambient" : anc ? "anc" : "off";
            report("noise", mode, notify);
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
        started = false;
        send([255, 3, 0, 0, 0, 29, 0, 0]);
        {
            state.set("available.anc", false);
        }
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
            runtime.markReady();
        }
        if (!notify && pending?.cmd === kind) finish();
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
