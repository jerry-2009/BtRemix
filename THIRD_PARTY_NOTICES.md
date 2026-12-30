# Third-Party Notices and Protocol Attribution

BtRemix (`MelodyLinkNeo`) is distributed under the **GNU General Public License v3.0** ([`LICENSE`](LICENSE)). This document records the upstream open-source protocol references, ported/adapted protocol logic, community contributions, and third-party libraries used by BtRemix.

---

## 1. HyperEars (Primary Protocol Reference)

- **Project**: [silverpoetry/HyperEars](https://github.com/silverpoetry/HyperEars)
- **Author**: `silverpoetry`（霜冷长河）and contributors
- **Upstream License**: GNU GPL-3.0-only
- **Reviewed Revision**: `v4.1.0` (`4b5ab1ae338885933827b7eae2a53928bb3df02e`)

### Modification & Porting Notice (GPL-3.0 §5(a))

In December 2026 (`2026-12`), FusionBT referenced HyperEars's protocol specifications, wire codecs, adapter state transitions, error-handling boundaries, and model profiles, and ported/re-implemented them into BtRemix's isolated QuickJS sandbox protocol drivers (`packs/drivers/*.driver`, `.drpkg`) and declarative `.btdsl.json5` device definition packages (`packs/*`, `.dcpkg`). All derived/ported driver and package files are distributed under **GNU GPL v3.0**.

BtRemix's core host application, ColorOS Melody Xposed bridge, DexKit anchor solver, QuickJS runtime host, and Material 3 UI are independently developed. BtRemix does **not** distribute HyperEars binaries, APKs, or vendor proprietary assets.

### Driver & Device Pack Mapping

| BtRemix Driver | BtRemix Device Pack | HyperEars Reference Scope (`4b5ab1a`) |
| --- | --- | --- |
| `bose.bmap.driver` | `bose.bmap.pack` | `BoseBmapWireCodec`, `docs/bose-bmap-protocol.md` |
| `dailing.t3.driver` | `dailing.t3.pack` | `DailingT3ProtocolSession`, `JlRcspWireCodec`, `JlAuthCrypto`, `docs/dailing-t3-protocol.md` |
| `earfree.stream.driver` | `earfree.stream.pack` | `StarRingWireCodec`, `RoseEarfreeI5WireCodec`, `docs/starring-ultra-protocol.md` |
| `edifier.bes.driver` | `edifier.bes.pack` | `EdifierWireCodec`, `docs/edifier-bes-protocol.md` |
| `flo.s2.driver` | `flo.s2.pack` | `FloS2WireCodec`, `docs/flos2-sport-protocol.md` |
| `moondrop.gaia.driver` (v1.6.x `directSpp` dialect & profiles) | `moondrop.direct` | `docs/moondrop-robin-protocol.md`, `docs/moondrop-pudding-protocol.md`, `docs/moondrop-zzz-angels-protocol.md`, `docs/moondrop-pill-protocol.md` |
| `nicehck.orig.driver` | `nicehck.orig.pack` | `NiceHckWireCodec` |
| `qcy.c50s.driver` | `qcy.c50s.pack` | `docs/qcy-standard-gatt-protocol.md` |
| `rose.budsfeel.driver` | `rose.budsfeel.pack` | `RoseBudsFeelMk2WireCodec` |
| `rose.ceramicsx.driver` | `rose.ceramicsx.pack` | `RoseCeramicsXWireCodec`, `docs/rose-ceramics-x-protocol.md` |
| `samsung.buds.driver` | `samsung.buds.pack` | `SamsungBudsCodec`, `docs/samsung-buds2-pro-protocol.md` |
| `sennheiser.gaia.driver` | `sennheiser.gaia.pack` | `SennheiserGaiaWireCodec`, `docs/sennheiser-gaia-protocol.md` |
| `sony.tandem.driver` (WH-1000XM4 unsolicited `A5` ACK/retry & fixture) | `sony.audio` | `SonyEarbudAdapter`, `SonyEarbudAdapterTest` |
| `spp.tlv5a.driver` (Honor X5s Pro & initial Huawei 5A TLV baseline) | `spp.tlv5a` | `docs/honor-x5s-protocol.md`, `docs/huawei-freebuds-protocol.md` |
| `swarmoo.mo3.driver` | `swarmoo.mo3.pack` | `SwarmooMo3WireCodec`, `docs/swarmoo-mo3-protocol.md` |
| `technics.race.driver` | `technics.race.pack` | `TechnicsRaceWireCodec`, `docs/technics-race-protocol.md` |
| `vivo.gaia.driver` | `vivo.tws.family` | `VivoTwsProtocol`, `VivoEarbudAdapter`, `docs/vivo-family-support.md`, `docs/vivo-tws-air3-pro-protocol.md` |

### Preserved Upstream Notices & Contributors Carried Through HyperEars

#### JieLi RCSP Authentication SDK (Apache-2.0)

- **Source**: [Jieli-Tech/WeChat-Mini-Program-OTA](https://github.com/Jieli-Tech/WeChat-Mini-Program-OTA) (`libs/jl_auth_2.0.0.js`)
- **Reviewed Revision**: `fbaeecdf9b1eb15bb5cffbe6ea98303948805969` (v2.0.0)
- **License**: Apache License 2.0
- **Note**: Ported to Kotlin as `JlAuthCrypto` by `Jgckm` in [HyperEars PR #129](https://github.com/silverpoetry/HyperEars/pull/129), and subsequently ported to QuickJS in `dailing.t3.driver`. The full Apache-2.0 license text is also preserved verbatim inside `packs/drivers/dailing.t3.driver/driver/driver.js`.

#### NiceHCK Controller (MIT)

- **Source**: [ZaeXT/NiceHCK_Controller](https://github.com/ZaeXT/NiceHCK_Controller/tree/f1348a8d09fc57e3b7098a4f15bae5f926475771)
- **Reviewed Revision**: `f1348a8d09fc57e3b7098a4f15bae5f926475771`
- **License**: MIT License

```text
MIT License

Copyright (c) 2025 Zhang Xinlin

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

#### HyperEars Community Contributors

We gratefully acknowledge the community contributors credited in HyperEars's `THIRD_PARTY_NOTICES.md` and `README.md`:

- **MYHealer** — Edifier 花再 Evo Pro capture evidence ([PR #17](https://github.com/silverpoetry/HyperEars/pull/17))
- **@998-998** — QCY protocol references & `QYCC50S` identifier ([PR #21](https://github.com/silverpoetry/HyperEars/pull/21))
- **Te_River** — Honor X5s Pro SPP frames & hardware verification ([PR #23](https://github.com/silverpoetry/HyperEars/pull/23))
- **aodianjun** — Edifier FitClip Ultra protocol support ([PR #54](https://github.com/silverpoetry/HyperEars/pull/54), [PR #59](https://github.com/silverpoetry/HyperEars/pull/59), [PR #61](https://github.com/silverpoetry/HyperEars/pull/61))
- **sksnnjj** — Edifier FitBuds Turbo plaintext BES protocol ([PR #62](https://github.com/silverpoetry/HyperEars/pull/62))
- **Conastin** — TheAstro OpenPro S2 / FloS2 GATT protocol ([PR #90](https://github.com/silverpoetry/HyperEars/pull/90))
- **ZaneZhang111** — SWARMOO MO3 PRO capture & transport notes ([Issue #97](https://github.com/silverpoetry/HyperEars/issues/97))
- **Jgckm** — DAILING T3 RCSP & `JlAuthCrypto` Kotlin port ([PR #129](https://github.com/silverpoetry/HyperEars/pull/129))
- **kiyonoRin / RIN** — MOONDROP PILL GAIA support ([PR #130](https://github.com/silverpoetry/HyperEars/pull/130))

#### Upstream Protocol Research Projects Cited by HyperEars

- [timschneeb/GalaxyBudsClient](https://github.com/timschneeb/GalaxyBudsClient) — GNU GPL-3.0
- [melianmiko/OpenFreebuds](https://github.com/melianmiko/OpenFreebuds) — GNU GPL-3.0
- [DOHEX/HyperRose](https://github.com/DOHEX/HyperRose) — GNU GPL-3.0 (declared in README)
- [SouthautumnYa/QCYpods](https://github.com/SouthautumnYa/QCYpods) — GNU GPL-3.0 (declared in README)
- [MartinKayJr/TechincsPods](https://github.com/MartinKayJr/TechincsPods) — GNU GPL-3.0 (declared in README)
- [Star-ZER0/Pods-Protocol-Reverse-Engineering](https://github.com/Star-ZER0/Pods-Protocol-Reverse-Engineering) — CC BY-SA 4.0
- [aaronsb/bosectl](https://github.com/aaronsb/bosectl) — MIT
- [danielgjackson/noisecancel](https://github.com/danielgjackson/noisecancel) — MIT
- [Oein/sennheiser-desktop-client](https://github.com/Oein/sennheiser-desktop-client)
- [HellzYeahh/earshot](https://github.com/HellzYeahh/earshot) — MIT
- [Picazsoo/android-momentum-4-widget](https://github.com/Picazsoo/android-momentum-4-widget) — MIT
- [moculll/ScrewVivoTWS](https://github.com/moculll/ScrewVivoTWS)

---

## 2. Other Upstream Protocol References

- **HuaweiPods** — [Nshpiter/HuaweiPods](https://github.com/Nshpiter/HuaweiPods)
  - Author: `Nshpiter`
  - Reviewed Revision: `bb3ffacc04f0e207e4f43b75878c8138b8c8bb61`
  - License: GNU GPL-3.0
  - Scope: Full-lineup Huawei SPP 5A TLV protocol reference (`spp.tlv5a.driver` v2.0.0 / `spp.tlv5a` v2.x).
- **SonyPods ColorOS** — [nicochanyo/sonypods-coloros](https://github.com/nicochanyo/sonypods-coloros)
  - Author: `nicochanyo`
  - Reviewed Revision: `a37e00432ebda6b8a9bd5d23c5cc8e8020eb220a`
  - License: GNU GPL-3.0
  - Scope: Sony Tandem T1 framing and protocol reference (`sony.tandem.driver`).
- **BudsLink** — [maniacx/BudsLink](https://github.com/maniacx/BudsLink)
  - Author: `maniacx`
  - License: GNU GPL-3.0
  - Scope: Sony Tandem T1 protocol and escape/framing test vector reference (`sony.tandem.driver`).
- **MiEarphonePC** — [Tomiya233/MiEarphonePC](https://github.com/Tomiya233/MiEarphonePC)
  - Author: `Tomiya233`
  - Reviewed Revision: `e436525bec54906267bd8ad43c5a495017032a01`
  - Scope: Xiaomi / Redmi MMA & RCSP authentication protocol reference (`xiaomi.mma.driver`).

---

## 3. Core Third-Party Libraries

- [Jetpack Compose & Material 3](https://developer.android.com/compose) — Apache License 2.0
- [QuickJS](https://bellard.org/quickjs/) — MIT License
- [libxposed API](https://github.com/libxposed/api) — Apache License 2.0
- [DexKit](https://github.com/LuckyPray/DexKit) — Apache License 2.0 / LGPL-3.0
- [Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android)
- [COUI KMP](https://github.com/suqi8/coui-kmp)

---

## 4. Trademark & Non-Affiliation Disclaimer

All trademarks, brand names, and product names mentioned in this repository and its device packages are the property of their respective owners and are used solely to describe interoperability and compatibility. BtRemix (`MelodyLinkNeo`) is an independent open-source project and is not affiliated with, endorsed by, or sponsored by any audio equipment or smartphone manufacturer.
