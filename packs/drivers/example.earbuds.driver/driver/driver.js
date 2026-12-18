(() => {
    "use strict";
    const { transport, runtime, state, action, crypto, config } = btremix;

    const hexToBytes = (hex) => {
        const clean = String(hex).replace(/[^0-9a-fA-F]/g, "");
        const out = new Uint8Array(clean.length >>> 1);
        for (let i = 0; i < out.length; ++i) {
            out[i] = parseInt(clean.slice(i * 2, i * 2 + 2), 16);
        }
        return out;
    };

    const key = hexToBytes(
        typeof config.keyHex === "string" ? config.keyHex : "000102030405060708090a0b0c0d0e0f"
    );
    const channel = typeof config.channel === "string" && config.channel.length > 0 ? config.channel : "default";
    const ancModes = { 0: "off", 1: "anc", 2: "ambient" };
    const ancCodes = { off: 0, anc: 1, ambient: 2 };
    const eqCodes = { balanced: 0, bass: 1, vocal: 2 };
    const eqNames = { 0: "balanced", 1: "bass", 2: "vocal" };
    const buffer = [];
    let phase = 0;

    btremix.driver.export({
        buildCommand: (opcode, value) => new Uint8Array([opcode & 0xff, value & 0xff]),
    });

    transport.onConnected(() => {
        buffer.length = 0;
        phase = 0;
        transport.send(channel, new Uint8Array([0x01]));
    });

    transport.onBytes(channel, (chunk) => {
        for (let i = 0; i < chunk.length; ++i) buffer.push(chunk[i]);
        while (buffer.length > 0) {
            const type = buffer[0];
            if (phase === 0 && type === 0x02) {
                if (buffer.length < 17) return;
                const challenge = Uint8Array.from(buffer.splice(0, 17).slice(1));
                const enc = crypto.aesEcbEncrypt(key, challenge);
                const proof = crypto.hmacSha256(key, enc).slice(0, 8);
                const response = new Uint8Array(9);
                response[0] = 0x03;
                response.set(proof, 1);
                transport.send(channel, response);
                phase = 1;
            } else if (phase === 1 && type === 0x04) {
                buffer.shift();
                phase = 2;
                runtime.markReady();
            } else if (phase === 2 && type === 0x05) {
                if (buffer.length < 4) return;
                const pkt = buffer.splice(0, 4);
                state.setMany({
                    "battery.left": pkt[1],
                    "battery.right": pkt[2],
                    ancMode: ancModes[pkt[3]] || "off",
                });
            } else {
                buffer.shift();
            }
        }
    });

    action.on("anc.setMode", (params) => {
        const mode = String(params.mode || "off");
        const code = ancCodes[mode] ?? 0;
        transport.send(channel, new Uint8Array([0x06, code]));
        state.set("ancMode", mode);
    });

    action.on("eq.setPreset", (params) => {
        const preset = String(params.preset || "balanced");
        const code = eqCodes[preset] ?? 0;
        transport.send(channel, new Uint8Array([0x07, code]));
        state.set("eqPreset", eqNames[code] || "balanced");
    });
})();
