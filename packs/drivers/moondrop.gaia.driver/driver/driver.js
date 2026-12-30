// SPDX-License-Identifier: GPL-3.0-only
// v1.6.x directSpp dialect & profiles reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors); see THIRD_PARTY_NOTICES.md.
// MOONDROP GAIA v3 protocol driver for BtRemix (quickjs-v1), v1.6.1.
//
// Evidence used for the protocol core:
// - MOONDROP Link 2.28.1c (2026-12-20, firmware 1.6.0) RFCOMM session:
//   handshake FF 01 00 00 00 0A 03 00 -> FF 04 00 04 00 0A 83 00 00 04 03 01,
//   then GAIA vendor 0x001D packets in FF 04 00 <payloadLen> frames.
// - 2026-09-19 Space Travel 2 Ultra real-device report (FxxkMoondrop issue #6)
//   confirms the same GAIA service family; the shared device profile is
//   "SPACE TRAVEL 2" with SET [off, anc, ambient, wind] = [1, 2, 4, 3] and
//   GET dev values 0=off, 1=anc, 2=ambient, 3=wind.
//
// Model-specific matching, transport choice and mode maps stay in the device
// package. This driver only talks GAIA and translates protocol values to the
// state keys declared by that package.
//
// v1.0.1: after a reported mode_not_confirmed failure, widen the ANC readback
// window, subscribe AudioCuration notifications, and expose the latest raw
// ANC payload through ancDebug.* states. The mode maps are unchanged.
//
// v1.1.0: add DAC gain, LDAC, and the MusicProcessing EQ scene presets.
// Scene-preset ids are configurable (the Ultra uses the reference-derived
// Reference=1 / Pop=0 / Monitor=2 map).
//
// v1.1.1: scene presets remain usable while LDAC is on (confirmed on the
// Ultra); remove the earlier LDAC guard from eq.setPreset. Only custom
// equalizer/online DSP paths may need the LDAC-off restriction.
//
// v1.2.0: add the local custom PEQ path used by MOONDROP Link's "online
// interactive DSP" page (the local half only). Evidence from the 2026-12-20
// official session: set custom slot 3F (0x05/0x03), read the profile
// (0x05/0x05 with payload 00 04), write it (0x05/0x06). The 39-byte profile
// is 00 04 + five 7-byte bands. Only per-band gain is edited; frequency,
// Q and preamp are preserved. LDAC on disables this local DSP path, matching
// the official App dialog. Target curves, auto EQ and upload are cloud
// features and are intentionally not implemented; recommend the official App.
//
// v1.3.0: add generic capability flags (available.*) for UI gating and expose
// the connected device name for model-profile selection. Supports raw GATT
// GAIA (framing "raw", handshake false) in addition to RFCOMM/SPP.
//
// v1.4.0: optional 9ECA BleSourceSwitch channel. Reads/switches the audio
// source (GET/SET_AUDIO_SOURCE). 9ECA is opened as an extra GATT channel and
// is optional: if it is absent or fails, GAIA still becomes ready. Polled
// audio-source readback is required after a switch; no ACK-only success.
//
// v1.5.0: apply verified device-name profiles for ANC maps and gain feature
// (GA2/Space Travel 2 AC maps; Pudding V2 maps and gain feature 0x1E).
(() => {
    "use strict";

    const { transport, runtime, state, action, timers, config, log } = btremix;

    const EMPTY = new Uint8Array(0);
    const MAX_RX_BUFFER = 8192;
    const MAX_FRAME_PAYLOAD = 2048;

    const FEATURE_BASIC = 0x00;
    const FEATURE_ANC_V1 = 0x02;
    const FEATURE_MUSIC_PROCESSING = 0x05;
    const FEATURE_AUDIO_CURATION = 0x08;
    const FEATURE_BATTERY = 0x0d;
    const FEATURE_DAC_GAIN = 0x0f;
    const FEATURE_CODEC_TYPE = 0x10;
    const FEATURE_ANC_V2 = 0x20;
    const FEATURE_ANC_V3 = 0x21;

    const TYPE_COMMAND = 0;
    const TYPE_NOTIFICATION = 1;
    const TYPE_RESPONSE = 2;
    const TYPE_ERROR = 3;

    const CMD_BASIC_GET_FEATURES = 0x01;
    const CMD_BASIC_GET_FEATURES_NEXT = 0x02;
    const CMD_BASIC_GET_VERSION = 0x05;
    const CMD_BASIC_REGISTER_NOTIFICATION = 0x07;
    const CMD_BATTERY_LEVELS = 0x01;
    const CMD_ANC_GET_MODE = 0x03;
    const CMD_ANC_SET_MODE = 0x04;
    const CMD_ANC1_GET_STATE = 0x01;
    const CMD_ANC1_SET_STATE = 0x02;
    const CMD_EQ_GET_SET = 0x02;
    const CMD_EQ_SET_SET = 0x03;
    const CMD_GAIN_GET = 0x01;
    const CMD_GAIN_SET = 0x02;
    const CMD_CODEC_GET_LDAC = 0x02;
    const CMD_CODEC_SET_LDAC = 0x04;
    const CMD_DSP_GET_PROFILE = 0x05;
    const CMD_DSP_SET_PROFILE = 0x06;
    const DSP_CUSTOM_EQ_SET = 0x3f;
    const DSP_GAIN_SCALE = 60;
    const DSP_Q_SCALE = 4096;
    const DSP_BAND_COUNT = 5;
    const DSP_GET_PROFILE_PAYLOAD = new Uint8Array([0x00, 0x04]);
    const NINE_ECA_MAGIC = 0xa5;
    const NINE_ECA_VERSION = 0x01;
    const NINE_ECA_HEADER_SIZE = 6;
    const NINE_ECA_MAX_PAYLOAD = 14;
    const NINE_ECA_FRAME_COMMAND = 1;
    const NINE_ECA_FRAME_RESPONSE = 2;
    const NINE_ECA_CMD_GET_AUDIO_SOURCE = 1;
    const NINE_ECA_CMD_SET_AUDIO_SOURCE = 2;
    const NINE_ECA_SOURCE_CODES = {
        bluetooth: 0,
        usb: 1,
        wireless24: 2,
        aux: 3,
        optical: 4,
        coaxial: 5,
        hdmi: 6,
        local: 7,
        auto: 127,
        no_signal: 254,
        unknown: 255,
    };
    const NINE_ECA_SOURCE_NAMES = {
        0: "bluetooth",
        1: "usb",
        2: "wireless24",
        3: "aux",
        4: "optical",
        5: "coaxial",
        6: "hdmi",
        7: "local",
        127: "auto",
        254: "no_signal",
        255: "unknown",
    };

    const hex2 = (n) => (n & 0xff).toString(16).padStart(2, "0");
    const bytesToHex = (bytes) => {
        let out = "";
        for (let i = 0; i < bytes.length; ++i) out += hex2(bytes[i]);
        return out;
    };
    const hasOwn = (obj, key) => Object.prototype.hasOwnProperty.call(obj, key);
    const errorText = (err) => {
        if (err === null || err === undefined) return "unknown error";
        if (typeof err === "string") return err;
        if (err.message) return String(err.message);
        return String(err);
    };
    const safeLog = (level, msg) => {
        if (log && typeof log[level] === "function") log[level](msg);
    };
    const intOr = (value, fallback, min, max) => {
        if (typeof value !== "number" || !Number.isInteger(value)) return fallback;
        if (value < min || value > max) return fallback;
        return value;
    };
    const boolOr = (value, fallback) => typeof value === "boolean" ? value : fallback;
    const positiveOr = (value, fallback) => {
        if (typeof value !== "number" || !Number.isFinite(value) || value < 0) return fallback;
        return Math.floor(value);
    };

    const CHANNEL = typeof config.channel === "string" && config.channel.length > 0
        ? config.channel
        : "default";
    const VENDOR_ID = intOr(config.vendorId, 0x001d, 0, 0xffff);
    const FRAMING = config.framing === "raw" ? "raw" : "rfcomm";
    const HANDSHAKE_ENABLED = boolOr(config.handshake, FRAMING === "rfcomm");
    const HANDSHAKE_VENDOR = intOr(config.handshakeVendor, 0x000a, 0, 0xffff);
    const HANDSHAKE_TIMEOUT_MS = Math.max(50, positiveOr(config.handshakeTimeoutMs, 2000));
    const HANDSHAKE_MAX_ATTEMPTS = Math.max(1, positiveOr(config.maxHandshakeAttempts, 2));
    const COMMAND_TIMEOUT_MS = Math.max(50, positiveOr(config.commandTimeoutMs, 2500));
    const CONFIRM_DELAY_MS = positiveOr(config.confirmDelayMs, 300);
    const CONFIRM_ATTEMPTS = Math.max(1, positiveOr(config.confirmAttempts, 8));
    const LDAC_CONFIRM_DELAY_MS = positiveOr(config.ldacConfirmDelayMs, 500);
    const LDAC_CONFIRM_ATTEMPTS = Math.max(1, positiveOr(config.ldacConfirmAttempts, 10));
    const SUBSCRIBE_ANC_NOTIFICATIONS = boolOr(config.subscribeAncNotifications, true);
    const QUERY_FIRMWARE = boolOr(config.queryFirmware, true);
    const STRICT_INIT = boolOr(config.strictInit, false);
    const EXPOSE_DSP = boolOr(config.exposeDsp, true);
    const NINE_ECA_CHANNEL = typeof config.nineecaChannel === "string" &&
        config.nineecaChannel.length > 0 ? config.nineecaChannel : null;
    const NINE_ECA_ENABLED = NINE_ECA_CHANNEL !== null;
    const NINE_ECA_TIMEOUT_MS = Math.max(100, positiveOr(config.nineecaTimeoutMs, 5000));
    const ANC_PATH_KEY = typeof config.ancPath === "string"
        ? config.ancPath.toLowerCase()
        : "auto";

    const REQUIRED_FEATURES = (() => {
        const out = [];
        if (!Array.isArray(config.requiredFeatures)) return out;
        for (let i = 0; i < config.requiredFeatures.length; ++i) {
            const value = config.requiredFeatures[i];
            if (Number.isInteger(value) && value >= 0 && value <= 0x7f) out.push(value);
        }
        return out;
    })();

    // HyperEars 4b5ab1a direct SPP dialects omit the feature enumeration.
    // Restrict this path to the three observed feature sets and retain discovery by default.
    const DIRECT_SPP = FRAMING === "rfcomm" && HANDSHAKE_ENABLED &&
        ["lr", "ac", "v2"].includes(config.directSpp) ? config.directSpp : null;

    const BATTERY_IDS = (() => {
        if (DIRECT_SPP === "ac") return [];
        const out = [];
        if (Array.isArray(config.batteryIds)) {
            for (let i = 0; i < config.batteryIds.length; ++i) {
                const value = config.batteryIds[i];
                if (value === 1 || value === 2 || value === 3) out.push(value);
            }
        }
        return out.length > 0 ? out : [1, 2];
    })();
    const BATTERY_STATE_KEYS = {
        "1": "battery.left",
        "2": "battery.right",
        "3": "battery.case",
    };

    const ANC_PATHS = [
        {
            key: "ac",
            feature: FEATURE_AUDIO_CURATION,
            getCommand: CMD_ANC_GET_MODE,
            setCommand: CMD_ANC_SET_MODE,
            notificationCommand: 0x01,
            // Official AudioCuration nominal encoding is 1-based on both
            // directions. The Space Travel 2 family overrides GET to 0-based
            // via its device package (0=off, 1=anc, 2=ambient, 3=wind).
            defaultSet: { off: 1, anc: 2, ambient: 3, wind: 4 },
            defaultGet: { "1": "off", "2": "anc", "3": "ambient", "4": "wind" },
        },
        {
            key: "v3",
            feature: FEATURE_ANC_V3,
            getCommand: CMD_ANC_GET_MODE,
            setCommand: CMD_ANC_SET_MODE,
            notificationCommand: null,
            defaultSet: { off: 0, anc: 1, ambient: 2, wind: 3, adaptive: 4 },
            defaultGet: { "0": "off", "1": "anc", "2": "ambient", "3": "wind", "4": "adaptive" },
        },
        {
            key: "v2",
            feature: FEATURE_ANC_V2,
            getCommand: CMD_ANC_GET_MODE,
            setCommand: CMD_ANC_SET_MODE,
            notificationCommand: 0x01,
            defaultSet: { off: 0, anc: 1, ambient: 2, wind: 3, adaptive: 4, live: 5 },
            defaultGet: { "0": "off", "1": "anc", "2": "ambient", "3": "wind", "4": "adaptive", "5": "live" },
        },
        {
            key: "v1",
            feature: FEATURE_ANC_V1,
            getCommand: CMD_ANC1_GET_STATE,
            setCommand: CMD_ANC1_SET_STATE,
            notificationCommand: null,
            defaultSet: { off: 0, anc: 1 },
            defaultGet: { "0": "off", "1": "anc" },
        },
    ];

    // Device-name profiles from FxxkMoondrop's verified ANC/DC tables.
    // The generic children must not apply one set of ANC codes to every model.
    const MODEL_PROFILES = [
        {
            key: "GOLDEN AGES 2",
            anc: {
                ac: {
                    set: { off: 1, anc: 2, ambient: 4, wind: 3 },
                    get: { "0": "off", "1": "anc", "2": "ambient", "3": "wind" },
                },
            },
            gainFeature: 0x0f,
        },
        {
            key: "SPACE TRAVEL 2",
            anc: {
                ac: {
                    set: { off: 1, anc: 2, ambient: 4, wind: 3 },
                    get: { "0": "off", "1": "anc", "2": "ambient", "3": "wind" },
                },
            },
            gainFeature: 0x0f,
        },
        {
            key: "PUDDING",
            ancPath: "v2",
            anc: {
                v2: {
                    set: { off: 0, anc: 4, ambient: 2, wind: 3, adaptive: 1 },
                    get: { "0": "off", "1": "adaptive", "2": "ambient", "3": "wind", "4": "anc" },
                },
            },
            gainFeature: 0x1e,
        },
    ];

    const matchModelProfile = (name) => {
        const upper = typeof name === "string" ? name.toUpperCase() : "";
        if (!upper) return null;
        for (let i = 0; i < MODEL_PROFILES.length; ++i) {
            if (upper.indexOf(MODEL_PROFILES[i].key) >= 0) return MODEL_PROFILES[i];
        }
        return null;
    };

    let session = 0;
    let ready = false;
    let rxBuffer = [];
    let pending = new Map();
    let handshake = null;
    let features = new Set();
    let ancPath = null;
    let ancSetMap = null;
    let ancGetMap = null;
    let ancWriteInFlight = false;
    let ancNotificationSeq = 0;
    const DIRECT_BATTERY_RETRY_DELAYS = [500, 800, 1200, 1600];
    let directBatteryRetryTimer = null;
    let directBatteryLeftSeen = false;
    let directBatteryRightSeen = false;
    const clearDirectBatteryRetry = () => {
        if (directBatteryRetryTimer !== null) {
            timers.clearTimeout(directBatteryRetryTimer);
            directBatteryRetryTimer = null;
        }
    };
    const scheduleDirectBatteryRetry = (gen, step) => {
        clearDirectBatteryRetry();
        if (!DIRECT_SPP || step >= DIRECT_BATTERY_RETRY_DELAYS.length) return;
        if (directBatteryLeftSeen && directBatteryRightSeen) return;
        directBatteryRetryTimer = timers.setTimeout(DIRECT_BATTERY_RETRY_DELAYS[step], async () => {
            directBatteryRetryTimer = null;
            if (session !== gen || !ready || (directBatteryLeftSeen && directBatteryRightSeen)) return;
            try {
                await readBattery(gen);
            } catch (_err) {
                if (session !== gen) return;
            }
            if (session === gen && ready && !(directBatteryLeftSeen && directBatteryRightSeen)) {
                scheduleDirectBatteryRetry(gen, step + 1);
            }
        });
    };
    let gainKeyToCode = null;
    let gainCodeToKey = null;
    let eqKeyToCode = null;
    let eqCodeToKey = null;
    let gainWriteInFlight = false;
    let ldacWriteInFlight = false;
    let eqWriteInFlight = false;
    let dspProfile = null;
    let dspRaw = null;
    let dspBusy = false;
    let connectedDeviceName = "";
    let gainFeature = FEATURE_DAC_GAIN;
    let nineEcaBuffer = [];
    let nineEcaSeq = 0;
    let nineEcaPending = null;
    let nineEcaWriteInFlight = false;

    const hasState = (key) => {
        try {
            return state.get(key) !== null;
        } catch (_) {
            return false;
        }
    };
    const getState = (key) => {
        try {
            return state.get(key);
        } catch (_) {
            return null;
        }
    };
    const setState = (key, value) => {
        if (hasState(key)) state.set(key, value);
    };

    const delay = (ms) => new Promise((resolve) => {
        timers.setTimeout(ms, resolve);
    });

    const buildPdu = (feature, type, command, payload) => {
        const data = payload || EMPTY;
        const commandValue = ((feature & 0x7f) << 9) | ((type & 0x03) << 7) | (command & 0x7f);
        const pdu = new Uint8Array(4 + data.length);
        pdu[0] = (VENDOR_ID >>> 8) & 0xff;
        pdu[1] = VENDOR_ID & 0xff;
        pdu[2] = (commandValue >>> 8) & 0xff;
        pdu[3] = commandValue & 0xff;
        for (let i = 0; i < data.length; ++i) pdu[4 + i] = data[i];
        return pdu;
    };

    const wrapFrame = (pdu, version) => {
        const payloadLength = pdu.length - 4;
        const lengthExtension = payloadLength > 0xff;
        const headerLength = lengthExtension ? 5 : 4;
        const flags = lengthExtension ? 0x02 : 0x00;
        const frame = new Uint8Array(headerLength + pdu.length);
        frame[0] = 0xff;
        frame[1] = version;
        frame[2] = flags;
        if (lengthExtension) {
            frame[3] = (payloadLength >>> 8) & 0xff;
            frame[4] = payloadLength & 0xff;
        } else {
            frame[3] = payloadLength & 0xff;
        }
        frame.set(pdu, headerLength);
        return frame;
    };

    const sendPdu = (pdu, version) => {
        if (FRAMING === "rfcomm") {
            transport.send(CHANNEL, wrapFrame(pdu, version || 4));
        } else {
            transport.send(CHANNEL, pdu);
        }
    };

    const sendGaia = (feature, type, command, payload) => {
        sendPdu(buildPdu(feature, type, command, payload), 4);
    };

    const sendHandshake = () => {
        const pdu = new Uint8Array(4);
        pdu[0] = (HANDSHAKE_VENDOR >>> 8) & 0xff;
        pdu[1] = HANDSHAKE_VENDOR & 0xff;
        pdu[2] = 0x03;
        pdu[3] = 0x00;
        sendPdu(pdu, 1);
    };

    const clearPending = (reason) => {
        const entries = [];
        pending.forEach((entry) => entries.push(entry));
        pending.clear();
        for (let i = 0; i < entries.length; ++i) {
            const entry = entries[i];
            if (entry.timer !== null) timers.clearTimeout(entry.timer);
            try {
                entry.reject(new Error(reason));
            } catch (_) {
                // The request may have been abandoned by its waiter.
            }
        }
    };

    const request = (feature, command, payload) => new Promise((resolve, reject) => {
        const key = feature + ":" + command;
        if (pending.has(key)) {
            reject(new Error("busy:" + key));
            return;
        }
        const entry = { resolve, reject, timer: null };
        pending.set(key, entry);
        entry.timer = timers.setTimeout(COMMAND_TIMEOUT_MS, () => {
            const current = pending.get(key);
            if (current !== entry) return;
            pending.delete(key);
            reject(new Error("timeout:" + key));
        });
        try {
            sendGaia(feature, TYPE_COMMAND, command, payload);
        } catch (err) {
            pending.delete(key);
            if (entry.timer !== null) timers.clearTimeout(entry.timer);
            reject(err);
        }
    });

    const parseFeaturePayload = (payload) => {
        if (!payload || payload.length < 4) return null;
        if (payload.length % 2 === 1) {
            const more = payload[0] !== 0;
            const found = new Set();
            for (let i = 1; i + 1 < payload.length; i += 2) {
                found.add(payload[i] & 0x7f);
            }
            return { features: found, more };
        }
        if (payload.length % 4 === 0) {
            const found = new Set();
            for (let wordIndex = 0; wordIndex < payload.length / 4; ++wordIndex) {
                let word = 0;
                for (let byteIndex = 0; byteIndex < 4; ++byteIndex) {
                    word = word * 256 + payload[wordIndex * 4 + byteIndex];
                }
                for (let bit = 0; bit < 32; ++bit) {
                    if (Math.floor(word / Math.pow(2, bit)) % 2 === 1) {
                        found.add(wordIndex * 32 + bit);
                    }
                }
            }
            return { features: found, more: false };
        }
        return null;
    };

    const decodeText = (payload) => {
        if (!payload || payload.length === 0) return "";
        let end = payload.length;
        while (end > 0 && (payload[end - 1] === 0 || payload[end - 1] === 0x20)) --end;
        let out = "";
        for (let i = 0; i < end; ++i) {
            const byte = payload[i];
            if (byte < 0x20 && byte !== 0x09 && byte !== 0x0a && byte !== 0x0d) return "";
            out += String.fromCharCode(byte);
        }
        return out;
    };

    const applyBatteryPayload = (payload) => {
        if (!payload || payload.length < 2 || payload.length % 2 !== 0) return false;
        let applied = false;
        for (let i = 0; i + 1 < payload.length; i += 2) {
            const id = payload[i];
            const level = payload[i + 1];
            if (level > 100) continue;
            const key = BATTERY_STATE_KEYS[String(id)];
            if (!key || (!DIRECT_SPP && !hasState(key))) continue;
            if (DIRECT_SPP) {
                if (id === 3 && DIRECT_SPP !== "v2") continue;
                if ((id === 1 || id === 2) && level === 0) continue;
                if (id === 1) directBatteryLeftSeen = true;
                if (id === 2) directBatteryRightSeen = true;
            }
            state.set(key, level);
            applied = true;
        }
        if (DIRECT_SPP && directBatteryLeftSeen && directBatteryRightSeen) {
            clearDirectBatteryRetry();
        }
        return true;
    };

    const applyAncPayload = (payload) => {
        if (!ancPath) return false;
        setState("ancDebug.lastPayloadHex", payload ? bytesToHex(payload) : "");
        if (!payload || payload.length < 1) {
            setState("ancDebug.lastDecodedMode", "empty");
            return false;
        }
        const dev = payload[0] & 0xff;
        let mode = null;
        if (ancGetMap && hasOwn(ancGetMap, String(dev))) {
            mode = ancGetMap[String(dev)];
        } else if (ancPath.key === "v1" && dev !== 0) {
            mode = "anc";
        }
        setState("ancDebug.lastDecodedMode", mode || "unknown");
        if (DIRECT_SPP) {
            if (mode) state.set("ancMode", mode);
        } else setState("ancMode", mode || "unknown");
        return Boolean(mode);
    };

    const applyGainPayload = (payload) => {
        if (!payload || payload.length < 1) {
            setState("audio.gain", "unknown");
            return false;
        }
        const code = payload[0] & 0xff;
        const level = gainCodeToKey ? gainCodeToKey[String(code)] : null;
        setState("audio.gain", level || "unknown");
        return Boolean(level);
    };

    const applyLdacPayload = (payload) => {
        if (!payload || payload.length < 1) return false;
        const value = payload[0] & 0xff;
        if (value > 1) return false;
        setState("audio.upscaling", value === 1);
        return true;
    };

    const applyEqPayload = (payload) => {
        if (!payload || payload.length < 1) {
            setState("eq.preset", "unknown");
            return false;
        }
        const code = payload[0] & 0xff;
        const preset = eqCodeToKey ? eqCodeToKey[String(code)] : null;
        setState("eq.preset", preset || "unknown");
        return Boolean(preset);
    };

    const readS16BE = (bytes, offset) => {
        const value = ((bytes[offset] & 0xff) << 8) | (bytes[offset + 1] & 0xff);
        return value >= 0x8000 ? value - 0x10000 : value;
    };

    const readU16BE = (bytes, offset) =>
        ((bytes[offset] & 0xff) << 8) | (bytes[offset + 1] & 0xff);

    const writeS16BE = (bytes, offset, value) => {
        const rounded = Math.max(-32768, Math.min(32767, Math.round(value))) & 0xffff;
        bytes[offset] = (rounded >>> 8) & 0xff;
        bytes[offset + 1] = rounded & 0xff;
    };

    const writeU16BE = (bytes, offset, value) => {
        const rounded = Math.max(0, Math.min(65535, Math.round(value))) & 0xffff;
        bytes[offset] = (rounded >>> 8) & 0xff;
        bytes[offset + 1] = rounded & 0xff;
    };

    const bytesEqual = (left, right) => {
        if (!left || !right || left.length !== right.length) return false;
        for (let i = 0; i < left.length; ++i) {
            if (left[i] !== right[i]) return false;
        }
        return true;
    };

    // MOONDROP Link local PEQ profile:
    //   00 04
    //   preamp s16be / 60
    //   per band (7 bytes): previous gain s16be / 60, freq u16be, Q u16be / 4096, 00
    //   last band's own gain s16be / 60
    // The layout is the same one FxxkMoondrop reconstructed from official frames.
    const decodeDspProfile = (payload) => {
        if (!payload || payload.length < 4 || payload[0] !== 0x00 || payload[1] !== 0x04) {
            return null;
        }
        const count = (payload.length - 4) / 7;
        if (!Number.isInteger(count) || count < 1 || count > 16) return null;
        const preampDb = readS16BE(payload, 2) / DSP_GAIN_SCALE;
        if (preampDb < -24 || preampDb > 0) return null;
        const bands = [];
        for (let i = 0; i < count; ++i) {
            const offset = 2 + i * 7;
            if (payload[offset + 6] !== 0) return null;
            const gainOffset = i < count - 1 ? offset + 7 : 2 + count * 7;
            const band = {
                freq: readU16BE(payload, offset + 2),
                gainDb: readS16BE(payload, gainOffset) / DSP_GAIN_SCALE,
                q: readU16BE(payload, offset + 4) / DSP_Q_SCALE,
            };
            if (band.freq < 20 || band.freq > 20000) return null;
            if (band.gainDb < -12 || band.gainDb > 3) return null;
            if (band.q < 0.1 || band.q > 12) return null;
            bands.push(band);
        }
        return { preampDb, bands };
    };

    const encodeDspProfile = (profile) => {
        if (!profile || !Array.isArray(profile.bands) || profile.bands.length < 1) {
            throw new Error("empty_dsp_profile");
        }
        const count = profile.bands.length;
        const out = new Uint8Array(4 + count * 7);
        out[0] = 0x00;
        out[1] = 0x04;
        writeS16BE(out, 2, profile.preampDb * DSP_GAIN_SCALE);
        for (let i = 0; i < count; ++i) {
            const offset = 2 + i * 7;
            const band = profile.bands[i];
            const previousGain = i === 0 ? profile.preampDb : profile.bands[i - 1].gainDb;
            writeS16BE(out, offset, previousGain * DSP_GAIN_SCALE);
            writeU16BE(out, offset + 2, band.freq);
            writeU16BE(out, offset + 4, band.q * DSP_Q_SCALE);
            out[offset + 6] = 0x00;
        }
        writeS16BE(out, 2 + count * 7, profile.bands[count - 1].gainDb * DSP_GAIN_SCALE);
        return out;
    };

    const dspSummary = (profile) => {
        const freqs = [];
        const qs = [];
        for (let i = 0; i < profile.bands.length; ++i) {
            freqs.push(String(profile.bands[i].freq));
            qs.push(profile.bands[i].q.toFixed(2));
        }
        return "预增益 " + profile.preampDb.toFixed(1) + " dB；频点 " +
            freqs.join("/") + " Hz；Q " + qs.join("/");
    };

    const applyDspProfileToStates = (profile) => {
        for (let i = 0; i < DSP_BAND_COUNT; ++i) {
            setState("dsp.band" + (i + 1), profile.bands[i].gainDb);
        }
        setState("dsp.info", dspSummary(profile));
        setState("dsp.loaded", true);
    };

    const clearDspState = () => {
        dspProfile = null;
        dspRaw = null;
        setState("dsp.loaded", false);
        for (let i = 0; i < DSP_BAND_COUNT; ++i) {
            setState("dsp.band" + (i + 1), 0);
        }
        setState("dsp.info", "");
    };

    const AVAILABILITY_KEYS = [
        "available.battery",
        "available.anc",
        "available.gain",
        "available.ldac",
        "available.eq",
        "available.dsp",
        "available.audio",
        "available.nineeca",
    ];

    const clearAvailability = () => {
        for (let i = 0; i < AVAILABILITY_KEYS.length; ++i) {
            setState(AVAILABILITY_KEYS[i], false);
        }
    };

    const updateAudioAvailability = () => {
        setState("available.audio",
            getState("available.gain") === true || getState("available.ldac") === true);
    };

    const dspLockedByLdac = () => getState("audio.upscaling") === true;

    const nineEcaSourceName = (code) => NINE_ECA_SOURCE_NAMES[String(code & 0xff)] || "unknown";

    const clearNineEcaPending = (reason) => {
        const entry = nineEcaPending;
        nineEcaPending = null;
        if (!entry) return;
        if (entry.timer !== null) timers.clearTimeout(entry.timer);
        try {
            entry.reject(new Error(reason));
        } catch (_) {
            // The request may have been abandoned by its waiter.
        }
    };

    const buildNineEcaFrame = (frameType, commandId, seq, payload) => {
        const data = payload || EMPTY;
        if (data.length > NINE_ECA_MAX_PAYLOAD) {
            throw new Error("nineeca_payload_too_large");
        }
        const frame = new Uint8Array(NINE_ECA_HEADER_SIZE + data.length);
        frame[0] = NINE_ECA_MAGIC;
        frame[1] = NINE_ECA_VERSION;
        frame[2] = frameType & 0xff;
        frame[3] = commandId & 0xff;
        frame[4] = seq & 0xff;
        frame[5] = data.length & 0xff;
        for (let i = 0; i < data.length; ++i) frame[NINE_ECA_HEADER_SIZE + i] = data[i];
        return frame;
    };

    const nineEcaRequest = (commandId, payload) => new Promise((resolve, reject) => {
        if (!NINE_ECA_ENABLED) {
            reject(new Error("nineeca_not_supported"));
            return;
        }
        if (nineEcaPending) {
            reject(new Error("nineeca_busy"));
            return;
        }
        const seq = nineEcaSeq & 0xff;
        nineEcaSeq = (nineEcaSeq + 1) & 0xff;
        let frame;
        try {
            frame = buildNineEcaFrame(NINE_ECA_FRAME_COMMAND, commandId, seq, payload);
        } catch (err) {
            reject(err);
            return;
        }
        const entry = { commandId, seq, resolve, reject, timer: null };
        nineEcaPending = entry;
        entry.timer = timers.setTimeout(NINE_ECA_TIMEOUT_MS, () => {
            if (nineEcaPending !== entry) return;
            nineEcaPending = null;
            reject(new Error("timeout:nineeca:" + commandId));
        });
        try {
            transport.send(NINE_ECA_CHANNEL, frame);
        } catch (err) {
            if (nineEcaPending === entry) nineEcaPending = null;
            if (entry.timer !== null) timers.clearTimeout(entry.timer);
            reject(err);
        }
    });

    const parseNineEcaSourcePayload = (payload) => {
        if (!payload || payload.length < 5) return null;
        return {
            status: payload[0] & 0xff,
            current: payload[1] & 0xff,
            target: payload[2] & 0xff,
            transition: payload[3] & 0xff,
            reason: payload[4] & 0xff,
        };
    };

    const handleNineEcaFrame = (frame) => {
        const frameType = frame[2] & 0xff;
        const commandId = frame[3] & 0xff;
        const seq = frame[4] & 0xff;
        const payload = frame.slice(NINE_ECA_HEADER_SIZE);
        if (frameType !== NINE_ECA_FRAME_RESPONSE) return;
        const entry = nineEcaPending;
        if (!entry || entry.commandId !== commandId || entry.seq !== seq) return;
        nineEcaPending = null;
        if (entry.timer !== null) timers.clearTimeout(entry.timer);
        try {
            entry.resolve(payload);
        } catch (_) {
            // The request may have been abandoned by its waiter.
        }
    };

    const handleNineEcaChunk = (chunk) => {
        if (!NINE_ECA_ENABLED || !chunk || typeof chunk.length !== "number") return;
        for (let i = 0; i < chunk.length; ++i) nineEcaBuffer.push(chunk[i]);
        while (nineEcaBuffer.length >= NINE_ECA_HEADER_SIZE) {
            if (nineEcaBuffer[0] !== NINE_ECA_MAGIC || nineEcaBuffer[1] !== NINE_ECA_VERSION) {
                safeLog("warn", "Discarding invalid 9ECA byte 0x" + hex2(nineEcaBuffer[0]));
                nineEcaBuffer.shift();
                continue;
            }
            const length = nineEcaBuffer[5] & 0xff;
            if (length > NINE_ECA_MAX_PAYLOAD) {
                safeLog("warn", "Discarding invalid 9ECA length " + length);
                nineEcaBuffer = [];
                break;
            }
            const total = NINE_ECA_HEADER_SIZE + length;
            if (nineEcaBuffer.length < total) break;
            const frame = new Uint8Array(nineEcaBuffer.slice(0, total));
            nineEcaBuffer.splice(0, total);
            handleNineEcaFrame(frame);
        }
    };

    const readNineEcaAudioSource = async (gen) => {
        if (!NINE_ECA_ENABLED) throw new Error("nineeca_not_supported");
        const payload = await nineEcaRequest(NINE_ECA_CMD_GET_AUDIO_SOURCE, EMPTY);
        if (session !== gen) return;
        const status = parseNineEcaSourcePayload(payload);
        if (!status) throw new Error("invalid_nineeca_source_payload");
        if (status.status !== 0) throw new Error("nineeca_source_status:" + status.status);
        setState("nineeca.audioSource", nineEcaSourceName(status.current));
        setState("available.nineeca", true);
    };

    const initNineEca = async (gen) => {
        if (!NINE_ECA_ENABLED) return;
        await readNineEcaAudioSource(gen);
    };

    const applyState = (feature, command, payload) => {
        if (feature === FEATURE_BASIC && command === CMD_BASIC_GET_VERSION) {
            const text = decodeText(payload);
            if (text.length > 0) setState("device.firmwareVersion", text);
            return;
        }
        if (feature === FEATURE_BATTERY && command === CMD_BATTERY_LEVELS) {
            applyBatteryPayload(payload);
            return;
        }
        if (feature === gainFeature && command === CMD_GAIN_GET) {
            applyGainPayload(payload);
            return;
        }
        if (feature === FEATURE_CODEC_TYPE && command === CMD_CODEC_GET_LDAC) {
            applyLdacPayload(payload);
            return;
        }
        if (feature === FEATURE_MUSIC_PROCESSING && command === CMD_EQ_GET_SET) {
            applyEqPayload(payload);
            return;
        }
        if (ancPath && feature === ancPath.feature &&
                (command === ancPath.getCommand || (DIRECT_SPP && command === ancPath.setCommand && payload && payload.length >= 1))) {
            applyAncPayload(payload);
        }
    };

    const takePending = (feature, command) => {
        const key = feature + ":" + command;
        const entry = pending.get(key);
        if (!entry) return null;
        pending.delete(key);
        if (entry.timer !== null) timers.clearTimeout(entry.timer);
        return entry;
    };

    const handlePdu = (pdu) => {
        if (!pdu || pdu.length < 4) return;
        const vendor = (pdu[0] << 8) | pdu[1];
        const commandValue = (pdu[2] << 8) | pdu[3];
        const feature = (commandValue >>> 9) & 0x7f;
        const type = (commandValue >>> 7) & 0x03;
        const command = commandValue & 0x7f;
        const payload = new Uint8Array(pdu.length - 4);
        for (let i = 0; i < payload.length; ++i) payload[i] = pdu[4 + i];

        if (handshake && !handshake.done && vendor === HANDSHAKE_VENDOR) {
            if (payload.length >= 4 && payload[0] === 0 && payload[1] >= 1 && payload[1] <= 4) {
                const current = handshake;
                current.done = true;
                if (current.timer !== null) timers.clearTimeout(current.timer);
                handshake = null;
                current.resolve({ protocolVersion: payload[1], apiVersion: payload[2], build: payload[3] });
            } else if (payload.length > 0) {
                const current = handshake;
                current.done = true;
                if (current.timer !== null) timers.clearTimeout(current.timer);
                handshake = null;
                current.reject(new Error("handshake_rejected"));
            }
            return;
        }

        if (vendor !== VENDOR_ID) return;

        if (type === TYPE_RESPONSE || type === TYPE_ERROR) {
            const entry = takePending(feature, command);
            if (entry) {
                if (type === TYPE_ERROR) {
                    const detail = payload.length > 0 ? ":" + bytesToHex(payload) : "";
                    entry.reject(new Error("device_error:" + detail));
                } else {
                    entry.resolve(payload);
                }
            }
            if (type === TYPE_RESPONSE) {
                applyState(feature, command, payload);
            } else if (!entry) {
                safeLog("warn", "GAIA error f=0x" + hex2(feature) + " cmd=0x" + hex2(command));
            }
            return;
        }

        if (type === TYPE_NOTIFICATION) {
            // Requests only match RESPONSE/ERROR frames. Some models send the
            // current mode on command 0x01 with type NOTIFICATION; when that
            // arrives, record it for the setMode early-confirmation check.
            if (feature === FEATURE_BATTERY && command === CMD_BATTERY_LEVELS) {
                applyBatteryPayload(payload);
            } else if (ancPath && ancPath.notificationCommand !== null &&
                    feature === ancPath.feature && command === ancPath.notificationCommand) {
                applyAncPayload(payload);
                ancNotificationSeq += 1;
            }
        }
    };

    const drainFrames = () => {
        while (rxBuffer.length > 0) {
            if (rxBuffer[0] !== 0xff) {
                rxBuffer.shift();
                continue;
            }
            if (rxBuffer.length < 4) return;
            const version = rxBuffer[1];
            const flags = rxBuffer[2];
            if (version < 1 || version > 4 || (flags & ~0x03) !== 0) {
                rxBuffer.shift();
                continue;
            }
            const lengthExtension = version >= 4 && (flags & 0x02) !== 0;
            const headerLength = lengthExtension ? 5 : 4;
            if (rxBuffer.length < headerLength) return;
            const payloadLength = lengthExtension
                ? ((rxBuffer[3] << 8) | rxBuffer[4])
                : rxBuffer[3];
            if (payloadLength > MAX_FRAME_PAYLOAD) {
                rxBuffer.shift();
                continue;
            }
            if (rxBuffer.length >= headerLength + 2) {
                const vendorHi = rxBuffer[headerLength];
                const vendorLo = rxBuffer[headerLength + 1];
                const expectedHi = (VENDOR_ID >>> 8) & 0xff;
                const expectedLo = VENDOR_ID & 0xff;
                const handshakeHi = (HANDSHAKE_VENDOR >>> 8) & 0xff;
                const handshakeLo = HANDSHAKE_VENDOR & 0xff;
                const validVendor =
                    (vendorHi === expectedHi && vendorLo === expectedLo) ||
                    (vendorHi === handshakeHi && vendorLo === handshakeLo);
                if (!validVendor) {
                    rxBuffer.shift();
                    continue;
                }
            } else {
                return;
            }
            const hasChecksum = (flags & 0x01) !== 0;
            const totalLength = headerLength + 4 + payloadLength + (hasChecksum ? 1 : 0);
            if (rxBuffer.length < totalLength) return;
            const pdu = new Uint8Array(payloadLength + 4);
            for (let i = 0; i < pdu.length; ++i) pdu[i] = rxBuffer[headerLength + i];
            rxBuffer.splice(0, totalLength);
            handlePdu(pdu);
        }
    };

    const handleRawChunk = (chunk) => {
        // Raw mode is intended for transports that deliver one complete GAIA
        // PDU per callback (for example BLE notifications). Framed devices
        // should keep using the RFCOMM mode.
        if (chunk[0] === 0xff) {
            for (let i = 0; i < chunk.length; ++i) rxBuffer.push(chunk[i]);
            drainFrames();
            return;
        }
        const vendorHi = (VENDOR_ID >>> 8) & 0xff;
        const vendorLo = VENDOR_ID & 0xff;
        const handshakeHi = (HANDSHAKE_VENDOR >>> 8) & 0xff;
        const handshakeLo = HANDSHAKE_VENDOR & 0xff;
        const validVendor =
            (chunk[0] === vendorHi && chunk[1] === vendorLo) ||
            (chunk[0] === handshakeHi && chunk[1] === handshakeLo);
        if (chunk.length >= 4 && validVendor) {
            handlePdu(new Uint8Array(chunk));
        }
    };

    const armHandshakeTimer = (gen) => {
        if (!handshake || handshake.done) return;
        handshake.timer = timers.setTimeout(HANDSHAKE_TIMEOUT_MS, () => {
            if (session !== gen || !handshake || handshake.done) return;
            if (handshake.attempts < HANDSHAKE_MAX_ATTEMPTS) {
                handshake.attempts += 1;
                try {
                    sendHandshake();
                } catch (err) {
                    const current = handshake;
                    handshake = null;
                    current.done = true;
                    current.reject(err);
                    return;
                }
                armHandshakeTimer(gen);
                return;
            }
            const current = handshake;
            handshake = null;
            current.done = true;
            current.reject(new Error("handshake_timeout"));
        });
    };

    const beginHandshake = (gen) => {
        if (!HANDSHAKE_ENABLED) return Promise.resolve();
        return new Promise((resolve, reject) => {
            handshake = {
                done: false,
                attempts: 1,
                timer: null,
                resolve,
                reject,
            };
            try {
                sendHandshake();
            } catch (err) {
                const current = handshake;
                handshake = null;
                current.done = true;
                reject(err);
                return;
            }
            armHandshakeTimer(gen);
        });
    };

    const fetchFeatures = async () => {
        if (DIRECT_SPP) {
            const fixed = new Set([FEATURE_BATTERY]);
            if (DIRECT_SPP === "ac") fixed.add(FEATURE_AUDIO_CURATION);
            if (DIRECT_SPP === "v2") fixed.add(FEATURE_ANC_V2);
            return fixed;
        }
        const found = new Set();
        let command = CMD_BASIC_GET_FEATURES;
        for (let page = 0; page < 128; ++page) {
            const payload = await request(FEATURE_BASIC, command, EMPTY);
            const parsed = parseFeaturePayload(payload);
            if (!parsed) throw new Error("invalid_feature_payload");
            parsed.features.forEach((value) => found.add(value));
            if (!parsed.more) return found;
            command = CMD_BASIC_GET_FEATURES_NEXT;
        }
        throw new Error("too_many_feature_pages");
    };

    const selectAncPath = (found) => {
        if (ANC_PATH_KEY === "none") return null;
        if (ANC_PATH_KEY !== "auto") {
            for (let i = 0; i < ANC_PATHS.length; ++i) {
                if (ANC_PATHS[i].key === ANC_PATH_KEY && found.has(ANC_PATHS[i].feature)) {
                    return ANC_PATHS[i];
                }
            }
            return null;
        }
        for (let i = 0; i < ANC_PATHS.length; ++i) {
            if (found.has(ANC_PATHS[i].feature)) return ANC_PATHS[i];
        }
        return null;
    };

    const sanitizeSetMap = (raw) => {
        const out = {};
        if (!raw || typeof raw !== "object" || Array.isArray(raw)) return out;
        const keys = Object.keys(raw);
        for (let i = 0; i < keys.length; ++i) {
            const key = keys[i];
            const value = raw[key];
            if (Number.isInteger(value) && value >= 0 && value <= 0xff) out[key] = value;
        }
        return out;
    };

    const invertMap = (source) => {
        const out = {};
        if (!source || typeof source !== "object") return out;
        const keys = Object.keys(source);
        for (let i = 0; i < keys.length; ++i) {
            const key = keys[i];
            const value = source[key];
            if (Number.isInteger(value)) out[String(value)] = key;
        }
        return out;
    };

    const sanitizeGetMap = (raw) => {
        const out = {};
        if (Array.isArray(raw)) {
            for (let i = 0; i < raw.length; ++i) {
                if (typeof raw[i] === "string") out[String(i)] = raw[i];
            }
            return out;
        }
        if (!raw || typeof raw !== "object") return out;
        const keys = Object.keys(raw);
        for (let i = 0; i < keys.length; ++i) {
            const key = keys[i];
            if (!/^\d+$/.test(key)) continue;
            const value = raw[key];
            if (typeof value === "string") out[String(parseInt(key, 10))] = value;
        }
        return out;
    };

    const readFirmware = async (gen) => {
        const payload = await request(FEATURE_BASIC, CMD_BASIC_GET_VERSION, EMPTY);
        if (session !== gen) return;
        const text = decodeText(payload);
        if (text.length === 0) throw new Error("invalid_firmware_payload");
        setState("device.firmwareVersion", text);
    };

    const readBattery = async (gen) => {
        if (!features.has(FEATURE_BATTERY)) throw new Error("battery_not_supported");
        const query = new Uint8Array(BATTERY_IDS.length);
        for (let i = 0; i < BATTERY_IDS.length; ++i) query[i] = BATTERY_IDS[i];
        const payload = await request(FEATURE_BATTERY, CMD_BATTERY_LEVELS, query);
        if (session !== gen) return;
        if (!applyBatteryPayload(payload)) throw new Error("invalid_battery_payload");
        setState("available.battery", true);
    };

    const readAnc = async (gen) => {
        if (!ancPath) throw new Error("anc_not_supported");
        const payload = await request(ancPath.feature, ancPath.getCommand, EMPTY);
        if (session !== gen) return;
        if (!payload || payload.length < 1) throw new Error("invalid_anc_payload");
        if (!applyAncPayload(payload)) throw new Error("invalid_anc_mode");
        setState("available.anc", true);
    };

    const readGain = async (gen) => {
        if (!features.has(gainFeature)) throw new Error("gain_not_supported");
        const payload = await request(gainFeature, CMD_GAIN_GET, EMPTY);
        if (session !== gen) return;
        if (!applyGainPayload(payload)) throw new Error("invalid_gain_payload");
        setState("available.gain", true);
        updateAudioAvailability();
    };

    const readLdac = async (gen) => {
        if (!features.has(FEATURE_CODEC_TYPE)) throw new Error("ldac_not_supported");
        const payload = await request(FEATURE_CODEC_TYPE, CMD_CODEC_GET_LDAC, EMPTY);
        if (session !== gen) return;
        if (!applyLdacPayload(payload)) throw new Error("invalid_ldac_payload");
        setState("available.ldac", true);
        updateAudioAvailability();
    };

    const readEqPreset = async (gen) => {
        if (!features.has(FEATURE_MUSIC_PROCESSING)) throw new Error("eq_not_supported");
        const payload = await request(FEATURE_MUSIC_PROCESSING, CMD_EQ_GET_SET, EMPTY);
        if (session !== gen) return;
        if (!payload || payload.length < 1) throw new Error("invalid_eq_payload");
        applyEqPayload(payload);
    };

    const confirmViaGet = async (gen, feature, command, stateKey, expected,
                                delayMs, attempts, errorPrefix) => {
        let lastError = null;
        for (let attempt = 0; attempt < attempts; ++attempt) {
            await delay(delayMs);
            if (session !== gen || !ready) throw new Error("disconnected");
            try {
                const payload = await request(feature, command, EMPTY);
                if (session !== gen || !ready) throw new Error("disconnected");
                const observed = getState(stateKey);
                if (observed === expected) return;
                lastError = new Error(errorPrefix + ":target=" + expected +
                    ":got=" + String(observed) + ":raw=" + bytesToHex(payload));
            } catch (err) {
                if (session !== gen || !ready) throw err;
                lastError = err;
            }
        }
        throw lastError || new Error(errorPrefix);
    };

    const abortedHandshake = (reason) => {
        if (!handshake) return;
        const current = handshake;
        handshake = null;
        if (!current.done) {
            current.done = true;
            if (current.timer !== null) timers.clearTimeout(current.timer);
            try {
                current.reject(new Error(reason));
            } catch (_) {
                // No waiter.
            }
        }
    };

    const startInit = async (gen, handshakePromise) => {
        try {
            await handshakePromise;
            if (session !== gen) return;

            const found = await fetchFeatures();
            if (session !== gen) return;
            features = found;
            const profile = DIRECT_SPP ? null : matchModelProfile(connectedDeviceName);
            gainFeature = profile && Number.isInteger(profile.gainFeature)
                ? profile.gainFeature
                : FEATURE_DAC_GAIN;
            setState("device.profile", profile ? profile.key : "default");

            const missing = REQUIRED_FEATURES.filter((value) => !found.has(value));
            if (missing.length > 0) {
                throw new Error("missing_features:" + missing.map((v) => "0x" + hex2(v)).join(","));
            }

            clearAvailability();
            setState("available.eq", found.has(FEATURE_MUSIC_PROCESSING));
            setState("available.dsp", found.has(FEATURE_MUSIC_PROCESSING) && EXPOSE_DSP);

            ancPath = selectAncPath(found);
            if (profile && profile.ancPath && ANC_PATH_KEY === "auto") {
                const preferred = ANC_PATHS.find((path) => path.key === profile.ancPath);
                if (preferred && found.has(preferred.feature)) ancPath = preferred;
            }
            if (ANC_PATH_KEY !== "none" && !ancPath) {
                if (STRICT_INIT) throw new Error("no_supported_anc_feature");
                safeLog("warn", "No supported ANC feature; continuing without ANC");
            }
            if (ancPath) {
                const customSet = sanitizeSetMap(config.ancSetMap);
                const customGet = sanitizeGetMap(config.ancGetMap);
                ancSetMap = Object.keys(customSet).length > 0 ? customSet : ancPath.defaultSet;
                ancGetMap = Object.keys(customGet).length > 0 ? customGet : ancPath.defaultGet;
                const profileMaps = profile && profile.anc ? profile.anc[ancPath.key] : null;
                if (profileMaps) {
                    ancSetMap = profileMaps.set;
                    ancGetMap = profileMaps.get;
                }
            } else {
                ancSetMap = null;
                ancGetMap = null;
            }

            const customGain = sanitizeSetMap(config.gainLevels);
            gainKeyToCode = Object.keys(customGain).length > 0
                ? customGain
                : { low: 2, mid: 1, high: 0 };
            gainCodeToKey = invertMap(gainKeyToCode);
            const customEq = sanitizeSetMap(config.eqPresets);
            eqKeyToCode = Object.keys(customEq).length > 0
                ? customEq
                : { reference: 1, pop: 0, monitor: 2, custom: 0x3f };
            eqCodeToKey = invertMap(eqKeyToCode);

            if (ancPath && SUBSCRIBE_ANC_NOTIFICATIONS) {
                // Official MOONDROP Link session: BASIC cmd 0x07 with the
                // AudioCuration feature id as payload. The response is
                // intentionally untracked; it must not block initialization.
                sendGaia(FEATURE_BASIC, TYPE_COMMAND, CMD_BASIC_REGISTER_NOTIFICATION,
                    new Uint8Array([ancPath.feature]));
                safeLog("debug", "Subscribed ANC feature 0x" + hex2(ancPath.feature));
            }

            if (QUERY_FIRMWARE) {
                try {
                    await readFirmware(gen);
                } catch (err) {
                    if (session !== gen) return;
                    if (STRICT_INIT) throw err;
                    safeLog("warn", "Firmware query failed: " + errorText(err));
                }
            }

            if (ancPath) {
                try {
                    await readAnc(gen);
                } catch (err) {
                    if (session !== gen) return;
                    if (STRICT_INIT) throw err;
                    safeLog("warn", "ANC query failed: " + errorText(err));
                }
            }

            if (found.has(FEATURE_BATTERY)) {
                try {
                    await readBattery(gen);
                } catch (err) {
                    if (session !== gen) return;
                    if (STRICT_INIT) throw err;
                    safeLog("warn", "Battery query failed: " + errorText(err));
                }
            } else if (STRICT_INIT && REQUIRED_FEATURES.indexOf(FEATURE_BATTERY) >= 0) {
                throw new Error("battery_not_supported");
            }

            if (found.has(gainFeature)) {
                try {
                    await readGain(gen);
                } catch (err) {
                    if (session !== gen) return;
                    if (STRICT_INIT) throw err;
                    safeLog("warn", "Gain query failed: " + errorText(err));
                }
            }

            if (found.has(FEATURE_CODEC_TYPE)) {
                try {
                    await readLdac(gen);
                } catch (err) {
                    if (session !== gen) return;
                    if (STRICT_INIT) throw err;
                    safeLog("warn", "LDAC query failed: " + errorText(err));
                }
            }

            if (found.has(FEATURE_MUSIC_PROCESSING)) {
                try {
                    await readEqPreset(gen);
                } catch (err) {
                    if (session !== gen) return;
                    if (STRICT_INIT) throw err;
                    safeLog("warn", "EQ query failed: " + errorText(err));
                }
            }

            if (NINE_ECA_ENABLED) {
                try {
                    await initNineEca(gen);
                } catch (err) {
                    if (session !== gen) return;
                    safeLog("warn", "9ECA init failed: " + errorText(err));
                    setState("available.nineeca", false);
                }
            }

            if (session !== gen) return;
            ready = true;
            runtime.markReady();
            if (DIRECT_SPP && found.has(FEATURE_BATTERY) && !(directBatteryLeftSeen && directBatteryRightSeen)) {
                scheduleDirectBatteryRetry(gen, 0);
            }
            safeLog("info", "Moondrop GAIA ready (" + found.size + " features)");
        } catch (err) {
            if (session !== gen) return;
            ready = false;
            clearAvailability();
            runtime.failInit("moondrop.gaia.init_failed", errorText(err));
        }
    };

    transport.onConnected((info) => {
        session += 1;
        const gen = session;
        connectedDeviceName = info && typeof info.deviceName === "string" ? info.deviceName : "";
        abortedHandshake("reconnected");
        clearPending("reconnected");
        clearDirectBatteryRetry();
        directBatteryLeftSeen = false;
        directBatteryRightSeen = false;
        rxBuffer = [];
        ready = false;
        features = new Set();
        ancPath = null;
        ancSetMap = null;
        ancGetMap = null;
        ancWriteInFlight = false;
        gainKeyToCode = null;
        gainCodeToKey = null;
        eqKeyToCode = null;
        eqCodeToKey = null;
        gainWriteInFlight = false;
        ldacWriteInFlight = false;
        eqWriteInFlight = false;
        dspBusy = false;
        clearDspState();
        clearAvailability();
        gainFeature = FEATURE_DAC_GAIN;
        setState("device.profile", "default");
        clearNineEcaPending("reconnected");
        nineEcaBuffer = [];
        nineEcaSeq = 0;
        nineEcaWriteInFlight = false;
        setState("nineeca.audioSource", "unknown");
        setState("device.name", connectedDeviceName);
        setState("ancMode", "unknown");
        setState("audio.gain", "unknown");
        setState("audio.upscaling", false);
        setState("eq.preset", "unknown");

        const handshakePromise = beginHandshake(gen);
        startInit(gen, handshakePromise);
    });

    transport.onBytes(CHANNEL, (chunk) => {
        if (!chunk || typeof chunk.length !== "number" || chunk.length === 0) return;
        if (FRAMING === "raw") {
            handleRawChunk(chunk);
            return;
        }
        if (rxBuffer.length + chunk.length > MAX_RX_BUFFER) {
            rxBuffer = [];
            safeLog("warn", "GAIA RX buffer overflow; discarding buffered bytes");
        }
        for (let i = 0; i < chunk.length; ++i) rxBuffer.push(chunk[i]);
        drainFrames();
    });

    if (NINE_ECA_ENABLED) {
        transport.onBytes(NINE_ECA_CHANNEL, (chunk) => {
            handleNineEcaChunk(chunk);
        });
    }

    transport.onDisconnected(() => {
        session += 1;
        abortedHandshake("disconnected");
        clearPending("disconnected");
        clearDirectBatteryRetry();
        directBatteryLeftSeen = false;
        directBatteryRightSeen = false;
        rxBuffer = [];
        ready = false;
        ancPath = null;
        ancSetMap = null;
        ancGetMap = null;
        ancWriteInFlight = false;
        gainKeyToCode = null;
        gainCodeToKey = null;
        eqKeyToCode = null;
        eqCodeToKey = null;
        gainWriteInFlight = false;
        ldacWriteInFlight = false;
        eqWriteInFlight = false;
        dspBusy = false;
        clearDspState();
        clearAvailability();
        clearNineEcaPending("disconnected");
        nineEcaBuffer = [];
        nineEcaSeq = 0;
        nineEcaWriteInFlight = false;
        setState("nineeca.audioSource", "unknown");
    });

    action.on("battery.refresh", async () => {
        if (!ready) return { ok: false, error: "not_ready" };
        const gen = session;
        try {
            await readBattery(gen);
            return { ok: true };
        } catch (err) {
            return { ok: false, error: errorText(err) };
        }
    });

    action.on("anc.refresh", async () => {
        if (!ready) return { ok: false, error: "not_ready" };
        if (ancWriteInFlight) return { ok: false, error: "busy" };
        const gen = session;
        try {
            await readAnc(gen);
            return { ok: true };
        } catch (err) {
            return { ok: false, error: errorText(err) };
        }
    });

    action.on("anc.setMode", async (params) => {
        if (!ready) return { ok: false, error: "not_ready" };
        if (!ancPath || !ancSetMap || !ancGetMap) return { ok: false, error: "anc_not_supported" };
        if (ancWriteInFlight) return { ok: false, error: "busy" };

        const values = params || {};
        const mode = typeof values.mode === "string"
            ? values.mode
            : (typeof values.value === "string" ? values.value : "");
        if (!hasOwn(ancSetMap, mode)) return { ok: false, error: "unsupported_mode:" + mode };
        const dev = ancSetMap[mode];
        if (!Number.isInteger(dev) || dev < 0 || dev > 0xff) {
            return { ok: false, error: "invalid_mode_map" };
        }

        const gen = session;
        ancWriteInFlight = true;
        const notifySeqAtStart = ancNotificationSeq;
        try {
            sendGaia(ancPath.feature, TYPE_COMMAND, ancPath.setCommand, new Uint8Array([dev]));

            let lastError = null;
            for (let attempt = 0; attempt < CONFIRM_ATTEMPTS; ++attempt) {
                await delay(CONFIRM_DELAY_MS);
                if (session !== gen || !ready) throw new Error("disconnected");
                if (ancNotificationSeq > notifySeqAtStart && getState("ancMode") === mode) {
                    return { ok: true };
                }
                try {
                    const payload = await request(ancPath.feature, ancPath.getCommand, EMPTY);
                    if (session !== gen || !ready) throw new Error("disconnected");
                    applyAncPayload(payload);
                    const observed = getState("ancMode");
                    if (observed === mode) return { ok: true };
                    lastError = new Error("mode_not_confirmed:target=" + mode +
                        ":got=" + String(observed) + ":raw=" + bytesToHex(payload));
                } catch (err) {
                    if (session !== gen || !ready) throw err;
                    lastError = err;
                }
            }
            throw lastError || new Error("mode_not_confirmed");
        } catch (err) {
            return { ok: false, error: errorText(err) };
        } finally {
            ancWriteInFlight = false;
        }
    });

    action.on("audio.setGain", async (params) => {
        if (!ready) return { ok: false, error: "not_ready" };
        if (!features.has(gainFeature)) return { ok: false, error: "gain_not_supported" };
        if (gainWriteInFlight) return { ok: false, error: "busy" };

        const values = params || {};
        const level = typeof values.level === "string"
            ? values.level
            : (typeof values.value === "string" ? values.value : "");
        if (!gainKeyToCode || !hasOwn(gainKeyToCode, level)) {
            return { ok: false, error: "unsupported_gain:" + level };
        }
        const code = gainKeyToCode[level];
        if (!Number.isInteger(code) || code < 0 || code > 0xff) {
            return { ok: false, error: "invalid_gain_map" };
        }

        const gen = session;
        gainWriteInFlight = true;
        try {
            sendGaia(gainFeature, TYPE_COMMAND, CMD_GAIN_SET, new Uint8Array([code]));
            await confirmViaGet(gen, gainFeature, CMD_GAIN_GET, "audio.gain", level,
                CONFIRM_DELAY_MS, CONFIRM_ATTEMPTS, "gain_not_confirmed");
            return { ok: true };
        } catch (err) {
            return { ok: false, error: errorText(err) };
        } finally {
            gainWriteInFlight = false;
        }
    });

    action.on("audio.setUpscaling", async (params) => {
        if (!ready) return { ok: false, error: "not_ready" };
        if (!features.has(FEATURE_CODEC_TYPE)) return { ok: false, error: "ldac_not_supported" };
        if (dspBusy) return { ok: false, error: "busy" };
        if (ldacWriteInFlight) return { ok: false, error: "busy" };

        const values = params || {};
        const enabled = typeof values.enabled === "boolean"
            ? values.enabled
            : (typeof values.value === "boolean" ? values.value : null);
        if (enabled === null) {
            return { ok: false, error: "invalid_ldac_value" };
        }

        const gen = session;
        ldacWriteInFlight = true;
        try {
            sendGaia(FEATURE_CODEC_TYPE, TYPE_COMMAND, CMD_CODEC_SET_LDAC,
                new Uint8Array([enabled ? 1 : 0]));
            await confirmViaGet(gen, FEATURE_CODEC_TYPE, CMD_CODEC_GET_LDAC,
                "audio.upscaling", enabled,
                LDAC_CONFIRM_DELAY_MS, LDAC_CONFIRM_ATTEMPTS, "ldac_not_confirmed");
            if (enabled) clearDspState();
            return { ok: true };
        } catch (err) {
            return { ok: false, error: errorText(err) };
        } finally {
            ldacWriteInFlight = false;
        }
    });

    action.on("eq.setPreset", async (params) => {
        if (!ready) return { ok: false, error: "not_ready" };
        if (!features.has(FEATURE_MUSIC_PROCESSING)) {
            return { ok: false, error: "eq_not_supported" };
        }
        if (dspBusy) return { ok: false, error: "busy" };
        if (eqWriteInFlight) return { ok: false, error: "busy" };

        const values = params || {};
        const preset = typeof values.preset === "string"
            ? values.preset
            : (typeof values.value === "string" ? values.value : "");
        if (!eqKeyToCode || !hasOwn(eqKeyToCode, preset)) {
            return { ok: false, error: "unsupported_preset:" + preset };
        }
        const code = eqKeyToCode[preset];
        if (!Number.isInteger(code) || code < 0 || code > 0xff) {
            return { ok: false, error: "invalid_eq_map" };
        }

        const gen = session;
        eqWriteInFlight = true;
        try {
            sendGaia(FEATURE_MUSIC_PROCESSING, TYPE_COMMAND, CMD_EQ_SET_SET, new Uint8Array([code]));
            await confirmViaGet(gen, FEATURE_MUSIC_PROCESSING, CMD_EQ_GET_SET, "eq.preset", preset,
                CONFIRM_DELAY_MS, CONFIRM_ATTEMPTS, "eq_not_confirmed");
            if (preset !== "custom") clearDspState();
            return { ok: true };
        } catch (err) {
            return { ok: false, error: errorText(err) };
        } finally {
            eqWriteInFlight = false;
        }
    });

    const dspGuard = () => {
        if (!ready) return "not_ready";
        if (!features.has(FEATURE_MUSIC_PROCESSING)) return "dsp_not_supported";
        if (!hasState("dsp.loaded")) return "dsp_not_supported";
        if (dspLockedByLdac()) return "ldac_on:dsp_locked";
        if (dspBusy || eqWriteInFlight || ldacWriteInFlight) return "busy";
        return null;
    };

    action.on("dsp.load", async () => {
        const guardError = dspGuard();
        if (guardError) return { ok: false, error: guardError };
        if (!eqKeyToCode || !hasOwn(eqKeyToCode, "custom")) {
            return { ok: false, error: "custom_eq_not_mapped" };
        }

        const gen = session;
        dspBusy = true;
        try {
            clearDspState();
            sendGaia(FEATURE_MUSIC_PROCESSING, TYPE_COMMAND, CMD_EQ_SET_SET,
                new Uint8Array([DSP_CUSTOM_EQ_SET]));
            await confirmViaGet(gen, FEATURE_MUSIC_PROCESSING, CMD_EQ_GET_SET, "eq.preset", "custom",
                CONFIRM_DELAY_MS, CONFIRM_ATTEMPTS, "eq_custom_not_confirmed");

            const payload = await request(FEATURE_MUSIC_PROCESSING, CMD_DSP_GET_PROFILE,
                DSP_GET_PROFILE_PAYLOAD);
            if (session !== gen || !ready) throw new Error("disconnected");
            const profile = decodeDspProfile(payload);
            if (!profile) {
                throw new Error("dsp_unsupported_layout:" + (payload ? payload.length : 0));
            }
            if (profile.bands.length !== DSP_BAND_COUNT) {
                throw new Error("dsp_expected_" + DSP_BAND_COUNT + "_bands:" + profile.bands.length);
            }
            if (!bytesEqual(encodeDspProfile(profile), payload)) {
                throw new Error("dsp_layout_not_self_consistent");
            }
            dspProfile = profile;
            dspRaw = Uint8Array.from(payload);
            applyDspProfileToStates(profile);
            setState("eq.preset", "custom");
            return { ok: true };
        } catch (err) {
            return { ok: false, error: errorText(err) };
        } finally {
            dspBusy = false;
        }
    });

    const registerDspBandAction = (index) => {
        action.on("dsp.setBand" + (index + 1), async (params) => {
            const guardError = dspGuard();
            if (guardError) return { ok: false, error: guardError };
            if (!dspProfile || getState("dsp.loaded") !== true) {
                return { ok: false, error: "dsp_not_loaded" };
            }
            const values = params || {};
            let value = values.value;
            if (value === undefined) value = values.level;
            if (typeof value !== "number" || !Number.isFinite(value)) {
                return { ok: false, error: "invalid_dsp_gain" };
            }
            if (value < -12 || value > 3) return { ok: false, error: "dsp_gain_out_of_range" };
            value = Math.round(value * 10) / 10;
            dspProfile.bands[index].gainDb = value;
            setState("dsp.band" + (index + 1), value);
            return { ok: true };
        });
    };

    for (let i = 0; i < DSP_BAND_COUNT; ++i) registerDspBandAction(i);

    action.on("dsp.zero", async () => {
        const guardError = dspGuard();
        if (guardError) return { ok: false, error: guardError };
        if (!dspProfile || getState("dsp.loaded") !== true) {
            return { ok: false, error: "dsp_not_loaded" };
        }
        for (let i = 0; i < DSP_BAND_COUNT; ++i) {
            dspProfile.bands[i].gainDb = 0;
            setState("dsp.band" + (i + 1), 0);
        }
        return { ok: true };
    });

    action.on("dsp.apply", async () => {
        const guardError = dspGuard();
        if (guardError) return { ok: false, error: guardError };
        if (!dspProfile || getState("dsp.loaded") !== true) {
            return { ok: false, error: "dsp_not_loaded" };
        }

        const snapshot = {
            preampDb: dspProfile.preampDb,
            bands: dspProfile.bands.map((band) => ({
                freq: band.freq,
                gainDb: band.gainDb,
                q: band.q,
            })),
        };
        let raw;
        try {
            raw = encodeDspProfile(snapshot);
        } catch (err) {
            return { ok: false, error: errorText(err) };
        }

        const gen = session;
        dspBusy = true;
        try {
            sendGaia(FEATURE_MUSIC_PROCESSING, TYPE_COMMAND, CMD_DSP_SET_PROFILE, raw);
            let lastError = null;
            for (let attempt = 0; attempt < 4; ++attempt) {
                await delay(attempt === 0 ? 500 : 800);
                if (session !== gen || !ready) throw new Error("disconnected");
                try {
                    const payload = await request(FEATURE_MUSIC_PROCESSING, CMD_DSP_GET_PROFILE,
                        DSP_GET_PROFILE_PAYLOAD);
                    if (session !== gen || !ready) throw new Error("disconnected");
                    if (bytesEqual(payload, raw)) {
                        const verified = decodeDspProfile(payload);
                        if (!verified) {
                            throw new Error("dsp_unsupported_layout:" + (payload ? payload.length : 0));
                        }
                        if (verified.bands.length !== DSP_BAND_COUNT) {
                            throw new Error("dsp_expected_" + DSP_BAND_COUNT + "_bands:" +
                                verified.bands.length);
                        }
                        dspProfile = verified;
                        dspRaw = Uint8Array.from(payload);
                        applyDspProfileToStates(verified);
                        return { ok: true };
                    }
                    lastError = new Error("dsp_not_confirmed:target=" + bytesToHex(raw) +
                        ":raw=" + bytesToHex(payload));
                } catch (err) {
                    if (session !== gen || !ready) throw err;
                    lastError = err;
                }
            }
            throw lastError || new Error("dsp_not_confirmed:raw=none");
        } catch (err) {
            return { ok: false, error: errorText(err) };
        } finally {
            dspBusy = false;
        }
    });

    action.on("nineeca.refresh", async () => {
        if (!ready) return { ok: false, error: "not_ready" };
        if (!NINE_ECA_ENABLED) return { ok: false, error: "nineeca_not_supported" };
        if (nineEcaWriteInFlight) return { ok: false, error: "busy" };
        try {
            await readNineEcaAudioSource(session);
            return { ok: true };
        } catch (err) {
            return { ok: false, error: errorText(err) };
        }
    });

    action.on("nineeca.setAudioSource", async (params) => {
        if (!ready) return { ok: false, error: "not_ready" };
        if (!NINE_ECA_ENABLED) return { ok: false, error: "nineeca_not_supported" };
        if (getState("available.nineeca") !== true) {
            return { ok: false, error: "nineeca_not_available" };
        }
        if (nineEcaWriteInFlight) return { ok: false, error: "busy" };

        const values = params || {};
        const sourceKey = typeof values.source === "string"
            ? values.source
            : (typeof values.value === "string" ? values.value : "");
        if (!hasOwn(NINE_ECA_SOURCE_CODES, sourceKey)) {
            return { ok: false, error: "unsupported_nineeca_source:" + sourceKey };
        }
        const code = NINE_ECA_SOURCE_CODES[sourceKey];
        const gen = session;
        nineEcaWriteInFlight = true;
        try {
            const setPayload = await nineEcaRequest(NINE_ECA_CMD_SET_AUDIO_SOURCE,
                new Uint8Array([code, 0x00, 0x05]));
            if (session !== gen) throw new Error("disconnected");
            let status = parseNineEcaSourcePayload(setPayload);
            if (!status) throw new Error("invalid_nineeca_source_payload");
            if (status.status !== 0) throw new Error("nineeca_set_source_status:" + status.status);

            let confirmed = status.current === code && status.transition === 0;
            for (let attempt = 0; !confirmed && attempt < 6; ++attempt) {
                await delay(300);
                if (session !== gen || !ready) throw new Error("disconnected");
                const payload = await nineEcaRequest(NINE_ECA_CMD_GET_AUDIO_SOURCE, EMPTY);
                status = parseNineEcaSourcePayload(payload);
                if (!status) throw new Error("invalid_nineeca_source_payload");
                if (status.status !== 0) throw new Error("nineeca_source_status:" + status.status);
                confirmed = status.current === code && status.transition === 0;
            }
            if (!confirmed) {
                throw new Error("nineeca_source_not_confirmed:target=" + code +
                    ":current=" + String(status.current) +
                    ":transition=" + String(status.transition));
            }
            setState("nineeca.audioSource", nineEcaSourceName(status.current));
            setState("available.nineeca", true);
            return { ok: true };
        } catch (err) {
            return { ok: false, error: errorText(err) };
        } finally {
            nineEcaWriteInFlight = false;
        }
    });
})();
