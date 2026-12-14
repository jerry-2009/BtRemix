// Synthetic protocol for tests only. No device credentials or real commands.
(() => {
    const { transport, runtime, crypto, state, action } = btremix;
    const modes = ["off", "anc", "ambient"];
    const key = Uint8Array.from({length: 16}, (_, i) => i);
    const send = (...bytes) => transport.send("default", new Uint8Array(bytes));
    let phase = "challenge", buffer = [];
    transport.onConnected(() => send(1));
    transport.onBytes("default", chunk => {
        buffer.push(...chunk);
        while (buffer.length) {
            const size = {2: 17, 4: 1, 5: 4}[buffer[0]];
            if (!size) return runtime.failInit("unexpected", "Unknown message");
            if (buffer.length < size) return;
            const [op, ...data] = buffer.splice(0, size);
            if (op === 2 && phase === "challenge") {
                const cipher = crypto.aesEcbEncrypt(key, new Uint8Array(data));
                phase = "confirm";
                send(3, ...crypto.hmacSha256(key, cipher).slice(0, 8));
            } else if (op === 4 && phase === "confirm") {
                phase = "ready";
                runtime.markReady();
            } else if (op === 5 && phase === "ready" && modes[data[2]]) {
                state.setMany({"battery.left": data[0], "battery.right": data[1], ancMode: modes[data[2]]});
            } else {
                return runtime.failInit("phase", "Unexpected reply");
            }
        }
    });
    action.on("anc.setMode", ({mode}) => {
        const code = modes.indexOf(mode);
        if (code < 0) return {ok: false, error: "Unknown mode"};
        send(6, code);
        state.set("ancMode", mode);
    });
})();
