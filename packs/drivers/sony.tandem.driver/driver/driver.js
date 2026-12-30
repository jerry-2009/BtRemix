// SPDX-License-Identifier: GPL-3.0-only
// Sony Tandem T1 over RFCOMM. Wire references:
// - SonyPods ColorOS (https://github.com/nicochanyo/sonypods-coloros, a37e004, GNU GPL-3.0): SonyTandemFraming, SonyTandemProtocol.
// - BudsLink (https://github.com/maniacx/BudsLink, GNU GPL-3.0): sonyConfig / sonySocketV1,V2.
// - HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors): WH-1000XM4 unsolicited A5 ACK/retry behavior.
// Ported and modified for BtRemix; see THIRD_PARTY_NOTICES.md.
// Each connection owns its sequence, parser, negotiated inquiries and observed values.
(() => {
    "use strict";
    const { config, transport, timers, state, runtime, action } = btremix;
    const ACK = 1, T1 = 0x0c;
    const PRESETS = {
        off: 0, bright: 16, excited: 17, mellow: 18, relaxed: 19, vocal: 20,
        treble: 21, bass: 22, speech: 23, manual: 160, custom1: 161, custom2: 162,
    };
    const TOUCH = { ambient: 0, volume: 16, playback: 32, voice: 48, none: 255 };
    const POWER = { min5: 0, min15: 4, min30: 1, min60: 2, min180: 3, removed: 16, never: 17 };
    const keyOf = (table, n) => Object.keys(table).find(k => table[k] === n);
    const flag = n => n === 0 || n === 1;
    if (!["single", "dual", "dualCase"].includes(config.battery) ||
        (config.bands !== undefined && ![6, 10].includes(config.bands))) {
        throw new Error("Invalid Tandem battery layout or EQ band count");
    }
    let session = null;

    function send(type, seq, data) {
        const raw = [type, seq, 0, 0, 0, data.length, ...data];
        raw.push(raw.reduce((a, b) => a + b, 0) & 255);
        const bytes = [0x3e];
        for (const b of raw) {
            if (b >= 0x3c && b <= 0x3e) bytes.push(0x3d, b & 0xef);
            else bytes.push(b);
        }
        bytes.push(0x3c);
        transport.send("default", new Uint8Array(bytes));
    }

    // One request at a time. An ACK only confirms delivery of a SET. GETs
    // require a T1 RET with both the requested opcode and inquiry type.
    function request(s, data, write = false, timeout = 700) {
        if (s !== session || s.pending) throw new Error("会话已断开或正忙");
        // 0x22 means POWER_OFF on Tandem V1. Never infer V2 from a model or UUID.
        if (data[0] === 0x22 && s.version !== 2) throw new Error("未确认 Tandem V2");
        return new Promise(resolve => {
            const seq = s.seq;
            const timer = timers.setTimeout(timeout, () => done(null));
            function done(value) {
                timers.clearTimeout(timer);
                s.pending = null;
                resolve(value);
            }
            s.pending = { data, write, seq, done };
            s.seq ^= 1;
            send(T1, seq, data);
        });
    }

    function receive(s, raw) {
        if (raw.length < 7 || !flag(raw[1]) || raw[2] || raw[3] ||
            raw[4] * 256 + raw[5] !== raw.length - 7) return;
        const checksum = raw.pop();
        if ((raw.reduce((a, b) => a + b, 0) & 255) !== checksum) return;
        const [type, seq] = raw;
        const pending = s.pending;
        if (type === ACK) {
            if (raw.length === 6 && pending?.write && pending.seq !== seq) pending.done(true);
            return;
        }
        if (type === T1 || type === 0x0e || type === 0x2c) send(ACK, seq ^ 1, []);
        if (type !== T1 || raw.length < 8) return;
        const p = raw.slice(6);
        if (pending && !pending.write && p[0] === pending.data[0] + 1 && p[1] === pending.data[1]) {
            pending.done(p);
        } else if (config.retryInitOnCommand === true && !s.initRetried &&
            pending?.data[0] === 0 && pending.data[1] === 0 && p[0] !== 1) {
            // HyperEars 4b5ab1a SonyEarbudAdapter: ACK unsolicited traffic first.
            // Repeat the pending GET once without extending its deadline.
            s.initRetried = true;
            send(T1, pending.seq, pending.data);
        } else if (s.version) {
            // Only unsolicited notifications may change state outside a transaction.
            const item = s.reads.find(r => r.get[0] + 3 === p[0] &&
                (r.get[1] === p[1] || (r.name === "battery" && s.version === 2 &&
                    (r.get[1] ^ 8) === p[1])));
            if (item && publish(s, item, p)) {
                s.ntfyCount[item.name] = (s.ntfyCount[item.name] || 0) + 1;
            }
        }
    }

    transport.onBytes("default", bytes => {
        const s = session;
        if (!s) return;
        for (const b of bytes) {
            if (b === 0x3e) {
                s.raw = [];
                s.escape = false;
            } else if (s.raw) {
                if (b === 0x3c) {
                    if (!s.escape) receive(s, s.raw);
                    s.raw = null;
                } else if (s.raw.length >= 16384) {
                    s.raw = null;
                } else if (s.escape) {
                    if (b >= 0x2c && b <= 0x2e) s.raw.push(b | 16);
                    else s.raw = null;
                    s.escape = false;
                } else if (b === 0x3d) s.escape = true;
                else s.raw.push(b);
            }
        }
    });

    function battery(p, sides) {
        if (p.length < 2 + sides.length * 2) return;
        const values = {};
        sides.forEach((side, i) => {
            const level = p[2 + i * 2], charging = p[3 + i * 2];
            // Missing ear / closed case: keep the last valid reading.
            if (level < 1 || level > 100) return;
            values["battery." + side] = level;
            if (flag(charging) || charging === 3) values["battery." + side + "Charging"] = charging === 1;
        });
        if (Object.keys(values).length) return values;
    }

    function decodeAnc(s, p) {
        const type = p[1];
        let mode, focus, level;
        if (s.version === 1) {
            if (type !== 2 || p.length !== 8 || ![0, 1, 17].includes(p[2]) ||
                p[3] > 2 || p[4] > 2 || !flag(p[5])) return;
            mode = !p[2] ? "off" : p[4] ? "anc" : "ambient";
            if (config.wind && p[2] && p[3] === 2 && p[4] === 1) mode = "wind";
            focus = p[6];
            level = p[7];
        } else if (type === 0x21 || type === 0x22) {
            if (p.length < 6 || !flag(p[3]) || !flag(p[4]) ||
                (type === 0x21 ? !flag(p[5]) : p[5] > 20)) return;
            mode = (type === 0x21 ? p[5] : p[3]) ? "ambient" : "off";
        } else {
            const long = type === 0x15 || type === 0x16;
            if (p.length < (long ? 8 : 7) || !flag(p[3]) || !flag(p[4])) return;
            mode = !p[3] ? "off" : p[4] ? "ambient" : "anc";
            if (config.wind && p[3] && type === 0x15 && [3, 5].includes(p[5])) mode = "wind";
            focus = p[long ? 6 : 5];
            level = p[long ? 7 : 6];
        }
        const values = { ancMode: mode };
        if (config.anc !== "ambient") {
            if (!flag(focus) || level > 20) return;
            values["anc.voiceFocus"] = focus === 1;
            if (level > 0) values.ancLevel = level;
        }
        s.ancFrame = p;
        return values;
    }

    function encodeAnc(s, changes) {
        const p = s.ancFrame, type = p[1];
        const mode = changes.ancMode ?? "ambient";
        const focus = Number(Boolean(changes["anc.voiceFocus"] ?? s.values["anc.voiceFocus"]));
        const level = changes.ancLevel ?? s.values.ancLevel ?? 10;
        const on = Number(mode !== "off"), ambient = Number(mode === "ambient");
        if (mode === "wind" && (!config.wind || (s.version === 1 ? p[3] !== 2 : type !== 0x15))) {
            throw new Error("当前固件不支持风噪模式");
        }
        if (s.version === 1) {
            if (!p[5] && changes.ancLevel !== undefined) throw new Error("设备仅支持环境声开关");
            const nc = mode === "wind" ? 1 : mode === "anc" ? (p[3] === 2 ? 2 : 1) : 0;
            return [0x68, 2, on * 0x11, p[3], nc,
                p[5], focus, ambient ? (p[5] ? level : 1) : 0];
        }
        const head = [0x68, type, 1, on];
        if (type === 0x21 || type === 0x22) return [...head, p[4], type === 0x21 ? ambient : (p[5] || 10)];
        if (type === 0x15 || type === 0x16) {
            const nc = mode === "wind" ? 3 : type === 0x15 || mode === "anc" ? 2 : 0;
            return [...head, ambient, nc, focus, level];
        }
        const result = [...head, ambient, focus, level];
        if (type === 0x19) result.push(p[7] ?? 0, p[8] ?? 0);
        return result;
    }

    function decodeEq(s, p) {
        if (p.length < 4 || p.length < 4 + p[3]) return;
        const preset = keyOf(PRESETS, p[2]);
        if (!preset) return;
        const values = { "eq.preset": preset };
        const offset = config.bands === 10 ? 6 : 10;
        s.bands = null;
        if (p[3] === config.bands) {
            const bands = p.slice(4, 4 + p[3]);
            if (bands.some(b => b > offset * 2)) return;
            s.bands = bands;
            bands.forEach((b, i) => values["eq.band" + i] = b - offset);
        }
        return values;
    }

    // Keep GET and notification decoding together. Alternate inquiry IDs are
    // selected from the returned function list, never from the priority bytes.
    function plan(s, functions) {
        const v1 = s.version === 1;
        const has = id => functions.includes(id);
        function add(name, cmd, sub, decode, alternate) {
            s.reads.push({ name, get: [cmd, sub], decode, alternate });
        }
        function power(sub, ...sides) {
            const type = !v1 && has(0x28 + sub) ? sub + 8 : sub;
            add("battery", v1 ? 0x10 : 0x22, type, p => battery(p, sides));
        }
        if (config.battery === "single") power(0, "left");
        else {
            power(1, "left", "right");
            if (config.battery === "dualCase") power(2, "case");
        }
        add("firmware", 4, 2, p => {
            if (!p[2] || p[2] > 64 || p.length < 3 + p[2]) return;
            const bytes = p.slice(3, 3 + p[2]);
            if (bytes.every(b => b >= 32 && b < 127)) {
                return { "device.firmwareVersion": String.fromCharCode(...bytes) };
            }
        });
        if (config.anc && !(v1 && config.anc === "ambient")) {
            const type = v1 ? 2 : config.anc === "ambient" ? (has(0x67) ? 0x22 : 0x21) :
                has(0x6d) ? 0x19 : has(0x6b) ? 0x17 : has(0x6a) ? 0x16 : has(0x68) ? 0x15 : config.anc;
            if (v1 || [0x15, 0x16, 0x17, 0x18, 0x19, 0x21, 0x22].includes(type)) {
                add("anc", 0x66, type, p => decodeAnc(s, p), type === 0x18 ? 0x17 : undefined);
            }
        }
        if (config.bands) {
            const eq = v1 ? 1 : has(0x50) ? 0 : has(0x51) ? 1 : has(0x52) ? 2 :
                has(0x57) ? 4 : has(0x55) ? 0x31 : 0;
            add("eq", 0x56, eq, p => decodeEq(s, p));
        }
        function toggle(key, get, sub, invert, alternate) {
            add(key, get, sub, p => {
                if (v1 && (p.length !== 4 || p[2] !== (sub === 5 ? 1 : 0))) return;
                const b = p[v1 ? 3 : 2];
                if (flag(b)) return { [key]: b === (invert ? 0 : 1) };
            }, v1 ? undefined : alternate);
        }
        if (config.dsee) toggle("audio.upscaling", 0xe6, v1 ? 2 : 1, false, 0x0b);
        if (config.wear) toggle("wear.autoPause", 0xf6, v1 ? 3 : 1, !v1);
        if (config.speak) toggle("audio.speakToChat", 0xf6, v1 ? 5 : has(0xfc) ? 12 : 2, !v1, has(0xfc) ? 2 : 12);
        if (v1 && config.advancedV1) {
            add("connection", 0xe6, 1, p => {
                if (p.length === 4 && p[2] === 0 && flag(p[3])) {
                    return { connectionMode: p[3] ? "stable" : "soundQuality" };
                }
            });
            add("power", 0xf6, 4, p => {
                const key = keyOf(POWER, p[3]);
                if (p.length === 5 && key) return { autoPowerOff: key };
            });
            add("touch", 0xf6, 6, p => {
                const left = keyOf(TOUCH, p[3]), right = keyOf(TOUCH, p[4]);
                if (p.length === 5 && p[2] === 2 && left && right) {
                    return { touchLeft: left, touchRight: right };
                }
            });
        }
    }

    function publish(s, item, p) {
        const values = item.decode(p);
        if (!values) return null;
        Object.assign(s.values, values);
        state.setMany(values);
        return values;
    }

    async function read(s, item, timeout = 700) {
        const p = await request(s, item.get, false, timeout);
        if (session !== s) return null;
        let values = p && publish(s, item, p);
        if (!values && item.alternate !== undefined && !s.confirmed.has(item.name)) {
            const other = [item.get[0], item.alternate];
            const reply = await request(s, other, false, timeout);
            if (session !== s) return null;
            values = reply && publish(s, item, reply);
            if (values) item.get = other;
        }
        if (values && !s.confirmed.has(item.name)) {
            s.confirmed.add(item.name);
            if (!["battery", "firmware"].includes(item.name)) state.set("available." + item.name, true);
        }
        return values;
    }

    async function refresh(s, name) {
        let count = 0;
        for (const item of s.reads) {
            if ((!name || item.name === name) && await read(s, item)) count++;
        }
        if (!count) throw new Error("设备未返回有效数据");
    }

    async function initialize(s) {
        const info = await request(s, [0, 0], false, 1600);
        if (!info || info.length < 4) throw new Error("Tandem 握手失败");
        const support = await request(s, [6, 0]);
        const count = support?.[2] || 0;
        const width = count ? (support.length - 3) / count : 0;
        // A V1 support list has one byte per function, V2 has (id, priority).
        // Require unambiguous evidence before issuing generation-specific commands.
        if (info.length === 4 && (!count || width === 1)) s.version = 1;
        else if (([6, 8].includes(info.length) || (info.length === 5 && width === 2)) &&
            (!count || width === 2)) s.version = 2;
        else throw new Error("无法确认 Tandem 协议版本");
        if (s !== session) return;
        state.set("protocol.version", "V" + s.version);
        const functions = [];
        if (width === s.version) {
            for (let i = 0; i < count; i++) functions.push(support[3 + i * width]);
        }
        plan(s, functions);
        await refresh(s);
        if (s !== session) return;
        s.ready = true;
        runtime.markReady();
    }

    transport.onConnected(() => {
        const s = { seq: 0, reads: [], values: {}, confirmed: new Set(), ntfyCount: {} };
        session = s;
        initialize(s).catch(e => {
            if (s === session) runtime.failInit("tandem.init", String(e));
        });
    });
    transport.onDisconnected(() => {
        const old = session;
        session = null;
        old?.pending?.done(null);
    });

    function register(id, run) {
        action.on(id, async params => {
            const s = session;
            if (!s?.ready || s.busy) return { ok: false, error: "连接未就绪或设备忙" };
            s.busy = true;
            try {
                await run(s, params);
            } finally {
                s.busy = false;
            }
        });
    }
    register("battery.refresh", s => refresh(s, "battery"));
    register("device.refreshAll", s => refresh(s));
    if (config.anc) register("anc.refresh", s => refresh(s, "anc"));

    function writer(id, group, encode) {
        register(id, async (s, params) => {
            const item = s.reads.find(r => r.name === group);
            if (!item || !s.confirmed.has(group)) throw new Error("尚未读到该功能的有效状态");
            const [packet, target] = encode(s, params, item.get[1]);
            if (!packet.every(b => Number.isInteger(b) && b >= 0 && b <= 255)) {
                throw new Error("参数无效");
            }
            const beforeNtfy = s.ntfyCount[group] || 0;
            if (!await request(s, packet, true, 1200)) throw new Error("设备未确认接收");
            const actual = await read(s, item, 1500);
            if (actual) {
                if (!Object.keys(target).every(k => actual[k] === target[k])) {
                    throw new Error("设备回读未确认更改");
                }
            } else {
                const confirmedByNtfy = (s.ntfyCount[group] || 0) > beforeNtfy &&
                    Object.keys(target).every(k => s.values[k] === target[k]);
                if (!confirmedByNtfy) throw new Error("设备回读未确认更改");
            }
        });
    }

    if (config.anc) {
        writer("anc.setMode", "anc", (s, { mode }) => {
            if (!["off", "ambient", "anc", "wind"].includes(mode) || (config.anc === "ambient" && mode === "anc")) {
                throw new Error("不支持此模式");
            }
            const change = { ancMode: mode };
            return [encodeAnc(s, change), change];
        });
        if (config.anc !== "ambient") {
            writer("anc.setLevel", "anc", (s, { value }) => {
                if (!Number.isInteger(value) || value < 1 || value > 20) throw new Error("环境声等级无效");
                const change = { ancMode: "ambient", ancLevel: value };
                return [encodeAnc(s, change), change];
            });
            writer("anc.setFocusOnVoice", "anc", (s, { enabled }) => {
                const change = { ancMode: "ambient", "anc.voiceFocus": enabled };
                return [encodeAnc(s, change), change];
            });
        }
    }

    if (config.bands) {
        writer("eq.setPreset", "eq", (s, { preset }, type) =>
            [[0x58, type, PRESETS[preset], 0], { "eq.preset": preset }]);
        for (let i = 0; i < config.bands; i++) {
            writer("eq.setBand" + i, "eq", (s, { value }, type) => {
                const offset = config.bands === 10 ? 6 : 10;
                if (!s.bands || type === 2 || !Number.isInteger(value) || Math.abs(value) > offset) {
                    throw new Error("不支持该频段或尚未读取完整均衡器");
                }
                const next = s.bands.slice();
                next[i] = value + offset;
                return [[0x58, type, PRESETS.manual, next.length, ...next], { ["eq.band" + i]: value }];
            });
        }
    }
    if (config.dsee) writer("audio.setUpscaling", "audio.upscaling", (s, { enabled }, type) =>
        [[0xe8, type, ...(s.version === 1 ? [0] : []), Number(enabled)], { "audio.upscaling": enabled }]);
    if (config.wear) writer("wear.setAutoPause", "wear.autoPause", (s, { enabled }, type) =>
        [[0xf8, type, ...(s.version === 1 ? [0, Number(enabled)] : [Number(!enabled)])], { "wear.autoPause": enabled }]);
    if (config.speak) writer("audio.setSpeakToChat", "audio.speakToChat", (s, { enabled }, type) =>
        [[0xf8, type, ...(s.version === 1 ? [1, Number(enabled)] : [Number(!enabled), 1])], { "audio.speakToChat": enabled }]);

    if (config.advancedV1) {
        writer("connectionMode.set", "connection", (s, { value }) =>
            [[0xe8, 1, 0, Number(value === "stable")], { connectionMode: value }]);
        writer("autopower.set", "power", (s, { value }) => {
            const n = POWER[value];
            return [[0xf8, 4, 1, n, n >= 16 ? 0 : n], { autoPowerOff: value }];
        });
        for (const side of ["Left", "Right"]) {
            writer("touch.set" + side, "touch", (s, { value }) => {
                const change = { ["touch" + side]: value };
                const next = { ...s.values, ...change };
                return [[0xf8, 6, 2, TOUCH[next.touchLeft], TOUCH[next.touchRight]], change];
            });
        }
    }
})();
