// Reference: HyperEars 4b5ab1a.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // AppleAapWireCodec. The service UUID, not the display name, selects AAP.
    const header = 7;
    const codes = { off: 1, anc: 2, ambient: 3 };
    function battery() { send([4, 0, 4, 0, 15, 0, 255, 255, 255, 255]); }
    function noise() { battery(); }
    function write(value) { send([4, 0, 4, 0, 9, 0, 13, value, 0, 0, 0]); }

    function frameSize(b, i) {
        if (b[i] !== 4 || b[i + 1] || b[i + 2] !== 4 || b[i + 3] || b[i + 5]) return 0;
        const field = b[i + 6];
        if (b[i + 4] === 9 && field === 13) return 11;
        return b[i + 4] === 4 && field >= 1 && field <= 3 ? 7 + field * 5 : 0;
    }
    function decode(f) {
        if (f[4] === 9) {
            report("noise", [null, "off", "anc", "ambient"][f[7]]);
            return;
        }
        const data = {};
        for (let i = 7; i < f.length; i += 5) {
            if (f[i + 1] !== 1 || f[i + 4] !== 1) return;
            const part = ({ 4: "left", 2: "right", 8: "case" })[f[i]];
            if (!part || f[i + 2] > 100 || ![1, 2].includes(f[i + 3])) continue;
            data["battery." + part] = f[i + 2];
            data["battery." + part + "Charging"] = f[i + 3] === 1;
        }
        report("battery", data);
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
        send([0, 0, 4, 0, 1, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0]);
        send([4, 0, 4, 0, 77, 0, 255, 0, 0, 0, 0, 0, 0, 0]);
        {
            state.set("available.anc", false);
            noise();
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
