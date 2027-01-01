![MelodyLinkNeo · BtRemix 蓝牙音频设备中心](assets/melodylink-banner.png)

# BtRemix (`MelodyLinkNeo`)

<p align="center">
  <strong>可扩展的蓝牙音频设备中心与 ColorOS Melody Xposed 桥接模块</strong>
</p>

<p align="center">
  <img alt="Version" src="https://img.shields.io/badge/version-v1.4-005AC1" />
  <img alt="Android" src="https://img.shields.io/badge/Android-15%2B%20(API%2035%2B)-3DDC84" />
  <img alt="libxposed" src="https://img.shields.io/badge/libxposed-API%20101-006A6A" />
  <img alt="Sandbox" src="https://img.shields.io/badge/Driver%20Sandbox-QuickJS-B8452C" />
  <img alt="UI" src="https://img.shields.io/badge/UI-Material%203%20Expressive-6750A4" />
</p>

BtRemix（应用显示名 **MelodyLinkNeo**，应用包名 `com.Fusion.Btremix`）是一个基于 **包驱动架构** 的跨品牌蓝牙音频设备控制中心。它通过独立进程隔离的协议沙箱与声明式设备定义，在不向核心代码硬编码任何厂商逻辑的前提下，将第三方耳机与音响的电量、降噪、均衡器、空间音频等功能原生投影到 **ColorOS Melody** 系统控制面板与音量条面板中。

<img align="left" width="68" alt="MelodyLinkNeo 五条声波应用图标" src="assets/melodylink-icon.png" />

**桌面图标**采用深蓝底色，五根圆角声波条从青蓝过渡到浅蓝和蓝紫。启动器可将图标裁切为圆形或圆角方形，开启 Android 主题图标后，声波轮廓会跟随系统配色。

<br clear="left" />

---

## 核心特性

- **ColorOS Melody 原生面板桥接**
  - 通过 **AIDL 单会话共享**机制，App 界面与 `com.oplus.melody` / `com.oplus.wirelesssettings` 宿主共享同一条蓝牙控制通道，避免重复建连与状态冲突。
  - 内置 **DexKit 动态锚点定位**，宿主版本更新后可自动重新定位锚点并上报覆盖率。
  - 支持原生 **COUI 半屏控制面板**、设备卡片图标投影及 **音量面板降噪（ANC）快捷联动**。
- **包驱动的协议解耦生态**
  - 使用 `.btdsl.json5` 描述设备匹配规则、状态、动作、UI 与 Melody 投影。
  - 支持 **独立协议驱动包（`.drpkg`）** 与 **设备定义包（`.dcpkg`）** 解耦分发：
    - 格式 1：零脚本声明式 / 引用外部驱动的单型号设备包
    - 格式 2：携带受限 `overlay.js` 或 `driver.js` 脚本的单型号设备包
    - 格式 3：多型号合集包（一次安装、统一升级、按型号独立启停）
- **QuickJS 独立进程隔离沙箱**
  - 协议脚本运行在 `android:isolatedProcess="true"` 的隔离服务中，通过受控 API 通信，禁止文件、网络、反射与原生动态加载。
  - 基础驱动脚本上限 256 KiB，覆盖补丁脚本上限 64 KiB，全部归档与脚本均经过 SHA-256 校验。
- **多通道蓝牙传输引擎**
  - 统一调度 **BLE GATT**、**经典蓝牙 RFCOMM / SPP** 与 **L2CAP CoC** 会话，支持蓝牙连接后自动建立与释放会话。
- **在线静态包仓库**
  - 内置官方源（优先访问 GitHub Raw，失败自动回退 jsDelivr），也支持添加自建 HTTPS 仓库源。
  - 安装设备包时自动补齐缺失驱动并同步升级依赖，支持按配对名称推荐与一键更新，严格校验索引摘要与包大小。
- **Material 3 Expressive & Liquid Glass 界面**
  - 支持动态取色（壁纸取色）、浅色/深色/跟随系统主题与折射式液态玻璃底栏（`Liquid-Glass-Android`）。
  - 内置 **开发者工具**（默认收起于「设置 → 开发者」）：**Melody 诊断**、**BLE Explorer**（扫描/GATT 调试/抓包导出骨架）和 **定义 Studio**（编辑/校验/模拟预览）。

