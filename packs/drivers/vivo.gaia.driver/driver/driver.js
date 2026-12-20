// Wire reference: HyperEars 4b5ab1a, VivoTwsProtocol and VivoEarbudAdapter.
(() => {
    "use strict";
    const { transport, runtime, timers, state, config, action } = btremix;
    const modes = ["anc", "off", "ambient"];
    const version = config.profile === "family" ? 4 : 3;
    const suffix = version === 4 ? [3, 1] : config.profile === "3e" ? [3] : [4, 0];
    let buffer = [], pending, initTimer, ready = false, canWrite = false;

    function send(v, vendor, command, payload = []) {
        transport.send("default", new Uint8Array([
            255, v, 0, payload.length, 0, vendor, command >> 8, command & 255, ...payload
        ]));
    }

    function queryNoise() {
        send(version, 27, 0x0230, version === 4 ? [0] : []);
    }

    function queryBattery() {
        send(4, 27, 0x0207);
    }

    function finish(error) {
        if (!pending) return;
        timers.clearTimeout(pending.timer);
        pending.resolve(error ? { ok: false, error } : { ok: true });
        pending = null;
    }

    function request(response, transmit, mode) {
        if (!ready || pending) return { ok: false, error: "busy" };
        return new Promise(resolve => {
            pending = { response, mode, resolve, timer: timers.setTimeout(1800, () => finish("timeout")) };
            transmit();
        });
    }

    action.on("battery.refresh", () => request(0x8207, queryBattery));
    action.on("anc.refresh", () => request(0x8230, queryNoise));
    action.on("anc.setMode", params => {
        const mode = modes.indexOf(params.mode);
        if (!canWrite || mode < 0) return { ok: false, error: "unsupported_mode" };
        return request(0x8130, () => send(version, 27, 0x0130, [mode, ...suffix]), mode);
    });

    function reset() {
        if (initTimer != null) timers.clearTimeout(initTimer);
        finish("disconnected");
        buffer = [];
        ready = canWrite = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        state.set("available.anc", false);
        initTimer = timers.setTimeout(5000, () => runtime.failInit("timeout", "GAIA 无有效响应"));
        send(4, 10, 0x0300);
        queryNoise();
        queryBattery();
    });

    function receive(vendor, cmd, p) {
        const matching = pending && pending.response === cmd && vendor === 27;
        if (p[0] !== 0) {
            if (matching) finish("device_error");
            return;
        }
        if (vendor === 27 && cmd === 0x8207 && p.length >= 5) {
            ["left", "right", "case"].forEach((part, i) => {
                if (p[i + 1] <= 100) state.set("battery." + part, p[i + 1]);
                state.set("battery." + part + "Charging", !!(p[4] & (1 << i)));
            });
        } else if (vendor === 27 && (cmd === 0x8230 || cmd === 0x8130)) {
            if (cmd === 0x8130 && !matching) return;
            if (!modes[p[1]] || (cmd === 0x8130 && pending.mode !== p[1])) {
                if (matching) finish("invalid_mode");
                return;
            }
            canWrite = true;
            state.setMany({ "available.anc": true, ancMode: modes[p[1]] });
        } else if (vendor !== 10 || cmd !== 0x8300) return;
        if (!ready) {
            ready = true;
            timers.clearTimeout(initTimer);
            runtime.markReady();
        }
        if (matching) finish();
    }

    transport.onBytes("default", chunk => {
        buffer = buffer.concat(Array.from(chunk));
        let i = 0;
        while (i < buffer.length) {
            if (buffer[i] !== 255) { i++; continue; }
            if (buffer.length - i < 4) break;
            const flags = buffer[i + 2];
            if (![3, 4].includes(buffer[i + 1]) || flags > 3) { i++; continue; }
            const h = i + (flags & 2 ? 5 : 4);
            if (h > buffer.length) break;
            const size = flags & 2 ? buffer[i + 3] * 256 + buffer[i + 4] : buffer[i + 3];
            if (size > 1024) { i++; continue; }
            const end = h + 4 + size;
            if (end + (flags & 1) > buffer.length) break;
            let xor = 0;
            if (flags & 1) for (let j = i; j <= end; j++) xor ^= buffer[j];
            if (!xor) receive(buffer[h] * 256 + buffer[h + 1],
                buffer[h + 2] * 256 + buffer[h + 3], buffer.slice(h + 4, end));
            i = end + (flags & 1);
        }
        buffer = buffer.slice(i);
    });
})();
