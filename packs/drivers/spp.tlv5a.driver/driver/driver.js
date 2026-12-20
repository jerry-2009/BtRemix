// HyperEars 4b5ab1a: HuaweiFreebudsSppCodec and HonorX5sSppCodec.
// XMODEM also reproduces the X5s query, smart ANC, bypass and off vectors.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action, crypto, config } = btremix;
    const modes = ["off", "anc", "ambient"].slice(0, config.modes);
    let buffer = [], pending, init, ready, enabled;

    function crc(bytes) {
        return crypto.crc16(new Uint8Array(bytes), 0x1021, 0, 0, false);
    }

    function send(cmd, params) {
        const bytes = [0x5a, 0, params.length + 3, 0, cmd >> 8, cmd & 255, ...params];
        const sum = crc(bytes);
        transport.send("default", new Uint8Array([...bytes, sum >> 8, sum & 255]));
    }

    function battery() { send(0x0108, [1, 0, 2, 0, 3, 0]); }
    function noise() { send(0x2b2a, config.honor ? [1, 0] : [1, 0, 2, 0]); }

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

    action.on("battery.refresh", () => request(0x0108, battery));
    if (modes.length) {
        action.on("anc.refresh", () => request(0x2b2a, noise));
        action.on("anc.setMode", ({ mode }) => {
            const index = modes.indexOf(mode);
            if (!enabled || index < 0) return { ok: false, error: "unsupported" };
            return request(0x2b2a, () => {
                const level = config.honor ? Number(index === 1) : index ? 255 : 0;
                send(0x2b04, [1, 2, index, level]);
                if (!config.honor) noise();
            }, mode);
        });
    }

    function reset() {
        if (init != null) timers.clearTimeout(init);
        finish("disconnect");
        buffer = [];
        ready = enabled = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        init = timers.setTimeout(5000, () => runtime.failInit("timeout", "SPP 无有效响应"));
        battery();
        if (modes.length) {
            state.set("available.anc", false);
            noise();
        }
    });

    function decode(frame) {
        if (frame[3] !== 0) return;
        const cmd = frame[4] * 256 + frame[5];
        const fields = {};
        for (let i = 6; i < frame.length;) {
            const tag = frame[i++], size = frame[i++];
            if (size == null || i + size > frame.length) return;
            fields[tag] = frame.slice(i, i + size);
            i += size;
        }
        if (cmd === 0x0108 || cmd === 0x0127) {
            const values = fields[2];
            if (!values || values.length !== 3 || !values.some(v => v > 0 && v <= 100)) return;
            ["left", "right", "case"].forEach((key, i) => {
                if (values[i] > 0 && values[i] <= 100) state.set("battery." + key, values[i]);
            });
            if (config.honor && fields[3]?.length === 3) state.set("battery.caseCharging", fields[3][2] === 1);
        } else if (modes.length && cmd === 0x2b2a && fields[1]?.length === 2) {
            const [x, y] = fields[1];
            const index = config.honor && x === 1 && y <= 3 ? Number(y !== 0) : y;
            if (!modes[index] || (config.honor && x > 1)) return;
            enabled = true;
            state.setMany({ "available.anc": true, ancMode: modes[index] });
            if (pending?.target && pending.target !== modes[index]) return;
        } else {
            if (modes.length && !config.honor && cmd === 0x2b03) noise();
            return;
        }
        if (!ready) {
            ready = true;
            timers.clearTimeout(init);
            runtime.markReady();
        }
        if (pending?.cmd === cmd) finish();
    }

    transport.onBytes("default", chunk => {
        buffer = buffer.concat(Array.from(chunk));
        let i = 0;
        while (buffer.length - i >= 3) {
            const length = buffer[i + 1] * 256 + buffer[i + 2];
            if (buffer[i] !== 90 || length < 3 || length > 4091) { i++; continue; }
            const end = i + 3 + length;
            if (end + 2 > buffer.length) break;
            const frame = buffer.slice(i, end);
            if (crc(frame) === buffer[end] * 256 + buffer[end + 1]) decode(frame);
            i = end + 2;
        }
        buffer = buffer.slice(i);
    });
})();
