// SPDX-License-Identifier: GPL-3.0-only
// AKG N5 Hybrid QuickJS sandbox driver (Airoha RACE over Classic RFCOMM SPP).
// Verified against AKG Headphones 3.5.20 protocol analysis and real AKG N5 Hybrid hardware.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;

    const HDR = 6;
    const MODE_PAYLOADS = {
        关闭: [0x00, 0x0b],
        降噪: [0x00, 0x0a, 0x01, 0x00],
        环境声: [0x00, 0x0a, 0x0a, 0x04],
        对话: [0x00, 0x0a, 0x09, 0x04],
    };
    const SPATIAL_MODES = { 音乐: 1, 电影: 2, 游戏: 3 };
    const SPATIAL_REV = { 1: "音乐", 2: "电影", 3: "游戏" };
    const TALK_TIMES = { "5 秒": 5, "15 秒": 15, "20 秒": 20 };
    const TALK_REV = { 5: "5 秒", 15: "15 秒", 20: "20 秒" };
    const AWARE_LEVELS = { 低: 1, 中: 2, 高: 3 };
    const AWARE_REV = { 1: "低", 2: "中", 3: "高" };
    const GESTURE_KEY = [0xd6, 0xf2];
    const GESTURE_ACTIONS = {
        无: [0x000000],
        环境声音: [0x01f026, 0x02f006, 0x040020, 0x010023, 0x040023, 0x030090],
        播放控制: [0x010053, 0x010055, 0x02005a, 0x03005b, 0x040020, 0x010023, 0x040023],
        音量控制: [0x01000a, 0x02000b, 0x040020, 0x010023, 0x040023],
    };

    function pkt(cmd, payload = []) {
        const len = payload.length + 2;
        return [0x05, 0x5a, len & 0xff, (len >> 8) & 0xff, cmd & 0xff, (cmd >> 8) & 0xff, ...payload];
    }

    function peerWrap(cmd, payload = []) {
        return pkt(0x0d01, [0x05, 0x06, ...pkt(cmd, payload)]);
    }

    function decodeAscii(bytes, start, end) {
        let out = "";
        for (let i = start; i < end && i < bytes.length; i++) {
            const b = bytes[i];
            if (b === 0) break;
            if (b >= 32 && b < 127) out += String.fromCharCode(b);
        }
        return out.trim();
    }

    function classifyGesture(f) {
        if (f.length < 8) return null;
        const dataLen = f[6] | (f[7] << 8);
        if (dataLen !== f.length - 8 || f.length % 8 !== 0) return null;
        const codes = [];
        for (let i = 8; i < f.length; i += 8) {
            if (f[i + 1] !== 0x7e) return null;
            if ((f[i + 4] | f[i + 5] | f[i + 6] | f[i + 7]) !== 0) return null;
            codes.push((f[i] << 16) | f[i + 2] | (f[i + 3] << 8));
        }
        const sorted = codes.slice().sort((a, b) => a - b);
        const eq = (arr) => {
            const s = arr.slice().sort((a, b) => a - b);
            return s.length === sorted.length && s.every((v, idx) => v === sorted[idx]);
        };
        if (eq(GESTURE_ACTIONS["无"])) return "无";
        if (eq(GESTURE_ACTIONS["播放控制"])) return "播放控制";
        if (eq(GESTURE_ACTIONS["音量控制"])) return "音量控制";
        for (let k = 0; k < 4; k++) {
            const amb = [0x01f026 + k, 0x02f006, 0x040020, 0x010023, 0x040023, 0x030090];
            if (eq(amb)) return "环境声音";
        }
        return null;
    }

    function encodeGesturePayload(mode) {
        const list = GESTURE_ACTIONS[mode];
        if (!list) return null;
        const out = [GESTURE_KEY[0], GESTURE_KEY[1]];
        for (const a of list) {
            out.push((a >> 16) & 0xff, 0x7e, a & 0xff, (a >> 8) & 0xff, 0, 0, 0, 0);
        }
        return out;
    }

    let queue = [];
    let pacing = null;
    let buffer = [];
    let initTimer = null;
    let pending = null;
    let ready = false;
    let ancEnabled = false;

    // Live runtime caches (cleared on every disconnect, never hardcoded).
    let agentIsRight = null;
    let roleBat = [null, null];
    let roleChg = [null, null];
    let roleWear = [null, null];
    let curMode = null;
    let curAncLevel = null;
    let curAmbLevel = null;
    let curSpatialOn = false;
    let curSpatialMode = 1;
    let curTalkOn = false;
    let curTalkTime = 15;
    let curAwareOn = false;
    let curAwareLevel = 2;
    let curPromptEn = null;
    let curPromptIdx = null;
    let curHiRes = null;
    let dongleQueried = false;

    function drain() {
        if (!queue.length) {
            pacing = null;
            return;
        }
        const frame = queue.shift();
        transport.send("default", new Uint8Array(frame));
        pacing = queue.length ? timers.setTimeout(60, drain) : null;
    }

    function enqueue(frames) {
        for (const f of frames) queue.push(f);
        if (pacing == null) drain();
    }

    function clearQueue() {
        queue = [];
        if (pacing != null) {
            timers.clearTimeout(pacing);
            pacing = null;
        }
    }

    let retryTimers = [];
    function clearRetries() {
        for (const t of retryTimers) timers.clearTimeout(t);
        retryTimers = [];
    }
    function scheduleReads(delays, frame) {
        clearRetries();
        for (const ms of delays) {
            retryTimers.push(timers.setTimeout(ms, () => {
                if (pending) enqueue([frame]);
            }));
        }
    }

    function finish(error) {
        if (!pending) return;
        const p = pending;
        pending = null;
        clearRetries();
        clearQueue();
        if (p.timer != null) timers.clearTimeout(p.timer);
        p.resolve(error ? { ok: false, error } : { ok: true });
    }

    function request(kind, transmit, matcher, timeoutMs = 2600, supersedeSame = false) {
        if (!ready) return { ok: false, error: "设备尚未就绪，请稍候" };
        if (pending) {
            if (supersedeSame && pending.kind === kind) {
                finish("已被新操作替代");
            } else {
                return { ok: false, error: "上一个操作正在执行，请稍候" };
            }
        }
        return new Promise((resolve) => {
            pending = {
                kind,
                matcher,
                resolve,
                timer: timers.setTimeout(timeoutMs, () => finish("操作超时，请确认耳机已佩戴并保持连接")),
            };
            transmit();
        });
    }

    function markReadyIfNeeded() {
        if (!ready) {
            ready = true;
            if (initTimer != null) {
                timers.clearTimeout(initTimer);
                initTimer = null;
            }
            runtime.markReady();
        }
    }

    function publishRoleMapped() {
        if (agentIsRight == null) return;
        const leftRole = agentIsRight ? 1 : 0;
        const rightRole = agentIsRight ? 0 : 1;
        const patch = {};
        if (roleBat[leftRole] != null) patch["battery.left"] = roleBat[leftRole];
        if (roleBat[rightRole] != null) patch["battery.right"] = roleBat[rightRole];
        if (roleChg[leftRole] != null) patch["battery.leftCharging"] = roleChg[leftRole];
        if (roleChg[rightRole] != null) patch["battery.rightCharging"] = roleChg[rightRole];
        if (roleWear[leftRole] != null) patch["wear.left"] = roleWear[leftRole];
        if (roleWear[rightRole] != null) patch["wear.right"] = roleWear[rightRole];
        if (roleWear[leftRole] != null && roleWear[rightRole] != null) {
            patch["wear.both"] = !!(roleWear[leftRole] && roleWear[rightRole]);
        }
        if (Object.keys(patch).length) state.setMany(patch);
    }

    function publishVoicePrompt() {
        if (curPromptEn == null) return;
        if (curPromptEn === 0) {
            state.set("device.voicePrompt", "关闭");
            notify("voicePrompt", "关闭");
        } else if (curPromptIdx != null) {
            const val = curPromptIdx === 255 ? "提示音" : "语音";
            state.set("device.voicePrompt", val);
            notify("voicePrompt", val);
        }
    }

    function notify(kind, data) {
        if (!pending || pending.kind !== kind) return;
        if (pending.matcher && !pending.matcher(data)) return;
        finish();
    }

    function failIfPending(kind, reason) {
        if (pending && pending.kind === kind) finish(reason);
    }

    function queryCore() {
        enqueue([
            pkt(0x0cd4),
            pkt(0x0901, [0x05, 0x00]),
            pkt(0x0cd6, [0x00]),
            pkt(0x0cd6, [0x01]),
            pkt(0x000b),
            pkt(0x0009, [0x00]),
            pkt(0x0009, [0x01]),
            pkt(0x000c, [0x00]),
            pkt(0x000c, [0x01]),
        ]);
    }

    function queryExtended() {
        enqueue([
            pkt(0x0e26, [0x00, 0x0d, 0x00, 0x00]),
            pkt(0x0075),
            pkt(0x0013),
            pkt(0x0060),
            pkt(0x0058),
            pkt(0x0014),
            pkt(0x2c83, [0x02, 0x00]),
            pkt(0x0051),
            pkt(0x2c83, [0x07, 0x00]),
            pkt(0x2c83, [0x06, 0x00]),
            pkt(0x0032),
            pkt(0x0901, [0x01, 0x00]),
            pkt(0x2c83, [0x09, 0x00]),
            pkt(0x1c07, [0x00]),
            pkt(0x0a0c, [0x03, 0xf3, 0xe8, 0x03]),
            pkt(0x3100, [0x04]),
            pkt(0x0a00, [GESTURE_KEY[0], GESTURE_KEY[1], 100, 0]),
            peerWrap(0x0a00, [GESTURE_KEY[0], GESTURE_KEY[1], 100, 0]),
        ]);
    }

    function handleGestureReply(isPeer, f) {
        const mode = classifyGesture(f);
        if (!mode || agentIsRight == null) return;
        const isRight = isPeer ? !agentIsRight : agentIsRight;
        const key = isRight ? "controls.rightMode" : "controls.leftMode";
        state.set(key, mode);
        notify(isRight ? "gestureRight" : "gestureLeft", mode);
    }

    function decode(f) {
        if (f.length < HDR) return;
        const type = f[1];
        const id = f[4] | (f[5] << 8);

        // Peer-forwarded RACE response (0x0D01, type 0x5D, [0x05, 0x06, inner...])
        if (id === 0x0d01 && type === 0x5d && f.length >= 14 && f[6] === 0x05 && f[7] === 0x06) {
            const inner = f.slice(8);
            const innerId = inner[4] | (inner[5] << 8);
            if (innerId === 0x0a00) {
                handleGestureReply(true, inner);
            } else if (innerId === 0x0a01 && inner.length >= 7 && inner[6] !== 0) {
                failIfPending("gestureLeft", "耳机拒绝了该设置");
                failIfPending("gestureRight", "耳机拒绝了该设置");
            }
            return;
        }

        // Agent channel (0x0CD4)
        if (id === 0x0cd4 && type === 0x5b && f.length >= 8 && f[6] === 0 && f[7] <= 1) {
            agentIsRight = f[7] === 1;
            publishRoleMapped();
            return;
        }

        // Earbud battery (0x0CD6)
        if (id === 0x0cd6 && type === 0x5d && f.length >= 9 && f[6] === 0 && f[7] <= 1 && f[8] <= 100) {
            roleBat[f[7]] = f[8];
            publishRoleMapped();
            markReadyIfNeeded();
            notify("battery", true);
            return;
        }

        // Case battery (0x000B)
        if (id === 0x000b && type === 0x5d && f.length >= 8 && f[6] === 0 && f[7] <= 100) {
            state.set("battery.case", f[7]);
            markReadyIfNeeded();
            notify("battery", true);
            return;
        }

        // Charging state (0x0009)
        if (id === 0x0009 && type === 0x5d && f.length >= 9 && f[6] === 0 && f[7] <= 1 && f[8] <= 1) {
            roleChg[f[7]] = f[8] === 1;
            publishRoleMapped();
            return;
        }

        // Wear detection (0x000C)
        if (id === 0x000c && type === 0x5d && f.length >= 9 && f[6] === 0 && f[7] <= 1 && f[8] <= 1) {
            roleWear[f[7]] = f[8] === 1;
            publishRoleMapped();
            return;
        }

        // ANC mode & level (0x0901 [5, 0]) and voice prompt enable (0x0901 [1, 0])
        if (id === 0x0901 && type === 0x5b) {
            if (f.length >= 12 && f[6] === 0x05 && f[7] === 0x00) {
                if (f[8] !== 0) {
                    failIfPending("noise", "状态回读异常");
                    return;
                }
                let mode = null;
                if (f[9] === 0) mode = "关闭";
                else if (f[9] >= 1 && f[9] <= 4) mode = "降噪";
                else if (f[9] === 10) mode = "环境声";
                else if (f[9] === 9) mode = "对话";
                if (!mode) return;
                const rawLv = f[10] | (f[11] << 8);
                const level = rawLv >= 1 && rawLv <= 7 ? rawLv : null;
                curMode = mode;
                ancEnabled = true;
                const patch = { "available.anc": true, ancMode: mode };
                if (mode === "降噪" && level != null) {
                    curAncLevel = level;
                    patch.ancLevel = level;
                } else if (mode === "环境声" && level != null) {
                    curAmbLevel = level;
                    patch["anc.ambientLevel"] = level;
                }
                state.setMany(patch);
                markReadyIfNeeded();
                notify("noise", { mode, level });
                return;
            }
            if (f.length >= 10 && f[6] === 0x01 && f[7] === 0x00 && f[8] === 0x00 && f[9] <= 1) {
                curPromptEn = f[9];
                publishVoicePrompt();
                return;
            }
        }

        // 0x0E06 ACK alone does not prove final ANC mode; wait for spaced 0x0901 / 0x0E26 readback.
        if (id === 0x0e06 && type === 0x5b) {
            return;
        }

        // Adaptive ANC & Auto Compensation (0x0E26)
        if (id === 0x0e26 && type === 0x5b && f.length >= 9 && f[6] === 0 && f[7] === 0x0d) {
            const patch = {};
            let adaptive = null;
            let comp = null;
            if (f[8] <= 2) {
                adaptive = f[8] === 1;
                patch["anc.adaptive"] = adaptive;
            }
            if (f.length > 14 && f[14] <= 1) {
                comp = f[14] === 0;
                patch["anc.autoComp"] = comp;
            }
            if (Object.keys(patch).length) state.setMany(patch);
            if (adaptive != null) notify("adaptive", adaptive);
            if (comp != null) notify("autoComp", comp);
            return;
        }

        // Spatial audio (0x0013)
        if (id === 0x0013 && (type === 0x5d || type === 0x5b) && f.length >= 9 && f[6] === 0 && f[7] <= 1) {
            curSpatialOn = f[7] === 1;
            const patch = { "audio.spatial": curSpatialOn };
            if (SPATIAL_REV[f[8]]) {
                curSpatialMode = f[8];
                patch["audio.spatialMode"] = SPATIAL_REV[f[8]];
            }
            state.setMany(patch);
            notify("spatial", { on: curSpatialOn, mode: SPATIAL_REV[f[8]] });
            return;
        }

        // Smart Talk (0x0060)
        if (id === 0x0060 && (type === 0x5b || type === 0x5d) && f.length >= 9 && f[6] === 0 && f[7] <= 1) {
            curTalkOn = f[7] === 1;
            const patch = { "audio.smartTalk": curTalkOn };
            if (TALK_REV[f[8]]) {
                curTalkTime = f[8];
                patch["audio.smartTalkTime"] = TALK_REV[f[8]];
            }
            state.setMany(patch);
            notify("smartTalk", { on: curTalkOn, time: TALK_REV[f[8]] });
            return;
        }

        // Low-Volume EQ (0x0058)
        if (id === 0x0058 && type === 0x5b && f.length >= 8 && f[6] === 0 && f[7] <= 1) {
            const on = f[7] === 1;
            state.set("audio.lowVolEq", on);
            notify("lowVolEq", on);
            return;
        }

        // Hi-Res (0x0075)
        if (id === 0x0075 && type === 0x5b && f.length >= 8 && f[6] === 0 && f[7] <= 1) {
            curHiRes = f[7] === 1;
            state.set("audio.upscaling", curHiRes);
            notify("upscaling", curHiRes);
            return;
        }

        // Volume Limit / Safe Sound (0x0014)
        if (id === 0x0014 && type === 0x5b && f.length >= 8 && f[6] === 0 && f[7] <= 1) {
            const on = f[7] === 1;
            state.set("audio.volumeLimit", on);
            notify("volumeLimit", on);
            return;
        }

        // Call Limiter (0x0051)
        if (id === 0x0051 && type === 0x5b && f.length >= 8 && f[6] === 0 && f[7] <= 1) {
            const on = f[7] === 1;
            state.set("call.limiter", on);
            notify("callLimiter", on);
            return;
        }

        // Private Call (0x0032)
        if (id === 0x0032 && type === 0x5b && f.length >= 8 && f[6] === 0 && f[7] <= 1) {
            const on = f[7] === 1;
            state.set("call.privateMode", on);
            notify("privateCall", on);
            return;
        }

        // Sub-module queries (0x2C83): 2=autoPause, 6=voiceAwareLevel, 7=voiceAware, 9=voicePromptIndex
        if (id === 0x2c83 && type === 0x5b && f.length >= 10 && f[6] === 0 && f[8] === 0) {
            const sub = f[7];
            if (sub === 0x02 && f[9] <= 1) {
                const on = f[9] === 1;
                state.set("wear.autoPause", on);
                notify("autoPause", on);
            } else if (sub === 0x07 && f[9] <= 1) {
                curAwareOn = f[9] === 1;
                state.set("call.voiceAware", curAwareOn);
                notify("voiceAware", { on: curAwareOn, level: AWARE_REV[curAwareLevel] });
            } else if (sub === 0x06 && f.length >= 11 && f[10] === 0 && AWARE_REV[f[9]]) {
                curAwareLevel = f[9];
                state.set("call.voiceAwareLevel", AWARE_REV[f[9]]);
                notify("voiceAware", { on: curAwareOn, level: AWARE_REV[f[9]] });
            } else if (sub === 0x09) {
                curPromptIdx = f[9];
                publishVoicePrompt();
            }
            return;
        }

        // Firmware version (0x1C07, live readback)
        if (id === 0x1c07 && type === 0x5d && f.length >= 10 && f[6] === 0 && f[7] === 0) {
            const fw = decodeAscii(f, 9, f.length);
            if (fw && /^[A-Za-z0-9._-]+$/.test(fw)) state.set("device.firmwareVersion", fw);
            return;
        }

        // Serial number (0x0A0C, live readback)
        if (id === 0x0a0c && type === 0x5b && f.length >= 17) {
            const snLen = f[15];
            if (snLen > 0 && 16 + snLen <= f.length) {
                const sn = decodeAscii(f, 16, 16 + snLen);
                if (sn) state.set("device.serialNumber", sn);
            }
            return;
        }

        // Dongle handle (0x3100) -> Dongle firmware (0x3101, live readback)
        if (id === 0x3100 && type === 0x5b && f.length >= 8 && f[6] === 0 && !dongleQueried) {
            dongleQueried = true;
            const handleId = f.length >= 9 ? f[8] : f[7];
            enqueue([pkt(0x3101, [handleId, 0x05])]);
            return;
        }
        if (id === 0x3101 && type === 0x5d && f.length >= 12 && f[7] === 0x05 && f[8] === 0) {
            const dfw = decodeAscii(f, 11, f.length);
            if (dfw) state.set("device.dongleFirmware", dfw);
            return;
        }

        // Agent gesture read (0x0A00)
        if (id === 0x0a00 && type === 0x5b) {
            handleGestureReply(false, f);
            return;
        }

        // FindMe ACK (0x2C01)
        if (id === 0x2c01 && f.length >= 6) {
            notify("findMe", true);
            return;
        }
    }

    // ---- Standard & Extended Actions (with readback verification) ----

    action.on("battery.refresh", () => request("battery", queryCore));
    action.on("anc.refresh", () => request("noise", () => enqueue([pkt(0x0901, [0x05, 0x00])])));

    action.on("anc.setMode", ({ mode }) => {
        if (!ancEnabled || !MODE_PAYLOADS[mode]) return { ok: false, error: "当前模式不支持该操作" };
        return request(
            "noise",
            () => {
                enqueue([pkt(0x0e06, MODE_PAYLOADS[mode]), pkt(0x0901, [0x05, 0x00])]);
                scheduleReads([200, 480, 820, 1250, 1750, 2300], pkt(0x0901, [0x05, 0x00]));
            },
            (info) => info.mode === mode,
            3200,
            true
        );
    });

    action.on("anc.setLevel", ({ value }) => {
        const lv = Math.round(value);
        if (!ancEnabled || lv < 1 || lv > 7) return { ok: false, error: "参数超出范围" };
        const frames = [];
        if (curMode !== "降噪") frames.push(pkt(0x0e06, MODE_PAYLOADS["降噪"]));
        frames.push(pkt(0x0e06, [0x00, 0x1e, lv, 0x00]), pkt(0x0901, [0x05, 0x00]));
        return request("noise", () => {
            enqueue(frames);
            scheduleReads([220, 560, 1000, 1550, 2150], pkt(0x0901, [0x05, 0x00]));
        }, (info) => info.mode === "降噪" && info.level === lv, 3200, true);
    });

    action.on("anc.setAmbientLevel", ({ value }) => {
        const lv = Math.round(value);
        if (!ancEnabled || lv < 1 || lv > 7) return { ok: false, error: "参数超出范围" };
        const frames = [];
        if (curMode !== "环境声") frames.push(pkt(0x0e06, MODE_PAYLOADS["环境声"]));
        frames.push(pkt(0x0e06, [0x00, 0x1e, lv, 0x00]), pkt(0x0901, [0x05, 0x00]));
        return request("noise", () => {
            enqueue(frames);
            scheduleReads([220, 560, 1000, 1550, 2150], pkt(0x0901, [0x05, 0x00]));
        }, (info) => info.mode === "环境声" && info.level === lv, 3200, true);
    });

    action.on("anc.setAdaptive", ({ enabled }) => {
        if (curMode !== "降噪") return { ok: false, error: "请先切换到降噪模式" };
        const want = !!enabled;
        const payload = want
            ? [0x00, 0x0a, 0x01, 0x05, 0x01, 0x00, 0x01, 0x01, 0x00, 0x02, 0x08, 0x00, 0x00, 0x00, 0x00]
            : [0x00, 0x0a, 0x01, 0x00];
        return request(
            "adaptive",
            () => {
                enqueue([pkt(0x0e06, payload), pkt(0x0e26, [0x00, 0x0d, 0x00, 0x00])]);
                scheduleReads([350, 850, 1500, 2200], pkt(0x0e26, [0x00, 0x0d, 0x00, 0x00]));
            },
            (actual) => actual === want,
            3600
        );
    });

    action.on("anc.setAutoComp", ({ enabled }) => {
        if (curMode !== "降噪") return { ok: false, error: "请先切换到降噪模式" };
        const want = !!enabled;
        return request(
            "autoComp",
            () => {
                enqueue([pkt(0x0e13, [0x05, want ? 0x00 : 0x01]), pkt(0x0e26, [0x00, 0x0d, 0x00, 0x00])]);
                scheduleReads([350, 850, 1500, 2200], pkt(0x0e26, [0x00, 0x0d, 0x00, 0x00]));
            },
            (actual) => actual === want,
            3200
        );
    });

    action.on("audio.setSpatial", ({ enabled }) => {
        if (curHiRes === true) return { ok: false, error: "已开启 Hi-Res 高清音频，暂不支持此功能" };
        const want = !!enabled;
        return request(
            "spatial",
            () => enqueue([pkt(0x0012, [want ? 1 : 0, curSpatialMode]), pkt(0x0013)]),
            (info) => info.on === want
        );
    });

    action.on("audio.setSpatialMode", ({ mode }) => {
        if (curHiRes === true || !SPATIAL_MODES[mode]) return { ok: false, error: "当前模式不支持该操作" };
        return request(
            "spatial",
            () => enqueue([pkt(0x0012, [1, SPATIAL_MODES[mode]]), pkt(0x0013)]),
            (info) => info.on === true && info.mode === mode
        );
    });

    action.on("audio.setLowVolEq", ({ enabled }) => {
        if (curHiRes === true) return { ok: false, error: "已开启 Hi-Res 高清音频，暂不支持此功能" };
        const want = !!enabled;
        return request("lowVolEq", () => enqueue([pkt(0x0059, [want ? 1 : 0]), pkt(0x0058)]), (v) => v === want);
    });

    action.on("audio.setUpscaling", ({ enabled }) => {
        const want = !!enabled;
        return request("upscaling", () => enqueue([pkt(0x0076, [want ? 1 : 0]), pkt(0x0075)]), (v) => v === want);
    });

    action.on("audio.setSmartTalk", ({ enabled }) => {
        const want = !!enabled;
        return request(
            "smartTalk",
            () => enqueue([pkt(0x0061, [want ? 1 : 0, curTalkTime]), pkt(0x0060)]),
            (info) => info.on === want
        );
    });

    action.on("audio.setSmartTalkTime", ({ mode }) => {
        if (!TALK_TIMES[mode]) return { ok: false, error: "当前模式不支持该操作" };
        return request(
            "smartTalk",
            () => enqueue([pkt(0x0061, [1, TALK_TIMES[mode]]), pkt(0x0060)]),
            (info) => info.on === true && info.time === mode
        );
    });

    action.on("audio.setVolumeLimit", ({ enabled }) => {
        const want = !!enabled;
        return request("volumeLimit", () => enqueue([pkt(0x0015, [want ? 1 : 0]), pkt(0x0014)]), (v) => v === want);
    });

    action.on("wear.setAutoPause", ({ enabled }) => {
        const want = !!enabled;
        return request(
            "autoPause",
            () => enqueue([pkt(0x2c82, [0x02, 0x00, want ? 1 : 0]), pkt(0x2c83, [0x02, 0x00])]),
            (v) => v === want
        );
    });

    action.on("call.setVoiceAware", ({ enabled }) => {
        const want = !!enabled;
        const frames = [pkt(0x2c82, [0x07, 0x00, want ? 1 : 0])];
        if (want) frames.push(pkt(0x2c82, [0x06, 0x00, curAwareLevel, 0x00]));
        frames.push(pkt(0x2c83, [0x07, 0x00]));
        return request("voiceAware", () => enqueue(frames), (info) => info.on === want);
    });

    action.on("call.setVoiceAwareLevel", ({ mode }) => {
        if (!AWARE_LEVELS[mode]) return { ok: false, error: "当前模式不支持该操作" };
        const lv = AWARE_LEVELS[mode];
        return request(
            "voiceAware",
            () => enqueue([pkt(0x2c82, [0x07, 0x00, 1]), pkt(0x2c82, [0x06, 0x00, lv, 0x00]), pkt(0x2c83, [0x06, 0x00])]),
            (info) => info.level === mode
        );
    });

    action.on("call.setPrivateMode", ({ enabled }) => {
        const want = !!enabled;
        return request("privateCall", () => enqueue([pkt(0x0033, [want ? 1 : 0]), pkt(0x0032)]), (v) => v === want);
    });

    action.on("call.setLimiter", ({ enabled }) => {
        const want = !!enabled;
        return request("callLimiter", () => enqueue([pkt(0x0050, [want ? 1 : 0]), pkt(0x0051)]), (v) => v === want);
    });

    action.on("device.setVoicePrompt", ({ mode }) => {
        if (!["关闭", "语音", "提示音"].includes(mode)) return { ok: false, error: "当前模式不支持该操作" };
        const frames = [];
        if (mode !== "关闭") frames.push(pkt(0x2c82, [0x09, 0x00, mode === "提示音" ? 0xff : 0x00]));
        frames.push(pkt(0x0900, [0x01, 0x00, mode === "关闭" ? 0 : 1]), pkt(0x0901, [0x01, 0x00]), pkt(0x2c83, [0x09, 0x00]));
        return request("voicePrompt", () => enqueue(frames), (v) => v === mode);
    });

    function setGesture(sideIsRight, mode) {
        if (agentIsRight == null) return { ok: false, error: "正在识别左右耳声道，请稍后重试" };
        const payload = encodeGesturePayload(mode);
        if (!payload) return { ok: false, error: "当前模式不支持该操作" };
        const isPeer = sideIsRight !== agentIsRight;
        const wrap = (c, p) => (isPeer ? peerWrap(c, p) : pkt(c, p));
        return request(
            sideIsRight ? "gestureRight" : "gestureLeft",
            () => enqueue([
                wrap(0x0a01, payload),
                wrap(0x0a09, GESTURE_KEY),
                wrap(0x0a00, [GESTURE_KEY[0], GESTURE_KEY[1], 100, 0]),
            ]),
            (actual) => actual === mode,
            3200
        );
    }
    action.on("controls.setLeftMode", ({ mode }) => setGesture(false, mode));
    action.on("controls.setRightMode", ({ mode }) => setGesture(true, mode));

    function ringEar(target) {
        if (agentIsRight == null) return { ok: false, error: "正在读取佩戴状态，请稍后重试" };
        const leftRole = agentIsRight ? 1 : 0;
        const rightRole = agentIsRight ? 0 : 1;
        if (roleWear[leftRole] !== false || roleWear[rightRole] !== false) {
            return { ok: false, error: "请先摘下双耳后再查找耳机" };
        }
        return request("findMe", () => enqueue([pkt(0x2c01, [0x01, 0x01, target])]));
    }
    action.on("device.findLeft", () => ringEar(0));
    action.on("device.findRight", () => ringEar(1));
    action.on("device.stopFind", () => request("findMe", () => enqueue([pkt(0x2c01, [0x00, 0x00, 0x00]), pkt(0x2c01, [0x00, 0x00, 0x01])])));

    // ---- Lifecycle & Stream Deframing ----

    function reset() {
        clearRetries();
        clearQueue();
        if (initTimer != null) {
            timers.clearTimeout(initTimer);
            initTimer = null;
        }
        finish("蓝牙连接已断开");
        buffer = [];
        ready = false;
        ancEnabled = false;
        agentIsRight = null;
        roleBat = [null, null];
        roleChg = [null, null];
        roleWear = [null, null];
        curMode = null;
        curAncLevel = null;
        curAmbLevel = null;
        curHiRes = null;
        curPromptEn = null;
        curPromptIdx = null;
        dongleQueried = false;
    }

    transport.onDisconnected(reset);

    transport.onConnected(() => {
        reset();
        initTimer = timers.setTimeout(6000, () => runtime.failInit("timeout", "AKG N5 Hybrid 无有效控制响应"));
        state.set("available.anc", false);
        queryCore();
        queryExtended();
    });

    function frameSize(b, i) {
        const size = 4 + (b[i + 2] | (b[i + 3] << 8));
        return b[i] === 0x05 && [0x5a, 0x5b, 0x5c, 0x5d].includes(b[i + 1]) && size >= HDR && size <= 1024 ? size : 0;
    }

    transport.onBytes("default", (chunk) => {
        for (let k = 0; k < chunk.length; k++) buffer.push(chunk[k]);
        let i = 0;
        while (buffer.length - i >= HDR) {
            const size = frameSize(buffer, i);
            if (!size) {
                i++;
                continue;
            }
            if (i + size > buffer.length) break;
            decode(buffer.slice(i, i + size));
            i += size;
        }
        buffer = buffer.slice(i);
    });
})();
