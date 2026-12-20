// Reference: HyperEars 4b5ab1a.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // BoseBmapWireCodec. Require the model's product ID before selecting a control block.
    const header = 4;
    const cfg = btremix.config;
    const codes = { anc: 1, off: 0, ambient: 2 };
    const anr = cfg.dialect === "anr", cnc = cfg.dialect === "cnc";
    let identified, previous;

    function battery() { send([2, 2, 1, 0]); }
    function noise() { send(anr ? [1, 6, 1, 0] : cnc ? [1, 5, 1, 0] : [31, 3, 1, 0]); }
    function write(value) {
        if (anr) send([1, 6, 2, 1, value]);
        else if (cnc) {
            const command = [1, 5, 2, 2, value === 2 ? 10 : 0, value ? 1 : 0];
            send(command);
            if (value === 2 && previous === "off") send(command);
        } else send([31, 3, 5, 2, value - 1, 0]);
    }
    function frameSize(b, i) { return 4 + b[i + 3]; }
    function decode(f) {
        if ((f[2] & 15) !== 3) return;
        const id = f[0] * 256 + f[1], p = f.slice(4);
        if (!identified) {
            if (id !== 3 || p.length < 3 || p[0] * 256 + p[1] !== cfg.product) return;
            identified = true;
            battery();
            noise();
            return;
        }
        if (id === 514 && p.length % 4 === 0) {
            const data = {};
            for (let i = 0; i < p.length; i += 4) {
                const part = cfg.tws ? [null, "left", "right", "case"][p[i + 3]] :
                    [0, 4].includes(p[i + 3]) ? "left" : null;
                if (part && p[i] <= 100) data["battery." + part] = p[i];
            }
            report("battery", data);
            return;
        }
        let mode;
        if (anr && id === 262) mode = ["off", "anc"][p[0]];
        if (cnc && id === 261 && p.length >= 3 && p[1] <= 10 && p[2] <= 1) {
            mode = !p[2] ? "off" : p[1] === 10 ? "ambient" : "anc";
        }
        if (!anr && !cnc && id === 7939) mode = ["anc", "ambient"][p[0]];
        if (mode) {
            previous = mode;
            report("noise", mode);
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
        if (!enabled || (anr && mode === "ambient") || (!anr && !cnc && mode === "off") || typeof codes[mode] !== "number") return { ok: false, error: "unsupported" };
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
        init = timers.setTimeout(2500, () => runtime.failInit("timeout", "无有效响应"));
        identified = false;
        send([0, 1, 1, 0]);
        send([0, 3, 1, 0]);
        {
            state.set("available.anc", false);
        }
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