---

## 官方仓库已收录设备

以下列表来自当前仓库 [`repo/index.json`](repo/index.json)：

<!-- packages:start -->
| 设备包 | 包 ID | 当前版本 | 依赖驱动 | 型号数 |
| --- | --- | --- | --- | --- |
| AKG N5 Hybrid | `akg.n5_hybrid` | `1.0.3` |  | 1 |
| Bose QuietComfort / NC 700 | `bose.bmap.pack` | `1.0.2` | `bose.bmap.driver` (1.0.2) | 11 |
| Cleer ARC 3 | `cleer.arc3` | `2.2.2` | `cleer.v5.driver` (1.2.0) | 1 |
| DAILING T3 | `dailing.t3.pack` | `1.0.1` | `dailing.t3.driver` (1.0.1) | 1 |
| EARFREE i5 / StarRing Ultra | `earfree.stream.pack` | `1.0.1` | `earfree.stream.driver` (1.0.1) | 2 |
| EDIFIER / 花再 BES | `edifier.bes.pack` | `1.0.2` | `edifier.bes.driver` (1.0.1) | 4 |
| Flo S2 / OpenPro S2 | `flo.s2.pack` | `1.0.1` | `flo.s2.driver` (1.0.1) | 2 |
| 水月雨 SPP 五款 | `moondrop.direct` | `1.0.1` | `moondrop.gaia.driver` (1.6.1) | 5 |
| Moondrop 通用合集 | `moondrop.universal` | `0.3.2` | `moondrop.gaia.driver` (1.6.1) | 3 |
| NiceHCK YuanDao OriG in | `nicehck.orig.pack` | `1.0.1` | `nicehck.orig.driver` (1.0.1) | 1 |
| QCY Crossky C50S | `qcy.c50s.pack` | `1.0.3` | `qcy.c50s.driver` (1.0.2) | 1 |
| ROSE BudsFeel / Ceramics Ultra / Furina | `rose.budsfeel.pack` | `1.0.1` | `rose.budsfeel.driver` (1.0.2) | 3 |
| ROSE Ceramics X | `rose.ceramicsx.pack` | `1.0.1` | `rose.ceramicsx.driver` (1.0.1) | 1 |
| Samsung Galaxy Buds 合集 | `samsung.buds.pack` | `1.0.1` | `samsung.buds.driver` (1.0.1) | 11 |
| Sennheiser MOMENTUM 4 / ACCENTUM | `sennheiser.gaia.pack` | `1.0.2` | `sennheiser.gaia.driver` (1.0.2) | 3 |
| Sony 耳机与音响合集 | `sony.audio` | `1.0.5` | `sony.tandem.driver` (1.0.2) | 63 |
| 华为 FreeBuds / FreeClip / FreeArc / Eyewear 与荣耀 X5s Pro | `spp.tlv5a` | `2.1.0` | `spp.tlv5a.driver` (2.0.0) | 21 |
| SWARMOO MO3 PRO | `swarmoo.mo3.pack` | `1.0.1` | `swarmoo.mo3.driver` (1.0.1) | 1 |
| Technics EAH-AZ | `technics.race.pack` | `1.0.1` | `technics.race.driver` (1.0.1) | 5 |
| vivo / iQOO TWS 合集 | `vivo.tws.family` | `1.0.1` | `vivo.gaia.driver` (1.0.1) | 19 |
| 小米 / Redmi 耳机合集 (MMA) | `xiaomi.mma` | `4.0.0` | `xiaomi.mma.driver` (3.0.0) | 37 |
<!-- packages:end -->

> 具体可用功能因耳机型号与固件版本而异。离线安装与自建源格式见 [`repo/README.md`](repo/README.md)。

---

## 环境要求与快速上手

### 运行环境

- **Android 系统**：Android 15 及以上（`minSdk = 35`，`targetSdk = 37`）
- **宿主环境**：ColorOS 设备（包含 `com.oplus.melody` 与 `com.oplus.wirelesssettings`）
- **模块框架**：支持 **libxposed API 101** 的 LSPosed 框架

### 使用步骤

