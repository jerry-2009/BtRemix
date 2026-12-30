// SPDX-License-Identifier: GPL-3.0-only
// SPP 5A TLV protocol driver v2.0.0
// Protocol references:
// - HuaweiPods (https://github.com/Nshpiter/HuaweiPods, bb3ffacc, GNU GPL-3.0) via HUAWEIPODS_PROTOCOL_ANALYSIS.md.
// - HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors) for Honor X5s Pro & initial 5A TLV baseline.
// Ported and modified for BtRemix; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action, crypto, config } = btremix;

    const HONOR = !!config.honor;
    const RFCOMM_BATTERY = !HONOR && config.rfcommBattery !== false;
    const HAS_CASE = config.hasCase !== false;
    const USES_REPORTED_AVAIL = !!config.usesReportedAvail;
    const ANC = config.anc || null;
    const EQ = config.eq || null;
    const SPATIAL = config.spatial || null;
    const GESTURES = config.gestures || null;
    const SETTINGS = config.settings || null;
    const DEVICE_INFO = !HONOR && config.deviceInfo !== false;
    const INIT_SYNC = config.initSync !== false;

    const CURVES = {
        C8: { id: 0xc8, gains: [15, 15, 10, -5, 15, 25, 15, -5, 50, 45], name: "200" },
        C9: { id: 0xc9, gains: [-5, 20, 30, 10, 0, 0, -25, -10, 10, 0], name: "201" },
    };
    const HONOR_MODES = ["off", "anc", "ambient"];
    const HONOR_DEPTHS = ["deep", "smart", "light", "medium"];
    const MODE_KEYS = ["off", "anc", "ambient"];
    const SPATIAL_MODES = { off: 0, head_tracking: 1, fixed: 2 };
    const SPATIAL_SCENES = { default: 0, audio_theater: 1, cinema: 2, concert_hall: 3 };
    const HEAD_ACTIONS = { none: 0, answer: 1, reject: 2 };
    const EAR_TIPS = { silicone: 1, foam: 2 };
    const PINCH_DEFS = {
        playPause: { slot: 0, ctx: 2, on: 2, state: "controls.pinchPlayPause", action: "controls.setPinchPlayPause" },
        next: { slot: 1, ctx: 2, on: 4, state: "controls.pinchNext", action: "controls.setPinchNext" },
        prev: { slot: 2, ctx: 2, on: 3, state: "controls.pinchPrev", action: "controls.setPinchPrev" },
        callAnswer: { slot: 0, ctx: 1, on: 0, state: "controls.pinchCallAnswer", action: "controls.setPinchCallAnswer" },
        callReject: { slot: 1, ctx: 1, on: 1, state: "controls.pinchCallReject", action: "controls.setPinchCallReject" },
    };

    const MAX_BUFFER = 65536;
    const DEFAULT_TIMEOUT_MS = 1800;

    let buffer = [];
    let queue = [];
    let active = null;
    let delayTimer = null;
    let retryTimer = null;
    let initTimer = null;
    let syncTimer = null;
    let ready = false;
    let ancEnabled = false;
    let singleEarbud = false;
    let deviceInfoDone = false;
    let syncStarted = false;
    let eqBands = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
    let wearState = null;

    function crc16(bytes) {
        return crypto.crc16(new Uint8Array(bytes), 0x1021, 0, 0, false);
    }

    function buildFrame(cmd, tlvs) {
        const payload = tlvs || [];
        const len = payload.length + 3;
        const body = [0x5a, (len >> 8) & 0xff, len & 0xff, 0x00, (cmd >> 8) & 0xff, cmd & 0xff, ...payload];
        const sum = crc16(body);
        return new Uint8Array([...body, (sum >> 8) & 0xff, sum & 0xff]);
    }

    function sendRaw(cmd, tlvs) {
        transport.send("default", buildFrame(cmd, tlvs));
    }

    function u8ToHex(b) {
        return ((b & 0xff) < 16 ? "0" : "") + (b & 0xff).toString(16).toUpperCase();
    }

    function bytesToHex(bytes) {
        let out = "";
        for (let i = 0; i < bytes.length; i++) out += u8ToHex(bytes[i]);
        return out;
    }

    function toSigned(b) {
        return b > 127 ? b - 256 : b;
    }

    function toU8(v) {
        return ((v | 0) + 256) & 0xff;
    }

    function asciiBytes(str) {
        const out = [];
        for (let i = 0; i < str.length; i++) out.push(str.charCodeAt(i) & 0x7f);
        return out;
    }

    function decodeUtf8(bytes) {
        // Trim trailing NULs
        let end = bytes.length;
        while (end > 0 && bytes[end - 1] === 0) end--;
        let out = "";
        for (let i = 0; i < end;) {
            const b0 = bytes[i++];
            if (b0 < 0x80) {
                out += String.fromCharCode(b0);
            } else if ((b0 & 0xe0) === 0xc0 && i < end) {
                const b1 = bytes[i++];
                out += String.fromCharCode(((b0 & 0x1f) << 6) | (b1 & 0x3f));
            } else if ((b0 & 0xf0) === 0xe0 && i + 1 < end) {
                const b1 = bytes[i++], b2 = bytes[i++];
                out += String.fromCharCode(((b0 & 0x0f) << 12) | ((b1 & 0x3f) << 6) | (b2 & 0x3f));
            } else if ((b0 & 0xf8) === 0xf0 && i + 2 < end) {
                const b1 = bytes[i++], b2 = bytes[i++], b3 = bytes[i++];
                let cp = ((b0 & 0x07) << 18) | ((b1 & 0x3f) << 12) | ((b2 & 0x3f) << 6) | (b3 & 0x3f);
                cp -= 0x10000;
                out += String.fromCharCode(0xd800 + (cp >> 10), 0xdc00 + (cp & 0x3ff));
            } else {
                out += "?";
            }
        }
        return out;
    }

    function reverseMap(obj) {
        const out = {};
        if (!obj) return out;
        const keys = Object.keys(obj);
        for (let i = 0; i < keys.length; i++) {
            const k = keys[i];
            out[obj[k]] = k;
        }
        return out;
    }

    function parseTlvs(frame) {
        const list = [];
        const map = {};
        const strictByteMap = {};
        let strictOk = true;
        for (let i = 6; i < frame.length;) {
            if (i + 2 > frame.length) return null;
            const tag = frame[i++];
            const size = frame[i++];
            if (i + size > frame.length) return null;
            const val = frame.slice(i, i + size);
            i += size;
            list.push({ tag, val });
            map[tag] = val;
            if (strictOk) {
                if (size !== 1 || strictByteMap[tag] !== undefined) strictOk = false;
                else strictByteMap[tag] = val[0];
            }
        }
        return { list, map, strictByteMap: strictOk ? strictByteMap : null };
    }

    // Standard query helpers
    function queryBattery() { sendRaw(0x0108, [1, 0, 2, 0, 3, 0]); }
    function queryDeviceInfo() {
        sendRaw(0x0107, [
            1, 0, 2, 0, 3, 0, 4, 0, 5, 0,
            6, 0, 7, 0, 8, 0, 9, 0, 10, 0,
            11, 0, 12, 0, 15, 0, 24, 0, 25, 0,
        ]);
    }
    function queryNoise() { sendRaw(0x2b2a, [1, 0]); }
    function queryEq() { sendRaw(0x2b4a, [2, 0]); }
    function querySpatial() { sendRaw(0x2bb4, [1, 1, 0x18, 2, 0, 3, 0]); }
    function queryB4Bool(feat) { sendRaw(0x2bb4, [1, 1, feat, 2, 0]); }
    function writeB4Bool(feat, enabled) { sendRaw(0x2bb4, [1, 1, feat, 2, 1, enabled ? 1 : 0]); }
    function queryHeadMotion() { sendRaw(0x2bb4, [1, 1, 0x0b]); }
    function queryCaseSoundB4() { sendRaw(0x2bb4, [1, 1, 0x10]); }

    // Timer & FIFO queue management
    function clearTaskTimers() {
        if (delayTimer != null) { timers.clearTimeout(delayTimer); delayTimer = null; }
        if (retryTimer != null) { timers.clearTimeout(retryTimer); retryTimer = null; }
        if (active && active.timeoutTimer != null) {
            timers.clearTimeout(active.timeoutTimer);
            active.timeoutTimer = null;
        }
    }

    function finishActive(error) {
        clearTaskTimers();
        if (!active) return;
        const done = active;
        active = null;
        done.resolve(error ? { ok: false, error } : { ok: true });
        pumpQueue();
    }

    function pumpQueue() {
        if (active || queue.length === 0) return;
        const task = queue.shift();
        active = task;
        task.sawQuery = false;
        task.sawRetry = false;
        task.sawMismatch = false;

        if (task.mode === "writeOnly") {
            try {
                if (task.sendWrite) task.sendWrite();
                if (task.onWriteOnly) task.onWriteOnly();
            } catch (e) {
                finishActive("send_error");
                return;
            }
            finishActive(null);
            return;
        }

        const timeoutMs = task.timeoutMs || DEFAULT_TIMEOUT_MS;
        task.timeoutTimer = timers.setTimeout(timeoutMs, () => {
            finishActive(task.sawMismatch ? "mismatch" : "timeout");
        });

        try {
            if (task.mode === "query") {
                task.sawQuery = true;
                task.sendQuery();
            } else if (task.mode === "writeQuery") {
                task.sendWrite();
                const d = task.delayMs || 0;
                const scheduleRetry = () => {
                    if (task.sendQuery && task.retryDelayMs > 0) {
                        retryTimer = timers.setTimeout(task.retryDelayMs, () => {
                            retryTimer = null;
                            if (active === task) {
                                task.sawRetry = true;
                                task.sendQuery();
                            }
                        });
                    }
                };
                if (d > 0) {
                    delayTimer = timers.setTimeout(d, () => {
                        delayTimer = null;
                        if (active === task) {
                            task.sawQuery = true;
                            task.sendQuery();
                            scheduleRetry();
                        }
                    });
                } else {
                    task.sawQuery = true;
                    if (task.sendQuery) task.sendQuery();
                    scheduleRetry();
                }
            } else if (task.mode === "writeEcho") {
                task.sendWrite();
                if (task.sendQuery) {
                    const d = task.delayMs || 350;
                    delayTimer = timers.setTimeout(d, () => {
                        delayTimer = null;
                        if (active === task) {
                            task.sawQuery = true;
                            task.sendQuery();
                        }
                    });
                }
            }
        } catch (e) {
            finishActive("send_error");
        }
    }

    function deferInitSync(ms) {
        if (!INIT_SYNC || HONOR || !RFCOMM_BATTERY || syncStarted) return;
        if (syncTimer != null) { timers.clearTimeout(syncTimer); syncTimer = null; }
        syncTimer = timers.setTimeout(ms, () => {
            syncTimer = null;
            if (!ready || syncStarted) return;
            if (active || queue.length > 0) {
                deferInitSync(500);
                return;
            }
            syncStarted = true;
            runExtraSync();
        });
    }

    function enqueue(task) {
        if (!ready && !task.isInit) return Promise.resolve({ ok: false, error: "not_ready" });
        if (!task.isQuiet) deferInitSync(500);
        return new Promise(resolve => {
            task.resolve = resolve;
            if (task.isQuiet) {
                queue.push(task);
            } else {
                // Keep user-initiated commands ahead of background sync queries.
                let insertAt = queue.length;
                for (let i = 0; i < queue.length; i++) {
                    if (queue[i].isQuiet) { insertAt = i; break; }
                }
                queue.splice(insertAt, 0, task);
            }
            pumpQueue();
        });
    }

    function matchActive(cmd, featureId, info) {
        if (!active) return;
        if (active.cmd !== cmd) return;
        if (active.featureId != null && active.featureId !== featureId) return;
        if (active.slotKey != null && active.slotKey !== info?.slotKey) return;
        if (!active.matcher) {
            if (active.onMatch) active.onMatch(info);
            finishActive(null);
            return;
        }
        if (info && active.matcher(info)) {
            if (active.onMatch) active.onMatch(info);
            finishActive(null);
        } else if (active.mode === "writeQuery" || active.mode === "writeEcho") {
            active.sawMismatch = true;
            if (active.sawRetry && !active.waitThroughRetry) {
                finishActive("mismatch");
            }
        }
    }

    function markReadyNow() {
        if (ready) return;
        ready = true;
        if (initTimer != null) { timers.clearTimeout(initTimer); initTimer = null; }
        runtime.markReady();
        deferInitSync(50);
    }

    function queueQuiet(task) {
        if (!ready) return;
        task.isQuiet = true;
        task.timeoutMs = task.timeoutMs || 1200;
        enqueue(task);
    }

    function runExtraSync() {
        if (DEVICE_INFO && !deviceInfoDone) {
            queueQuiet({ mode: "query", cmd: 0x0107, sendQuery: queryDeviceInfo });
        }
        if (EQ) {
            queueQuiet({ mode: "query", cmd: 0x2b4a, sendQuery: queryEq });
        }
        if (SPATIAL) {
            queueQuiet({ mode: "query", cmd: 0x2bb4, featureId: 0x18, sendQuery: querySpatial });
        }
        if (SETTINGS) {
            if (SETTINGS.wear) queueQuiet({ mode: "query", cmd: 0x2b11, sendQuery: () => sendRaw(0x2b11, [1, 0]) });
            if (SETTINGS.lowLatency === "rw") queueQuiet({ mode: "query", cmd: 0x2b6c, sendQuery: () => sendRaw(0x2b6c, [2, 0]) });
            if (SETTINGS.hdAudio) queueQuiet({ mode: "query", cmd: 0x2ba3, sendQuery: () => sendRaw(0x2ba3, [1, 1]) });
            if (SETTINGS.autoSwitch) queueQuiet({ mode: "query", cmd: 0x2b2f, sendQuery: () => sendRaw(0x2b2f, [1, 0]) });
            if (SETTINGS.caseSound === "b1") queueQuiet({ mode: "query", cmd: 0x2bb1, sendQuery: () => sendRaw(0x2bb1, [2, 0, 3, 0]) });
            if (SETTINGS.caseSound === "b4") queueQuiet({ mode: "query", cmd: 0x2bb4, featureId: 0x10, sendQuery: queryCaseSoundB4 });
            if (SETTINGS.noisyVolumeBoost) queueQuiet({ mode: "query", cmd: 0x2b88, sendQuery: () => sendRaw(0x2b88, [1, 0]) });
            if (SETTINGS.adaptiveVolume) queueQuiet({ mode: "query", cmd: 0x2bb4, featureId: 0x02, sendQuery: () => queryB4Bool(0x02) });
            if (SETTINGS.dropReminder) queueQuiet({ mode: "query", cmd: 0x2bb4, featureId: 0x07, sendQuery: () => queryB4Bool(0x07) });
            if (SETTINGS.singleEarAnc) queueQuiet({ mode: "query", cmd: 0x2bb4, featureId: 0x05, sendQuery: () => queryB4Bool(0x05) });
            if (SETTINGS.windNoise) queueQuiet({ mode: "query", cmd: 0x2bb4, featureId: 0x1d, sendQuery: () => queryB4Bool(0x1d) });
            if (SETTINGS.voiceControl) queueQuiet({ mode: "query", cmd: 0x2bb4, featureId: 0x03, sendQuery: () => queryB4Bool(0x03) });
            if (SETTINGS.earTipMaterial) queueQuiet({ mode: "query", cmd: 0x2bb4, featureId: 0x08, sendQuery: () => queryB4Bool(0x08) });
            if (SETTINGS.headMotion) queueQuiet({ mode: "query", cmd: 0x2bb4, featureId: 0x0b, sendQuery: queryHeadMotion });
            if (SETTINGS.dualDeviceList) queueQuiet({ mode: "query", cmd: 0x2b31, sendQuery: () => sendRaw(0x2b31, [1, 0, 0x0d, 1, 0]) });
        }
        if (GESTURES) {
            if ((GESTURES.doubleTap && GESTURES.doubleTap.readback !== false) || GESTURES.doubleTapToggle) {
                queueQuiet({ mode: "query", cmd: 0x0120, sendQuery: () => sendRaw(0x0120, [1, 0, 2, 0]) });
            }
            if (GESTURES.tripleTap && GESTURES.tripleTap.readback !== false) {
                queueQuiet({ mode: "query", cmd: 0x0126, sendQuery: () => sendRaw(0x0126, [1, 0, 2, 0]) });
            }
            if (GESTURES.longPress && GESTURES.longPress.readback !== false) {
                queueQuiet({ mode: "query", cmd: 0x2b17, sendQuery: () => sendRaw(0x2b17, [1, 0, 2, 0]) });
            }
            if ((GESTURES.swipe && GESTURES.swipe.readback !== false) || (GESTURES.swipeToggle && GESTURES.swipeToggle.readback !== false)) {
                queueQuiet({ mode: "query", cmd: 0x2b1f, sendQuery: () => sendRaw(0x2b1f, [1, 0, 2, 0]) });
            }
            if (GESTURES.pinch && GESTURES.pinch.readback !== false && Array.isArray(GESTURES.pinch.slots)) {
                for (let i = 0; i < GESTURES.pinch.slots.length; i++) {
                    const def = PINCH_DEFS[GESTURES.pinch.slots[i]];
                    if (!def) continue;
                    const slotKey = def.ctx + ":" + def.slot;
                    queueQuiet({
                        mode: "query",
                        cmd: 0x2b93,
                        slotKey,
                        sendQuery: () => sendRaw(0x2b93, [1, 1, def.slot, 2, 1, def.ctx]),
                    });
                }
            }
        }
    }

    // Reverse lookup tables built from config
    const ancLevelWire = (ANC && ANC.levels) || null;
    const ancLevelByWire = reverseMap(ancLevelWire);
    const ambLevelWire = (ANC && ANC.ambientLevels) || null;
    const ambLevelByWire = reverseMap(ambLevelWire);
    const eqPresetWire = (EQ && EQ.presets) || null;
    const eqPresetByWire = reverseMap(eqPresetWire);
    const eqCurveKeys = (EQ && EQ.curves) || null;
    const eqCurveByWire = {};
    if (eqCurveKeys) {
        const ck = Object.keys(eqCurveKeys);
        for (let i = 0; i < ck.length; i++) {
            const name = ck[i];
            const c = CURVES[eqCurveKeys[name]];
            if (c) eqCurveByWire[c.id] = name;
        }
    }

    // --- Register actions ---
    if (RFCOMM_BATTERY || HONOR) {
        action.on("battery.refresh", () => enqueue({ mode: "query", cmd: 0x0108, sendQuery: queryBattery }));
    }

    action.on("device.refreshAll", () => {
        if (!ready) return { ok: false, error: "not_ready" };
        if (RFCOMM_BATTERY || HONOR) queueQuiet({ mode: "query", cmd: 0x0108, sendQuery: queryBattery });
        if (ANC && ANC.readback !== false && !ANC.legacy) queueQuiet({ mode: "query", cmd: 0x2b2a, sendQuery: queryNoise });
        runExtraSync();
        return { ok: true };
    });

    if (ANC) {
        if (ANC.legacy) {
            action.on("anc.setMode", ({ mode }) => {
                if (mode !== "off" && mode !== "anc") return { ok: false, error: "unsupported" };
                const val = mode === "anc" ? 1 : 0;
                return enqueue({
                    mode: "writeOnly",
                    cmd: 0x2b04,
                    sendWrite: () => sendRaw(0x2b04, [1, 1, val]),
                    onWriteOnly: () => state.setMany({ "available.anc": true, ancMode: mode }),
                });
            });
            if (ANC.dial) {
                action.on("anc.setLevel", ({ value }) => {
                    const n = Number(value);
                    if (!Number.isInteger(n) || n < 0 || n > 8) return { ok: false, error: "unsupported" };
                    return enqueue({
                        mode: "writeOnly",
                        cmd: 0x2b08,
                        sendWrite: () => sendRaw(0x2b08, [1, 1, n]),
                        onWriteOnly: () => state.set("ancLevel", n),
                    });
                });
            }
        } else if (HONOR) {
            action.on("anc.refresh", () => enqueue({ mode: "query", cmd: 0x2b2a, sendQuery: queryNoise }));
            action.on("anc.setMode", ({ mode }) => {
                const idx = HONOR_MODES.indexOf(mode);
                if (!ancEnabled || idx < 0) return { ok: false, error: "unsupported" };
                const level = Number(idx === 1);
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x2b2a,
                    delayMs: 0,
                    retryDelayMs: 0,
                    sendWrite: () => sendRaw(0x2b04, [1, 2, idx, level]),
                    sendQuery: null,
                    matcher: info => info.mode === mode,
                });
            });
            if (ANC.honorDepth) {
                action.on("anc.setLevel", ({ value }) => {
                    const wire = HONOR_DEPTHS.indexOf(value);
                    if (!ancEnabled || wire < 0) return { ok: false, error: "unsupported" };
                    return enqueue({
                        mode: "writeQuery",
                        cmd: 0x2b2a,
                        delayMs: 0,
                        retryDelayMs: 0,
                        sendWrite: () => sendRaw(0x2b04, [1, 2, 1, wire]),
                        sendQuery: null,
                        matcher: info => info.mode === "anc" && info.ancLevel === value,
                    });
                });
            }
        } else {
            const maxModes = ANC.modes || 2;
            const hasReadback = ANC.readback !== false;
            if (hasReadback) {
                action.on("anc.refresh", () => enqueue({ mode: "query", cmd: 0x2b2a, sendQuery: queryNoise }));
            }
            action.on("anc.setMode", ({ mode }) => {
                const idx = MODE_KEYS.indexOf(mode);
                if (idx < 0 || idx >= maxModes) return { ok: false, error: "unsupported" };
                if (hasReadback && !ancEnabled) return { ok: false, error: "unsupported" };
                let sub = 0;
                if (idx === 1) sub = typeof ANC.defaultLevel === "number" ? ANC.defaultLevel : 0xff;
                else if (idx === 2) sub = typeof ANC.defaultAmbient === "number" ? ANC.defaultAmbient : 0xff;
                if (!hasReadback) {
                    return enqueue({
                        mode: "writeOnly",
                        cmd: 0x2b04,
                        sendWrite: () => sendRaw(0x2b04, [1, 2, idx, sub]),
                        onWriteOnly: () => state.setMany({ "available.anc": true, ancMode: mode }),
                    });
                }
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x2b2a,
                    delayMs: 120,
                    retryDelayMs: 250,
                    sendWrite: () => sendRaw(0x2b04, [1, 2, idx, sub]),
                    sendQuery: queryNoise,
                    matcher: info => info.mode === mode,
                });
            });
            if (ancLevelWire) {
                action.on("anc.setLevel", ({ value }) => {
                    const wire = ancLevelWire[value];
                    if (!ancEnabled || typeof wire !== "number") return { ok: false, error: "unsupported" };
                    return enqueue({
                        mode: "writeQuery",
                        cmd: 0x2b2a,
                        delayMs: 120,
                        retryDelayMs: 250,
                        sendWrite: () => sendRaw(0x2b04, [1, 2, 1, wire]),
                        sendQuery: queryNoise,
                        matcher: info => info.mode === "anc" && info.ancLevel === value,
                    });
                });
            }
            if (ambLevelWire) {
                action.on("anc.setAmbientLevel", ({ value }) => {
                    const wire = ambLevelWire[value];
                    if (!ancEnabled || typeof wire !== "number") return { ok: false, error: "unsupported" };
                    return enqueue({
                        mode: "writeQuery",
                        cmd: 0x2b2a,
                        delayMs: 120,
                        retryDelayMs: 250,
                        sendWrite: () => sendRaw(0x2b04, [1, 2, 2, wire]),
                        sendQuery: queryNoise,
                        matcher: info => info.mode === "ambient" && info.ambientLevel === value,
                    });
                });
            }
        }
    }

    if (EQ) {
        function sendCustomEq(bands) {
            const custom = EQ.custom;
            const slot = typeof custom.slot === "number" ? custom.slot : 0x64;
            const op = custom.op ? 1 : 0;
            const scale = custom.scale || 10;
            const rawGains = bands.map(v => toU8(Math.max(-60, Math.min(60, Math.round(v * scale)))));
            const name = asciiBytes("Custom");
            sendRaw(0x2b49, [
                1, 1, slot,
                2, 1, 10,
                5, 1, op,
                3, 10, ...rawGains,
                4, name.length, ...name,
            ]);
        }

        action.on("eq.setPreset", params => {
            const preset = params.preset != null ? params.preset : params.value;
            if (preset === "custom") {
                if (!EQ.custom) return { ok: false, error: "unsupported" };
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x2b4a,
                    delayMs: 120,
                    retryDelayMs: 250,
                    sendWrite: () => sendCustomEq(eqBands),
                    sendQuery: queryEq,
                    matcher: info => info.preset === "custom",
                });
            }
            if (eqCurveKeys && eqCurveKeys[preset]) {
                const c = CURVES[eqCurveKeys[preset]];
                if (!c) return { ok: false, error: "unsupported" };
                const name = asciiBytes(c.name);
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x2b4a,
                    delayMs: 120,
                    retryDelayMs: 250,
                    sendWrite: () => sendRaw(0x2b49, [
                        1, 1, c.id,
                        2, 1, 10,
                        5, 1, 1,
                        3, 10, ...c.gains.map(toU8),
                        4, name.length, ...name,
                    ]),
                    sendQuery: queryEq,
                    matcher: info => info.preset === preset,
                });
            }
            if (eqPresetWire && typeof eqPresetWire[preset] === "number") {
                const id = eqPresetWire[preset];
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x2b4a,
                    delayMs: 120,
                    retryDelayMs: 250,
                    sendWrite: () => sendRaw(0x2b49, [1, 1, id]),
                    sendQuery: queryEq,
                    matcher: info => info.preset === preset,
                });
            }
            return { ok: false, error: "unsupported" };
        });

        if (EQ.custom) {
            for (let idx = 0; idx < 10; idx++) {
                const bandIndex = idx;
                action.on("eq.setBand" + bandIndex, ({ value }) => {
                    const n = Number(value);
                    if (!Number.isFinite(n) || n < -6 || n > 6) return { ok: false, error: "unsupported" };
                    const rounded = Math.round(n);
                    const nextBands = eqBands.slice();
                    nextBands[bandIndex] = rounded;
                    return enqueue({
                        mode: "writeQuery",
                        cmd: 0x2b4a,
                        delayMs: 120,
                        retryDelayMs: 250,
                        sendWrite: () => sendCustomEq(nextBands),
                        sendQuery: queryEq,
                        matcher: info => info.preset === "custom" && info.bands && info.bands[bandIndex] === rounded,
                    });
                });
            }
        }
    }

    if (SPATIAL) {
        action.on("audio.setSpatial", ({ value }) => {
            const wire = SPATIAL_MODES[value];
            if (typeof wire !== "number") return { ok: false, error: "unsupported" };
            return enqueue({
                mode: "writeEcho",
                cmd: 0x2bb4,
                featureId: 0x18,
                delayMs: 350,
                sendWrite: () => sendRaw(0x2bb4, [1, 1, 0x18, 2, 1, wire]),
                sendQuery: querySpatial,
                matcher: info => info.mode === value,
                onMatch: () => {
                    if (SPATIAL.refreshHdOnChange && SETTINGS && SETTINGS.hdAudio) {
                        queueQuiet({ mode: "query", cmd: 0x2ba3, sendQuery: () => sendRaw(0x2ba3, [1, 1]) });
                    }
                },
            });
        });
        if (SPATIAL.scene) {
            action.on("audio.setSpatialScene", ({ value }) => {
                const wire = SPATIAL_SCENES[value];
                if (typeof wire !== "number") return { ok: false, error: "unsupported" };
                return enqueue({
                    mode: "writeEcho",
                    cmd: 0x2bb4,
                    featureId: 0x18,
                    delayMs: 350,
                    sendWrite: () => sendRaw(0x2bb4, [1, 1, 0x18, 3, 1, wire]),
                    sendQuery: querySpatial,
                    matcher: info => info.scene === value,
                });
            });
        }
    }

    if (GESTURES) {
        function registerSideGesture(cfg, writeCmd, queryCmd, leftAction, rightAction, leftState, rightState) {
            if (!cfg || !cfg.options) return;
            const opts = cfg.options;
            const rb = cfg.readback !== false;
            const register = (side, actId, stateKey) => {
                action.on(actId, ({ value }) => {
                    const wire = opts[value];
                    if (typeof wire !== "number") return { ok: false, error: "unsupported" };
                    if (!rb) {
                        return enqueue({
                            mode: "writeOnly",
                            cmd: writeCmd,
                            sendWrite: () => sendRaw(writeCmd, [side, 1, wire]),
                            onWriteOnly: () => state.set(stateKey, value),
                        });
                    }
                    return enqueue({
                        mode: "writeQuery",
                        cmd: queryCmd,
                        delayMs: 120,
                        retryDelayMs: 250,
                        sendWrite: () => sendRaw(writeCmd, [side, 1, wire]),
                        sendQuery: () => sendRaw(queryCmd, [1, 0, 2, 0]),
                        matcher: info => (side === 1 ? info.left : info.right) === value,
                    });
                });
            };
            register(1, leftAction, leftState);
            register(2, rightAction, rightState);
        }

        registerSideGesture(GESTURES.doubleTap, 0x011f, 0x0120, "controls.setLeftDoubleTap", "controls.setRightDoubleTap", "controls.leftDoubleTap", "controls.rightDoubleTap");
        registerSideGesture(GESTURES.tripleTap, 0x0125, 0x0126, "controls.setLeftTripleTap", "controls.setRightTripleTap", "controls.leftTripleTap", "controls.rightTripleTap");
        registerSideGesture(GESTURES.longPress, 0x2b16, 0x2b17, "controls.setLeftLongPress", "controls.setRightLongPress", "controls.leftLongPress", "controls.rightLongPress");
        registerSideGesture(GESTURES.swipe, 0x2b1e, 0x2b1f, "controls.setLeftSwipe", "controls.setRightSwipe", "controls.leftSwipe", "controls.rightSwipe");

        if (GESTURES.doubleTapToggle) {
            action.on("controls.setDoubleTapToggle", ({ enabled }) => {
                const on = !!enabled;
                const act = on ? 0x01 : 0xff;
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x0120,
                    delayMs: 120,
                    retryDelayMs: 250,
                    sendWrite: () => sendRaw(0x011f, [1, 1, act, 2, 1, act]),
                    sendQuery: () => sendRaw(0x0120, [1, 0, 2, 0]),
                    matcher: info => info.toggle === on,
                });
            });
        }

        if (GESTURES.swipeToggle) {
            const rb = GESTURES.swipeToggle.readback !== false;
            action.on("controls.setSwipeVolume", ({ enabled }) => {
                const on = !!enabled;
                const act = on ? 0x00 : 0xff;
                // Wire quirk captured on Pro 2 / Pro 3 / Pro 5 / 7i / 7: [1, 1, act, 2, 2, act]
                const send = () => sendRaw(0x2b1e, [1, 1, act, 2, 2, act]);
                if (!rb) {
                    return enqueue({
                        mode: "writeOnly",
                        cmd: 0x2b1e,
                        sendWrite: send,
                        onWriteOnly: () => state.set("controls.swipeVolume", on),
                    });
                }
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x2b1f,
                    delayMs: 120,
                    retryDelayMs: 250,
                    sendWrite: send,
                    sendQuery: () => sendRaw(0x2b1f, [1, 0, 2, 0]),
                    matcher: info => info.toggle === on,
                });
            });
        }

        if (GESTURES.swipeEyewear2 && GESTURES.swipeEyewear2.options) {
            const opts = GESTURES.swipeEyewear2.options;
            const regE2 = (side, actId, stateKey) => {
                action.on(actId, ({ value }) => {
                    const wire = opts[value];
                    if (typeof wire !== "number") return { ok: false, error: "unsupported" };
                    // Eyewear 2 quirk: [side, side, act, side, side, act]
                    return enqueue({
                        mode: "writeOnly",
                        cmd: 0x2b1e,
                        sendWrite: () => sendRaw(0x2b1e, [side, side, wire, side, side, wire]),
                        onWriteOnly: () => state.set(stateKey, value),
                    });
                });
            };
            regE2(1, "controls.setLeftSwipe", "controls.leftSwipe");
            regE2(2, "controls.setRightSwipe", "controls.rightSwipe");
        }

        if (GESTURES.pinch && Array.isArray(GESTURES.pinch.slots)) {
            const rb = GESTURES.pinch.readback !== false;
            for (let i = 0; i < GESTURES.pinch.slots.length; i++) {
                const def = PINCH_DEFS[GESTURES.pinch.slots[i]];
                if (!def) continue;
                const slotKey = def.ctx + ":" + def.slot;
                action.on(def.action, ({ enabled }) => {
                    const on = !!enabled;
                    const act = on ? def.on : 0xff;
                    const send = () => sendRaw(0x2b92, [1, 1, def.slot, 2, 1, def.ctx, 3, 1, act, 4, 1, act]);
                    if (!rb) {
                        return enqueue({
                            mode: "writeOnly",
                            cmd: 0x2b92,
                            sendWrite: send,
                            onWriteOnly: () => state.set(def.state, on),
                        });
                    }
                    return enqueue({
                        mode: "writeQuery",
                        cmd: 0x2b93,
                        slotKey,
                        delayMs: 120,
                        retryDelayMs: 250,
                        sendWrite: send,
                        sendQuery: () => sendRaw(0x2b93, [1, 1, def.slot, 2, 1, def.ctx]),
                        matcher: info => info.enabled === on,
                    });
                });
            }
        }
    }

    if (SETTINGS) {
        if (SETTINGS.wear) {
            action.on("wear.setAutoPause", ({ enabled }) => {
                const on = !!enabled;
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x2b11,
                    delayMs: 200,
                    retryDelayMs: 300,
                    sendWrite: () => sendRaw(0x2b10, [1, 1, on ? 1 : 0]),
                    sendQuery: () => sendRaw(0x2b11, [1, 0]),
                    matcher: info => info.value === on,
                });
            });
        }
        if (SETTINGS.lowLatency) {
            const rw = SETTINGS.lowLatency === "rw";
            action.on("audio.setLowLatency", ({ enabled }) => {
                const on = !!enabled;
                const send = () => sendRaw(0x2b6c, [1, 1, on ? 1 : 0]);
                if (!rw) {
                    return enqueue({
                        mode: "writeOnly",
                        cmd: 0x2b6c,
                        sendWrite: send,
                        onWriteOnly: () => state.set("audio.lowLatency", on),
                    });
                }
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x2b6c,
                    delayMs: 120,
                    retryDelayMs: 250,
                    sendWrite: send,
                    sendQuery: () => sendRaw(0x2b6c, [2, 0]),
                    matcher: info => info.value === on,
                });
            });
        }
        if (SETTINGS.hdAudio) {
            action.on("audio.setUpscaling", ({ enabled }) => {
                const on = !!enabled;
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x2ba3,
                    delayMs: 120,
                    retryDelayMs: 250,
                    sendWrite: () => sendRaw(0x2ba2, [1, 1, on ? 1 : 0]),
                    sendQuery: () => sendRaw(0x2ba3, [1, 1]), // Quirk: 01 01 (F7 94)
                    matcher: info => info.value === on,
                    onMatch: () => {
                        if (SPATIAL && SPATIAL.refreshHdOnChange) {
                            queueQuiet({ mode: "query", cmd: 0x2bb4, featureId: 0x18, sendQuery: querySpatial });
                        }
                    },
                });
            });
        }
        if (SETTINGS.autoSwitch) {
            action.on("audio.setMultipoint", ({ enabled }) => {
                const on = !!enabled;
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x2b2f,
                    delayMs: 120,
                    retryDelayMs: 250,
                    sendWrite: () => sendRaw(0x2b2e, [1, 1, on ? 1 : 0]),
                    sendQuery: () => sendRaw(0x2b2f, [1, 0]),
                    matcher: info => info.value === on,
                });
            });
        }
        if (SETTINGS.caseSound) {
            const isB4 = SETTINGS.caseSound === "b4";
            action.on("device.setCaseSound", ({ enabled }) => {
                const on = !!enabled;
                return enqueue({
                    mode: "writeQuery",
                    cmd: isB4 ? 0x2bb4 : 0x2bb1,
                    featureId: isB4 ? 0x10 : null,
                    delayMs: 120,
                    retryDelayMs: 250,
                    sendWrite: () => sendRaw(0x2bb1, [1, 1, on ? 1 : 0]),
                    sendQuery: isB4 ? queryCaseSoundB4 : () => sendRaw(0x2bb1, [2, 0, 3, 0]),
                    matcher: info => info.value === on,
                });
            });
        }
        if (SETTINGS.noisyVolumeBoost) {
            action.on("audio.setNoisyVolumeBoost", ({ enabled }) => {
                const on = !!enabled;
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x2b88,
                    delayMs: 120,
                    retryDelayMs: 250,
                    sendWrite: () => sendRaw(0x2b87, [1, 1, on ? 1 : 0]),
                    sendQuery: () => sendRaw(0x2b88, [1, 0]),
                    matcher: info => info.value === on,
                });
            });
        }
        function regB4Bool(flag, feat, actId, echo) {
            if (!flag) return;
            action.on(actId, ({ enabled }) => {
                const on = !!enabled;
                return enqueue({
                    mode: echo ? "writeEcho" : "writeQuery",
                    cmd: 0x2bb4,
                    featureId: feat,
                    delayMs: echo ? 350 : 120,
                    retryDelayMs: echo ? 0 : 250,
                    sendWrite: () => writeB4Bool(feat, on),
                    sendQuery: () => queryB4Bool(feat),
                    matcher: info => info.value === on,
                });
            });
        }
        regB4Bool(SETTINGS.adaptiveVolume, 0x02, "audio.setAdaptiveVolume", false);
        regB4Bool(SETTINGS.voiceControl, 0x03, "controls.setVoiceControl", false);
        regB4Bool(SETTINGS.singleEarAnc, 0x05, "anc.setSingleEar", false);
        regB4Bool(SETTINGS.dropReminder, 0x07, "device.setDropReminder", false);
        regB4Bool(SETTINGS.windNoise, 0x1d, "anc.setWindNoise", true);

        if (SETTINGS.earTipMaterial) {
            action.on("device.setEarTipMaterial", ({ value }) => {
                const wire = EAR_TIPS[value];
                if (typeof wire !== "number") return { ok: false, error: "unsupported" };
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x2bb4,
                    featureId: 0x08,
                    delayMs: 120,
                    retryDelayMs: 250,
                    sendWrite: () => sendRaw(0x2bb4, [1, 1, 0x08, 2, 1, wire]),
                    sendQuery: () => queryB4Bool(0x08),
                    matcher: info => info.value === value,
                });
            });
        }
        if (SETTINGS.headMotion) {
            action.on("controls.setHeadMotion", ({ enabled }) => {
                const on = !!enabled;
                return enqueue({
                    mode: "writeQuery",
                    cmd: 0x2bb4,
                    featureId: 0x0b,
                    delayMs: 120,
                    retryDelayMs: 250,
                    sendWrite: () => writeB4Bool(0x0b, on),
                    sendQuery: queryHeadMotion,
                    matcher: info => info.enabled === on,
                });
            });
            if (SETTINGS.headMotion === "actions") {
                const regAction = (field, actId, prop) => {
                    action.on(actId, ({ value }) => {
                        const wire = HEAD_ACTIONS[value];
                        if (typeof wire !== "number") return { ok: false, error: "unsupported" };
                        return enqueue({
                            mode: "writeQuery",
                            cmd: 0x2bb4,
                            featureId: 0x0b,
                            delayMs: 120,
                            retryDelayMs: 250,
                            sendWrite: () => sendRaw(0x2bb4, [1, 1, 0x0b, field, 1, wire]),
                            sendQuery: queryHeadMotion,
                            matcher: info => info[prop] === value,
                        });
                    });
                };
                regAction(3, "controls.setHeadNod", "nod");
                regAction(4, "controls.setHeadShake", "shake");
            }
        }
        if (SETTINGS.dualDeviceList) {
            action.on("device.refreshConnectedDevices", () => enqueue({
                mode: "query",
                cmd: 0x2b31,
                sendQuery: () => sendRaw(0x2b31, [1, 0, 0x0d, 1, 0]),
            }));
        }
    }

    // --- Connection lifecycle ---
    function reset() {
        if (initTimer != null) { timers.clearTimeout(initTimer); initTimer = null; }
        if (syncTimer != null) { timers.clearTimeout(syncTimer); syncTimer = null; }
        clearTaskTimers();
        if (active) {
            const done = active;
            active = null;
            done.resolve({ ok: false, error: "disconnect" });
        }
        while (queue.length > 0) {
            const pending = queue.shift();
            pending.resolve({ ok: false, error: "disconnect" });
        }
        buffer = [];
        ready = false;
        ancEnabled = false;
        singleEarbud = false;
        deviceInfoDone = false;
        syncStarted = false;
        eqBands = [0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
        wearState = null;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        if (!HONOR && !RFCOMM_BATTERY) {
            // FreeBuds 3: no RFCOMM battery or ANC readback
            if (ANC) {
                ancEnabled = true;
                state.set("available.anc", true);
            }
            markReadyNow();
            return;
        }
        initTimer = timers.setTimeout(5000, () => runtime.failInit("timeout", "SPP 无有效响应"));
        queryBattery();
        if (ANC && ANC.readback !== false && !ANC.legacy) {
            state.set("available.anc", false);
            if (ancLevelWire) state.set("available.ancLevel", false);
            if (ambLevelWire) state.set("available.ambientLevel", false);
            if (ancLevelWire || ambLevelWire) state.set("available.modeLevel", false);
            if (ANC.honorDepth) state.set("available.ancLevel", false);
            queryNoise();
        }
    });

    // --- Decoders ---
    function decodeHonorMode(x, y) {
        if (singleEarbud) {
            if (x === 1 && y === 0) return { mode: "off", depth: null };
            if (y === 1) return { mode: "anc", depth: null };
            if (y === 2) return { mode: "ambient", depth: null };
            if (x === 0 && y === 0) return { mode: "off", depth: null };
            return null;
        }
        if (x === 1) {
            if (y === 0) return { mode: "off", depth: null };
            if (y >= 0 && y <= 3) return { mode: "anc", depth: HONOR_DEPTHS[y] };
            return null;
        }
        if (y === 1) return { mode: "anc", depth: "deep" };
        if (y === 2) return { mode: "ambient", depth: null };
        if (y === 0) return { mode: "off", depth: null };
        return null;
    }

    function decodeDeviceInfo(map) {
        const code = map[0x02];
        const full = map[0x0a];
        const prefix = map[0x0f];
        const color = map[0x19];
        if (!code || code.length !== 2 || !full || !prefix || !color || color.length !== 1) return false;
        const fullStr = decodeUtf8(full);
        const prefixStr = decodeUtf8(prefix);
        const m = /^([A-Za-z0-9]+)-([0-9A-Fa-f]{6})$/.exec(fullStr);
        if (!m || m[1] !== prefixStr) return false;
        const modelId = m[2].toUpperCase();
        if (modelId === "00000A") return false;
        if (bytesToHex(code) !== modelId.slice(2)) return false;
        const updates = { "device.modelId": modelId, "device.colorway": u8ToHex(color[0]) };
        if (map[0x07] && map[0x07].length > 0) {
            const fw = decodeUtf8(map[0x07]).trim();
            if (fw.length > 0) updates["device.firmwareVersion"] = fw;
        }
        deviceInfoDone = true;
        state.setMany(updates);
        return true;
    }

    function decodeBattery(map) {
        const values = map[0x02];
        const chg = map[0x03];
        const avail = map[0x05];
        if (HONOR) {
            if (!values || values.length !== 3 || !values.some(v => v > 0 && v <= 100)) return false;
            singleEarbud = values[0] === 0 || values[1] === 0;
            ["left", "right", "case"].forEach((k, i) => {
                if (values[i] > 0 && values[i] <= 100) state.set("battery." + k, values[i]);
            });
            if (chg && chg.length === 3) state.set("battery.caseCharging", chg[2] === 1);
            return true;
        }
        if (!values || values.length < 2) return false;
        if (HAS_CASE && values.length < 3) return false;
        const relevant = HAS_CASE ? values.slice(0, 3) : values.slice(0, 2);
        const hasValid = relevant.some(v => v > 0 && v <= 100) || (USES_REPORTED_AVAIL && avail && avail.length >= 2 && relevant.every(v => v >= 0 && v <= 100));
        if (!hasValid) return false;
        const updates = {};
        if (values[0] > 0 && values[0] <= 100) updates["battery.left"] = values[0];
        if (values[1] > 0 && values[1] <= 100) updates["battery.right"] = values[1];
        if (HAS_CASE && values[2] > 0 && values[2] <= 100) updates["battery.case"] = values[2];
        if (chg && chg.length >= 2) {
            updates["battery.leftCharging"] = chg[0] !== 0;
            updates["battery.rightCharging"] = chg[1] !== 0;
            if (HAS_CASE && chg.length >= 3) updates["battery.caseCharging"] = chg[2] !== 0;
        }
        if (USES_REPORTED_AVAIL && avail && avail.length >= 2) {
            updates["device.leftInCase"] = avail[0] === 1;
            updates["device.rightInCase"] = avail[1] === 1;
        }
        state.setMany(updates);
        return true;
    }

    function decodeAnc(map) {
        if (!ANC || !map[0x01] || map[0x01].length !== 2) return null;
        const [x, y] = map[0x01]; // Note: read order is [subMode, mode]
        if (HONOR) {
            const decoded = decodeHonorMode(x, y);
            if (!decoded || HONOR_MODES.indexOf(decoded.mode) < 0) return null;
            ancEnabled = true;
            const u = { "available.anc": true, ancMode: decoded.mode };
            if (ANC.honorDepth) {
                u["available.ancLevel"] = decoded.mode === "anc" && !!decoded.depth;
                if (decoded.depth) u.ancLevel = decoded.depth;
            }
            state.setMany(u);
            return { mode: decoded.mode, ancLevel: decoded.depth, ambientLevel: null };
        }
        const maxModes = ANC.modes || 2;
        if (y >= maxModes) return null;
        const mode = MODE_KEYS[y];
        let ancLevel = null;
        let ambientLevel = null;
        if (mode === "anc" && ancLevelWire) {
            ancLevel = ancLevelByWire[x] || null;
            if (!ancLevel) return null; // Reject invalid submode for this model
        }
        if (mode === "ambient" && ambLevelWire) {
            ambientLevel = ambLevelByWire[x] || (ANC.pro3AmbientFallback && x === 0x02 ? "normal" : null);
        }
        ancEnabled = true;
        const u = { "available.anc": true, ancMode: mode };
        if (ancLevelWire) {
            u["available.ancLevel"] = mode === "anc" && !!ancLevel;
            if (ancLevel) u.ancLevel = ancLevel;
        }
        if (ambLevelWire) {
            u["available.ambientLevel"] = mode === "ambient" && !!ambientLevel;
            if (ambientLevel) u["anc.ambientLevel"] = ambientLevel;
        }
        if (ancLevelWire || ambLevelWire) {
            u["available.modeLevel"] = !!(u["available.ancLevel"] || u["available.ambientLevel"]);
        }
        state.setMany(u);
        return { mode, ancLevel, ambientLevel };
    }

    function decodeEq(map) {
        if (!EQ) return null;
        if (map[0x01] && map[0x01].length === 1 && map[0x01][0] === 0) return null;
        const sel = map[0x02];
        if (!sel || sel.length !== 1) return null;
        const id = sel[0];
        let preset = null;
        if (eqPresetByWire[id]) preset = eqPresetByWire[id];
        else if (eqCurveByWire[id]) preset = eqCurveByWire[id];
        else if ((EQ.custom || EQ.readOnlyCustom) && id >= 0x64 && id <= 0x66) preset = "custom";
        if (!preset) return null;
        const u = { "available.eq": true, "eq.preset": preset };
        let bands = null;
        const curve = map[0x06];
        if (curve && curve.length === 10 && EQ.custom) {
            const scale = EQ.custom.scale || 10;
            bands = [];
            for (let i = 0; i < 10; i++) {
                const v = Math.max(-6, Math.min(6, Math.round(toSigned(curve[i]) / scale)));
                bands.push(v);
                u["eq.band" + i] = v;
            }
            eqBands = bands;
        }
        state.setMany(u);
        return { preset, bands };
    }

    function decodeDualDevices(list) {
        const devices = [];
        let cur = null;
        for (let i = 0; i < list.length; i++) {
            const { tag, val } = list[i];
            if (tag === 0x04 && val.length === 6) {
                if (cur) devices.push(cur);
                cur = { mac: val.map(u8ToHex).join(":"), connected: false, name: "" };
            } else if (tag === 0x05 && val.length >= 1 && cur) {
                cur.connected = val[0] === 1;
            } else if (tag === 0x09 && cur) {
                cur.name = decodeUtf8(val).trim();
            }
        }
        if (cur) devices.push(cur);
        const text = devices.length === 0
            ? "暂无设备"
            : devices.map(d => (d.name || d.mac) + (d.connected ? "（已连接）" : "（已配对）")).join("、");
        state.setMany({ "available.dualDeviceList": true, "device.connectedDevices": text });
        return { count: devices.length, text };
    }

    function decodeB4(parsed) {
        const map = parsed.map;
        const fidBytes = map[0x01];
        if (!fidBytes || fidBytes.length !== 1) return;
        const fid = fidBytes[0];
        const v2 = map[0x02];

        if (fid === 0x18 && SPATIAL) {
            if (!v2 || v2.length !== 1) return;
            const modeKey = reverseMap(SPATIAL_MODES)[v2[0]];
            if (!modeKey) return;
            const u = { "available.spatial": true, "audio.spatial": modeKey };
            let sceneKey = null;
            if (SPATIAL.scene && map[0x03] && map[0x03].length === 1) {
                sceneKey = reverseMap(SPATIAL_SCENES)[map[0x03][0]] || null;
                if (sceneKey) u["audio.spatialScene"] = sceneKey;
            }
            state.setMany(u);
            matchActive(0x2bb4, 0x18, { mode: modeKey, scene: sceneKey });
            return;
        }
        if (!SETTINGS) return;
        if (fid === 0x02 && SETTINGS.adaptiveVolume && v2 && v2.length >= 1) {
            const val = v2[v2.length - 1] !== 0;
            state.set("audio.adaptiveVolume", val);
            matchActive(0x2bb4, 0x02, { value: val });
        } else if (fid === 0x03 && SETTINGS.voiceControl && v2 && v2.length >= 1) {
            const val = v2[0] !== 0;
            state.set("controls.voiceControl", val);
            matchActive(0x2bb4, 0x03, { value: val });
        } else if (fid === 0x05 && SETTINGS.singleEarAnc && v2 && v2.length >= 1) {
            const val = v2[0] !== 0;
            state.set("anc.singleEar", val);
            matchActive(0x2bb4, 0x05, { value: val });
        } else if (fid === 0x07 && SETTINGS.dropReminder && v2 && v2.length >= 1) {
            const val = v2[0] !== 0;
            state.set("device.dropReminder", val);
            matchActive(0x2bb4, 0x07, { value: val });
        } else if (fid === 0x08 && SETTINGS.earTipMaterial && v2 && v2.length >= 1) {
            const key = reverseMap(EAR_TIPS)[v2[v2.length - 1]];
            if (!key) return;
            state.set("device.earTipMaterial", key);
            matchActive(0x2bb4, 0x08, { value: key });
        } else if (fid === 0x0b && SETTINGS.headMotion) {
            const s = parsed.strictByteMap;
            if (!s || s[0x02] == null || (s[0x02] !== 0 && s[0x02] !== 1)) return;
            const enabled = s[0x02] === 1;
            const info = { enabled, nod: null, shake: null };
            const u = { "controls.headMotion": enabled };
            if (SETTINGS.headMotion === "actions") {
                const ha = reverseMap(HEAD_ACTIONS);
                if (s[0x03] != null && ha[s[0x03]]) { info.nod = ha[s[0x03]]; u["controls.headNod"] = info.nod; }
                if (s[0x04] != null && ha[s[0x04]]) { info.shake = ha[s[0x04]]; u["controls.headShake"] = info.shake; }
            }
            state.setMany(u);
            matchActive(0x2bb4, 0x0b, info);
        } else if (fid === 0x10 && SETTINGS.caseSound === "b4" && v2 && v2.length >= 1) {
            const val = v2[0] !== 0;
            state.set("device.caseSound", val);
            matchActive(0x2bb4, 0x10, { value: val });
        } else if (fid === 0x1d && SETTINGS.windNoise && v2 && v2.length === 1 && (v2[0] === 0 || v2[0] === 1)) {
            const val = v2[0] === 1;
            state.set("anc.windNoise", val);
            matchActive(0x2bb4, 0x1d, { value: val });
        }
    }

    function decodeSideGesture(cmd, map, cfg, leftState, rightState) {
        if (!cfg || !cfg.options) return;
        const rev = reverseMap(cfg.options);
        const info = { left: null, right: null };
        const u = {};
        if (map[0x01] && map[0x01].length === 1 && rev[map[0x01][0]]) {
            info.left = rev[map[0x01][0]];
            u[leftState] = info.left;
        }
        if (map[0x02] && map[0x02].length === 1 && rev[map[0x02][0]]) {
            info.right = rev[map[0x02][0]];
            u[rightState] = info.right;
        }
        if (info.left || info.right) {
            state.setMany(u);
            matchActive(cmd, null, info);
        }
    }

    function decodeFrame(frame) {
        if (frame[3] !== 0 && frame[1] !== 0) return;
        const cmd = (frame[4] << 8) | frame[5];
        const parsed = parseTlvs(frame);
        if (!parsed) return;
        const { list, map, strictByteMap } = parsed;

        if (cmd === 0x0107 && DEVICE_INFO) {
            if (decodeDeviceInfo(map)) matchActive(0x0107, null, {});
        } else if ((cmd === 0x0108 || cmd === 0x0127) && (RFCOMM_BATTERY || HONOR)) {
            if (decodeBattery(map)) {
                markReadyNow();
                matchActive(cmd, null, {});
            }
        } else if (cmd === 0x2b2a && ANC && !ANC.legacy) {
            const info = decodeAnc(map);
            if (info) {
                markReadyNow();
                matchActive(0x2b2a, null, info);
            }
        } else if (cmd === 0x2b03 && ANC && !ANC.legacy && !HONOR && ANC.readback !== false) {
            // Mode changed on headset button -> re-read 2B/2A
            if (active && active.cmd === 0x2b2a) {
                queryNoise();
            } else {
                queueQuiet({ mode: "query", cmd: 0x2b2a, sendQuery: queryNoise });
            }
        } else if (cmd === 0x2b4a && EQ) {
            const info = decodeEq(map);
            if (info) matchActive(0x2b4a, null, info);
        } else if (cmd === 0x2bb4) {
            decodeB4(parsed);
        } else if (cmd === 0x0120 && GESTURES) {
            if (GESTURES.doubleTapToggle) {
                const l = map[0x01]?.[0];
                const r = map[0x02]?.[0];
                if (l != null || r != null) {
                    const toggle = l === 1 || r === 1;
                    state.set("controls.doubleTapEnabled", toggle);
                    matchActive(0x0120, null, { toggle });
                }
            } else {
                decodeSideGesture(0x0120, map, GESTURES.doubleTap, "controls.leftDoubleTap", "controls.rightDoubleTap");
            }
        } else if (cmd === 0x0126 && GESTURES) {
            decodeSideGesture(0x0126, map, GESTURES.tripleTap, "controls.leftTripleTap", "controls.rightTripleTap");
        } else if (cmd === 0x2b17 && GESTURES) {
            decodeSideGesture(0x2b17, map, GESTURES.longPress, "controls.leftLongPress", "controls.rightLongPress");
        } else if (cmd === 0x2b1f && GESTURES) {
            if (GESTURES.swipeToggle) {
                const l = map[0x01]?.[0];
                const r = map[0x02]?.[0];
                if (l != null || r != null) {
                    const toggle = l === 0 || r === 0;
                    state.set("controls.swipeVolume", toggle);
                    matchActive(0x2b1f, null, { toggle });
                }
            } else {
                decodeSideGesture(0x2b1f, map, GESTURES.swipe, "controls.leftSwipe", "controls.rightSwipe");
            }
        } else if (cmd === 0x2b93 && GESTURES && GESTURES.pinch) {
            if (!strictByteMap) return;
            const slot = strictByteMap[0x01];
            const ctx = strictByteMap[0x02];
            const l = strictByteMap[0x03];
            const r = strictByteMap[0x04];
            if (slot == null || ctx == null || l == null || r == null) return;
            const slots = GESTURES.pinch.slots || [];
            for (let i = 0; i < slots.length; i++) {
                const def = PINCH_DEFS[slots[i]];
                if (def && def.slot === slot && def.ctx === ctx) {
                    const lValid = l === def.on || l === 0xff;
                    const rValid = r === def.on || r === 0xff;
                    if (!lValid || !rValid) return;
                    const enabled = l === def.on || r === def.on;
                    state.set(def.state, enabled);
                    matchActive(0x2b93, null, { slotKey: ctx + ":" + slot, enabled });
                    return;
                }
            }
        } else if (SETTINGS) {
            if (cmd === 0x2b11 && SETTINGS.wear && strictByteMap && (strictByteMap[0x01] === 0 || strictByteMap[0x01] === 1)) {
                wearState = strictByteMap[0x01] === 1;
                state.set("wear.autoPause", wearState);
                matchActive(0x2b11, null, { value: wearState });
            } else if (cmd === 0x2b6c && SETTINGS.lowLatency === "rw" && map[0x02]?.length === 1 && (map[0x02][0] === 0 || map[0x02][0] === 1)) {
                const val = map[0x02][0] === 1;
                state.set("audio.lowLatency", val);
                matchActive(0x2b6c, null, { value: val });
            } else if (cmd === 0x2ba3 && SETTINGS.hdAudio && map[0x02]?.length === 1 && (map[0x02][0] === 0 || map[0x02][0] === 1)) {
                const val = map[0x02][0] === 1;
                state.set("audio.upscaling", val);
                matchActive(0x2ba3, null, { value: val });
            } else if (cmd === 0x2b2f && SETTINGS.autoSwitch && strictByteMap && (strictByteMap[0x01] === 0 || strictByteMap[0x01] === 1)) {
                const val = strictByteMap[0x01] === 1;
                state.set("audio.multipoint", val);
                matchActive(0x2b2f, null, { value: val });
            } else if (cmd === 0x2bb1 && SETTINGS.caseSound === "b1" && map[0x02]?.length === 1 && (map[0x02][0] === 0 || map[0x02][0] === 1)) {
                const val = map[0x02][0] === 1;
                state.set("device.caseSound", val);
                matchActive(0x2bb1, null, { value: val });
            } else if (cmd === 0x2b88 && SETTINGS.noisyVolumeBoost && strictByteMap && (strictByteMap[0x01] === 0 || strictByteMap[0x01] === 1)) {
                const val = strictByteMap[0x01] === 1;
                state.set("audio.noisyVolumeBoost", val);
                matchActive(0x2b88, null, { value: val });
            } else if (cmd === 0x2b31 && SETTINGS.dualDeviceList) {
                const info = decodeDualDevices(list);
                matchActive(0x2b31, null, info);
            }
        }
    }

    transport.onBytes("default", chunk => {
        for (let k = 0; k < chunk.length; k++) buffer.push(chunk[k]);
        if (buffer.length > MAX_BUFFER) buffer = buffer.slice(buffer.length - MAX_BUFFER);
        let i = 0;
        while (buffer.length - i >= 4) {
            if (buffer[i] !== 0x5a) { i++; continue; }
            let length = -1;
            if (buffer[i + 3] === 0) {
                length = (buffer[i + 1] << 8) | buffer[i + 2];
            } else if (buffer[i + 1] === 0) {
                length = buffer[i + 2] | (buffer[i + 3] << 8);
            } else {
                i++;
                continue;
            }
            if (length < 3 || length > 4091) { i++; continue; }
            const end = i + 3 + length;
            if (end + 2 > buffer.length) break;
            const frame = buffer.slice(i, end);
            if (crc16(frame) !== ((buffer[end] << 8) | buffer[end + 1])) {
                i++;
                continue;
            }
            if (length >= 4) decodeFrame(frame);
            i = end + 2;
        }
        buffer = buffer.slice(i);
    });
})();
