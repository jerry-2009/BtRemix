// SPDX-License-Identifier: GPL-3.0-only AND Apache-2.0
// Protocol & behavior reference: HyperEars (https://github.com/silverpoetry/HyperEars, v4.1.0 / 4b5ab1a, GNU GPL-3.0-only, by silverpoetry & contributors).
// Ported and modified into a BtRemix QuickJS sandbox driver (2026-12) by FusionBT; see THIRD_PARTY_NOTICES.md.
(() => {
    "use strict";
    const { transport, timers, state, runtime, action } = btremix;
    // SPDX-License-Identifier: Apache-2.0
    // Preserve the SDK license in the compiled single-script archive.
    const authNotice = "JieLi RCSP SDK jl_auth_2.0.0.js (Jieli-Tech/WeChat-Mini-Program-OTA fbaeecdf), Kotlin port by Jgckm in HyperEars. Modified and ported to QuickJS for BtRemix.\n                                 Apache License\n                           Version 2.0, January 2004\n                        http://www.apache.org/licenses/\n\n   TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION\n\n   1. Definitions.\n\n      \"License\" shall mean the terms and conditions for use, reproduction,\n      and distribution as defined by Sections 1 through 9 of this document.\n\n      \"Licensor\" shall mean the copyright owner or entity authorized by\n      the copyright owner that is granting the License.\n\n      \"Legal Entity\" shall mean the union of the acting entity and all\n      other entities that control, are controlled by, or are under common\n      control with that entity. For the purposes of this definition,\n      \"control\" means (i) the power, direct or indirect, to cause the\n      direction or management of such entity, whether by contract or\n      otherwise, or (ii) ownership of fifty percent (50%) or more of the\n      outstanding shares, or (iii) beneficial ownership of such entity.\n\n      \"You\" (or \"Your\") shall mean an individual or Legal Entity\n      exercising permissions granted by this License.\n\n      \"Source\" form shall mean the preferred form for making modifications,\n      including but not limited to software source code, documentation\n      source, and configuration files.\n\n      \"Object\" form shall mean any form resulting from mechanical\n      transformation or translation of a Source form, including but\n      not limited to compiled object code, generated documentation,\n      and conversions to other media types.\n\n      \"Work\" shall mean the work of authorship, whether in Source or\n      Object form, made available under the License, as indicated by a\n      copyright notice that is included in or attached to the work\n      (an example is provided in the Appendix below).\n\n      \"Derivative Works\" shall mean any work, whether in Source or Object\n      form, that is based on (or derived from) the Work and for which the\n      editorial revisions, annotations, elaborations, or other modifications\n      represent, as a whole, an original work of authorship. For the purposes\n      of this License, Derivative Works shall not include works that remain\n      separable from, or merely link (or bind by name) to the interfaces of,\n      the Work and Derivative Works thereof.\n\n      \"Contribution\" shall mean any work of authorship, including\n      the original version of the Work and any modifications or additions\n      to that Work or Derivative Works thereof, that is intentionally\n      submitted to Licensor for inclusion in the Work by the copyright owner\n      or by an individual or Legal Entity authorized to submit on behalf of\n      the copyright owner. For the purposes of this definition, \"submitted\"\n      means any form of electronic, verbal, or written communication sent\n      to the Licensor or its representatives, including but not limited to\n      communication on electronic mailing lists, source code control systems,\n      and issue tracking systems that are managed by, or on behalf of, the\n      Licensor for the purpose of discussing and improving the Work, but\n      excluding communication that is conspicuously marked or otherwise\n      designated in writing by the copyright owner as \"Not a Contribution.\"\n\n      \"Contributor\" shall mean Licensor and any individual or Legal Entity\n      on behalf of whom a Contribution has been received by Licensor and\n      subsequently incorporated within the Work.\n\n   2. Grant of Copyright License. Subject to the terms and conditions of\n      this License, each Contributor hereby grants to You a perpetual,\n      worldwide, non-exclusive, no-charge, royalty-free, irrevocable\n      copyright license to reproduce, prepare Derivative Works of,\n      publicly display, publicly perform, sublicense, and distribute the\n      Work and such Derivative Works in Source or Object form.\n\n   3. Grant of Patent License. Subject to the terms and conditions of\n      this License, each Contributor hereby grants to You a perpetual,\n      worldwide, non-exclusive, no-charge, royalty-free, irrevocable\n      (except as stated in this section) patent license to make, have made,\n      use, offer to sell, sell, import, and otherwise transfer the Work,\n      where such license applies only to those patent claims licensable\n      by such Contributor that are necessarily infringed by their\n      Contribution(s) alone or by combination of their Contribution(s)\n      with the Work to which such Contribution(s) was submitted. If You\n      institute patent litigation against any entity (including a\n      cross-claim or counterclaim in a lawsuit) alleging that the Work\n      or a Contribution incorporated within the Work constitutes direct\n      or contributory patent infringement, then any patent licenses\n      granted to You under this License for that Work shall terminate\n      as of the date such litigation is filed.\n\n   4. Redistribution. You may reproduce and distribute copies of the\n      Work or Derivative Works thereof in any medium, with or without\n      modifications, and in Source or Object form, provided that You\n      meet the following conditions:\n\n      (a) You must give any other recipients of the Work or\n          Derivative Works a copy of this License; and\n\n      (b) You must cause any modified files to carry prominent notices\n          stating that You changed the files; and\n\n      (c) You must retain, in the Source form of any Derivative Works\n          that You distribute, all copyright, patent, trademark, and\n          attribution notices from the Source form of the Work,\n          excluding those notices that do not pertain to any part of\n          the Derivative Works; and\n\n      (d) If the Work includes a \"NOTICE\" text file as part of its\n          distribution, then any Derivative Works that You distribute must\n          include a readable copy of the attribution notices contained\n          within such NOTICE file, excluding those notices that do not\n          pertain to any part of the Derivative Works, in at least one\n          of the following places: within a NOTICE text file distributed\n          as part of the Derivative Works; within the Source form or\n          documentation, if provided along with the Derivative Works; or,\n          within a display generated by the Derivative Works, if and\n          wherever such third-party notices normally appear. The contents\n          of the NOTICE file are for informational purposes only and\n          do not modify the License. You may add Your own attribution\n          notices within Derivative Works that You distribute, alongside\n          or as an addendum to the NOTICE text from the Work, provided\n          that such additional attribution notices cannot be construed\n          as modifying the License.\n\n      You may add Your own copyright statement to Your modifications and\n      may provide additional or different license terms and conditions\n      for use, reproduction, or distribution of Your modifications, or\n      for any such Derivative Works as a whole, provided Your use,\n      reproduction, and distribution of the Work otherwise complies with\n      the conditions stated in this License.\n\n   5. Submission of Contributions. Unless You explicitly state otherwise,\n      any Contribution intentionally submitted for inclusion in the Work\n      by You to the Licensor shall be under the terms and conditions of\n      this License, without any additional terms or conditions.\n      Notwithstanding the above, nothing herein shall supersede or modify\n      the terms of any separate license agreement you may have executed\n      with Licensor regarding such Contributions.\n\n   6. Trademarks. This License does not grant permission to use the trade\n      names, trademarks, service marks, or product names of the Licensor,\n      except as required for reasonable and customary use in describing the\n      origin of the Work and reproducing the content of the NOTICE file.\n\n   7. Disclaimer of Warranty. Unless required by applicable law or\n      agreed to in writing, Licensor provides the Work (and each\n      Contributor provides its Contributions) on an \"AS IS\" BASIS,\n      WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or\n      implied, including, without limitation, any warranties or conditions\n      of TITLE, NON-INFRINGEMENT, MERCHANTABILITY, or FITNESS FOR A\n      PARTICULAR PURPOSE. You are solely responsible for determining the\n      appropriateness of using or redistributing the Work and assume any\n      risks associated with Your exercise of permissions under this License.\n\n   8. Limitation of Liability. In no event and under no legal theory,\n      whether in tort (including negligence), contract, or otherwise,\n      unless required by applicable law (such as deliberate and grossly\n      negligent acts) or agreed to in writing, shall any Contributor be\n      liable to You for damages, including any direct, indirect, special,\n      incidental, or consequential damages of any character arising as a\n      result of this License or out of the use or inability to use the\n      Work (including but not limited to damages for loss of goodwill,\n      work stoppage, computer failure or malfunction, or any and all\n      other commercial damages or losses), even if such Contributor\n      has been advised of the possibility of such damages.\n\n   9. Accepting Warranty or Additional Liability. While redistributing\n      the Work or Derivative Works thereof, You may choose to offer,\n      and charge a fee for, acceptance of support, warranty, indemnity,\n      or other liability obligations and/or rights consistent with this\n      License. However, in accepting such obligations, You may act only\n      on Your own behalf and on Your sole responsibility, not on behalf\n      of any other Contributor, and only if You agree to indemnify,\n      defend, and hold each Contributor harmless for any liability\n      incurred by, or claims asserted against, such Contributor by reason\n      of your accepting any such warranty or additional liability.\n\n   END OF TERMS AND CONDITIONS\n\n   APPENDIX: How to apply the Apache License to your work.\n\n      To apply the Apache License to your work, attach the following\n      boilerplate notice, with the fields enclosed by brackets \"[]\"\n      replaced with your own identifying information. (Don't include\n      the brackets!)  The text should be enclosed in the appropriate\n      comment syntax for the file format. We also recommend that a\n      file or class name and description of purpose be included on the\n      same \"printed page\" as the copyright notice for easier\n      identification within third-party archives.\n\n   Copyright [yyyy] [name of copyright owner]\n\n   Licensed under the Apache License, Version 2.0 (the \"License\");\n   you may not use this file except in compliance with the License.\n   You may obtain a copy of the License at\n\n       http://www.apache.org/licenses/LICENSE-2.0\n\n   Unless required by applicable law or agreed to in writing, software\n   distributed under the License is distributed on an \"AS IS\" BASIS,\n   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.\n   See the License for the specific language governing permissions and\n   limitations under the License.\n";
    const iv = [17, 34, 51, 51, 34, 17];
    const linkKey = [6, 119, 95, 135, 145, 141, 212, 35, 0, 93, 241, 216, 207, 12, 20, 43];
    const rounds = [
        [119, 241, 86, 36, 126, 71, 27, 134, 189, 112, 142, 30, 59, 115, 22, 3],
        [100, 172, 40, 90, 201, 179, 55, 197, 10, 16, 183, 163, 186, 177, 151, 70],
        [61, 5, 220, 102, 110, 246, 154, 248, 13, 88, 149, 103, 198, 170, 171, 236],
        [160, 104, 155, 150, 212, 235, 191, 67, 73, 54, 233, 106, 137, 216, 195, 138],
        [148, 99, 153, 188, 123, 190, 193, 34, 187, 92, 113, 213, 31, 146, 87, 93],
        [143, 68, 65, 29, 81, 230, 64, 23, 251, 253, 25, 50, 52, 184, 97, 42],
        [202, 35, 111, 218, 57, 247, 162, 1, 127, 214, 49, 231, 222, 128, 4, 221],
        [44, 89, 130, 175, 168, 224, 15, 205, 161, 18, 62, 48, 209, 28, 208, 58],
        [51, 114, 46, 79, 144, 2, 19, 6, 117, 206, 135, 194, 239, 178, 173, 125],
        [56, 21, 225, 82, 159, 122, 108, 47, 39, 196, 226, 129, 169, 207, 141, 192],
        [215, 223, 255, 96, 118, 20, 140, 94, 85, 9, 228, 8, 199, 66, 32, 252],
        [210, 80, 145, 217, 76, 98, 158, 232, 185, 166, 249, 26, 0, 33, 11, 250],
        [53, 156, 78, 75, 105, 72, 203, 14, 200, 164, 91, 234, 132, 7, 180, 24],
        [244, 174, 107, 219, 167, 204, 63, 139, 74, 12, 60, 37, 229, 84, 77, 69],
        [131, 237, 17, 240, 176, 83, 147, 242, 116, 38, 181, 157, 109, 124, 243, 45],
        [241, 86, 36, 126, 71, 27, 134, 189, 112, 142, 30, 59, 115, 22, 3, 182],
        [172, 40, 90, 201, 179, 55, 197, 10, 16, 183, 163, 186, 177, 151, 70, 136]
    ];
    const forward = [1, 45, 226, 147, 190, 69, 21, 174, 120, 3, 135, 164, 184, 56, 207, 63, 8, 103, 9, 148, 235, 38, 168, 107, 189, 24, 52, 27, 187, 191, 114, 247, 64, 53, 72, 156, 81, 47, 59, 85, 227, 192, 159, 216, 211, 243, 141, 177, 255, 167, 62, 220, 134, 119, 215, 166, 17, 251, 244, 186, 146, 145, 100, 131, 241, 51, 239, 218, 44, 181, 178, 43, 136, 209, 153, 203, 140, 132, 29, 20, 129, 151, 113, 202, 95, 163, 139, 87, 60, 130, 196, 82, 92, 28, 232, 160, 4, 180, 133, 74, 246, 19, 84, 182, 223, 12, 26, 142, 222, 224, 57, 252, 32, 155, 36, 78, 169, 152, 158, 171, 242, 96, 208, 108, 234, 250, 199, 217, 0, 212, 31, 110, 67, 188, 236, 83, 137, 254, 122, 93, 73, 201, 50, 194, 249, 154, 248, 109, 22, 219, 89, 150, 68, 233, 205, 230, 70, 66, 143, 10, 193, 204, 185, 101, 176, 210, 198, 172, 30, 65, 98, 41, 46, 14, 116, 80, 2, 90, 195, 37, 123, 138, 42, 91, 240, 6, 13, 71, 111, 112, 157, 126, 16, 206, 18, 39, 213, 76, 79, 214, 121, 48, 104, 54, 117, 125, 228, 237, 128, 106, 144, 55, 162, 94, 118, 170, 197, 127, 61, 175, 165, 229, 25, 97, 253, 77, 124, 183, 11, 238, 173, 75, 34, 245, 231, 115, 35, 33, 200, 5, 225, 102, 221, 179, 88, 105, 99, 86, 15, 161, 49, 149, 23, 7, 58, 40];
    const inverse = [128, 0, 176, 9, 96, 239, 185, 253, 16, 18, 159, 228, 105, 186, 173, 248, 192, 56, 194, 101, 79, 6, 148, 252, 25, 222, 106, 27, 93, 78, 168, 130, 112, 237, 232, 236, 114, 179, 21, 195, 255, 171, 182, 71, 68, 1, 172, 37, 201, 250, 142, 65, 26, 33, 203, 211, 13, 110, 254, 38, 88, 218, 50, 15, 32, 169, 157, 132, 152, 5, 156, 187, 34, 140, 99, 231, 197, 225, 115, 198, 175, 36, 91, 135, 102, 39, 247, 87, 244, 150, 177, 183, 92, 139, 213, 84, 121, 223, 170, 246, 62, 163, 241, 17, 202, 245, 209, 23, 123, 147, 131, 188, 189, 82, 30, 235, 174, 204, 214, 53, 8, 200, 138, 180, 226, 205, 191, 217, 208, 80, 89, 63, 77, 98, 52, 10, 72, 136, 181, 86, 76, 46, 107, 158, 210, 61, 60, 3, 19, 251, 151, 81, 117, 74, 145, 113, 35, 190, 118, 42, 95, 249, 212, 85, 11, 220, 55, 49, 22, 116, 215, 119, 167, 230, 7, 219, 164, 47, 70, 243, 97, 69, 103, 227, 12, 162, 59, 28, 133, 24, 4, 29, 41, 160, 143, 178, 90, 216, 166, 126, 238, 141, 83, 75, 161, 154, 193, 14, 122, 73, 165, 44, 129, 196, 199, 54, 43, 127, 67, 149, 51, 242, 108, 104, 109, 240, 2, 40, 206, 221, 155, 234, 94, 153, 124, 20, 134, 207, 229, 66, 184, 64, 120, 45, 58, 233, 100, 31, 146, 144, 125, 57, 111, 224, 137, 48];

    function transform(input, key, second) {
        let rolling = [...key, key.reduce((a, b) => a ^ b, 0)];
        const schedule = [key];
        for (let r = 1; r <= 16; r++) {
            rolling = rolling.map(x => ((x << 3) | (x >> 5)) & 255);
            schedule.push(key.map((_, i) => (rolling[(r + i) % 17] + rounds[r][15 - i]) & 255));
        }
        const order = [8, 11, 12, 15, 2, 1, 6, 5, 10, 9, 14, 13, 0, 7, 4, 3];
        const outer = i => i % 4 === 0 || i % 4 === 3;
        const mix = (x, y, i) => outer(i) ? x ^ y : (x + y) & 255;
        let s = input.slice();
        for (let r = 0; r < 8; r++) {
            if (second && r === 2) s = s.map((x, i) => mix(x, input[i], i));
            s = s.map((x, i) => {
                const v = mix(x, schedule[2 * r][i], i);
                const k = schedule[2 * r + 1][i];
                return outer(i) ? (forward[v] + k) & 255 : inverse[v] ^ k;
            });
            for (let pass = 0; pass < 4; pass++) {
                for (let i = 0; i < 16; i += 2) {
                    s[i + 1] = (s[i] + s[i + 1]) & 255;
                    s[i] = (s[i] + s[i + 1]) & 255;
                }
                if (pass < 3) s = order.map(i => s[i]);
            }
        }
        return s.map((x, i) => mix(x, schedule[16][i], i));
    }

    function authenticate(input) {
        const first = transform(input, linkKey, false);
        const data = first.map((x, i) => ((x ^ input[i]) + iv[i % 6]) & 255);
        const secondKey = linkKey.map((x, i) => {
            const n = [233, 229, 223, 193, 179, 167, 149, 131][i % 8];
            return (i < 8) === (i % 2 === 0) ? (x + n) & 255 : x ^ n;
        });
        return transform(data, secondKey, true);
    }

    // HyperEars DailingT3ProtocolSession and JlRcspWireCodec, 4b5ab1a.
    let phase = 0, seq = 0, gameAvailable = false, readbackTimer = null;
    const validFlags = [0, 128, 192];
    const pass = [2, 112, 97, 115, 115];
    const codes = { off: 0, anc: 1, ambient: 2 };
    function command(op, ...p) {
        send([254, 220, 186, 192, op, 0, p.length + 1, seq, ...p, 239]);
        seq = (seq + 1) & 255;
    }
    function battery() { command(195, 0); }
    function noise() { command(7, 255, 0, 0, 32, 0); }
    function game() { command(193, 0, 0, 0, 32); }
    function write(value) {
        const x = [0, 96, 64][value];
        command(8, 255, 10, 13, value, x, 0, x, 0, x, 0, x, 0);
    }
    function clearReadback() {
        if (readbackTimer != null) {
            timers.clearTimeout(readbackTimer);
            readbackTimer = null;
        }
    }
    function scheduleReadback(kind, transmit) {
        clearReadback();
        readbackTimer = timers.setTimeout(120, () => {
            readbackTimer = null;
            if (pending?.cmd === kind) transmit();
        });
    }
    action.on("audio.setLowLatency", ({ enabled: flag }) => {
        if (!gameAvailable || typeof flag !== "boolean") return { ok: false, error: "unsupported" };
        return request("lowLatency", () => {
            command(192, 2, 5, flag ? 2 : 1);
            scheduleReadback("lowLatency", game);
        }, flag);
    });

    function fields(p, start) {
        const out = {};
        for (let i = start; i < p.length;) {
            const size = p[i++], type = p[i];
            if (!size || i + size > p.length || out[type]) return null;
            out[type] = p.slice(i + 1, i + size);
            i += size;
        }
        return out;
    }

    function levels(l, r) {
        if ([l, r].some(v => v > 100 && v !== 255)) return;
        const data = {};
        if (l > 0 && l <= 100) data["battery.left"] = l;
        if (r > 0 && r <= 100) data["battery.right"] = r;
        if (Object.keys(data).length) {
            report("battery", data);
        } else if (ready && pending?.cmd === "battery") {
            finish();
        }
    }

    function decode(f) {
        const flag = f[3], op = f[4], p = f.slice(7, -1);
        const reply = flag === 0 && p.length >= 2 && p[0] === 0;
        if (reply && op === 193) {
            const attrs = fields(p, 2);
            if (!attrs) return;
            if (attrs[0]?.length === 3) levels(attrs[0][0], attrs[0][1]);
            if (attrs[5]?.length === 1 && [1, 2].includes(attrs[5][0])) {
                gameAvailable = true;
                const active = attrs[5][0] === 2;
                report("lowLatency", { "available.lowLatency": true, "audio.lowLatency": active });
            }
        } else if (flag === 128 && op === 194 && p.length === 19) {
            levels(p[15], p[16]);
        } else if ((flag === 128 && op === 9) || (reply && (op === 7 || op === 8))) {
            const start = reply ? 2 : 1;
            if (p[start] !== 255) return;
            const v = fields(p, start + 1)?.[13];
            if (v?.length === 9) report("noise", ["off", "anc", "ambient"][v[0]]);
        } else if (reply && op === 3 && Object.keys(fields(p, 2) || {}).length) {
            confirmed();
        }
    }

    function confirmed() {
        if (ready) return;
        ready = true;
        if (init != null) { timers.clearTimeout(init); init = null; }
        battery();
        noise();
        game();
        runtime.markReady();
    }

    let buffer = [], pending = null, init = null, ready = false, enabled = false;
    function send(bytes) { transport.send("default", new Uint8Array(bytes)); }

    function finish(error) {
        clearReadback();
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

    action.on("battery.refresh", () => request("battery", battery));
    action.on("anc.refresh", () => request("noise", noise));
    action.on("anc.setMode", ({ mode }) => {
        if (!enabled || typeof codes[mode] !== "number") return { ok: false, error: "unsupported" };
        return request("noise", () => {
            write(codes[mode]);
            scheduleReadback("noise", noise);
        }, mode);
    });

    function reset() {
        if (init != null) { timers.clearTimeout(init); init = null; }
        finish("disconnect");
        buffer = [];
        phase = seq = 0;
        gameAvailable = false;
        ready = enabled = false;
    }

    transport.onDisconnected(reset);
    transport.onConnected(() => {
        reset();
        init = timers.setTimeout(5000, () => runtime.failInit("timeout", "无有效响应"));
        state.setMany({ "available.anc": false, "available.lowLatency": false });
        send([0, ...btremix.crypto.randomBytes(16)]);
    });

    function report(kind, data) {
        if (kind === "noise") {
            if (!data) return;
            enabled = true;
            state.setMany({ "available.anc": true, ancMode: data });
            if (pending?.target && pending.target !== data) return;
        } else {
            if (!Object.keys(data).length) return;
            state.setMany(data);
            if (kind === "lowLatency" && pending?.target !== data["audio.lowLatency"]) {
                confirmed();
                return;
            }
        }
        confirmed();
        if (pending?.cmd === kind) finish();
    }

    transport.onBytes("default", chunk => {
        if (phase < 0) return;
        buffer = buffer.concat(Array.from(chunk));
        while (phase < 3) {
            const expectedFirst = [1, 0, 2][phase];
            if (buffer.length > 0 && buffer[0] !== expectedFirst) {
                phase = -1;
                if (init != null) { timers.clearTimeout(init); init = null; }
                runtime.failInit("auth", "认证失败");
                return;
            }
            const size = phase === 2 ? 5 : 17;
            if (buffer.length < size) return;
            const p = buffer.splice(0, size);
            if (phase === 2 && !pass.every((v, i) => p[i] === v)) {
                phase = -1;
                if (init != null) { timers.clearTimeout(init); init = null; }
                runtime.failInit("auth", "认证失败");
                return;
            }
            if (phase === 0) send(pass);
            else if (phase === 1) send([1, ...authenticate(p.slice(1))]);
            else {
                command(3, 255, 255, 255, 255, 0);
                command(7, 255, 0, 0, 0, 4);
                battery();
                command(193, 0, 0, 0, 1);
                command(193, 0, 0, 0, 2);
            }
            phase++;
        }
        let i = 0;
        while (i + 7 <= buffer.length) {
            const length = buffer[i + 5] * 256 + buffer[i + 6];
            if (buffer[i] !== 254 || buffer[i + 1] !== 220 || buffer[i + 2] !== 186 ||
                !validFlags.includes(buffer[i + 3]) || length > 512) {
                i++;
                continue;
            }
            const end = i + 8 + length;
            if (end > buffer.length) break;
            if (buffer[end - 1] !== 239) { i++; continue; }
            decode(buffer.slice(i, end));
            i = end;
        }
        buffer = buffer.slice(i);
    });
})();