1. 安装 **MelodyLinkNeo**（`BtRemix`）APK。
2. 在 **LSPosed** 中启用模块 `BtRemix Melody Bridge`，作用域包含：
   - `com.oplus.melody`
   - `com.oplus.wirelesssettings`
   - `com.heytap.mydevices`（设备服务 / 流体云胶囊）
   - `com.android.bluetooth`（推荐，仅做轻量 `bindService` 保活，不注入协议栈）
3. 首次勾选 `com.android.bluetooth` 后请**重启手机**生效（首页可选择重启作用域，系统蓝牙默认不选，重启会断开所有蓝牙连接），随后打开 **MelodyLinkNeo** 确认模块状态与锚点覆盖率。
4. 前往 **定义 → 右上角云下载图标**，同步官方源并安装所需的设备包（缺少的驱动会自动安装）。
5. 授予蓝牙相关权限；如需在连接耳机时自动接入系统面板，请在 **设置 → 蓝牙连接时自动建立会话** 中开启开关，并可按需开启 **在最近任务中隐藏** 与忽略电池优化。

> 设备适配、测试与发布流程请参阅 [`doc/AI_DEVICE_ADAPTATION_SOP.md`](doc/AI_DEVICE_ADAPTATION_SOP.md)。

---

## 项目结构

```text
BtRemix/
├── app/                     # Android 主应用、UI（Compose M3 Expressive + Liquid Glass）、蓝牙传输与 Melody Xposed 桥接
├── definition-core/         # 设备定义 DSL 模型、标准能力字典、校验器、包格式与匹配逻辑
├── definition-runtime/      # 声明式协议编解码与定义会话运行时
├── driver-runtime-api/      # 驱动沙箱接口与跨进程通信协议定义
├── driver-runtime-quickjs/  # QuickJS 原生引擎封装（Android NDK + 桌面端回放库）
├── protocol-extension-api/  # 第一方编译期协议扩展接口
├── tools/btxc/              # CLI 工具：编译、离线夹具回放、btsnoop 分析与仓库索引生成
├── packs/                   # 设备包与驱动源码
│   ├── std/                 # 标准协议族（families）与能力模板（mixins）
│   ├── drivers/             # 独立协议驱动源码
│   ├── examples/            # 声明式 / 内联沙箱 / 覆盖补丁 / 多型号合集示例
│   ├── sony.audio/          # Sony 耳机与音响合集包
│   ├── xiaomi.mma/          # 小米 / Redmi MMA 设备包
│   └── cleer.arc3/          # Cleer ARC 3 设备包
├── repo/                    # 官方静态包仓库（index.json、.dcpkg、.drpkg）
├── sdk/driver-ts/           # QuickJS 驱动 TypeScript 类型声明（btremix-driver.d.ts）
└── doc/                     # 教程与可逐步执行的 SOP
```

---

## 构建、测试与 `btxc` 工具链

### 开发环境要求

- **JDK**：兼容的 JDK 或 Android Studio 内置 JBR（macOS 示例：`/Applications/Android Studio.app/Contents/jbr/Contents/Home`）
- **Android SDK**：`compileSdk = 37`，`minSdk = 35`，`NDK 28.2.13676358`，`CMake 3.22.1`
- **C/C++ 工具链**：用于构建桌面端 `libbtremix_driver`（供单元测试与 `btxc` 离线回放使用）

### 常用构建与测试命令

在仓库根目录执行（macOS 如未配置系统 Java，请先导出 `JAVA_HOME`）：

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"

# 编译 Debug APK
./gradlew :app:assembleDebug

# 运行核心单元测试（含桌面 QuickJS 回放）
./gradlew :tools:btxc:test :driver-runtime-quickjs:test :app:testDebugUnitTest
```

> Windows 请使用 `gradlew.bat` 执行对应任务。

### `btxc` 命令行工具

Gradle 的 `:tools:btxc:run` 默认以 `tools/btxc/` 为工作目录，传入相对路径时请以 `../../` 回到仓库根目录：

```bash
# 查看内置协议族与能力模板
./gradlew -q :tools:btxc:run --args="list-templates"

# 生成设备包脚手架
./gradlew -q :tools:btxc:run --args="init --family gatt-tlv --id demo.trial --name Trial --mixins battery-lrc,anc-3mode --out ../../build/demo-draft"

