// Reference: HyperEars 4b5ab1a.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // TechnicsRaceWireCodec. Preserve the ordered Outside Control sequence.
    const header = 6;
    const codes = { off: 0, anc: 1, ambient: 2 };
    let scheduled = [];
    function cancel() {
        for (const id of scheduled) timers.clearTimeout(id);
        scheduled = [];
    }
    function sequence(frames) {
        cancel();
        frames.forEach((frame, i) => {
            if (!i) send(frame);
            else scheduled.push(timers.setTimeout(120 * i, () => send(frame)));
        });
    }
    const query = [5, 90, 2, 0, 10, 0];
    function battery() {
        send([5, 90, 3, 0, 214, 12, 0]);
        send([5, 90, 3, 0, 214, 12, 1]);
        send([5, 90, 2, 0, 64, 0]);
    }
    function noise() { send(query); }
    function write(value) {
        const frames = [[5, 90, 3, 0, 104, 0, 0]];
        if (value === 2) frames.push([5, 90, 4, 0, 34, 0, 0, 0]);
        frames.push([5, 90, 5, 0, 11, 0, value, 100, 50]);
        if (value === 1) frames.push([5, 90, 4, 0, 57, 0, 32, 2]);
        sequence([...frames, query]);
    }

    function frameSize(b, i) {
        const size = 4 + b[i + 2] + 256 * b[i + 3];
        return b[i] === 5 && [91, 93].includes(b[i + 1]) && size <= 512 ? size : 0;
    }

    function decode(f) {
        if (f[6] !== 0) return;
        const id = f[4] + f[5] * 256;
        if (id === 0x0cd6 && f[1] === 93 && f[7] <= 1 && f[8] <= 100) {
            report("battery", { [f[7] ? "battery.left" : "battery.right"]: f[8] });
        } else if (id === 64 && f[1] === 91 && f[7] <= 100) {
            report("battery", { "battery.case": f[7] });
        } else if (id === 10 && f[1] === 91 && f[8] <= 100 && f[9] <= 100) {
            report("noise", ["off", "anc", "ambient"][f[7]]);
        }
    }

    let buffer = [], pending, init, ready, enabled;
    function send(bytes) { transport.send("default", new Uint8Array(bytes)); }

    function finish(error) {
        if (!pending) return;
        cancel();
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
        cancel();
        if (init != null) timers.clearTimeout(init);
        finish("disconnect");
        buffer = [];
        ready = enabled = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        init = timers.setTimeout(5000, () => runtime.failInit("timeout", "无有效响应"));
        battery();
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
