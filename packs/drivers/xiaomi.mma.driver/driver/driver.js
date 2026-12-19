// Xiaomi MMA / RCSP sandboxed QuickJS driver (quickjs-v1) v3.0.0.
// Aligned with MiEarphonePC v2.1.0 (verified against Xiaomi Earbuds APK 1.39.0 & real-device captures):
// - Official default link-key seed kConst6 = 11 22 33 33 22 11 with configurable fallback candidates.
// - Correct RCSP flags: APP_CONFIG = 0 (0xC0), APP_AUTH = 1 (0xC1), host response = 0x01.
// - Bidirectional framed RCSP auth (0x50/0x51) + unframed raw-stream auth (17B / 5B 'pass') with auto fallback.
// - Host handling & ACK for device-initiated 0x50, 0x51, 0xF4, 0x0E, and other need_response commands.
// - TargetInfo TLV (0x02, mask FF FF FF FF, sn=0), VID/PID profile table, and CommonConfig controls.
(() => {
    "use strict";

    const { transport, runtime, state, action, timers, crypto, config, log } = btremix;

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

    const decodeUtf8 = (bytes) => {
        let end = bytes.length;
        while (end > 0 && bytes[end - 1] === 0) end--;
        let out = "";
        let i = 0;
        while (i < end) {
            const b0 = bytes[i++];
            if (b0 < 0x80) {
                out += String.fromCharCode(b0);
            } else if ((b0 & 0xe0) === 0xc0 && i < end) {
                const b1 = bytes[i++];
                out += String.fromCharCode(((b0 & 0x1f) << 6) | (b1 & 0x3f));
            } else if ((b0 & 0xf0) === 0xe0 && i + 1 < end) {
                const b1 = bytes[i++];
                const b2 = bytes[i++];
                out += String.fromCharCode(((b0 & 0x0f) << 12) | ((b1 & 0x3f) << 6) | (b2 & 0x3f));
            } else if ((b0 & 0xf8) === 0xf0 && i + 2 < end) {
                const b1 = bytes[i++];
                const b2 = bytes[i++];
                const b3 = bytes[i++];
                const cp = (((b0 & 0x07) << 18) | ((b1 & 0x3f) << 12) | ((b2 & 0x3f) << 6) | (b3 & 0x3f)) - 0x10000;
                out += String.fromCharCode(0xd800 + (cp >> 10), 0xdc00 + (cp & 0x3ff));
            }
        }
        return out;
    };

    const constantTimeEqual = (a, b) => {
        let diff = a.length ^ b.length;
        const len = Math.min(a.length, b.length);
        for (let i = 0; i < len; ++i) {
            diff |= a[i] ^ b[i];
        }
        return diff === 0;
    };

    const startsWith = (bytes, prefix) => {
        if (bytes.length < prefix.length) return false;
        for (let i = 0; i < prefix.length; ++i) {
            if (bytes[i] !== prefix[i]) return false;
        }
        return true;
    };

    const safeLog = (level, msg) => {
        if (log && typeof log[level] === "function") {
            log[level](msg);
        }
    };

    const BLOCK_BYTES = 16;
    const SEED_BYTES = 6;

    // Official Xiaomi Earbuds APK 1.39.0 / MiEarphonePC auth_cipher.cpp kConst6.
    const DEFAULT_LINK_KEY_HEX = "112233332211";
    // Legacy TWS-Pods-PC compatibility seed kept as default fallback candidate.
    const LEGACY_FALLBACK_KEY_HEX = "06775f87918dd423005df1d8cf0c142b";

    const parseKeyCandidate = (hex) => {
        if (typeof hex !== "string") return null;
        const bytes = hexToBytes(hex);
        if (bytes.length < SEED_BYTES) return null;
        return bytes;
    };

    const PRIMARY_LINK_KEY = parseKeyCandidate(config.linkKeyHex) || hexToBytes(DEFAULT_LINK_KEY_HEX);
    const CANDIDATE_KEYS = [PRIMARY_LINK_KEY];
    const seenSeedHex = new Set([bytesToHex(PRIMARY_LINK_KEY.slice(0, SEED_BYTES))]);

    const rawFallbacks = Array.isArray(config.fallbackLinkKeysHex)
        ? config.fallbackLinkKeysHex
        : [LEGACY_FALLBACK_KEY_HEX];

    for (let i = 0; i < rawFallbacks.length; ++i) {
        const parsed = parseKeyCandidate(rawFallbacks[i]);
        if (!parsed) continue;
        const seedHex = bytesToHex(parsed.slice(0, SEED_BYTES));
        if (!seenSeedHex.has(seedHex)) {
            seenSeedHex.add(seedHex);
            CANDIDATE_KEYS.push(parsed);
        }
    }

    const posNum = (v, fallback) => (typeof v === "number" && Number.isFinite(v) && v > 0 ? v : fallback);

    const CHANNEL = typeof config.channel === "string" && config.channel.length > 0 ? config.channel : "default";
    const AUTH_MODE_CONFIG = (() => {
        const m = typeof config.authMode === "string" ? config.authMode.toLowerCase() : "auto";
        if (m === "framed" || m === "raw" || m === "raw-first" || m === "auto") return m;
        return "auto";
    })();

    const FRAMED_AUTH_TIMEOUT_MS = posNum(config.framedAuthTimeoutMs, posNum(config.authTimeoutMs, 2000));
    const COMPLETE_TIMEOUT_MS = posNum(config.completeTimeoutMs, 1500);
    const RAW_AUTH_TIMEOUT_MS = posNum(config.rawAuthTimeoutMs, 2500);
    const RAW_CHALLENGE_GRACE_MS = posNum(config.rawChallengeGraceMs, 350);
    const PROBE_TIMEOUT_MS = posNum(config.probeTimeoutMs, 1200);
    const REQUEST_TIMEOUT_MS = posNum(config.requestTimeoutMs, 2500);
    const MAX_FRAME_BYTES = 4096;

    // -----------------------------------------------------------------------
    // Cipher (function_E21: 8-round custom block cipher + 16-round key schedule)
    // Tables verified against MiEarphonePC/auth_cipher.cpp (4/4 real captures)
    // and TWS-Pods-PC ground_truth.json (36/36 legacy fallback vectors).
    // -----------------------------------------------------------------------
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
        let w16 = s[0], w17 = s[1], w3 = s[2], w4 = s[3], w5 = s[4];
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

    const mmaResponse = (challenge, linkKey = PRIMARY_LINK_KEY) => {
        const s0 = new Uint8Array(BLOCK_BYTES);
        for (let i = 0; i < BLOCK_BYTES; ++i) {
            s0[i] = linkKey[i % SEED_BYTES];
        }
        const scheduleInput = challenge.slice();
        scheduleInput[15] ^= 0x06;
        const roundKeys = keySchedule(scheduleInput);
        const backup = s0.slice();
        let s = s0;
        for (let round = 0; round < 8; ++round) {
            if (round === 2) s = keyMixCommon(s, backup);
            s = keyMixCommon(s, roundKeys[2 * round]);
            s = substitute(s);
            s = keyMixSecond(s, roundKeys[2 * round + 1]);
            s = mix(s);
        }
        return keyMixCommon(s, roundKeys[16]);
    };

    const matchCandidateKey = (challenge, actual16) => {
        if (!actual16 || actual16.length !== BLOCK_BYTES) return null;
        for (let i = 0; i < CANDIDATE_KEYS.length; ++i) {
            const key = CANDIDATE_KEYS[i];
            const expected = mmaResponse(challenge, key);
            if (constantTimeEqual(expected, actual16)) {
                return key;
            }
        }
        return null;
    };

    // -----------------------------------------------------------------------
    // RCSP Protocol Constants (from MiEarphonePC/rcsp.hpp)
    // -----------------------------------------------------------------------
    const APP_CONFIG = 0; // flags 0xC0
    const APP_AUTH = 1;   // flags 0xC1

    const CMD_GET_TARGET_INFO = 0x02;
    const CMD_REPORT_DEVICE_STATUS = 0x0e;
    const CMD_AUTH_CHECK = 0x50;
    const CMD_AUTH_SEND_CALC_RESULT = 0x51;
    const CMD_SET_DEVICE_CONFIG = 0xf2;
    const CMD_GET_DEVICE_CONFIG = 0xf3;
    const CMD_NOTIFY_DEVICE_CONFIG = 0xf4;

    const CFG_AUTO_ANSWER_PHONE = 3;
    const CFG_MULTIPOINT = 4;
    const CFG_WEAR_LISTENER = 6;
    const CFG_EQ_MODEL = 7;
    const CFG_FIND_DEVICE = 9;
    const CFG_NOISE_LEVEL_CHOOSE = 11;
    const CFG_SWITCH_SPATIAL_AUDIO = 29;
    const CFG_SPATIAL_AUDIO_CONFIG = 30;
    const CFG_VIRTUAL_SURROUND = 36;
    const CFG_AUTO_NOISE = 37;
    const CFG_EARPHONE_SN = 39;
    const CFG_LOW_LATENCY = 47;
    const CFG_SCENE_RENDERING = 54;
    const CFG_PERSONALIZED_ANC = 59;
    const CFG_ADAPTIVE_VOLUME = 72;

    const TARGET_ATTR_NAME = 0x00;
    const TARGET_ATTR_VERSION = 0x01;
    const TARGET_ATTR_QUANTITY = 0x02;
    const TARGET_ATTR_VID_PID = 0x03;
    const TARGET_ATTR_MUL_QUANTITY = 0x07;

    const STATUS_ATTR_QUANTITY = 0x00;

    const ANC_MODE_CLOSE = 0;
    const ANC_MODE_NOISE = 1;
    const ANC_MODE_TRANSPARENT = 2;

    const ANC_MODE_NAMES = {
        0: "off",
        1: "anc",
        2: "transparency",
        0xff: "unsupported",
        0xfe: "unknown",
    };
    const ANC_MODE_CODES = { off: 0, anc: 1, transparency: 2 };

    // CFG 11 manual ANC gears: 1=mild, 0=balanced, 2=deep (adaptive ANC uses CFG 37).
    const ANC_LEVEL_NAMES = { 0: "balanced", 1: "mild", 2: "deep" };
    const ANC_LEVEL_CODES = { balanced: 0, mild: 1, deep: 2 };

    // CFG 11 transparency gears: 0=standard, 1=vocal, 2=env.
    const TRANS_LEVEL_NAMES = { 0: "standard", 1: "vocal", 2: "env" };
    const TRANS_LEVEL_CODES = { standard: 0, vocal: 1, env: 2 };

    const EQ_PRESET_NAMES = {
        0: "default",
        1: "vocal",
        2: "rock",
        3: "classic",
        4: "pop",
        5: "bass",
        6: "treble",
        7: "volumeBoost",
        10: "custom",
    };
    const EQ_PRESET_CODES = {
        default: 0,
        vocal: 1,
        rock: 2,
        classic: 3,
        pop: 4,
        bass: 5,
        treble: 6,
        volumeBoost: 7,
        custom: 10,
    };

    const SCENE_MODE_NAMES = {
        1: "standard",
        2: "music",
        3: "video",
        4: "game",
        5: "audiobook",
    };
    const SCENE_MODE_CODES = {
        off: 0,
        standard: 1,
        music: 2,
        video: 3,
        game: 4,
        audiobook: 5,
    };

    // -----------------------------------------------------------------------
    // APK 1.39.0 VID/PID profile table (from MiEarphonePC/rcsp.cpp kKnownProfiles)
    // Format: "VVVV:PPPP": [codename, marketName, brand]
    // -----------------------------------------------------------------------
    const VENDOR_NAMES = {
        0x2717: "Xiaomi",
        0x5a4d: "ZMI",
        0x1915: "Nordic/Airoha",
    };

    const KNOWN_PROFILES = {
        // Xiaomi-branded models
        "2717:5019": ["J77S", "小米 FlipBuds Pro", "Xiaomi"],
        "2717:5036": ["J77S", "小米 FlipBuds Pro", "Xiaomi"],
        "2717:5025": ["K73", "Xiaomi Buds 3 Pro", "Xiaomi"],
        "2717:502d": ["K73a", "Xiaomi Buds 3 Pro", "Xiaomi"],
        "2717:5026": ["K75", "Xiaomi Buds 3", "Xiaomi"],
        "2717:502b": ["K75", "Xiaomi Buds 3", "Xiaomi"],
        "2717:505a": ["K75s", "Xiaomi Buds 3 (星球大战版)", "Xiaomi"],
        "5a4d:ea0e": ["L76", "Xiaomi Buds 4 Pro", "Xiaomi"],
        "5a4d:ea0f": ["L76", "Xiaomi Buds 4 Pro", "Xiaomi"],
        "5a4d:ea10": ["L76", "Xiaomi Buds 4 Pro", "Xiaomi"],
        "2717:5044": ["M75A", "Xiaomi Buds 4", "Xiaomi"],
        "2717:5045": ["M75A", "Xiaomi Buds 4", "Xiaomi"],
        "2717:5088": ["N79", "Xiaomi 开放式耳机", "Xiaomi"],
        "2717:5089": ["N79", "Xiaomi 开放式耳机", "Xiaomi"],
        "2717:508a": ["N79A", "Xiaomi 开放式耳机", "Xiaomi"],
        "2717:508b": ["N79A", "Xiaomi 开放式耳机", "Xiaomi"],
        "2717:508c": ["N79A", "Xiaomi 开放式耳机", "Xiaomi"],
        "2717:508d": ["N79A", "Xiaomi 开放式耳机", "Xiaomi"],
        "2717:509a": ["N79B", "Xiaomi 开放式耳机", "Xiaomi"],
        "2717:509b": ["N79B", "Xiaomi 开放式耳机", "Xiaomi"],
        "2717:509c": ["N79S", "Xiaomi 开放式耳机", "Xiaomi"],
        "2717:50ab": ["O71", "Xiaomi Buds 5 Pro", "Xiaomi"],
        "2717:50ac": ["O71", "Xiaomi Buds 5 Pro (WiFi版)", "Xiaomi"],
        "2717:50ad": ["O71", "Xiaomi Buds 5 Pro", "Xiaomi"],
        "2717:50b4": ["O71", "Xiaomi Buds 5 Pro (BT版)", "Xiaomi"],
        "2717:50b8": ["O74", "Xiaomi Buds 5", "Xiaomi"],
        "2717:50d7": ["O74", "Xiaomi Buds 5", "Xiaomi"],
        "2717:50f0": ["O70C", "Xiaomi 耳机 (O70C)", "Xiaomi"],
        "2717:50fb": ["O70C", "Xiaomi 耳机 (O70C)", "Xiaomi"],
        "2717:50b5": ["O73", "Xiaomi 耳机 (O73)", "Xiaomi"],
        "2717:50ea": ["P75", "Xiaomi 耳机 (P75)", "Xiaomi"],
        "2717:50eb": ["P75", "Xiaomi 耳机 (P75)", "Xiaomi"],
        "2717:50e3": ["P76", "Xiaomi 耳机 (P76)", "Xiaomi"],
        "2717:50e5": ["P76", "Xiaomi 耳机 (P76)", "Xiaomi"],
        "2717:50f4": ["P76Bose", "Xiaomi 耳机 (P76 Bose 联名)", "Xiaomi"],
        "2717:50e1": ["P79", "Xiaomi 耳机 (P79)", "Xiaomi"],
        "2717:50e2": ["P79", "Xiaomi 耳机 (P79)", "Xiaomi"],
        "2717:511e": ["Q74C", "Xiaomi 耳机 (Q74C)", "Xiaomi"],
        "2717:511f": ["Q74C", "Xiaomi 耳机 (Q74C)", "Xiaomi"],
        "2717:50db": ["Q74u", "Xiaomi 耳机 (Q74u)", "Xiaomi"],
        "2717:50dc": ["Q74u", "Xiaomi 耳机 (Q74u)", "Xiaomi"],
        // Redmi-branded models
        "2717:5035": ["L71", "Redmi Buds 4", "Redmi"],
        "2717:503b": ["L71", "Redmi Buds 4", "Redmi"],
        "2717:5034": ["L77", "Redmi Buds 4 Pro", "Redmi"],
        "2717:5037": ["L77", "Redmi Buds 4 Pro", "Redmi"],
        "2717:5038": ["L77", "Redmi Buds 4 Pro", "Redmi"],
        "2717:505d": ["L77s", "Redmi Buds 4 Pro (哈利波特版)", "Redmi"],
        "2717:505f": ["M79A", "Redmi Buds 4 活力版", "Redmi"],
        "2717:5060": ["M79A", "Redmi Buds 4 青春版", "Redmi"],
        "2717:5061": ["M79A", "Redmi Buds 4 活力版", "Redmi"],
        "2717:5062": ["M79A", "Redmi Buds 4 活力版", "Redmi"],
        "2717:5069": ["M79A", "Redmi Buds 4 活力版", "Redmi"],
        "2717:508e": ["M79I", "Redmi Buds 4 (M79I)", "Redmi"],
        "2717:507f": ["N74A", "Redmi Buds 5A", "Redmi"],
        "2717:5080": ["N74A", "Redmi Buds 5A", "Redmi"],
        "2717:5081": ["N75", "Redmi Buds 5", "Redmi"],
        "2717:5082": ["N75", "Redmi Buds 5", "Redmi"],
        "2717:506c": ["N76", "Redmi Buds 5 Pro", "Redmi"],
        "2717:506d": ["N76", "Redmi Buds 5 Pro", "Redmi"],
        "2717:506e": ["N76GIP", "Redmi Buds 5 Pro (IP联名版)", "Redmi"],
        "2717:506f": ["N76G", "Redmi Buds 5 Pro (电竞版)", "Redmi"],
        "2717:506a": ["N77", "Redmi 耳机 (N77)", "Redmi"],
        "2717:5075": ["N77", "Redmi 耳机 (N77)", "Redmi"],
        "2717:5087": ["N77", "Redmi 耳机 (N77)", "Redmi"],
        "2717:506b": ["N77Ip", "Redmi 耳机 (N77 IP联名版)", "Redmi"],
        "2717:5095": ["N77S", "Redmi 耳机 (N77S)", "Redmi"],
        "2717:509d": ["O76", "Redmi Buds 6 Pro", "Redmi"],
        "2717:509e": ["O76", "Redmi Buds 6 Pro", "Redmi"],
        "2717:50af": ["O76G", "Redmi Buds 6 Pro (电竞版)", "Redmi"],
        "2717:509f": ["O77", "Redmi Buds 6", "Redmi"],
        "2717:50a0": ["O77", "Redmi Buds 6", "Redmi"],
        "2717:50a7": ["O77", "Redmi Buds 6", "Redmi"],
        "2717:50b9": ["O77S", "REDMI Buds 7S", "Redmi"],
        // ZMI legacy models
        "5a4d:ea01": ["TW100", "ZMI PurPods Pro", "ZMI"],
        "5a4d:ea02": ["TW101", "ZMI PurPods Pro", "ZMI"],
        "5a4d:ac01": ["NZBT01", "ZMI PurPods", "ZMI"],
        "5a4d:ba02": ["B508", "ZMI 蓝牙耳机 B508", "ZMI"],
        "5a4d:ba03": ["B608", "ZMI 蓝牙耳机 B608", "ZMI"],
        "5a4d:ba04": ["WBS02", "ZMI 蓝牙耳机 WBS02", "ZMI"],
    };

    const findDeviceProfile = (vid, pid) => {
        if (vid === 0 && pid === 0) return null;
        const key = vid.toString(16).padStart(4, "0") + ":" + pid.toString(16).padStart(4, "0");
        const entry = KNOWN_PROFILES[key];
        if (!entry) return null;
        return { vid, pid, codename: entry[0], marketName: entry[1], brand: entry[2] };
    };

    // -----------------------------------------------------------------------
    // RCSP Frame & Codec Helpers
    // -----------------------------------------------------------------------
    const encodeCommand = (opcode, seq, payload, app = APP_CONFIG, hasResponse = true) => {
        const body = payload || new Uint8Array(0);
        const flags = 0x80 | (hasResponse ? 0x40 : 0) | (app & 0x07);
        const paramLen = 1 + body.length;
        const frame = new Uint8Array(8 + paramLen);
        frame[0] = 0xfe;
        frame[1] = 0xdc;
        frame[2] = 0xba;
        frame[3] = flags;
        frame[4] = opcode & 0xff;
        frame[5] = (paramLen >>> 8) & 0xff;
        frame[6] = paramLen & 0xff;
        frame[7] = seq & 0xff;
        frame.set(body, 8);
        frame[7 + paramLen] = 0xef;
        return frame;
    };

    const encodeResponse = (opcode, seq, business, status = 0) => {
        const body = business || new Uint8Array(0);
        const paramLen = 2 + body.length;
        const frame = new Uint8Array(8 + paramLen);
        frame[0] = 0xfe;
        frame[1] = 0xdc;
        frame[2] = 0xba;
        frame[3] = 0x01; // response + APP_AUTH(1) per MiEarphonePC build_response()
        frame[4] = opcode & 0xff;
        frame[5] = (paramLen >>> 8) & 0xff;
        frame[6] = paramLen & 0xff;
        frame[7] = status & 0xff;
        frame[8] = seq & 0xff;
        frame.set(body, 9);
        frame[7 + paramLen] = 0xef;
        return frame;
    };

    const encodeConfig = (cfgId, valueBytes) => {
        const val = valueBytes || new Uint8Array(0);
        if (cfgId === 52) {
            const vlen = val.length;
            const out = new Uint8Array(5 + vlen);
            out[0] = (vlen + 2) & 0xff;
            out[1] = (cfgId >>> 8) & 0xff;
            out[2] = cfgId & 0xff;
            out[3] = (vlen >>> 8) & 0xff;
            out[4] = vlen & 0xff;
            out.set(val, 5);
            return out;
        }
        const n = (val.length + 2) & 0xff;
        const out = new Uint8Array(1 + n);
        out[0] = n;
        out[1] = (cfgId >>> 8) & 0xff;
        out[2] = cfgId & 0xff;
        out.set(val, 3);
        return out;
    };

    const encodeConfigQuery = (ids) => {
        const out = new Uint8Array(ids.length * 2);
        for (let i = 0; i < ids.length; ++i) {
            out[i * 2] = (ids[i] >>> 8) & 0xff;
            out[i * 2 + 1] = ids[i] & 0xff;
        }
        return out;
    };

    const decodeConfigs = (buf) => {
        const out = [];
        let off = 0;
        while (off < buf.length) {
            const n = buf[off];
            if (n === 0xff && off + 5 <= buf.length) {
                const t = (buf[off + 1] << 8) | buf[off + 2];
                if (t !== 52) {
                    off++;
                    continue;
                }
                const vlen = (buf[off + 3] << 8) | buf[off + 4];
                if (off + 5 + vlen > buf.length) break;
                out.push({ type: 52, value: buf.slice(off + 5, off + 5 + vlen) });
                off += 5 + vlen;
                continue;
            }
            if (n < 2 || off + 1 + n > buf.length) break;
            const type = (buf[off + 1] << 8) | buf[off + 2];
            out.push({ type, value: buf.slice(off + 3, off + 1 + n) });
            off += 1 + n;
        }
        return out;
    };

    const parseTlvAttrs = (buf) => {
        const attrs = {};
        let off = 0;
        while (off + 1 < buf.length) {
            const n = buf[off++];
            if (n === 0 || off + n > buf.length) break;
            const attrType = buf[off];
            attrs[attrType] = buf.slice(off + 1, off + n);
            off += n;
        }
        return attrs;
    };

    const makeRawAuthPacket = (tag, body16) => {
        const out = new Uint8Array(17);
        out[0] = tag & 0xff;
        out.set(body16, 1);
        return out;
    };

    // -----------------------------------------------------------------------
    // RX Demuxer: handles both unframed raw auth (17B / 5B 'pass') and RCSP frames.
    // -----------------------------------------------------------------------
    const PASS_TOKEN = [0x02, 0x70, 0x61, 0x73, 0x73]; // 0x02 'p' 'a' 's' 's'
    const rxBuffer = [];

    const drainEvents = (allowRawAuth) => {
        const events = [];
        while (rxBuffer.length > 0) {
            const b0 = rxBuffer[0];

            // Framed RCSP packets always start with FE DC BA and are never raw auth.
            if (b0 === 0xfe) {
                if (rxBuffer.length < 3) break;
                if (rxBuffer[1] !== 0xdc || rxBuffer[2] !== 0xba) {
                    rxBuffer.shift();
                    continue;
                }
                if (rxBuffer.length < 8) break;
                const control = rxBuffer[3];
                const opcode = rxBuffer[4];
                const paramLen = (rxBuffer[5] << 8) | rxBuffer[6];
                const totalLen = 8 + paramLen;
                if (paramLen < 1 || totalLen > MAX_FRAME_BYTES) {
                    rxBuffer.shift();
                    continue;
                }
                if (rxBuffer.length < totalLen) break;
                if (rxBuffer[totalLen - 1] !== 0xef) {
                    rxBuffer.shift();
                    continue;
                }
                const raw = Uint8Array.from(rxBuffer.splice(0, totalLen));
                const isCommand = (control & 0x80) !== 0;
                const needResponse = (control & 0x40) !== 0;
                if (isCommand) {
                    events.push({
                        kind: "frame",
                        isCommand: true,
                        isResponse: false,
                        needResponse,
                        control,
                        opcode,
                        status: 0,
                        seq: raw[7],
                        payload: raw.slice(8, totalLen - 1),
                    });
                } else {
                    events.push({
                        kind: "frame",
                        isCommand: false,
                        isResponse: true,
                        needResponse: false,
                        control,
                        opcode,
                        status: raw[7],
                        seq: paramLen > 1 ? raw[8] : 0,
                        payload: paramLen > 2 ? raw.slice(9, totalLen - 1) : new Uint8Array(0),
                    });
                }
                continue;
            }

            if (allowRawAuth) {
                // 17-byte raw challenge/response: [0x00 | 0x01][16B]
                if (b0 === 0x00 || b0 === 0x01) {
                    if (rxBuffer.length < 17) break;
                    const pkt = Uint8Array.from(rxBuffer.splice(0, 17));
                    events.push({ kind: "raw", packet: pkt });
                    continue;
                }
                // 5-byte pass token: [0x02, 'p', 'a', 's', 's']
                if (b0 === 0x02) {
                    let prefixMatch = true;
                    const checkLen = Math.min(rxBuffer.length, PASS_TOKEN.length);
                    for (let i = 0; i < checkLen; ++i) {
                        if (rxBuffer[i] !== PASS_TOKEN[i]) {
                            prefixMatch = false;
                            break;
                        }
                    }
                    if (prefixMatch) {
                        if (rxBuffer.length < PASS_TOKEN.length) break;
                        const pkt = Uint8Array.from(rxBuffer.splice(0, PASS_TOKEN.length));
                        events.push({ kind: "raw", packet: pkt });
                        continue;
                    }
                }
            }

            // Resync: discard non-frame noise until the next possible start byte.
            rxBuffer.shift();
        }
        return events;
    };

    // -----------------------------------------------------------------------
    // State / Semantic Decoders
    // -----------------------------------------------------------------------
    let currentAncMode = "unknown";
    let currentAncLevel = 2;      // default deep (2)
    let currentTransLevel = 0;    // default standard (0)
    let currentAdaptive = false;
    let currentSpatialOpen = false;
    let currentSpatialPref = 1;   // 0=HQ, 1=LL
    let currentHeadTracking = false;
    let currentVirtualSurround = false;

    const applyMulBattery = (mulBytes, updates) => {
        const slots = [
            [0, "left"],
            [1, "right"],
            [2, "case"],
        ];
        for (let i = 0; i < slots.length; ++i) {
            const [offset, name] = slots[i];
            if (offset >= mulBytes.length) break;
            const raw = mulBytes[offset];
            if (raw === 0xff) continue;
            const level = raw & 0x7f;
            if (level <= 100) {
                updates["battery." + name] = level;
                updates["battery." + name + "Charging"] = (raw & 0x80) === 0x80;
            }
        }
    };

    const applyTargetInfoAttrs = (attrs) => {
        const updates = {};
        if (attrs[TARGET_ATTR_NAME] && attrs[TARGET_ATTR_NAME].length > 0) {
            const nm = decodeUtf8(attrs[TARGET_ATTR_NAME]);
            if (nm.length > 0) updates["device.name"] = nm;
        }
        if (attrs[TARGET_ATTR_VERSION] && attrs[TARGET_ATTR_VERSION].length >= 2) {
            const b0 = attrs[TARGET_ATTR_VERSION][0];
            const b1 = attrs[TARGET_ATTR_VERSION][1];
            updates["device.firmwareVersion"] =
                ((b0 >>> 4) & 0xf).toString(16).toUpperCase() + "." +
                (b0 & 0xf).toString(16).toUpperCase() + "." +
                ((b1 >>> 4) & 0xf).toString(16).toUpperCase() + "." +
                (b1 & 0xf).toString(16).toUpperCase();
        }
        if (attrs[TARGET_ATTR_VID_PID] && attrs[TARGET_ATTR_VID_PID].length >= 4) {
            const vp = attrs[TARGET_ATTR_VID_PID];
            const vid = (vp[0] << 8) | vp[1];
            const pid = (vp[2] << 8) | vp[3];
            const profile = findDeviceProfile(vid, pid);
            if (profile) {
                updates["device.brand"] = profile.brand;
                updates["device.model"] = profile.marketName;
            } else {
                updates["device.brand"] = VENDOR_NAMES[vid] || "Unknown";
            }
        }
        if (attrs[TARGET_ATTR_MUL_QUANTITY] && attrs[TARGET_ATTR_MUL_QUANTITY].length > 0) {
            applyMulBattery(attrs[TARGET_ATTR_MUL_QUANTITY], updates);
        }
        if (Object.keys(updates).length > 0) {
            state.setMany(updates);
        }
        return Object.keys(updates).length > 0;
    };

    const applyStatusAttrs = (attrs) => {
        const updates = {};
        if (attrs[STATUS_ATTR_QUANTITY] && attrs[STATUS_ATTR_QUANTITY].length >= 2) {
            applyMulBattery(attrs[STATUS_ATTR_QUANTITY], updates);
        }
        // Per MiEarphonePC bt_session.cpp:926-928: do NOT overwrite ancMode from 0x0E attr 4
        // (out-of-ear reports DSP standby 0 even while CFG 11 remains ANC/Transparency).
        if (Object.keys(updates).length > 0) {
            state.setMany(updates);
        }
    };

    const applyConfigUpdate = (type, val, updates) => {
        if (!val || val.length === 0) return;
        switch (type) {
            case CFG_NOISE_LEVEL_CHOOSE:
                if (val.length >= 2) {
                    const modeCode = val[0];
                    const levelCode = val[1];
                    const modeName = ANC_MODE_NAMES[modeCode];
                    if (modeName) {
                        currentAncMode = modeName;
                        updates.ancMode = modeName;
                        updates.noiseMode = modeName; // legacy key (silently trimmed if undeclared)
                    }
                    if (modeCode === ANC_MODE_NOISE && ANC_LEVEL_NAMES[levelCode]) {
                        currentAncLevel = levelCode;
                        updates.ancLevel = ANC_LEVEL_NAMES[levelCode];
                    } else if (modeCode === ANC_MODE_TRANSPARENT && TRANS_LEVEL_NAMES[levelCode]) {
                        currentTransLevel = levelCode;
                        updates["anc.transparencyLevel"] = TRANS_LEVEL_NAMES[levelCode];
                    }
                }
                break;
            case CFG_AUTO_NOISE:
                currentAdaptive = val[0] === 1;
                updates["anc.adaptive"] = currentAdaptive;
                break;
            case CFG_EQ_MODEL:
                if (EQ_PRESET_NAMES[val[0]]) {
                    updates["eq.preset"] = EQ_PRESET_NAMES[val[0]];
                }
                break;
            case CFG_SWITCH_SPATIAL_AUDIO:
            case CFG_SPATIAL_AUDIO_CONFIG: {
                const b = val[0];
                currentSpatialOpen = (b & 0x01) !== 0;
                currentSpatialPref = (b >>> 1) & 0x03;
                currentHeadTracking = (b & 0x08) !== 0;
                currentVirtualSurround = (b & 0x10) !== 0;
                updates["audio.spatial"] = currentSpatialOpen;
                updates["audio.headTracking"] = currentHeadTracking;
                updates["audio.virtualSurround"] = currentVirtualSurround;
                break;
            }
            case CFG_VIRTUAL_SURROUND:
                currentVirtualSurround = val[0] === 1;
                updates["audio.virtualSurround"] = currentVirtualSurround;
                break;
            case CFG_SCENE_RENDERING:
                if (val[0] === 0) {
                    updates["audio.sceneMode"] = "off";
                } else if (val.length >= 2 && SCENE_MODE_NAMES[val[1]]) {
                    updates["audio.sceneMode"] = SCENE_MODE_NAMES[val[1]];
                }
                break;
            case CFG_LOW_LATENCY:
                updates["audio.lowLatency"] = val[0] === 1;
                break;
            case CFG_MULTIPOINT:
                updates["audio.multipoint"] = val[0] === 1;
                break;
            case CFG_PERSONALIZED_ANC:
                updates["anc.personalized"] = val[0] === 1;
                break;
            case CFG_ADAPTIVE_VOLUME:
                updates["audio.adaptiveVolume"] = val[0] === 1;
                break;
            case CFG_AUTO_ANSWER_PHONE:
                updates["call.autoAnswer"] = val[0] === 1;
                break;
            case CFG_WEAR_LISTENER:
                updates["wear.autoPause"] = val[0] === 1;
                break;
            case CFG_EARPHONE_SN: {
                const sn = decodeUtf8(val);
                if (sn.length > 0) updates["device.serialNumber"] = sn;
                break;
            }
            default:
                break;
        }
    };

    const applyConfigPayload = (payload) => {
        const cfgs = decodeConfigs(payload);
        const updates = {};
        for (let i = 0; i < cfgs.length; ++i) {
            applyConfigUpdate(cfgs[i].type, cfgs[i].value, updates);
        }
        if (Object.keys(updates).length > 0) {
            state.setMany(updates);
        }
        return cfgs;
    };

    // -----------------------------------------------------------------------
    // Session State Machine
    // -----------------------------------------------------------------------
    let phase = "idle";
    let seq = 0;
    let activeLinkKey = PRIMARY_LINK_KEY;
    let activeAuthMode = "none";
    let triedFramed = false;
    let triedRaw = false;
    let initTimerId = null;
    let rawGraceTimerId = null;
    let framedChallenge = null;
    let rawChallenge = null;
    let rawProved = false;
    let pendingAuthSeq = -1;
    let targetInfoResent = false;
    let pendingInitProbe = null;
    let notifyCounter = 0;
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

    const clearRawGraceTimer = () => {
        if (rawGraceTimerId !== null) {
            timers.clearTimeout(rawGraceTimerId);
            rawGraceTimerId = null;
        }
    };

    const cleanupAll = (reason) => {
        clearInitTimer();
        clearRawGraceTimer();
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

    const sendCommand = (opcode, payload, app = APP_CONFIG, fixedSeq = null) => {
        const s = fixedSeq !== null ? (fixedSeq & 0xff) : nextSeq();
        transport.send(CHANNEL, encodeCommand(opcode, s, payload, app, true));
        return s;
    };

    const sendResponse = (opcode, reqSeq, business, status = 0) => {
        transport.send(CHANNEL, encodeResponse(opcode, reqSeq, business, status));
    };

    const CORE_CONFIG_IDS = [
        CFG_NOISE_LEVEL_CHOOSE,
        CFG_EQ_MODEL,
        CFG_LOW_LATENCY,
        CFG_MULTIPOINT,
        CFG_AUTO_NOISE,
    ];
    const EXT_CONFIG_IDS = [
        CFG_SPATIAL_AUDIO_CONFIG,
        CFG_SCENE_RENDERING,
        CFG_PERSONALIZED_ANC,
        CFG_ADAPTIVE_VOLUME,
        CFG_AUTO_ANSWER_PHONE,
        CFG_WEAR_LISTENER,
        CFG_EARPHONE_SN,
    ];

    const finishReady = () => {
        clearInitTimer();
        pendingInitProbe = null;
        phase = "ready";
        runtime.markReady();
    };

    const startExtConfigInitProbe = () => {
        phase = "init_configs_ext";
        const reqSeq = sendCommand(CMD_GET_DEVICE_CONFIG, encodeConfigQuery(EXT_CONFIG_IDS), APP_CONFIG);
        initTimerId = timers.setTimeout(PROBE_TIMEOUT_MS, () => {
            if (phase !== "init_configs_ext") return;
            finishReady();
        });
        pendingInitProbe = {
            opcode: CMD_GET_DEVICE_CONFIG,
            seq: reqSeq,
            onMatch: (frame) => {
                clearInitTimer();
                pendingInitProbe = null;
                if (frame.status === 0) applyConfigPayload(frame.payload);
                finishReady();
            },
        };
    };

    const startCoreConfigInitProbe = () => {
        phase = "init_configs_core";
        const reqSeq = sendCommand(CMD_GET_DEVICE_CONFIG, encodeConfigQuery(CORE_CONFIG_IDS), APP_CONFIG);
        initTimerId = timers.setTimeout(PROBE_TIMEOUT_MS, () => {
            if (phase !== "init_configs_core") return;
            pendingInitProbe = null;
            startExtConfigInitProbe();
        });
        pendingInitProbe = {
            opcode: CMD_GET_DEVICE_CONFIG,
            seq: reqSeq,
            onMatch: (frame) => {
                clearInitTimer();
                pendingInitProbe = null;
                if (frame.status === 0) applyConfigPayload(frame.payload);
                startExtConfigInitProbe();
            },
        };
    };

    const startTargetInfoInitProbe = () => {
        phase = "init_target_info";
        targetInfoResent = false;
        const reqSeq = sendCommand(CMD_GET_TARGET_INFO, Uint8Array.of(0xff, 0xff, 0xff, 0xff), APP_AUTH, 0);
        initTimerId = timers.setTimeout(PROBE_TIMEOUT_MS, () => {
            if (phase !== "init_target_info") return;
            pendingInitProbe = null;
            startCoreConfigInitProbe();
        });
        pendingInitProbe = {
            opcode: CMD_GET_TARGET_INFO,
            seq: reqSeq,
            onMatch: (frame) => {
                clearInitTimer();
                pendingInitProbe = null;
                if (frame.status === 0) applyTargetInfoAttrs(parseTlvAttrs(frame.payload));
                startCoreConfigInitProbe();
            },
        };
    };

    const enterAuthenticated = (mode) => {
        clearInitTimer();
        clearRawGraceTimer();
        activeAuthMode = mode;
        state.setMany({ authenticated: true, authMode: mode });
        safeLog("info", "Xiaomi MMA authenticated via " + mode);
        startTargetInfoInitProbe();
    };

    const startFramedAuth = () => {
        triedFramed = true;
        clearInitTimer();
        clearRawGraceTimer();
        framedChallenge = crypto.randomBytes(BLOCK_BYTES);
        phase = "auth_framed_check";
        const reqPayload = new Uint8Array(1 + BLOCK_BYTES);
        reqPayload[0] = 0x01;
        reqPayload.set(framedChallenge, 1);
        pendingAuthSeq = sendCommand(CMD_AUTH_CHECK, reqPayload, APP_AUTH);
        initTimerId = timers.setTimeout(FRAMED_AUTH_TIMEOUT_MS, () => {
            if (phase !== "auth_framed_check") return;
            if (AUTH_MODE_CONFIG === "auto" && !triedRaw) {
                safeLog("info", "Framed RCSP auth timed out; falling back to raw-stream auth");
                startRawAuth();
            } else {
                failAuthentication("auth.timeout", "MMA framed authentication challenge timed out");
            }
        });
    };

    const startRawAuth = () => {
        triedRaw = true;
        clearInitTimer();
        clearRawGraceTimer();
        rawChallenge = crypto.randomBytes(BLOCK_BYTES);
        rawProved = false;
        phase = "auth_raw";
        transport.send(CHANNEL, rawChallenge);
        initTimerId = timers.setTimeout(RAW_AUTH_TIMEOUT_MS, () => {
            if (phase !== "auth_raw") return;
            if (rawProved) {
                enterAuthenticated("raw");
            } else if (AUTH_MODE_CONFIG === "raw-first" && !triedFramed) {
                safeLog("info", "Raw-stream auth timed out; falling back to framed RCSP auth");
                startFramedAuth();
            } else {
                failAuthentication("auth.timeout", "MMA raw-stream authentication timed out");
            }
        });
    };

    const scheduleRawAuthFinish = () => {
        clearRawGraceTimer();
        rawGraceTimerId = timers.setTimeout(RAW_CHALLENGE_GRACE_MS, () => {
            if (phase === "auth_raw" && rawProved) {
                enterAuthenticated("raw");
            }
        });
    };

    const handleRawAuthPacket = (pkt) => {
        if (pkt.length === PASS_TOKEN.length && startsWith(pkt, PASS_TOKEN)) {
            safeLog("info", "Raw-stream auth received pass token");
            enterAuthenticated("raw");
            return;
        }
        if (pkt.length !== 17) return;
        const tag = pkt[0];
        const body = pkt.slice(1, 17);
        if (tag === 0x01) {
            if (!rawChallenge) return;
            const matchedKey = matchCandidateKey(rawChallenge, body);
            if (!matchedKey) {
                safeLog("warn", "Raw-stream auth echo did not match any candidate link key");
                return;
            }
            activeLinkKey = matchedKey;
            rawProved = true;
            scheduleRawAuthFinish();
        } else if (tag === 0x00) {
            const ans = mmaResponse(body, activeLinkKey);
            transport.send(CHANNEL, makeRawAuthPacket(0x01, ans));
            if (rawProved) {
                scheduleRawAuthFinish();
            }
        }
    };

    const settlePendingRequest = (opcode, reqSeq, ok, frame, errMsg) => {
        const entry = pendingRequests.get(reqSeq);
        if (!entry || entry.opcode !== opcode) return false;
        pendingRequests.delete(reqSeq);
        timers.clearTimeout(entry.timerId);
        if (ok) {
            if (entry.onReply) entry.onReply(frame);
            entry.resolve({ ok: true });
        } else {
            entry.resolve({ ok: false, error: errMsg || "Command failed" });
        }
        return true;
    };

    const settlePendingByOpcode = (opcode, ok, frame) => {
        for (const [reqSeq, entry] of pendingRequests.entries()) {
            if (entry.opcode === opcode) {
                pendingRequests.delete(reqSeq);
                timers.clearTimeout(entry.timerId);
                if (ok && entry.onReply) entry.onReply(frame);
                entry.resolve(ok ? { ok: true } : { ok: false, error: "Command failed" });
                return true;
            }
        }
        return false;
    };

    const handleDeviceCommand = (frame) => {
        if (frame.opcode === CMD_AUTH_CHECK) {
            if (frame.payload.length >= 17) {
                const ans = mmaResponse(frame.payload.slice(1, 17), activeLinkKey);
                const biz = new Uint8Array(17);
                biz[0] = 0x01;
                biz.set(ans, 1);
                sendResponse(frame.opcode, frame.seq, biz, 0);
                // Some firmwares ignore the initial 0x02 sent before reverse auth completes.
                if (phase === "init_target_info" && pendingInitProbe && !targetInfoResent) {
                    targetInfoResent = true;
                    const reqSeq = sendCommand(CMD_GET_TARGET_INFO, Uint8Array.of(0xff, 0xff, 0xff, 0xff), APP_AUTH, 0);
                    pendingInitProbe.seq = reqSeq;
                }
            } else {
                sendResponse(frame.opcode, frame.seq);
            }
            return;
        }
        if (frame.opcode === CMD_AUTH_SEND_CALC_RESULT) {
            sendResponse(frame.opcode, frame.seq, Uint8Array.of(0x01), 0);
            return;
        }
        if (frame.opcode === CMD_NOTIFY_DEVICE_CONFIG) {
            applyConfigPayload(frame.payload);
            notifyCounter++;
            sendResponse(frame.opcode, frame.seq);
            // Some configs push 0xF4 without a direct 0xF2 reply.
            for (const [reqSeq, entry] of pendingRequests.entries()) {
                if (entry.opcode === CMD_SET_DEVICE_CONFIG && entry.acceptNotify) {
                    pendingRequests.delete(reqSeq);
                    timers.clearTimeout(entry.timerId);
                    entry.resolve({ ok: true });
                    break;
                }
            }
            return;
        }
        if (frame.opcode === CMD_REPORT_DEVICE_STATUS) {
            applyStatusAttrs(parseTlvAttrs(frame.payload));
            sendResponse(frame.opcode, frame.seq);
            return;
        }
        if (frame.needResponse) {
            sendResponse(frame.opcode, frame.seq);
        }
    };

    const requestAndWait = (opcode, payload, options) =>
        new Promise((resolve) => {
            if (phase !== "ready") {
                resolve({ ok: false, error: "Driver is not ready" });
                return;
            }
            const opts = options || {};
            const app = opts.app !== undefined ? opts.app : APP_CONFIG;
            const fixedSeq = opts.fixedSeq !== undefined ? opts.fixedSeq : null;
            const timeoutMs = opts.timeoutMs !== undefined ? opts.timeoutMs : REQUEST_TIMEOUT_MS;
            const timeoutError = opts.timeoutError || ("Request 0x" + opcode.toString(16) + " timed out");
            const reqSeq = sendCommand(opcode, payload, app, fixedSeq);
            const timerId = timers.setTimeout(timeoutMs, () => {
                pendingRequests.delete(reqSeq);
                resolve({ ok: false, error: timeoutError });
            });
            pendingRequests.set(reqSeq, {
                opcode,
                timerId,
                acceptNotify: Boolean(opts.acceptNotify),
                resolve,
                onReply: opts.onReply || null,
            });
        });

    const queryConfigs = (ids, timeoutMs = REQUEST_TIMEOUT_MS) =>
        requestAndWait(CMD_GET_DEVICE_CONFIG, encodeConfigQuery(ids), {
            app: APP_CONFIG,
            timeoutMs,
            timeoutError: "Config query timed out",
            onReply: (frame) => {
                if (frame.status === 0) applyConfigPayload(frame.payload);
            },
        });

    const setConfig = (cfgId, valueBytes, timeoutMs = REQUEST_TIMEOUT_MS) =>
        requestAndWait(CMD_SET_DEVICE_CONFIG, encodeConfig(cfgId, valueBytes), {
            app: APP_CONFIG,
            timeoutMs,
            acceptNotify: true,
            timeoutError: "Config " + cfgId + " write timed out",
        });

    const queryTargetInfo = () =>
        requestAndWait(CMD_GET_TARGET_INFO, Uint8Array.of(0xff, 0xff, 0xff, 0xff), {
            app: APP_AUTH,
            fixedSeq: 0,
            timeoutMs: REQUEST_TIMEOUT_MS,
            timeoutError: "Target info query timed out",
            onReply: (frame) => {
                if (frame.status === 0) applyTargetInfoAttrs(parseTlvAttrs(frame.payload));
            },
        });

    const pickParam = (params, keys) => {
        if (!params || typeof params !== "object") return undefined;
        for (let i = 0; i < keys.length; ++i) {
            if (params[keys[i]] !== undefined) return params[keys[i]];
        }
        return undefined;
    };

    const setSwitchAction = (cfgId, stateKey, params) => {
        if (phase !== "ready") return { ok: false, error: "Driver is not ready" };
        const raw = pickParam(params, ["enabled", "value"]);
        if (typeof raw !== "boolean") {
            return { ok: false, error: "Expected boolean parameter for " + stateKey };
        }
        return setConfig(cfgId, Uint8Array.of(raw ? 1 : 0)).then((res) => {
            if (res.ok) state.set(stateKey, raw);
            return res;
        });
    };

    // -----------------------------------------------------------------------
    // Driver Exports (for overlay scripts)
    // -----------------------------------------------------------------------
    btremix.driver.export({
        mmaResponse,
        hexToBytes,
        bytesToHex,
        encodeCommand,
        encodeResponse,
        encodeConfig,
        decodeConfigs,
        parseTlvAttrs,
        findDeviceProfile,
        APP_CONFIG,
        APP_AUTH,
        DEFAULT_LINK_KEY_HEX,
    });

    // -----------------------------------------------------------------------
    // Transport Hooks
    // -----------------------------------------------------------------------
    transport.onConnected(() => {
        rxBuffer.length = 0;
        cleanupAll("Reconnected");
        seq = crypto.randomBytes(1)[0];
        activeLinkKey = PRIMARY_LINK_KEY;
        activeAuthMode = "none";
        triedFramed = false;
        triedRaw = false;
        framedChallenge = null;
        rawChallenge = null;
        rawProved = false;
        pendingAuthSeq = -1;
        targetInfoResent = false;

        if (AUTH_MODE_CONFIG === "raw" || AUTH_MODE_CONFIG === "raw-first") {
            startRawAuth();
        } else {
            startFramedAuth();
        }
    });

    transport.onDisconnected((reason) => {
        phase = "disconnected";
        cleanupAll(reason || "Disconnected");
    });

    transport.onBytes(CHANNEL, (chunk) => {
        for (let i = 0; i < chunk.length; ++i) {
            rxBuffer.push(chunk[i]);
        }
        const allowRawAuth =
            phase === "auth_raw" ||
            (phase === "auth_framed_check" && AUTH_MODE_CONFIG === "auto");

        const events = drainEvents(allowRawAuth);
        for (let i = 0; i < events.length; ++i) {
            const ev = events[i];

            if (ev.kind === "raw") {
                if (phase === "auth_framed_check" && AUTH_MODE_CONFIG === "auto") {
                    safeLog("info", "Received raw-stream auth packet during framed auth; switching to raw mode");
                    clearInitTimer();
                    triedRaw = true;
                    phase = "auth_raw";
                    if (!rawChallenge) rawChallenge = crypto.randomBytes(BLOCK_BYTES);
                    initTimerId = timers.setTimeout(RAW_AUTH_TIMEOUT_MS, () => {
                        if (phase !== "auth_raw") return;
                        if (rawProved) enterAuthenticated("raw");
                        else failAuthentication("auth.timeout", "MMA raw-stream authentication timed out");
                    });
                }
                if (phase === "auth_raw") {
                    handleRawAuthPacket(ev.packet);
                }
                continue;
            }

            // ev.kind === "frame"
            if (ev.isCommand) {
                if (phase === "auth_raw" && ev.opcode !== CMD_AUTH_CHECK && ev.opcode !== CMD_AUTH_SEND_CALC_RESULT) {
                    enterAuthenticated("raw");
                }
                handleDeviceCommand(ev);
                continue;
            }

            // RCSP response
            if (phase === "auth_raw") {
                // Framed RCSP response on a raw channel implies device entered command mode.
                enterAuthenticated("raw");
            }

            if (phase === "auth_framed_check") {
                if (ev.opcode === CMD_AUTH_CHECK && ev.seq === pendingAuthSeq) {
                    clearInitTimer();
                    if (ev.status !== 0 || ev.payload.length < 17 || ev.payload[0] !== 0x01) {
                        failAuthentication(
                            "auth.mismatch",
                            "MMA authentication response does not match the expected challenge format"
                        );
                        return;
                    }
                    const matchedKey = matchCandidateKey(framedChallenge, ev.payload.slice(1, 17));
                    if (!matchedKey) {
                        failAuthentication(
                            "auth.mismatch",
                            "MMA authentication response does not match any configured link key"
                        );
                        return;
                    }
                    activeLinkKey = matchedKey;
                    phase = "auth_framed_complete";
                    pendingAuthSeq = sendCommand(CMD_AUTH_SEND_CALC_RESULT, Uint8Array.of(0x01, 0x00), APP_AUTH);
                    initTimerId = timers.setTimeout(COMPLETE_TIMEOUT_MS, () => {
                        if (phase === "auth_framed_complete") {
                            failAuthentication("auth.timeout", "MMA authentication completion timed out");
                        }
                    });
                }
                continue;
            }

            if (phase === "auth_framed_complete") {
                if (ev.opcode === CMD_AUTH_SEND_CALC_RESULT && ev.seq === pendingAuthSeq) {
                    clearInitTimer();
                    const ackOk = ev.status === 0 && (ev.payload.length === 0 || ev.payload[0] === 0x01);
                    if (!ackOk) {
                        failAuthentication("auth.complete", "MMA authentication completion was not acknowledged");
                        return;
                    }
                    enterAuthenticated("framed");
                }
                continue;
            }

            if (phase === "init_target_info" || phase === "init_configs_core" || phase === "init_configs_ext") {
                if (pendingInitProbe && ev.opcode === pendingInitProbe.opcode) {
                    pendingInitProbe.onMatch(ev);
                }
                continue;
            }

            if (phase !== "ready") continue;

            if (settlePendingRequest(ev.opcode, ev.seq, ev.status === 0, ev, "Device returned status " + ev.status)) {
                continue;
            }
            if (settlePendingByOpcode(ev.opcode, ev.status === 0, ev)) {
                continue;
            }
            if (ev.opcode === CMD_GET_TARGET_INFO && ev.status === 0) {
                applyTargetInfoAttrs(parseTlvAttrs(ev.payload));
            } else if (ev.opcode === CMD_GET_DEVICE_CONFIG && ev.status === 0) {
                applyConfigPayload(ev.payload);
            }
        }
    });

    // -----------------------------------------------------------------------
    // Actions
    // -----------------------------------------------------------------------
    action.on("battery.refresh", () => queryTargetInfo());

    action.on("device.refreshAll", async () => {
        if (phase !== "ready") return { ok: false, error: "Driver is not ready" };
        const infoRes = await queryTargetInfo();
        await queryConfigs(CORE_CONFIG_IDS);
        await queryConfigs(EXT_CONFIG_IDS);
        return infoRes;
    });

    const refreshAnc = () => queryConfigs([CFG_NOISE_LEVEL_CHOOSE, CFG_AUTO_NOISE]);
    action.on("anc.refresh", refreshAnc);
    action.on("noise.refresh", refreshAnc);

    const setAncModeHandler = (params) => {
        if (phase !== "ready") return { ok: false, error: "Driver is not ready" };
        const modeName = pickParam(params, ["mode", "value"]);
        const modeCode = ANC_MODE_CODES[modeName];
        if (modeCode === undefined) {
            return { ok: false, error: "Unknown ANC mode: " + String(modeName) };
        }
        const levelCode = modeCode === ANC_MODE_NOISE
            ? (currentAncLevel <= 2 ? currentAncLevel : 2)
            : (modeCode === ANC_MODE_TRANSPARENT ? (currentTransLevel <= 2 ? currentTransLevel : 0) : 0);
        return setConfig(CFG_NOISE_LEVEL_CHOOSE, Uint8Array.of(modeCode, levelCode)).then((res) => {
            if (res.ok) {
                currentAncMode = modeName;
                state.setMany({ ancMode: modeName, noiseMode: modeName });
            }
            return res;
        });
    };
    action.on("anc.setMode", setAncModeHandler);
    action.on("noise.setMode", setAncModeHandler);

    action.on("anc.setLevel", async (params) => {
        if (phase !== "ready") return { ok: false, error: "Driver is not ready" };
        const levelName = pickParam(params, ["value", "level"]);
        const levelCode = ANC_LEVEL_CODES[levelName];
        if (levelCode === undefined) {
            return { ok: false, error: "Unknown ANC level: " + String(levelName) };
        }
        // Per MiEarphonePC bt_session.cpp:1201-1208: switching to a manual gear clears Adaptive ANC (CFG 37).
        if (currentAdaptive) {
            const offRes = await setConfig(CFG_AUTO_NOISE, Uint8Array.of(0));
            if (offRes.ok) {
                currentAdaptive = false;
                state.set("anc.adaptive", false);
            }
        }
        const res = await setConfig(CFG_NOISE_LEVEL_CHOOSE, Uint8Array.of(ANC_MODE_NOISE, levelCode));
        if (res.ok) {
            currentAncMode = "anc";
            currentAncLevel = levelCode;
            state.setMany({ ancMode: "anc", noiseMode: "anc", ancLevel: levelName });
        }
        return res;
    });

    action.on("anc.setTransparencyLevel", (params) => {
        if (phase !== "ready") return { ok: false, error: "Driver is not ready" };
        const levelName = pickParam(params, ["value", "level"]);
        const levelCode = TRANS_LEVEL_CODES[levelName];
        if (levelCode === undefined) {
            return { ok: false, error: "Unknown transparency level: " + String(levelName) };
        }
        return setConfig(CFG_NOISE_LEVEL_CHOOSE, Uint8Array.of(ANC_MODE_TRANSPARENT, levelCode)).then((res) => {
            if (res.ok) {
                currentAncMode = "transparency";
                currentTransLevel = levelCode;
                state.setMany({
                    ancMode: "transparency",
                    noiseMode: "transparency",
                    "anc.transparencyLevel": levelName,
                });
            }
            return res;
        });
    });

    action.on("anc.setAdaptive", async (params) => {
        if (phase !== "ready") return { ok: false, error: "Driver is not ready" };
        const enabled = pickParam(params, ["enabled", "value"]);
        if (typeof enabled !== "boolean") {
            return { ok: false, error: "Expected boolean parameter for anc.adaptive" };
        }
        // Per MiEarphonePC bt_session.cpp:1364-1377: activate ANC first so adaptive ANC takes effect cleanly.
        if (enabled && currentAncMode !== "anc") {
            const baseLvl = currentAncLevel <= 2 ? currentAncLevel : 2;
            const ancRes = await setConfig(CFG_NOISE_LEVEL_CHOOSE, Uint8Array.of(ANC_MODE_NOISE, baseLvl));
            if (ancRes.ok) {
                currentAncMode = "anc";
                currentAncLevel = baseLvl;
                state.setMany({ ancMode: "anc", noiseMode: "anc", ancLevel: ANC_LEVEL_NAMES[baseLvl] });
            }
        }
        const res = await setConfig(CFG_AUTO_NOISE, Uint8Array.of(enabled ? 1 : 0));
        if (res.ok) {
            currentAdaptive = enabled;
            state.set("anc.adaptive", enabled);
        }
        return res;
    });

    action.on("anc.setPersonalized", (params) => setSwitchAction(CFG_PERSONALIZED_ANC, "anc.personalized", params));

    action.on("eq.setPreset", (params) => {
        if (phase !== "ready") return { ok: false, error: "Driver is not ready" };
        const preset = pickParam(params, ["preset", "value"]);
        const code = EQ_PRESET_CODES[preset];
        if (code === undefined) {
            return { ok: false, error: "Unknown EQ preset: " + String(preset) };
        }
        return setConfig(CFG_EQ_MODEL, Uint8Array.of(code)).then((res) => {
            if (res.ok) state.set("eq.preset", preset);
            return res;
        });
    });

    const encodeSpatialByte = (open, headTracking) => {
        let b = 0;
        if (open) b |= 0x01;
        b |= (currentSpatialPref & 0x03) << 1;
        if (open && headTracking) b |= 0x08;
        if (currentVirtualSurround) b |= 0x10;
        return b;
    };

    action.on("audio.setSpatial", async (params) => {
        if (phase !== "ready") return { ok: false, error: "Driver is not ready" };
        const enabled = pickParam(params, ["enabled", "value"]);
        if (typeof enabled !== "boolean") {
            return { ok: false, error: "Expected boolean parameter for audio.spatial" };
        }
        const nextHead = enabled ? currentHeadTracking : false;
        const res = await setConfig(CFG_SWITCH_SPATIAL_AUDIO, Uint8Array.of(encodeSpatialByte(enabled, nextHead)));
        if (res.ok) {
            currentSpatialOpen = enabled;
            currentHeadTracking = nextHead;
            state.setMany({ "audio.spatial": enabled, "audio.headTracking": nextHead });
            await queryConfigs([CFG_SPATIAL_AUDIO_CONFIG], 1500);
        }
        return res;
    });

    action.on("audio.setHeadTracking", async (params) => {
        if (phase !== "ready") return { ok: false, error: "Driver is not ready" };
        const enabled = pickParam(params, ["enabled", "value"]);
        if (typeof enabled !== "boolean") {
            return { ok: false, error: "Expected boolean parameter for audio.headTracking" };
        }
        const nextSpatial = enabled ? true : currentSpatialOpen;
        const res = await setConfig(CFG_SWITCH_SPATIAL_AUDIO, Uint8Array.of(encodeSpatialByte(nextSpatial, enabled)));
        if (res.ok) {
            currentSpatialOpen = nextSpatial;
            currentHeadTracking = enabled;
            state.setMany({ "audio.spatial": nextSpatial, "audio.headTracking": enabled });
            await queryConfigs([CFG_SPATIAL_AUDIO_CONFIG], 1500);
        }
        return res;
    });

    action.on("audio.setSceneMode", (params) => {
        if (phase !== "ready") return { ok: false, error: "Driver is not ready" };
        const mode = pickParam(params, ["value", "mode"]);
        const code = SCENE_MODE_CODES[mode];
        if (code === undefined) {
            return { ok: false, error: "Unknown scene mode: " + String(mode) };
        }
        const payload = mode === "off" ? Uint8Array.of(0x00) : Uint8Array.of(0x01, code);
        return setConfig(CFG_SCENE_RENDERING, payload).then((res) => {
            if (res.ok) state.set("audio.sceneMode", mode);
            return res;
        });
    });

    action.on("audio.setLowLatency", (params) => setSwitchAction(CFG_LOW_LATENCY, "audio.lowLatency", params));
    action.on("audio.setMultipoint", (params) => setSwitchAction(CFG_MULTIPOINT, "audio.multipoint", params));
    action.on("audio.setAdaptiveVolume", (params) => setSwitchAction(CFG_ADAPTIVE_VOLUME, "audio.adaptiveVolume", params));
    action.on("wear.setAutoPause", (params) => setSwitchAction(CFG_WEAR_LISTENER, "wear.autoPause", params));
    action.on("call.setAutoAnswer", (params) => setSwitchAction(CFG_AUTO_ANSWER_PHONE, "call.autoAnswer", params));

    action.on("device.findLeft", () => setConfig(CFG_FIND_DEVICE, Uint8Array.of(1, 1)));
    action.on("device.findRight", () => setConfig(CFG_FIND_DEVICE, Uint8Array.of(1, 2)));
    action.on("device.findBoth", () => setConfig(CFG_FIND_DEVICE, Uint8Array.of(1, 3)));
    action.on("device.findStop", () => setConfig(CFG_FIND_DEVICE, Uint8Array.of(0, 3)));
})();