# 编译设备包 / 独立驱动包
./gradlew -q :tools:btxc:run --args="compile --input ../../packs/examples/standard-earbuds --out ../../build/demo-out --target-schema 6"
./gradlew -q :tools:btxc:run --args="compile-driver --input ../../packs/drivers/cleer.v5.driver --out ../../build/drivers-out"

# 运行离线回放夹具
./gradlew -q :tools:btxc:run --args="test --input ../../packs/cleer.arc3 --driver-lib ../../repo/drivers/cleer.v5.driver/cleer.v5.driver-1.2.0.drpkg"

# 分析 btsnoop HCI 日志并生成草稿与夹具
./gradlew -q :tools:btxc:run --args="snoop-inspect --file ../../build/btsnoop_hci.log --segment off=0..5 --segment anc=10..15 --out ../../build/capture"

# 重新生成官方仓库索引
./gradlew :tools:btxc:indexOfficialRepo
```

完整的设备适配、离线验收、真机验证与仓库发布流程请参阅 **[AI 设备适配与发布教程](doc/AI_DEVICE_ADAPTATION_SOP.md)**。

---

## 文档规则

- 仓库内 [`doc/`](doc/) 仅存放教程与可逐步执行的 SOP。
- 仓库静态包布局与索引规范见 [`repo/README.md`](repo/README.md)。

---

## 开源组件与致谢

### 协议参考与开源致谢

- **[HyperEars](https://github.com/silverpoetry/HyperEars)**（`silverpoetry` · GNU GPL-3.0-only，参考基线 `v4.1.0` / `4b5ab1a`）— 本仓库多品牌蓝牙耳机 QuickJS 驱动与设备包（包括 Bose BMAP、DAILING T3、EARFREE / StarRing、Edifier BES、Flo S2、MOONDROP Direct SPP、NiceHCK OriG in、QCY C50S、ROSE BudsFeel / Ceramics X、Samsung Galaxy Buds、Sennheiser GAIA、Sony WH-1000XM4 握手参考、荣耀 X5s Pro 与早期华为 5A TLV、SWARMOO MO3、Technics RACE、vivo / iQOO GAIA 等）参考了 HyperEars 的协议文档、编解码逻辑、状态机边界与型号画像，在此谨向原作者与社区贡献者致以诚挚感谢。
- **[HuaweiPods](https://github.com/Nshpiter/HuaweiPods)**（`Nshpiter` · GNU GPL-3.0）— 华为全系 SPP 5A TLV 协议参考（`spp.tlv5a` v2.x）
- **[SonyPods ColorOS](https://github.com/nicochanyo/sonypods-coloros)**（`nicochanyo` · GNU GPL-3.0）与 **[BudsLink](https://github.com/maniacx/BudsLink)**（`maniacx` · GNU GPL-3.0）— Sony Tandem T1 协议参考（`sony.tandem.driver`）
- **[MiEarphonePC](https://github.com/Tomiya233/MiEarphonePC)**（`Tomiya233`）— 小米 / Redmi MMA 与 RCSP 认证协议参考（`xiaomi.mma.driver`）

> 完整的协议来源对照表、GPL-3.0 修改说明以及上游许可证原文（含 Apache-2.0 与 MIT）请见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

### 核心组件与依赖

- [Jetpack Compose & Material 3](https://developer.android.com/compose) — 声明式 UI 与 Material 3 Expressive 体系
- [QuickJS](https://bellard.org/quickjs/) — 轻量级嵌入式 JavaScript 协议沙箱引擎
- [libxposed API](https://github.com/libxposed/api) — 现代 Xposed 模块接口规范
- [DexKit](https://github.com/LuckyPray/DexKit) — 高性能 DEX 字节码解析与动态锚点定位
- [Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android) — 底部折射液态玻璃导航栏组件
- [COUI KMP](https://github.com/suqi8/coui-kmp) — 系统风格半屏设备面板界面组件

---

<p align="center">
  Built by <strong>FusionBT</strong> · BtRemix / MelodyLinkNeo
</p>

## 开源许可

本项目采用 [GNU GPL v3.0](LICENSE)。第三方组件、上游协议参考与修改说明见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

所有商标、品牌与产品名称仅用于描述兼容性，归其各自权利人所有。本项目与相关硬件或手机厂商无隶属关系。
