// Reference: HyperEars 4b5ab1a.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // RoseCeramicsXWireCodec. Only the noise characteristic has a known value layout.
    function normMac(v) { return typeof v === "string" ? v.trim().toUpperCase().replace(/-/g, ":") : ""; }
    function normName(v) { return typeof v === "string" ? v.toLowerCase().replace(/[^a-z0-9]/g, "") : ""; }
    if (transport.setCompanionResolver) {
        transport.setCompanionResolver({
            preferCompanion: true,
            scanTimeoutMs: 6000,
            isCompanion: session => normName(session.name) === "ceramicsxble",
            match: (session, candidate) => {
                const sm = normMac(session.mac), cm = normMac(candidate.mac);
                if (!sm || !cm || sm === cm) return false;
                return normName(candidate.name) === "ceramicsxble";
            }
        });
    }
    const header = 8;
    const codes = { anc: 1, ambient: 2, off: 3 };
    function noise() { send([0, 39, 1, 0, 1, 12]); }
    function write(value) { send([0, 44, 1, 0, 1, value]); }
    function frameSize(b, i) {
        return b[i] === 0 && [39, 40].includes(b[i + 1]) && b[i + 2] === 2 &&
            b[i + 3] === 0 && b[i + 4] === 3 && b[i + 5] === 12 && b[i + 6] === 1 ? 8 : 0;
    }

    function decode(frame) {
        report("noise", [null, "anc", "ambient", "off"][frame[7]], frame[1] === 40);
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
        {
            state.set("available.anc", false);
            noise();
        }
    });

    function report(kind, data, active) {
        {
            if (!data) return;
            enabled = true;
            state.setMany({ "available.anc": true, ancMode: data });
            if (pending?.target && pending.target !== data) return;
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
