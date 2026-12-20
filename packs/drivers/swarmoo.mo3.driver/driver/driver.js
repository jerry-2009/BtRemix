// Reference: HyperEars 4b5ab1a.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // SwarmooMo3WireCodec: do not combine notifications across characteristics.
    const codes = { off: 0, anc: 1, ambient: 2 };
    let queue = [], pacing, writable;
    function drain() {
        if (!queue.length) { pacing = null; return; }
        const [channel, kind, value] = queue.shift();
        transport.send(channel, new Uint8Array([85, 170, 10, kind, value]));
        if (channel === "mode" && kind === 0) writable = true;
        pacing = timers.setTimeout(300, drain);
    }
    function enqueue(channel, kind = 0, value = 255) {
        queue.push([channel, kind, value]);
        if (pacing == null) drain();
    }
    function battery() { enqueue("battery"); }
    function noise() { enqueue("mode"); }
    function write(value) {
        writable = false;
        enqueue("mode", 1, value);
        if (value === 1) enqueue("mode", 2, 2);
    }

    let pending, init, ready, enabled;


    function finish(error) {
        if (!pending) return;
        timers.clearTimeout(pending.timer);
        pending.resolve(error ? { ok: false, error } : { ok: true });
        pending = null;
    }

    function request(cmd, transmit, target) {
        if (!ready || pending) return { ok: false, error: "busy" };
        return new Promise(resolve => {
            pending = { cmd, target, resolve, timer: timers.setTimeout(3000, () => finish("timeout")) };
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
        queue = [];
        if (pacing != null) timers.clearTimeout(pacing);
        pacing = null;
        ready = enabled = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        init = timers.setTimeout(5000, () => runtime.failInit("timeout", "无有效响应"));
        {
            state.set("available.anc", false);
            noise();
            battery();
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

    function valid(f, size) {
        return f.length === size && f[0] === 85 && f[1] === 170 && f[2] === 11 && !f[3];
    }
    transport.onBytes("mode", f => {
        if (!valid(f, 23) || f[5] > 2 || (f[6] > 2 && !(f[5] === 0 && f[6] === 255))) return;
        if (pending?.target && (!writable || (pending.target === "anc" && f[6] !== 2))) return;
        report("noise", ["off", "anc", "ambient"][f[5]]);
    });
    transport.onBytes("battery", f => {
        if (!valid(f, 7) || Array.from(f.slice(4)).some(v => v > 100 && v !== 255)) return;
        const data = {};
        ["left", "right", "case"].forEach((part, i) => {
            if (f[4 + i] <= 100 && (i !== 2 || f[6])) data["battery." + part] = f[4 + i];
        });
        report("battery", data);
    });
})();
