// Cleer V5 over GAIA v3 sandboxed QuickJS driver (quickjs-v1) v1.2.0.
// Strictly derived from static analysis in Cleer+协议研究 (Cleer+ 2.0.49, com.cleer.connect)
// plus standard Qualcomm GAIA RFCOMM framing (0xFF | Version | Flags | Length | PDU | [XOR]):
// - Vendor ID = 0x0A80 (2688), Feature ID = 0x30 (48), big-endian 4-byte PDU header:
//   [vendorHi, vendorLo, descHi, descLo] where desc = (feature << 9) | (type << 7) | command.
// - Types: 0 = COMMAND, 1 = NOTIFICATION, 2 = RESPONSE, 3 = ERROR.
// - Framing supports `auto` (default: probes v3 nocrc -> v1 nocrc -> v1 crc -> v4 nocrc -> raw_pdu),
//   pinned `gaia_rfcomm`, or `raw_pdu`.
// - Responses and errors are correlated strictly by (vendor, feature, command), never by
//   arrival order. Unverified SET payload layouts are write-guarded unless explicitly
//   configured in `btremix.config.codecs`.
(() => {
    "use strict";

    const { transport, runtime, state, action, timers, config, log } = btremix;

    const hex2 = (n) => (n & 0xff).toString(16).padStart(2, "0");

    const bytesToHex = (bytes) => {
        let out = "";
        for (let i = 0; i < bytes.length; ++i) {
            out += hex2(bytes[i]);
        }
        return out;
    };

    const decodeName = (bytes) => {
        let end = bytes.length;
        while (end && bytes[end - 1] === 0) end--;
        // QuickJS has no browser TextDecoder. Reject malformed UTF-8 without dropping later frames.
        let escaped = "";
        for (let i = 0; i < end; i++) escaped += "%" + hex2(bytes[i]);
        try {
            return decodeURIComponent(escaped);
        } catch (_) {
            return null;
        }
    };

    const posInt = (v, fallback) => {
        if (typeof v === "number" && Number.isFinite(v) && v > 0) {
            return Math.floor(v);
        }
        return fallback;
    };

    const safeLog = (level, msg) => {
        if (log && typeof log[level] === "function") {
            log[level](msg);
        }
    };

    const CHANNEL = typeof config.channel === "string" && config.channel.length > 0
        ? config.channel
        : "default";

    const VENDOR_ID = (typeof config.vendorId === "number" && Number.isInteger(config.vendorId) && config.vendorId >= 0 && config.vendorId <= 0xffff)
        ? config.vendorId
        : 0x0a80;

    const FEATURE_ID = (typeof config.featureId === "number" && Number.isInteger(config.featureId) && config.featureId >= 0 && config.featureId <= 0x7f)
        ? config.featureId
        : 0x30;

    const VENDOR_HI = (VENDOR_ID >>> 8) & 0xff;
    const VENDOR_LO = VENDOR_ID & 0xff;

    const PROBE_TIMEOUT_MS = posInt(config.probeTimeoutMs, 700);
    const COMMAND_TIMEOUT_MS = posInt(config.commandTimeoutMs, 1500);
    const MAX_INIT_TIMEOUTS = posInt(config.maxInitTimeouts, 2);
    const MAX_RX_BUFFER = 4096;

    // Standard Qualcomm GAIA RFCOMM framing constants
    const RFCOMM_SOF = 0xff;
    const RFCOMM_FLAG_CHECKSUM = 0x01;
    const RFCOMM_FLAG_LENGTH_EXT = 0x02;

    const xorChecksum = (bytes, endExclusive) => {
        const limit = typeof endExclusive === "number" ? Math.min(endExclusive, bytes.length) : bytes.length;
        let sum = 0;
        for (let i = 0; i < limit; ++i) {
            sum ^= bytes[i] & 0xff;
        }
        return sum & 0xff;
    };

    const normalizeProfile = (raw) => {
        if (!raw || typeof raw !== "object") return null;
        if (raw.mode === "raw_pdu") {
            return { mode: "raw_pdu", version: 0, checksum: false, lengthExtension: false };
        }
        if (raw.mode === "gaia_rfcomm") {
            const ver = (typeof raw.version === "number" && Number.isInteger(raw.version) && raw.version >= 1 && raw.version <= 4)
                ? raw.version
                : 3;
            return {
                mode: "gaia_rfcomm",
                version: ver,
                checksum: Boolean(raw.checksum),
                lengthExtension: Boolean(raw.lengthExtension),
            };
        }
        return null;
    };

    const DEFAULT_AUTO_FRAMING_PROFILES = [
        { mode: "gaia_rfcomm", version: 0x03, checksum: false, lengthExtension: false },
        { mode: "gaia_rfcomm", version: 0x01, checksum: false, lengthExtension: false },
        { mode: "gaia_rfcomm", version: 0x01, checksum: true, lengthExtension: false },
        { mode: "gaia_rfcomm", version: 0x04, checksum: false, lengthExtension: false },
        { mode: "raw_pdu", version: 0, checksum: false, lengthExtension: false },
    ];

    const FRAMING_MODE = (() => {
        const m = typeof config.framingMode === "string" ? config.framingMode.toLowerCase() : "auto";
        if (m === "gaia_rfcomm" || m === "raw_pdu" || m === "auto") return m;
        return "auto";
    })();

    const CANDIDATE_PROFILES = (() => {
        if (FRAMING_MODE === "raw_pdu") {
            return [{ mode: "raw_pdu", version: 0, checksum: false, lengthExtension: false }];
        }
        if (FRAMING_MODE === "gaia_rfcomm") {
            const ver = (typeof config.rfcommVersion === "number" && Number.isInteger(config.rfcommVersion) && config.rfcommVersion >= 1 && config.rfcommVersion <= 4)
                ? config.rfcommVersion
                : 0x03;
            return [{
                mode: "gaia_rfcomm",
                version: ver,
                checksum: Boolean(config.rfcommChecksum),
                lengthExtension: Boolean(config.rfcommLengthExtension),
            }];
        }
        if (Array.isArray(config.autoFramingProfiles) && config.autoFramingProfiles.length > 0) {
            const parsed = [];
            for (let i = 0; i < config.autoFramingProfiles.length; ++i) {
                const p = normalizeProfile(config.autoFramingProfiles[i]);
                if (p) parsed.push(p);
            }
            if (parsed.length > 0) return parsed;
        }
        return DEFAULT_AUTO_FRAMING_PROFILES.slice();
    })();

    const profileLabel = (profile) => {
        if (!profile || profile.mode === "raw_pdu") return "raw_pdu";
        return "gaia_rfcomm:v" + profile.version + ":" + (profile.checksum ? "crc" : "nocrc") + (profile.lengthExtension ? ":extlen" : "");
    };

    const wrapFrame = (pdu, profile) => {
        if (!profile || profile.mode === "raw_pdu") return pdu;
        const version = profile.version & 0xff;
        const payloadLen = Math.max(0, pdu.length - 4);
        const useLenExt = Boolean(profile.lengthExtension) || (version >= 3 && payloadLen > 0xff);
        const useCrc = Boolean(profile.checksum);
        const flags = (useCrc ? RFCOMM_FLAG_CHECKSUM : 0x00) | (useLenExt ? RFCOMM_FLAG_LENGTH_EXT : 0x00);
        const headerSize = useLenExt ? 5 : 4;
        const total = headerSize + pdu.length + (useCrc ? 1 : 0);
        const out = new Uint8Array(total);
        out[0] = RFCOMM_SOF;
        out[1] = version;
        out[2] = flags;
        if (useLenExt) {
            out[3] = (payloadLen >>> 8) & 0xff;
            out[4] = payloadLen & 0xff;
        } else {
            out[3] = payloadLen & 0xff;
        }
        out.set(pdu, headerSize);
        if (useCrc) {
            out[total - 1] = xorChecksum(out, total - 1);
        }
        return out;
    };

    const DEFAULT_INIT_PROBES = [0x14, 0x15, 0x06, 0x2e];
    const DEFAULT_REFRESH_PROBES = [0x14, 0x15, 0x02, 0x4a, 0x06, 0x2e, 0x0e, 0x44, 0x42, 0x3f];

    const normalizeCmdList = (raw, fallback) => {
        if (!Array.isArray(raw) || raw.length === 0) return fallback.slice();
        const out = [];
        for (let i = 0; i < raw.length; ++i) {
            const v = raw[i];
            if (typeof v === "number" && Number.isInteger(v) && v >= 0 && v <= 0x7f) {
                out.push(v);
            }
        }
        return out.length > 0 ? out : fallback.slice();
    };

    const INIT_PROBES = normalizeCmdList(config.initProbes, DEFAULT_INIT_PROBES);
    const REFRESH_PROBES = normalizeCmdList(config.refreshProbes, DEFAULT_REFRESH_PROBES);
    const CODECS = (config.codecs && typeof config.codecs === "object") ? config.codecs : {};

    const PKT_TYPE = Object.freeze({
        COMMAND: 0,
        NOTIFICATION: 1,
        RESPONSE: 2,
        ERROR: 3,
    });

    const V3_ERROR_NAMES = Object.freeze({
        0x00: "FEATURE_NOT_SUPPORTED",
        0x01: "COMMAND_NOT_SUPPORTED",
        0x02: "NOT_AUTHENTICATED",
        0x03: "INSUFFICIENT_RESOURCES",
        0x04: "AUTHENTICATING",
        0x05: "INVALID_PARAMETER",
        0x06: "INCORRECT_STATE",
        0x07: "IN_PROGRESS",
    });

    // Confirmed ARC_III_* command IDs from V5CommandIds (COMMANDS-ARC3.csv).
    const COMMANDS = Object.freeze({
        GET_LINE_BATTERY_VALUE: 0x01,
        GET_SN: 0x02,
        GET_BATTERY_VALUE: 0x06,
        GET_ANC_LEVEL: 0x0e,
        SET_ANC_LEVEL: 0x0f,
        GET_CUSTOM_EQ_10: 0x10,
        SET_CUSTOM_EQ_10: 0x11,
        GET_EARBUD_MODE: 0x12,
        SET_EARBUD_MODE: 0x13,
        GET_FIRMWARE: 0x14,
        GET_EARBUD_TYPE: 0x15,
        GET_CASE_ADDRESS: 0x18,
        GET_EARBUD_MAC: 0x19,
        GET_ANC_STATE: 0x2e,
        SET_ANC_STATE: 0x2f,
        GET_SMART_VOICE_CONTROL_STATE: 0x30,
        SET_SMART_VOICE_CONTROL_STATE: 0x31,
        GET_LDAC_STATE: 0x3f,
        SET_LDAC_STATE: 0x40,
        GET_BATTERY_TIME: 0x41,
        GET_DOLBY_STATE: 0x42,
        SET_DOLBY_STATE: 0x43,
        GET_PRESET_EQ: 0x44,
        SET_PRESET_EQ: 0x45,
        GET_CUSTOM_EQ: 0x46,
        SET_CUSTOM_EQ: 0x47,
        SET_MEDIA_CONTROL: 0x48,
        GET_MEDIA_CONTROL: 0x49,
        GET_DEVICE_NAME: 0x4a,
        SET_DEVICE_NAME: 0x4b,
        GET_AUTO_OFF_TIME: 0x4c,
        SET_AUTO_OFF_TIME: 0x4d,
        GET_ASSISTANT_STATE: 0x4e,
        SET_ASSISTANT_STATE: 0x4f,
        GET_LOST_REMINDER: 0x52,
        SET_LOST_REMINDER: 0x53,
        GET_CUSTOM_TOUCH: 0x59,
        SET_CUSTOM_TOUCH: 0x5a,
        GET_PROMPT_VOICE: 0x5b,
        SET_PROMPT_VOICE: 0x5c,
        GET_SMART_SPORT_EQ: 0x63,
        SET_SMART_SPORT_EQ: 0x64,
        GET_ADAP_CALL_VOLUME: 0x65,
        SET_ADAP_CALL_VOLUME: 0x66,
        GET_HEAD_MUSIC_CONTROL: 0x67,
        SET_HEAD_MUSIC_CONTROL: 0x68,
        GET_HEAD_CALL_CONTROL: 0x69,
        SET_HEAD_CALL_CONTROL: 0x6a,
        GET_SMART_CALL_NOISE: 0x6b,
        SET_SMART_CALL_NOISE: 0x6c,
        GET_FIND_PEER_STATE: 0x6e,
        SET_FIND_PEER_STATE: 0x6f,
        GET_LIMITER_MODE: 0x74,
        SET_LIMITER_MODE: 0x75,
        GET_EARBUD_TIME: 0x7f,
    });

    const CMD_NAMES = {};
    const cmdEntries = Object.keys(COMMANDS);
    for (let i = 0; i < cmdEntries.length; ++i) {
        const key = cmdEntries[i];
        CMD_NAMES[COMMANDS[key]] = "ARC_III_" + key;
    }

    // Side-effect / destructive commands blocked per ARC3.md §7.
    const BLOCKED_SIDE_EFFECT_COMMANDS = new Set([
        0x03, // ARC_III_SET_SN
        0x16, // ARC_III_SET_EARBUD_TYPE
        0x17, // ARC_III_TAKE_PHOTO
        0x5d, // ARC_III_FACTORY_RESET
        0x5f, // ARC_III_CLEAR_ACCUMULATE_STEPS
        0x78, // ARC_III_SET_UP_RING
        0x7c, // ARC_III_SET_CASE_OTA
        0x7d, // ARC_III_SET_CASE_WALLPAPER
        0x7e, // ARC_III_SET_CASE_WALLPAPER_STUDENT
    ]);

    // ARC 3 earbud product IDs from ProductId (ARC3.md §1).
    const ARC3_EARBUD_PRODUCTS = Object.freeze({
        26: "ARC_III_MUSIC",
        27: "ARC_III_MUSIC_PRO",
        28: "ARC_III_SPORT",
        29: "ARC_III_SPORT_PRO",
        30: "ARC_III_YOUNG",
        31: "ARC_III_SPORT_MAX",
        32: "ARC_III_GAME",
        33: "ARC_III_CFDA_PRO",
        34: "ARC_III_CFDA_MAX",
        35: "ARC_III_SPORT_USA",
    });

    const EMPTY_BYTES = new Uint8Array(0);

    // Only GETs are eligible for config-driven probes, even if a pack supplies a SET id.
    const readCommands = new Set(cmdEntries.filter(name => name.startsWith("GET_")).map(name => COMMANDS[name]));
    const getPayload = (cmd) => cmd === COMMANDS.GET_FIRMWARE ? new Uint8Array([1]) : EMPTY_BYTES;

    const buildDescriptor = (feature, type, cmd) =>
        (((feature & 0x7f) << 9) | ((type & 0x03) << 7) | (cmd & 0x7f)) & 0xffff;

    const parseDescriptor = (desc) => ({
        feature: (desc >>> 9) & 0x7f,
        type: (desc >>> 7) & 0x03,
        command: desc & 0x7f,
    });

    const buildPacket = (vendor, feature, type, cmd, payloadBytes) => {
        const payload = payloadBytes instanceof Uint8Array ? payloadBytes : EMPTY_BYTES;
        const desc = buildDescriptor(feature, type, cmd);
        const out = new Uint8Array(4 + payload.length);
        out[0] = (vendor >>> 8) & 0xff;
        out[1] = vendor & 0xff;
        out[2] = (desc >>> 8) & 0xff;
        out[3] = desc & 0xff;
        if (payload.length > 0) {
            out.set(payload, 4);
        }
        return out;
    };

    const parsePacket = (bytes) => {
        if (!(bytes instanceof Uint8Array) || bytes.length < 4) return null;
        const vendor = ((bytes[0] & 0xff) << 8) | (bytes[1] & 0xff);
        const desc = ((bytes[2] & 0xff) << 8) | (bytes[3] & 0xff);
        const parsed = parseDescriptor(desc);
        return {
            vendor,
            feature: parsed.feature,
            type: parsed.type,
            command: parsed.command,
            descriptor: desc,
            payload: bytes.slice(4),
        };
    };

    const cmdKey = (vendor, feature, cmd) =>
        ((vendor & 0xffff) * 16384) + ((feature & 0x7f) * 128) + (cmd & 0x7f);

    const cmdNameOf = (cmd) => CMD_NAMES[cmd] || ("CMD_0x" + hex2(cmd).toUpperCase());

    const formatSortedHexSet = (set) => {
        if (set.size === 0) return "";
        const arr = [];
        set.forEach((v) => arr.push(v));
        arr.sort((a, b) => a - b);
        const parts = [];
        for (let i = 0; i < arr.length; ++i) {
            parts.push("0x" + hex2(arr[i]));
        }
        return parts.join(",");
    };

    const decodePrintableAsciiOrHex = (payload) => {
        let end = payload.length;
        while (end > 0 && payload[end - 1] === 0x00) end--;
        if (end === 0) return payload.length > 0 ? "hex:" + bytesToHex(payload) : "";
        let ascii = true;
        let text = "";
        for (let i = 0; i < end; ++i) {
            const b = payload[i];
            if (b < 0x20 || b > 0x7e) {
                ascii = false;
                break;
            }
            text += String.fromCharCode(b);
        }
        if (ascii && text.length > 0) return text;
        return "hex:" + bytesToHex(payload);
    };

    const errorNameOf = (statusCode) => V3_ERROR_NAMES[statusCode] || "FEATURE_SPECIFIC";

    btremix.driver.export({
        VENDOR_ID,
        FEATURE_ID,
        PKT_TYPE,
        COMMANDS,
        V3_ERROR_NAMES,
        ARC3_EARBUD_PRODUCTS,
        RFCOMM_SOF,
        RFCOMM_FLAG_CHECKSUM,
        RFCOMM_FLAG_LENGTH_EXT,
        xorChecksum,
        wrapFrame,
        buildDescriptor,
        parseDescriptor,
        buildPacket,
        parsePacket,
    });

    // Session state
    let rxBuffer = [];
    let sessionGen = 0;
    let activeFraming = CANDIDATE_PROFILES[0];
    let framingLocked = FRAMING_MODE !== "auto";
    const pending = new Map();
    const supportedCmds = new Set();
    const unsupportedCmds = new Set();

    const clearAllPending = (reason) => {
        const entries = [];
        pending.forEach((entry) => entries.push(entry));
        pending.clear();
        for (let i = 0; i < entries.length; ++i) {
            const entry = entries[i];
            try {
                timers.clearTimeout(entry.timerId);
            } catch (_e) {
                // ignore
            }
            entry.reject({
                kind: "disconnected",
                command: entry.cmd,
                message: reason || "session disconnected",
            });
        }
    };

    const decodeBatteryWithCodec = (payload, codec, updates) => {
        if (!codec || typeof codec !== "object") return;
        const chargingMask = typeof codec.chargingMask === "number" ? (codec.chargingMask & 0xff) : 0;
        const valueMask = chargingMask !== 0 ? ((~chargingMask) & 0xff) : 0xff;
        const applySide = (idx, levelKey, chargingKey) => {
            if (typeof idx !== "number" || idx < 0 || idx >= payload.length) return;
            const raw = payload[idx] & 0xff;
            if (raw === 0xff) return;
            const level = raw & valueMask;
            if (level >= 0 && level <= 100) {
                updates[levelKey] = level;
            }
            if (chargingMask !== 0) {
                updates[chargingKey] = (raw & chargingMask) !== 0;
            }
        };
        applySide(codec.leftIndex, "battery.left", "battery.leftCharging");
        applySide(codec.rightIndex, "battery.right", "battery.rightCharging");
        applySide(codec.caseIndex, "battery.case", "battery.caseCharging");
    };

    const decodeFirmware = (payload, updates) => {
        if (payload.length !== 9) return;
        const version = i => payload.slice(i, i + 3).join(".");
        const number = i => (payload[i] << 16) | (payload[i + 1] << 8) | payload[i + 2];
        const left = number(0);
        const right = number(3);
        updates["device.leftFirmware"] = version(0);
        updates["device.rightFirmware"] = version(3);
        updates["device.caseFirmware"] = version(6);
        updates["device.firmwareVersion"] = version(!left || (right && right < left) ? 3 : 0);
    };

    // Each control uses the same byte mapping for reading and writing.
    const controls = [
        { codec: CODECS.ancMode, key: "ancMode", action: "anc.setMode", param: "value",
            get: COMMANDS.GET_ANC_STATE, set: COMMANDS.SET_ANC_STATE },
        { codec: CODECS.ancLevel, key: "ancLevel", action: "anc.setLevel", param: "value",
            get: COMMANDS.GET_ANC_LEVEL, set: COMMANDS.SET_ANC_LEVEL },
        { codec: CODECS.eqPreset, key: "eq.preset", action: "eq.setPreset", param: "preset",
            get: COMMANDS.GET_PRESET_EQ, set: COMMANDS.SET_PRESET_EQ },
        { codec: CODECS.ldac, key: "audio.upscaling", action: "audio.setUpscaling",
            get: COMMANDS.GET_LDAC_STATE, set: COMMANDS.SET_LDAC_STATE },
        { codec: CODECS.smartVoice, key: "device.smartVoice", action: "device.setSmartVoice",
            get: COMMANDS.GET_SMART_VOICE_CONTROL_STATE, set: COMMANDS.SET_SMART_VOICE_CONTROL_STATE },
        { codec: CODECS.limiter, key: "audio.hearingProtection", action: "audio.setHearingProtection",
            get: COMMANDS.GET_LIMITER_MODE, set: COMMANDS.SET_LIMITER_MODE },
        { codec: CODECS.lostReminder, key: "device.lostReminder", action: "device.setLostReminder",
            get: COMMANDS.GET_LOST_REMINDER, set: COMMANDS.SET_LOST_REMINDER },
        { codec: CODECS.autoOff, key: "device.autoOff", action: "device.setAutoOff", param: "value",
            get: COMMANDS.GET_AUTO_OFF_TIME, set: COMMANDS.SET_AUTO_OFF_TIME },
    ];

    const decodeControl = (codec, byte) => {
        if (codec.values) {
            const value = Object.keys(codec.values).find(key => codec.values[key] === byte);
            return value ?? (codec.aliases && codec.aliases[byte]) ?? codec.fallback;
        }
        if (codec.levels) {
            const index = codec.levels.indexOf(byte);
            return index >= 0 ? index : undefined;
        }
        if (codec.on !== undefined) return byte === codec.on;
    };

    const encodeControl = (codec, value) => {
        if (codec.values && typeof value === "string") return codec.values[value];
        if (codec.levels && Number.isInteger(value)) return codec.levels[value];
        if (typeof value === "boolean") return value ? codec.on : codec.off;
    };

    // 0x43 replaces the whole register. Never derive bit 2 from host Android APIs.
    const SPATIAL = 0x01, TRACK = 0x02, ENHANCED = 0x04, MUSIC = 0x20;
    let dolbyBits = null;
    const decodeDolby = (bits, updates) => {
        dolbyBits = bits;
        updates["audio.spatial"] = !!(bits & SPATIAL);
        updates["audio.headTracking"] = !!(bits & TRACK);
        updates["audio.dolbyMode"] = bits & MUSIC ? "music" : "movie";
        updates["audio.dolbyEnhanced"] = !!(bits & ENHANCED);
    };

    const applyCommandPayload = (cmd, payload) => {
        const hex = bytesToHex(payload);
        const updates = {
            "protocol.lastCommand": "0x" + hex2(cmd) + " (" + cmdNameOf(cmd) + ")",
            "protocol.lastResponseHex": hex,
            "protocol.supportedCommands": formatSortedHexSet(supportedCmds),
        };

        switch (cmd) {
            case COMMANDS.GET_BATTERY_VALUE:
                updates["raw.batteryHex"] = hex;
                if (payload.length >= 3) decodeBatteryWithCodec(payload, CODECS.battery, updates);
                break;

            case COMMANDS.GET_FIRMWARE:
                updates["raw.firmwareHex"] = hex;
                decodeFirmware(payload, updates);
                break;

            case COMMANDS.GET_EARBUD_TYPE:
                updates["raw.earbudTypeHex"] = hex;
                if (CODECS.earbudType && typeof CODECS.earbudType === "object" && typeof CODECS.earbudType.productIdOffset === "number") {
                    const off = CODECS.earbudType.productIdOffset;
                    if (off >= 0 && off < payload.length) {
                        const pid = payload[off] & 0xff;
                        updates["device.model"] = ARC3_EARBUD_PRODUCTS[pid] || ("PID_" + pid + " (0x" + hex2(pid) + ")");
                    }
                } else {
                    updates["device.model"] = decodePrintableAsciiOrHex(payload);
                }
                break;

            case COMMANDS.GET_SN:
                if (hex) updates["device.serialNumber"] = hex;
                break;

            case COMMANDS.GET_DEVICE_NAME: {
                const name = decodeName(payload);
                if (name) updates["device.name"] = name;
                break;
            }

            case COMMANDS.GET_DOLBY_STATE:
                if (CODECS.dolby && payload.length) decodeDolby(payload[0], updates);
                break;

            default: {
                if (cmd === COMMANDS.GET_ANC_STATE || cmd === COMMANDS.GET_ANC_LEVEL) updates["raw.ancHex"] = hex;
                if (cmd === COMMANDS.GET_PRESET_EQ) updates["raw.eqHex"] = hex;
                const control = controls.find(item => item.get === cmd);
                if (control && control.codec && payload.length) {
                    const value = decodeControl(control.codec, payload[0]);
                    if (value !== undefined) updates[control.key] = value;
                }
            }
        }

        state.setMany(updates);
    };

    const handlePacket = (pdu) => {
        const pkt = parsePacket(pdu);
        if (!pkt) return;
        if (pkt.vendor !== VENDOR_ID || pkt.feature !== FEATURE_ID) {
            safeLog("debug", "Ignoring GAIA v3 packet vendor=0x" + pkt.vendor.toString(16) + " feature=0x" + pkt.feature.toString(16));
            return;
        }

        const key = cmdKey(pkt.vendor, pkt.feature, pkt.command);
        if (pkt.type === PKT_TYPE.RESPONSE) {
            supportedCmds.add(pkt.command);
            if (unsupportedCmds.delete(pkt.command)) {
                state.set("protocol.unsupportedCommands", formatSortedHexSet(unsupportedCmds));
            }
            applyCommandPayload(pkt.command, pkt.payload);
            const entry = pending.get(key);
            if (entry) {
                pending.delete(key);
                try {
                    timers.clearTimeout(entry.timerId);
                } catch (_e) {
                    // ignore
                }
                entry.resolve({
                    type: pkt.type,
                    command: pkt.command,
                    payload: pkt.payload,
                });
            }
        } else if (pkt.type === PKT_TYPE.NOTIFICATION) {
            // Async notifications update the same state model without resolving pending commands.
            applyCommandPayload(pkt.command, pkt.payload);
        } else if (pkt.type === PKT_TYPE.ERROR) {
            const statusCode = pkt.payload.length > 0 ? (pkt.payload[0] & 0xff) : 0xff;
            const statusName = errorNameOf(statusCode);
            const updates = {
                "protocol.lastCommand": "0x" + hex2(pkt.command) + " (" + cmdNameOf(pkt.command) + ")",
                "protocol.lastResponseHex": bytesToHex(pkt.payload),
                "protocol.lastError": "0x" + hex2(pkt.command) + ":" + statusName + "(0x" + hex2(statusCode) + ")",
            };
            if (statusCode === 0x00 || statusCode === 0x01) {
                supportedCmds.delete(pkt.command);
                updates["protocol.supportedCommands"] = formatSortedHexSet(supportedCmds);
                unsupportedCmds.add(pkt.command);
                updates["protocol.unsupportedCommands"] = formatSortedHexSet(unsupportedCmds);
            }
            // Do NOT mutate any feature states on ERROR.
            state.setMany(updates);

            const entry = pending.get(key);
            if (entry) {
                pending.delete(key);
                try {
                    timers.clearTimeout(entry.timerId);
                } catch (_e) {
                    // ignore
                }
                entry.reject({
                    kind: "error",
                    command: pkt.command,
                    statusCode,
                    statusName,
                    message: cmdNameOf(pkt.command) + " failed: " + statusName + " (0x" + hex2(statusCode) + ")",
                });
            }
        }
    };

    const isValidHeaderAt = (buf, offset) =>
        offset + 4 <= buf.length &&
        buf[offset] === VENDOR_HI &&
        buf[offset + 1] === VENDOR_LO &&
        ((buf[offset + 2] >>> 1) === FEATURE_ID);

    const drainRawPduBuffer = () => {
        while (rxBuffer.length > 0) {
            let start = -1;
            for (let i = 0; i < rxBuffer.length; ++i) {
                if (rxBuffer[i] === VENDOR_HI) {
                    start = i;
                    break;
                }
            }
            if (start < 0) {
                rxBuffer.length = 0;
                return;
            }
            if (start > 0) {
                rxBuffer.splice(0, start);
            }
            if (rxBuffer.length < 4) {
                return;
            }
            if (!isValidHeaderAt(rxBuffer, 0)) {
                rxBuffer.shift();
                continue;
            }
            // Scan past the 4-byte header for the start of any coalesced next PDU.
            let next = -1;
            for (let i = 4; i <= rxBuffer.length - 4; ++i) {
                if (isValidHeaderAt(rxBuffer, i)) {
                    next = i;
                    break;
                }
            }
            const end = next >= 0 ? next : rxBuffer.length;
            const pdu = Uint8Array.from(rxBuffer.splice(0, end));
            if (!framingLocked) {
                activeFraming = { mode: "raw_pdu", version: 0, checksum: false, lengthExtension: false };
                framingLocked = true;
                state.set("protocol.activeFraming", profileLabel(activeFraming));
            }
            handlePacket(pdu);
        }
    };

    const drainGaiaRfcommBuffer = () => {
        while (rxBuffer.length > 0) {
            let start = -1;
            for (let i = 0; i < rxBuffer.length; ++i) {
                if (rxBuffer[i] === RFCOMM_SOF) {
                    start = i;
                    break;
                }
            }
            if (start < 0) {
                rxBuffer.length = 0;
                return;
            }
            if (start > 0) {
                rxBuffer.splice(0, start);
            }
            if (rxBuffer.length < 4) {
                return;
            }
            const version = rxBuffer[1] & 0xff;
            const flags = rxBuffer[2] & 0xff;
            const validVersion = version >= 1 && version <= 4;
            const validFlags = (flags & ~0x03) === 0 && (((flags & RFCOMM_FLAG_LENGTH_EXT) === 0) || version >= 3);
            if (!validVersion || !validFlags) {
                rxBuffer.shift();
                continue;
            }
            const useLenExt = (flags & RFCOMM_FLAG_LENGTH_EXT) !== 0;
            const headerSize = useLenExt ? 5 : 4;
            if (rxBuffer.length < headerSize) {
                return;
            }
            const payloadLen = useLenExt
                ? (((rxBuffer[3] & 0xff) << 8) | (rxBuffer[4] & 0xff))
                : (rxBuffer[3] & 0xff);
            const useCrc = (flags & RFCOMM_FLAG_CHECKSUM) !== 0;
            const totalFrameSize = headerSize + 4 + payloadLen + (useCrc ? 1 : 0);
            if (totalFrameSize > MAX_RX_BUFFER) {
                rxBuffer.shift();
                continue;
            }
            if (rxBuffer.length < totalFrameSize) {
                return;
            }
            const frame = Uint8Array.from(rxBuffer.slice(0, totalFrameSize));
            if (useCrc) {
                const expected = xorChecksum(frame, totalFrameSize - 1);
                if (expected !== frame[totalFrameSize - 1]) {
                    safeLog("warn", "GAIA RFCOMM checksum mismatch: expected=0x" + hex2(expected) + " got=0x" + hex2(frame[totalFrameSize - 1]));
                    state.set("protocol.lastError", "rfcomm_checksum_mismatch");
                    rxBuffer.shift();
                    continue;
                }
            }
            rxBuffer.splice(0, totalFrameSize);
            const pdu = frame.slice(headerSize, headerSize + 4 + payloadLen);
            if (!framingLocked) {
                activeFraming = {
                    mode: "gaia_rfcomm",
                    version,
                    checksum: useCrc,
                    lengthExtension: useLenExt,
                };
                framingLocked = true;
                state.set("protocol.activeFraming", profileLabel(activeFraming));
            }
            handlePacket(pdu);
        }
    };

    const drainRxBuffer = () => {
        if (activeFraming.mode === "raw_pdu" && (framingLocked || rxBuffer[0] !== RFCOMM_SOF)) {
            drainRawPduBuffer();
        } else {
            drainGaiaRfcommBuffer();
        }
    };

    const sendCommand = (cmd, payload, timeoutMs) => {
        if (BLOCKED_SIDE_EFFECT_COMMANDS.has(cmd)) {
            return Promise.reject({
                kind: "blocked",
                command: cmd,
                message: "Blocked side-effect command " + cmdNameOf(cmd) + " (0x" + hex2(cmd) + ")",
            });
        }
        const key = cmdKey(VENDOR_ID, FEATURE_ID, cmd);
        const existing = pending.get(key);
        if (existing) {
            pending.delete(key);
            try {
                timers.clearTimeout(existing.timerId);
            } catch (_e) {
                // ignore
            }
            existing.reject({
                kind: "replaced",
                command: cmd,
                message: "Superseded by newer request for " + cmdNameOf(cmd),
            });
        }

        const effectiveTimeout = posInt(timeoutMs, COMMAND_TIMEOUT_MS);
        const pdu = buildPacket(VENDOR_ID, FEATURE_ID, PKT_TYPE.COMMAND, cmd, payload);
        const framed = wrapFrame(pdu, activeFraming);

        return new Promise((resolve, reject) => {
            const timerId = timers.setTimeout(effectiveTimeout, () => {
                const cur = pending.get(key);
                if (cur && cur.timerId === timerId) {
                    pending.delete(key);
                    reject({
                        kind: "timeout",
                        command: cmd,
                        message: cmdNameOf(cmd) + " timed out after " + effectiveTimeout + "ms",
                    });
                }
            });
            pending.set(key, { resolve, reject, timerId, cmd });
            transport.send(CHANNEL, framed);
        });
    };

    const readCommand = (cmd, timeoutMs) => {
        if (!readCommands.has(cmd)) {
            return Promise.reject({ kind: "blocked", message: "Not a GET: " + cmdNameOf(cmd) });
        }
        return sendCommand(cmd, getPayload(cmd), timeoutMs);
    };

    const runInitProbes = async (gen) => {
        let receivedAnyPacket = false;
        let consecutiveTimeouts = 0;
        let startProbeIndex = 0;

        if (!framingLocked) {
            const probeCmd = INIT_PROBES[0];
            for (let i = 0; i < CANDIDATE_PROFILES.length; ++i) {
                if (gen !== sessionGen) return;
                const profile = CANDIDATE_PROFILES[i];
                if (!framingLocked) {
                    activeFraming = profile;
                }
                rxBuffer.length = 0;
                state.set("protocol.activeFraming", "probing:" + profileLabel(activeFraming));
                try {
                    await readCommand(probeCmd, PROBE_TIMEOUT_MS);
                    if (gen !== sessionGen) return;
                    receivedAnyPacket = true;
                    consecutiveTimeouts = 0;
                    if (!framingLocked) {
                        framingLocked = true;
                    }
                    state.set("protocol.activeFraming", profileLabel(activeFraming));
                    startProbeIndex = 1;
                    break;
                } catch (err) {
                    if (gen !== sessionGen) return;
                    if (err && err.kind === "error") {
                        receivedAnyPacket = true;
                        consecutiveTimeouts = 0;
                        if (err.statusCode === 0x02) {
                            if (!framingLocked) framingLocked = true;
                            state.set("protocol.activeFraming", profileLabel(activeFraming));
                            runtime.failInit("cleer.v5.not_authenticated", err.message || "Device requires authentication");
                            return;
                        }
                        if (!framingLocked) framingLocked = true;
                        state.set("protocol.activeFraming", profileLabel(activeFraming));
                        safeLog("info", "Framing probe non-fatal error: " + (err.message || err.statusName));
                        startProbeIndex = 1;
                        break;
                    } else if (err && err.kind === "timeout") {
                        safeLog("warn", "Framing probe timeout (" + profileLabel(profile) + "): " + (err.message || cmdNameOf(probeCmd)));
                    } else {
                        runtime.failInit("cleer.v5.init_failed", (err && err.message) ? err.message : "Initialization failed");
                        return;
                    }
                }
            }
            if (!receivedAnyPacket) {
                runtime.failInit("cleer.v5.no_response", "No GAIA v3 response across " + CANDIDATE_PROFILES.length + " framing profiles");
                return;
            }
        }

        for (let i = startProbeIndex; i < INIT_PROBES.length; ++i) {
            if (gen !== sessionGen) return;
            const cmd = INIT_PROBES[i];
            try {
                await readCommand(cmd, PROBE_TIMEOUT_MS);
                if (gen !== sessionGen) return;
                receivedAnyPacket = true;
                consecutiveTimeouts = 0;
            } catch (err) {
                if (gen !== sessionGen) return;
                if (err && err.kind === "error") {
                    receivedAnyPacket = true;
                    consecutiveTimeouts = 0;
                    if (err.statusCode === 0x02) {
                        runtime.failInit("cleer.v5.not_authenticated", err.message || "Device requires authentication");
                        return;
                    }
                    // 0x00 / 0x01 and other error codes are handled non-fatally during probe.
                    safeLog("info", "Init probe non-fatal error: " + (err.message || err.statusName));
                } else if (err && err.kind === "timeout") {
                    consecutiveTimeouts++;
                    safeLog("warn", "Init probe timeout: " + (err.message || cmdNameOf(cmd)));
                    if (!receivedAnyPacket && consecutiveTimeouts >= MAX_INIT_TIMEOUTS) {
                        runtime.failInit("cleer.v5.no_response", "No GAIA v3 response after " + consecutiveTimeouts + " probe timeouts");
                        return;
                    }
                } else {
                    runtime.failInit("cleer.v5.init_failed", (err && err.message) ? err.message : "Initialization failed");
                    return;
                }
            }
        }

        if (gen !== sessionGen) return;
        if (receivedAnyPacket) {
            runtime.markReady();
        } else {
            runtime.failInit("cleer.v5.no_response", "No GAIA v3 response received during initialization");
        }
    };

    transport.onConnected(() => {
        sessionGen++;
        const gen = sessionGen;
        clearAllPending("reconnected");
        rxBuffer.length = 0;
        dolbyBits = null;
        supportedCmds.clear();
        unsupportedCmds.clear();
        activeFraming = CANDIDATE_PROFILES[0];
        framingLocked = FRAMING_MODE !== "auto";

        state.setMany({
            "protocol.vendorId": "0x" + VENDOR_ID.toString(16).toUpperCase().padStart(4, "0"),
            "protocol.featureId": "0x" + hex2(FEATURE_ID).toUpperCase(),
            "protocol.activeFraming": framingLocked ? profileLabel(activeFraming) : ("probing:" + profileLabel(activeFraming)),
            "protocol.lastRawRxHex": "",
            "protocol.lastError": "",
            "protocol.supportedCommands": "",
            "protocol.unsupportedCommands": "",
        });

        runInitProbes(gen);
    });

    transport.onBytes(CHANNEL, (chunk) => {
        if (!(chunk instanceof Uint8Array) || chunk.length === 0) return;
        const preview = bytesToHex(chunk.slice(0, 64));
        state.set("protocol.lastRawRxHex", preview);
        safeLog("debug", "RX(" + chunk.length + "B): " + preview);
        if (rxBuffer.length + chunk.length > MAX_RX_BUFFER) {
            safeLog("warn", "RX buffer overflow, discarding stale bytes");
            rxBuffer.length = 0;
        }
        for (let i = 0; i < chunk.length; ++i) {
            rxBuffer.push(chunk[i]);
        }
        drainRxBuffer();
    });

    transport.onDisconnected(() => {
        sessionGen++;
        clearAllPending("disconnected");
        rxBuffer.length = 0;
    });

    // Read-only V5 actions
    action.on("battery.refresh", async () => {
        try {
            await readCommand(COMMANDS.GET_BATTERY_VALUE, COMMAND_TIMEOUT_MS);
            return { ok: true };
        } catch (err) {
            return { ok: false, error: (err && err.message) ? err.message : "battery.refresh failed" };
        }
    });

    action.on("anc.refresh", async () => {
        const cmds = [COMMANDS.GET_ANC_STATE, COMMANDS.GET_ANC_LEVEL];
        let responded = 0;
        let lastError = "";
        for (let i = 0; i < cmds.length; ++i) {
            try {
                await readCommand(cmds[i], COMMAND_TIMEOUT_MS);
                responded++;
            } catch (err) {
                if (err && err.kind === "error" && (err.statusCode === 0x00 || err.statusCode === 0x01)) {
                    responded++;
                } else {
                    lastError = (err && err.message) ? err.message : (cmdNameOf(cmds[i]) + " failed");
                }
            }
        }
        if (lastError.length > 0 || responded === 0) {
            return { ok: false, error: lastError || "anc.refresh received no response" };
        }
        return { ok: true };
    });

    action.on("device.refreshAll", async () => {
        let responded = 0;
        let lastError = "";
        for (let i = 0; i < REFRESH_PROBES.length; ++i) {
            const cmd = REFRESH_PROBES[i];
            try {
                await readCommand(cmd, COMMAND_TIMEOUT_MS);
                responded++;
            } catch (err) {
                if (err && err.kind === "error" && (err.statusCode === 0x00 || err.statusCode === 0x01)) {
                    responded++;
                } else {
                    lastError = (err && err.message) ? err.message : (cmdNameOf(cmd) + " failed");
                }
            }
        }
        if (responded === 0) {
            return { ok: false, error: lastError || "device.refreshAll received no response" };
        }
        return { ok: true };
    });

    const registerWrite = (id, codec, get, set, encode) => {
        action.on(id, async (params) => {
            if (!codec) return { ok: false, error: "payload_unverified: " + cmdNameOf(set) };
            if (unsupportedCmds.has(get) || unsupportedCmds.has(set)) {
                return { ok: false, error: "Unsupported control: " + id };
            }
            try {
                const request = await encode(params || {});
                if (!request || !Number.isInteger(request.byte) || request.byte < 0 || request.byte > 255) {
                    return { ok: false, error: "Invalid value for " + id };
                }
                await sendCommand(set, new Uint8Array([request.byte]), COMMAND_TIMEOUT_MS);
                request.commit();
                return { ok: true };
            } catch (err) {
                return { ok: false, error: (err && err.message) || id + " failed" };
            }
        });
    };

    for (const control of controls) {
        registerWrite(control.action, control.codec, control.get, control.set, params => {
            const value = params[control.param || "enabled"];
            return {
                byte: encodeControl(control.codec, value),
                commit: () => state.set(control.key, value),
            };
        });
    }

    const registerDolbyWrite = (id, mask) => {
        registerWrite(id, CODECS.dolby, COMMANDS.GET_DOLBY_STATE, COMMANDS.SET_DOLBY_STATE, async params => {
            if (dolbyBits === null) await readCommand(COMMANDS.GET_DOLBY_STATE, COMMAND_TIMEOUT_MS);
            if (dolbyBits === null) throw new Error("Missing Dolby state");
            if (mask !== SPATIAL && !(dolbyBits & SPATIAL)) throw new Error("Enable Dolby Audio first");
            const mode = params.mode;
            if (mask === MUSIC && mode !== "movie" && mode !== "music") return null;
            if (mask !== MUSIC && typeof params.enabled !== "boolean") return null;
            const enabled = mask === MUSIC ? mode === "music" : params.enabled;
            const current = dolbyBits & (SPATIAL | TRACK | ENHANCED | MUSIC);
            const next = enabled ? current | mask : current & ~mask;
            const off = !(next & SPATIAL);
            return {
                byte: off ? 0 : next,
                commit: () => {
                    // OFF sends zero but keeps the scene and last reported capability for re-enable.
                    const updates = {};
                    decodeDolby(off ? next & (ENHANCED | MUSIC) : next, updates);
                    state.setMany(updates);
                },
            };
        });
    };
    registerDolbyWrite("audio.setSpatial", SPATIAL);
    registerDolbyWrite("audio.setHeadTracking", TRACK);
    registerDolbyWrite("audio.setDolbyMode", MUSIC);
})();
