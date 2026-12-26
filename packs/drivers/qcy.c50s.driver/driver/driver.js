// Reference: HyperEars 4b5ab1a.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // QcyWireCodec: validate the complete block list before emitting any state.
    const minFrameSize = 4;
    const readbackDelayMs = 120;
    const codes = { off: 0, anc: 1, ambient: 3 };
    function battery() { send([255, 3, 254, 1, 47]); }
    function noise() { send([255, 3, 254, 1, 12]); }
    function write(value) { send([255, 3, 12, 1, value]); }
    function frameSize(b, i) { return b[i] === 255 ? b[i + 1] + 2 : 0; }

    function decode(frame) {
        const blocks = [];
        for (let i = 2; i < frame.length;) {
            const tag = frame[i++], size = frame[i++];
            if (size == null || i + size > frame.length) return;
            blocks.push([tag, frame.slice(i, i + size)]);
            i += size;
        }
        for (const [tag, p] of blocks) {
            if (tag === 12 && p.length === 1) {
                report("noise", ["off", "anc", "anc", "ambient"][p[0]]);
            } else if (tag === 47 && p.length >= 3) {
                const data = {};
                ["left", "right", "case"].forEach((part, i) => {
                    const value = p[i] & 127;
                    if (value > 100) return;
                    data["battery." + part] = value;
                    data["battery." + part + "Charging"] = p[i] >= 128;
                });
                report("battery", data);
            }
        }
    }

    let buffer = [], pending = null, readbackTimer = null, init = null, ready = false, enabled = false;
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
    action.on("anc.refresh", () => request("noise", noise));
    action.on("anc.setMode", ({ mode }) => {
        if (!enabled || typeof codes[mode] !== "number") return { ok: false, error: "unsupported" };
        return request("noise", () => {
            write(codes[mode]);
            readbackTimer = timers.setTimeout(readbackDelayMs, () => {
                readbackTimer = null;
                if (pending?.cmd === "noise") noise();
            });
        }, mode);
    });

    function reset() {
        if (init != null) {
            timers.clearTimeout(init);
            init = null;
        }
        finish("disconnect");
        buffer = [];
        ready = enabled = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        init = timers.setTimeout(5000, () => runtime.failInit("timeout", "无有效响应"));
        battery();
        state.set("available.anc", false);
        noise();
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
        while (buffer.length - i >= 2) {
            const size = frameSize(buffer, i);
            if (size < minFrameSize || size > 1024) { i++; continue; }
            if (i + size > buffer.length) break;
            decode(buffer.slice(i, i + size));
            i += size;
        }
        buffer = buffer.slice(i);
    });
})();
