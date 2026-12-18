// Xiaomi MMA RCSP sandboxed QuickJS driver (quickjs-v1).
// Implements the verified default-link-key MMA challenge-response handshake,
// RCSP framing/reassembly, battery reporting, and noise-control actions.
(() => {
    "use strict";

    const { transport, runtime, state, action, timers, crypto, config } = btremix;

    const hexToBytes = (hex) => {
        const clean = String(hex).replace(/[^0-9a-fA-F]/g, "");
        const out = new Uint8Array(clean.length >>> 1);
        for (let i = 0; i < out.length; ++i) {
            out[i] = parseInt(clean.slice(i * 2, i * 2 + 2), 16);
        }
        return out;
    };

    const bytesToHex = (bytes) => {
        let out = "";
        for (let i = 0; i < bytes.length; ++i) {
            out += bytes[i].toString(16).padStart(2, "0");
        }
        return out;
    };

    const BLOCK_BYTES = 16;
    const DEFAULT_LINK_KEY_HEX = "06775f87918dd423005df1d8cf0c142b";
    const configuredKey = typeof config.linkKeyHex === "string" && config.linkKeyHex.length >= 32
        ? hexToBytes(config.linkKeyHex)
        : hexToBytes(DEFAULT_LINK_KEY_HEX);
    const DEFAULT_LINK_KEY = configuredKey.length === BLOCK_BYTES
        ? configuredKey
        : hexToBytes(DEFAULT_LINK_KEY_HEX);

    const CHANNEL = typeof config.channel === "string" && config.channel.length > 0 ? config.channel : "default";
    const AUTH_TIMEOUT_MS = typeof config.authTimeoutMs === "number" && config.authTimeoutMs > 0 ? config.authTimeoutMs : 2500;
    const COMPLETE_TIMEOUT_MS = typeof config.completeTimeoutMs === "number" && config.completeTimeoutMs > 0 ? config.completeTimeoutMs : 1500;
    const PROBE_TIMEOUT_MS = typeof config.probeTimeoutMs === "number" && config.probeTimeoutMs > 0 ? config.probeTimeoutMs : 1500;
    const REQUEST_TIMEOUT_MS = typeof config.requestTimeoutMs === "number" && config.requestTimeoutMs > 0 ? config.requestTimeoutMs : 3000;

    const SBOX = hexToBytes(
        "64ac285ac9b337c50a10b7a3bab197463d05dc666ef69af80d589567c6aaabec" +
        "a0689b96d4ebbf434936e96a89d8c38a946399bc7bbec122bb5c71d51f92575d" +
        "8f44411d51e64017fbfd193234b8612aca236fda39f7a2017fd631e7de8004dd" +
        "2c5982afa8e00fcda1123e30d11cd03a33722e4f9002130675ce87c2efb2ad7d" +
        "3815e1529f7a6c2f27c4e281a9cf8dc0d7dfff6076148c5e5509e408c74220fc" +
        "d25091d94c629ee8b9a6f91a00210bfa359c4e4b6948cb0ec8a45bea8407b418" +
        "f4ae6bdba7cc3f8b4a0c3c25e5544d4583ed11f0b05393f27426b59d6d7cf32d" +
        "f156247e471b86bd708e1e3b731603b6ac285ac9b337c50a10b7a3bab1974688"
    );

    const T1 = hexToBytes(
        "012de293be4515ae780387a4b838cf3f08670994eb26a86bbd18341bbbbf72f7" +
        "4035489c512f3b55e3c09fd8d3f38db1ffa73edc8677d7a611fbf4ba92916483" +
        "f133efda2cb5b22b88d199cb8c841d14819771ca5fa38b573c82c4525c1ce8a0" +
        "04b4854af61354b6df0c1a8edee039fc209b244ea9989eabf260d06ceafac7d9" +
        "00d41f6e43bcec5389fe7a5d49c932c2f99af86d16db599644e9cde646428f0a" +
        "c1ccb965b0d2c6ac1e4162292e0e7450025ac3257b8a2a5bf0060d476f709d7e" +
        "10ce1227d54c4fd679306836757de4ed806a9037a25e76aac57f3dafa5e51961" +
        "fd4d7cb70beead4b22f5e7732321c805e166ddb3586963560fa1319517073a28"
    );

    const T2 = hexToBytes(
        "8000b00960efb9fd10129fe469baadf8c038c2654f0694fc19de6a1b5d4ea882" +
        "70ede8ec72b315c3ffabb6474401ac25c9fa8e411a21cbd30d6efe2658da320f" +
        "20a99d8498059cbb228c63e7c5e173c6af245b876627f757f496b1b75c8bd554" +
        "79dfaaf63ea3f111caf5d1177b9383bcbd521eebaeccd63508c88ab4e2cdbfd9" +
        "d050593f4d62340a4888b5564c2e6b9ed23d3c0313fb9751754a917123be762a" +
        "5ff9d4550bdc37311674d777a7e607dba42f46f3614567e30ca23b1c8518041d" +
        "29a08fb25ad8a67eee8d534ba19ac10e7a49a52c81c4c7362b7f439533f26c68" +
        "6df00228cedd9bea5e997c1486cfe542b840782d3ae9641f92907d396fe08930"
    );

    const select = (index) => ((1 << index) & 0x9999) !== 0;

    const rol8 = (value, bits) => {
        const shift = bits & 7;
        return ((value << shift) | (value >>> (8 - shift))) & 0xff;
    };

    const keySchedule = (input) => {
        const roundKeys = new Array(17);
        roundKeys[0] = input.slice();
        let current = input.slice();
        const buffer = new Int32Array(17);
        for (let round = 0; round < 16; ++round) {
            let parity = 0;
            for (let i = 0; i < BLOCK_BYTES; ++i) {
                parity ^= current[i];
                buffer[i] = rol8(current[i], 3);
            }
            buffer[16] = rol8(parity, 3);
            const nextKey = new Uint8Array(BLOCK_BYTES);
            const nextCurrent = new Uint8Array(BLOCK_BYTES);
            for (let index = 0; index < BLOCK_BYTES; ++index) {
                const tableIndex = SBOX[15 + 16 * round - index];
                nextKey[index] = (tableIndex + buffer[(round + 1 + index) % 17]) & 0xff;
                nextCurrent[index] = buffer[index];
            }
            roundKeys[round + 1] = nextKey;
            current = nextCurrent;
        }
        return roundKeys;
    };

    const keyMixCommon = (s, key) => {
        const out = new Uint8Array(BLOCK_BYTES);
        for (let i = 0; i < BLOCK_BYTES; ++i) {
            out[i] = select(i) ? (s[i] ^ key[i]) : ((s[i] + key[i]) & 0xff);
        }
        return out;
    };

    const keyMixSecond = (s, key) => {
        const out = new Uint8Array(BLOCK_BYTES);
        for (let i = 0; i < BLOCK_BYTES; ++i) {
            out[i] = select(i) ? ((s[i] + key[i]) & 0xff) : (s[i] ^ key[i]);
        }
        return out;
    };

    const substitute = (s) => {
        const out = new Uint8Array(BLOCK_BYTES);
        for (let i = 0; i < BLOCK_BYTES; ++i) {
            out[i] = select(i) ? T1[s[i]] : T2[s[i]];
        }
        return out;
    };

    const mix = (s) => {
        let w16 = s[0];
        let w17 = s[1];
        let w3 = s[2];
        let w4 = s[3];
        let w5 = s[4];
        let w7 = (w17 + 2 * w16) & 0xff;
        let w6 = s[5];
        w16 = (w17 + w16) & 0xff;
        let w19 = s[6];
        let w20 = (w4 + 2 * w3) & 0xff;
        w17 = s[7];
        w3 = (w4 + w3) & 0xff;
        let w21 = s[8];
        let w22 = (w6 + 2 * w5) & 0xff;
        w4 = s[9];
        w5 = (w6 + w5) & 0xff;
        let w23 = s[10];
        let w24 = (w17 + 2 * w19) & 0xff;
        w6 = s[11];
        w17 = (w17 + w19) & 0xff;
        let w25 = s[12];
        let w26 = (w4 + 2 * w21) & 0xff;
        w19 = s[13];
        w4 = (w4 + w21) & 0xff;
        let w27 = s[14];
        let w28 = (w6 + 2 * w23) & 0xff;
        w21 = s[15];
        w6 = (w6 + w23) & 0xff;
        w23 = (w19 + 2 * w25) & 0xff;
        w19 = (w19 + w25) & 0xff;
        w25 = (w21 + 2 * w27) & 0xff;
        w21 = (w21 + w27) & 0xff;
        w27 = (w6 + 2 * w26) & 0xff;
        w6 = (w6 + w26) & 0xff;
        w26 = (w21 + 2 * w23) & 0xff;
        w21 = (w21 + w23) & 0xff;
        w23 = (w16 + 2 * w20) & 0xff;
        w16 = (w20 + w16) & 0xff;
        w20 = (w5 + 2 * w24) & 0xff;
        w5 = (w24 + w5) & 0xff;
        w24 = (w4 + 2 * w28) & 0xff;
        w4 = (w28 + w4) & 0xff;
        w28 = (w19 + 2 * w25) & 0xff;
        w19 = (w25 + w19) & 0xff;
        w25 = (w17 + 2 * w7) & 0xff;
        w17 = (w17 + w7) & 0xff;
        w7 = (w3 + 2 * w22) & 0xff;
        w3 = (w22 + w3) & 0xff;
        w22 = (w19 + 2 * w24) & 0xff;
        w19 = (w19 + w24) & 0xff;
        w24 = (w3 + 2 * w25) & 0xff;
        w3 = (w25 + w3) & 0xff;
        w25 = (w16 + 2 * w20) & 0xff;
        w16 = (w20 + w16) & 0xff;
        w20 = (w4 + 2 * w28) & 0xff;
        w4 = (w28 + w4) & 0xff;
        w28 = (w17 + 2 * w7) & 0xff;
        w17 = (w17 + w7) & 0xff;
        const w30 = (w20 + w17) & 0xff;
        w17 = (w17 + 2 * w20) & 0xff;
        w7 = (w5 + 2 * w27) & 0xff;
        w5 = (w27 + w5) & 0xff;
        w27 = (w21 + 2 * w23) & 0xff;
        w21 = (w21 + w23) & 0xff;
        const sp0 = w17;
        w17 = (w19 + w24) & 0xff;
        w23 = (w26 + w6) & 0xff;
        w19 = (w19 + 2 * w24) & 0xff;
        w20 = (w21 + w7) & 0xff;
        w7 = (w21 + 2 * w7) & 0xff;
        const sp5 = w17;
        w17 = (w23 + 2 * w25) & 0xff;
        const sp4 = w19;
        w19 = (w4 + w28) & 0xff;
        w4 = (w4 + 2 * w28) & 0xff;
        const sp2 = w7;
        const sp6 = w17;
        w17 = (w27 + w5) & 0xff;
        w7 = (w23 + w25) & 0xff;
        w5 = (w5 + 2 * w27) & 0xff;
        const sp8 = w4;
        w4 = (w22 + w16) & 0xff;
        w16 = (w16 + 2 * w22) & 0xff;
        const sp11 = w17;
        w17 = (w6 + 2 * w26) & 0xff;
        const sp1 = w30;
        const sp13 = w4;
        w4 = (w17 + w3) & 0xff;
        const sp12 = w16;
        w16 = (w3 + 2 * w17) & 0xff;
        const sp3 = w20;
        const sp7 = w7;
        const sp9 = w19;
        const sp10 = w5;
        const sp15 = w4;
        const sp14 = w16;
        return Uint8Array.of(
            sp0, sp1, sp2, sp3, sp4, sp5, sp6, sp7,
            sp8, sp9, sp10, sp11, sp12, sp13, sp14, sp15
        );
    };

    const mmaResponse = (challenge, linkKey = DEFAULT_LINK_KEY) => {
        let s = new Uint8Array(BLOCK_BYTES);
        for (let i = 0; i < BLOCK_BYTES; ++i) {
            if (i <= 5) s[i] = linkKey[i];
            else if (i <= 11) s[i] = linkKey[i - 6];
            else s[i] = linkKey[i - 12];
        }
        const scheduleInput = challenge.slice();
        scheduleInput[15] ^= 6;
        const roundKeys = keySchedule(scheduleInput);
        const backup = s.slice();
        for (let round = 0; round < 8; ++round) {
            if (round === 2) s = keyMixCommon(s, backup);
            s = keyMixCommon(s, roundKeys[2 * round]);
            s = substitute(s);
            s = keyMixSecond(s, roundKeys[2 * round + 1]);
            s = mix(s);
        }
        return keyMixCommon(s, roundKeys[16]);
    };

    const constantTimeEqual = (a, b) => {
        let diff = a.length ^ b.length;
        const len = Math.min(a.length, b.length);
        for (let i = 0; i < len; ++i) {
            diff |= a[i] ^ b[i];
        }
        return diff === 0;
    };

    const MAX_FRAME_BYTES = 4096;
    const CMD_BATTERY = 0x02;
    const CMD_AUTH_CHALLENGE = 0x50;
    const CMD_AUTH_COMPLETE = 0x51;
    const CMD_NOISE_SET = 0xf2;
    const CMD_NOISE_GET = 0xf3;
    const NOISE_MODES = {
        0: "off",
        1: "anc",
        2: "transparency",
        0xff: "unsupported",
        0xfe: "unknown",
    };
    const NOISE_CONTROL_CODES = {
        off: 0,
        anc: 1,
        transparency: 2,
    };

    const encodeRequest = (opcode, seq, payload) => {
        const paramLen = 1 + payload.length;
        const frame = new Uint8Array(8 + paramLen);
        frame[0] = 0xfe;
        frame[1] = 0xdc;
        frame[2] = 0xba;
        frame[3] = 0xc4;
        frame[4] = opcode & 0xff;
        frame[5] = (paramLen >>> 8) & 0xff;
        frame[6] = paramLen & 0xff;
        frame[7] = seq & 0xff;
        frame.set(payload, 8);
        frame[7 + paramLen] = 0xef;
        return frame;
    };

    const rxBuffer = [];
    const drainFrames = () => {
        const frames = [];
        while (rxBuffer.length >= 3) {
            if (rxBuffer[0] !== 0xfe || rxBuffer[1] !== 0xdc || rxBuffer[2] !== 0xba) {
                rxBuffer.shift();
                continue;
            }
            if (rxBuffer.length < 8) break;
            const control = rxBuffer[3];
            const opcode = rxBuffer[4];
            const paramLen = (rxBuffer[5] << 8) | rxBuffer[6];
            const isResponse = control < 0x80;
            const minParamLen = isResponse ? 2 : 1;
            const totalLen = 8 + paramLen;
            if (paramLen < minParamLen || totalLen > MAX_FRAME_BYTES) {
                rxBuffer.shift();
                continue;
            }
            if (rxBuffer.length < totalLen) break;
            if (rxBuffer[totalLen - 1] !== 0xef) {
                rxBuffer.shift();
                continue;
            }
            const raw = Uint8Array.from(rxBuffer.splice(0, totalLen));
            if (isResponse) {
                frames.push({
                    isResponse: true,
                    control,
                    opcode,
                    status: raw[7],
                    seq: raw[8],
                    payload: raw.slice(9, totalLen - 1),
                });
            } else {
                frames.push({
                    isResponse: false,
                    control,
                    opcode,
                    status: 0,
                    seq: raw[7],
                    payload: raw.slice(8, totalLen - 1),
                });
            }
        }
        return frames;
    };

    const startsWith = (bytes, prefix) => {
        if (bytes.length < prefix.length) return false;
        for (let i = 0; i < prefix.length; ++i) {
            if (bytes[i] !== prefix[i]) return false;
        }
        return true;
    };

    const decodeBattery = (payload) => {
        if (payload.length < 5 || payload[0] !== 0x04 || payload[1] !== 0x07) return false;
        const updates = {};
        const slots = [
            [2, "left"],
            [3, "right"],
            [4, "case"],
        ];
        for (let i = 0; i < slots.length; ++i) {
            const [offset, name] = slots[i];
            const raw = payload[offset];
            if (raw === 0xff) continue;
            const level = raw & 0x7f;
            if (level <= 100) {
                updates["battery." + name] = level;
                updates["battery." + name + "Charging"] = (raw & 0x80) === 0x80;
            }
        }
        if (Object.keys(updates).length > 0) {
            state.setMany(updates);
        }
        return true;
    };

    const decodeNoiseMode = (payload) => {
        if (payload.length < 4 || payload[0] !== 0x04 || payload[1] !== 0x00 || payload[2] !== 0x0b) {
            return false;
        }
        const mapped = NOISE_MODES[payload[3]];
        if (mapped) {
            state.set("noiseMode", mapped);
        }
        return true;
    };

    let phase = "idle";
    let seq = 0;
    let initTimerId = null;
    let expectedChallengeResponse = null;
    let pendingAuthSeq = -1;
    let pendingInitProbe = null;
    const pendingRequests = new Map();

    const nextSeq = () => {
        const current = seq & 0xff;
        seq = (current + 1) & 0xff;
        return current;
    };

    const clearInitTimer = () => {
        if (initTimerId !== null) {
            timers.clearTimeout(initTimerId);
            initTimerId = null;
        }
    };

    const cleanupAll = (reason) => {
        clearInitTimer();
        pendingInitProbe = null;
        for (const entry of pendingRequests.values()) {
            timers.clearTimeout(entry.timerId);
            entry.resolve({ ok: false, error: reason });
        }
        pendingRequests.clear();
    };

    const failAuthentication = (code, message) => {
        phase = "failed";
        cleanupAll(message);
        runtime.failInit(code, message);
    };

    const sendCommand = (opcode, payload) => {
        const s = nextSeq();
        transport.send(CHANNEL, encodeRequest(opcode, s, payload));
        return s;
    };

    btremix.driver.export({
        mmaResponse,
        hexToBytes,
        bytesToHex,
        encodeRequest,
    });

    const startNoiseInitProbe = () => {
        phase = "init_noise";
        const reqSeq = sendCommand(CMD_NOISE_GET, Uint8Array.of(0x00, 0x0b));
        const timerId = timers.setTimeout(PROBE_TIMEOUT_MS, () => {
            if (phase !== "init_noise") return;
            pendingInitProbe = null;
            phase = "ready";
            runtime.markReady();
        });
        initTimerId = timerId;
        pendingInitProbe = {
            opcode: CMD_NOISE_GET,
            seq: reqSeq,
            prefix: [0x04, 0x00, 0x0b],
            onMatch: (frame) => {
                clearInitTimer();
                pendingInitProbe = null;
                decodeNoiseMode(frame.payload);
                phase = "ready";
                runtime.markReady();
            },
        };
    };

    const startBatteryInitProbe = () => {
        phase = "init_battery";
        const reqSeq = sendCommand(CMD_BATTERY, Uint8Array.of(0x00, 0x00, 0x00, 0x80));
        const timerId = timers.setTimeout(PROBE_TIMEOUT_MS, () => {
            if (phase !== "init_battery") return;
            pendingInitProbe = null;
            startNoiseInitProbe();
        });
        initTimerId = timerId;
        pendingInitProbe = {
            opcode: CMD_BATTERY,
            seq: reqSeq,
            prefix: [0x04, 0x07],
            onMatch: (frame) => {
                clearInitTimer();
                pendingInitProbe = null;
                decodeBattery(frame.payload);
                startNoiseInitProbe();
            },
        };
    };

    const requestAndWait = (opcode, payload, prefix, timeoutMs, timeoutError, onReply) =>
        new Promise((resolve) => {
            if (phase !== "ready") {
                resolve({ ok: false, error: "Driver is not ready" });
                return;
            }
            const reqSeq = sendCommand(opcode, payload);
            const timerId = timers.setTimeout(timeoutMs, () => {
                pendingRequests.delete(reqSeq);
                resolve({ ok: false, error: timeoutError });
            });
            pendingRequests.set(reqSeq, {
                opcode,
                prefix,
                timerId,
                resolve,
                onReply,
            });
        });

    transport.onConnected(() => {
        rxBuffer.length = 0;
        cleanupAll("Reconnected");
        seq = crypto.randomBytes(1)[0];
        const challenge = crypto.randomBytes(BLOCK_BYTES);
        expectedChallengeResponse = new Uint8Array(1 + BLOCK_BYTES);
        expectedChallengeResponse[0] = 0x01;
        expectedChallengeResponse.set(mmaResponse(challenge), 1);

        phase = "challenge";
        const reqPayload = new Uint8Array(1 + BLOCK_BYTES);
        reqPayload[0] = 0x01;
        reqPayload.set(challenge, 1);
        pendingAuthSeq = sendCommand(CMD_AUTH_CHALLENGE, reqPayload);
        initTimerId = timers.setTimeout(AUTH_TIMEOUT_MS, () => {
            if (phase === "challenge") {
                failAuthentication("auth.timeout", "MMA authentication challenge timed out");
            }
        });
    });

    transport.onDisconnected((reason) => {
        phase = "disconnected";
        cleanupAll(reason || "Disconnected");
    });

    transport.onBytes(CHANNEL, (chunk) => {
        for (let i = 0; i < chunk.length; ++i) {
            rxBuffer.push(chunk[i]);
        }
        const frames = drainFrames();
        for (let i = 0; i < frames.length; ++i) {
            const frame = frames[i];
            if (phase === "challenge") {
                if (frame.isResponse && frame.opcode === CMD_AUTH_CHALLENGE && frame.seq === pendingAuthSeq) {
                    clearInitTimer();
                    if (!constantTimeEqual(frame.payload, expectedChallengeResponse)) {
                        failAuthentication(
                            "auth.mismatch",
                            "MMA authentication response does not match the default link-key transform"
                        );
                        return;
                    }
                    phase = "complete";
                    pendingAuthSeq = sendCommand(CMD_AUTH_COMPLETE, Uint8Array.of(0x01, 0x00));
                    initTimerId = timers.setTimeout(COMPLETE_TIMEOUT_MS, () => {
                        if (phase === "complete") {
                            failAuthentication("auth.timeout", "MMA authentication completion timed out");
                        }
                    });
                }
                continue;
            }
            if (phase === "complete") {
                if (frame.isResponse && frame.opcode === CMD_AUTH_COMPLETE && frame.seq === pendingAuthSeq) {
                    clearInitTimer();
                    if (frame.payload.length !== 1 || frame.payload[0] !== 0x01) {
                        failAuthentication("auth.complete", "MMA authentication completion was not acknowledged");
                        return;
                    }
                    state.set("authenticated", true);
                    startBatteryInitProbe();
                }
                continue;
            }
            if (phase === "init_battery" || phase === "init_noise") {
                if (
                    pendingInitProbe &&
                    frame.isResponse &&
                    frame.opcode === pendingInitProbe.opcode &&
                    frame.seq === pendingInitProbe.seq &&
                    startsWith(frame.payload, pendingInitProbe.prefix)
                ) {
                    pendingInitProbe.onMatch(frame);
                }
                continue;
            }
            if (phase !== "ready") {
                continue;
            }

            if (frame.isResponse) {
                const pending = pendingRequests.get(frame.seq);
                if (pending && pending.opcode === frame.opcode && startsWith(frame.payload, pending.prefix)) {
                    pendingRequests.delete(frame.seq);
                    timers.clearTimeout(pending.timerId);
                    pending.onReply(frame);
                    pending.resolve({ ok: true });
                    continue;
                }
            }

            if (frame.opcode === CMD_BATTERY) {
                decodeBattery(frame.payload);
            } else if (frame.opcode === CMD_NOISE_GET) {
                decodeNoiseMode(frame.payload);
            }
        }
    });

    action.on("battery.refresh", () =>
        requestAndWait(
            CMD_BATTERY,
            Uint8Array.of(0x00, 0x00, 0x00, 0x80),
            [0x04, 0x07],
            REQUEST_TIMEOUT_MS,
            "Battery refresh timed out",
            (frame) => decodeBattery(frame.payload)
        )
    );

    action.on("noise.refresh", () =>
        requestAndWait(
            CMD_NOISE_GET,
            Uint8Array.of(0x00, 0x0b),
            [0x04, 0x00, 0x0b],
            REQUEST_TIMEOUT_MS,
            "Noise control refresh timed out",
            (frame) => decodeNoiseMode(frame.payload)
        )
    );

    action.on("noise.setMode", (params) => {
        if (phase !== "ready") {
            return { ok: false, error: "Driver is not ready" };
        }
        const code = NOISE_CONTROL_CODES[params.value];
        if (code === undefined) {
            return { ok: false, error: "Unknown noise mode: " + String(params.value) };
        }
        sendCommand(CMD_NOISE_SET, Uint8Array.of(0x04, 0x00, 0x0b, code, 0x00));
        return requestAndWait(
            CMD_NOISE_GET,
            Uint8Array.of(0x00, 0x0b),
            [0x04, 0x00, 0x0b],
            REQUEST_TIMEOUT_MS,
            "Noise control readback timed out",
            (frame) => decodeNoiseMode(frame.payload)
        );
    });
})();
