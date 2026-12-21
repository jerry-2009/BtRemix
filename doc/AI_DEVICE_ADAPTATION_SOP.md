# BtRemix 设备适配、验证与发布 SOP

给编程助手的操作教程。以仓库根目录为工作目录，无需访问仓库外的设计文档。按任务选择起点。

| 任务 | 执行范围 | 交付物 |
| --- | --- | --- |
| 新增或修复耳机适配 | 第 1 至 6 步 | 源码、回放用例、候选包、验证结论 |
| 发布已验证的包 | 先执行第 2 步的环境初始化，再执行第 5 至 7 步 | 版本化归档、索引、提交记录 |
| 只写测试群更新 | 直接执行第 8 步 | 可复制的纯文本消息，不修改文件、不发布 |
| 从适配做到内测 | 按顺序执行全部步骤 | 上述结果及待实测项 |

## 制作前先确认三条要求

1. **优先引用已有驱动包。** 先查 [已发布驱动](../repo/index.json)、[驱动源码](../packs/drivers) 和同协议的设备包。已有兼容 `.drpkg` 时，用 `driverRef.id` 引用它。只改匹配、图标、面板或型号参数时，更新设备包即可。
2. **每个设备定义必须声明空间音频。** 新建、修改、迁移的设备包都要在最终的 `manifest.capabilities` 中包含 `"spatial"`。合集逐型号检查，覆盖只读设备和音箱。保留 Melody「音质音效 → 空间音频」入口。第 5.2 节提供成品检查命令。
3. **设备功能调节使用 COUI 半屏页面。** 从 Melody 打开降噪强度、环境声等级、均衡器等设置时，按第 4.3 节配置分区入口，避免弹出独立窗口。

这是制作和交付要求。编译器允许读取没有该声明的旧包，编译成功仍需检查成品。独立驱动包本身没有设备 `manifest`。

## 1. 确认任务和证据

把下面的任务单交给 AI，已有资料可直接填文件路径。先从仓库和提供的材料补齐信息，仅对影响下一步的缺口提问。

```text
请按 doc/AI_DEVICE_ADAPTATION_SOP.md 执行。
目标型号、固件和蓝牙广播名 =
任务范围 = 适配并离线验证 / 真机验证 / 发布 / 仅写更新
协议资料、抓包与各次操作的时间段 =
要求支持的读数和控制项 =
已有设备 ID、复用的驱动 ID 和验证版本、无法复用时的具体差异 =
真机与系统版本、ColorOS Melody 测试条件 =
需要发布时的目标分支、仓库及授权范围 =
写更新时的起始提交（不含）和截止提交（含） =
交付时分开列出已实现、已验证、待验证、缺失证据。
```

先执行 `git status --short --branch`、`git rev-parse HEAD`，检查 [设备和驱动源码](../packs) 与 [已发布索引](../repo/index.json)。记录基线、已有改动、当前版本和驱动依赖。保留其他人的工作。只写更新时以指定提交树为准。

逐项建立证据表，放在交付回复中。每条记录包含「功能、方向与通道、取值或偏移、来源、对应断言、验证状态」。来源写抓包帧号及操作时间段，或协议文档、参考实现的版本与具体位置。将推断和观测分开。缺少写命令或响应证据时，先交付能确认的只读功能和所需补测操作，禁止把示例字节、默认 UUID 或猜测的命令发给真机。

## 2. 准备工具并复现一个样例

以下命令在同一 Bash 会话执行，需可用的 Android Studio JBR 或兼容 JDK、Android SDK、CMake 和 C/C++ 工具链。SDK 通过 `ANDROID_HOME` 或本地 `local.properties` 配置。macOS 可用下列 JBR 路径，其他系统换成本机路径。Windows 可用 `gradlew.bat` 执行对应 Gradle 任务。

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"
btremix_cli() {
    sh ./gradlew -q :tools:btxc:run --args="$1"
}
mkdir -p build
OUT=$(mktemp -d build/btremix-sop.XXXXXX)
echo "$OUT"
btremix_cli "list-templates"
```

`sh ./gradlew` 可用于没有执行位的干净检出。[Gradle 的 run 任务](../tools/btxc/build.gradle.kts) 会构建桌面 QuickJS 库。Shell 在仓库根目录，**传给 btxc 的相对路径从 `tools/btxc/` 开始解析**，因此使用 `../../packs` 和 `../../$OUT`。每次演练使用新目录。任一命令失败时先处理错误，再继续依赖它的步骤。

先生成草稿，再编译并回放仓库里已有断言的[合成 GATT 样例](../packs/examples/standard-earbuds)。新草稿的 `fixtures/` 为空，不能用它证明适配成功。

```bash
btremix_cli "init --family gatt-tlv --id demo.trial --name Trial --mixins battery-lrc,anc-3mode --out ../../$OUT/draft"
btremix_cli "compile --input ../../packs/examples/standard-earbuds --out ../../$OUT/demo --target-schema 6"
btremix_cli "test --input ../../packs/examples/standard-earbuds"
```

预期看到 `demo.earbuds` 编译成功和 `1/1 cases passed`。打开[样例夹具](../packs/examples/standard-earbuds/fixtures/smoke.btfixture.json5)，核对分两次收到的电量帧如何得到左耳 80、右耳 65 且充电、盒子 95。以上数据只用于离线演练。

## 3. 从资料确定传输和实现方式

先按以下顺序判断能否复用驱动，再选容器格式。

1. 对比传输通道、握手代际、帧格式、查询和写入回读。品牌、相似名称或相同 UUID 只能帮助筛选。记录实际测试的驱动 ID、版本和归档路径。
2. 已兼容时先用 `driverRef.config` 和型号模板裁剪能力。少量动作差异用 `driverRef.overrideActions` 交给声明式动作。确需改写收发逻辑时再考虑私有 `overlay.js`。不要复制整份共享脚本。
3. 多款设备缺少同一功能时，先评估兼容扩展原驱动。改动共享驱动要提升驱动版本，并回放所有引用方。确无兼容实现时，记录差异，再选声明式协议或新驱动。

有 HCI 日志时，将已授权的日志放在本地 `$OUT/btsnoop_hci.log`，按实际操作替换时间段，单位为秒。多设备日志可在参数中追加 `--mac` 和目标地址。只有参考实现时，直接按第 1 步记录来源，跳过抓包命令。

```bash
btremix_cli "snoop-inspect --file ../../$OUT/btsnoop_hci.log --segment off=0..5 --segment anc=10..15 --segment ambient=16..20 --out ../../$OUT/capture"
```

核对 `capture/` 下的 `snoop-report.md`、`snoop-report.json`、`device.draft.btdsl.json5` 和 `fixtures/captured.btfixture.json5`。对照同一操作的多次记录，区分请求、响应和耳机主动通知。检查帧长度、大小端、序号、校验、状态位和错误码。可用 BLE Explorer 查看服务和写入、通知特征，再导出骨架到定义 Studio。ATT 句柄和 UUID 需通过服务发现结果对应。只提交脱敏且可复现的最小夹具，排除原始日志、真实地址、序列号与密钥。

| 依据 | 选择 | 从哪里开始 |
| --- | --- | --- |
| 已有兼容驱动，差异仅在参数和功能范围 | v7，`driverRef`，单型号格式 1，合集格式 3 | [单型号](../packs/cleer.arc3/device.btdsl.json5) 和 [合集共享模板](../packs/sony.audio/_templates/base.btdsl.json5) |
| 固定帧、事务和通知可用模板描述 | v6，运行时 API 2，设备包格式 1 | [协议族](../packs/std/families) 和 [能力模板](../packs/std/mixins) |
| 新协议需要多阶段握手或复杂状态机，多型号共用 | 独立 `.drpkg`，`driverFormat = 1`，各设备用 v7 引用 | [驱动清单和脚本](../packs/drivers/example.earbuds.driver) |
| 仅某一型号需拦截或改写已有驱动的行为 | v7，`driverRef` 加 `driver/overlay.js`，设备包格式 2 | [私有补丁示例](../packs/examples/overlay-earbuds) |
| 单型号确需自包含脚本 | v7，`driver/driver.js`，设备包格式 2 | [内联示例](../packs/examples/sandbox-earbuds) |
| 多个型号需要一次安装、统一升级、分别启停 | 设备包格式 3，按型号声明定义和驱动 | [双型号合集](../packs/examples/multi-device-earbuds) |

## 4. 编写最小可验证的设备包

1. 在 `packs/<设备ID>/device.btdsl.json5` 设置唯一 ID、语义版本、显示名和 `manifest.matchers`。先验证目标设备命中、相近型号不误匹配。GATT 分别确认服务、写入和通知特征及 MTU，RFCOMM 确认服务和配对条件，L2CAP 确认 PSM 来源。
2. **声明式路径**。按第 2 步生成骨架，替换 `--family`、`--id`、`--name`、`--mixins` 和输出目录。核对 `$extends`、`$mixins`、`$params` 中每个协议值。按需定义 `protocol.messages`、`transactions` 和 `inboundDecoders`。只保留负载布局与证据一致的模板。
3. **驱动路径**。设 `manifest.schemaVersion: 7`、`runtimeApi: 3`、`requires: ["driver.sandbox.v1"]`。共享驱动放在 `packs/drivers/<驱动ID>/`，包含 `driver.btdsl.json5` 和 `driver/driver.js`。设备的 `driverRef.id` 与驱动清单 ID 一致。优先用 `driverRef.config` 配置差异，声明式接管的动作列入 `driverRef.overrideActions` 并在 `actions` 实现。私有脚本用 `role: "overlay"`，自包含脚本用 `role: "standalone"`。
4. **驱动生命周期**。按 [SDK 声明](../sdk/driver-ts/btremix-driver.d.ts) 注册 `onConnected`、`onBytes`、`onDisconnected` 和 `action.on`。处理拆包、粘包和超时。握手完成调用 `btremix.runtime.markReady()`，失败调用 `failInit`。匹配成功响应后再确认写入，错误响应和超时保留原状态。断开时清理定时器、缓冲和未完成请求。
5. **界面和系统控制**。对照[标准能力字典](../definition-core/src/main/kotlin/com/Fusion/Btremix/definition/api/StandardCapabilityCatalog.kt) 声明 `states`、`actions` 与参数。先实现电量读取，再加控制。用 Studio 预览自动生成的控件和禁用条件。需要展开调节的功能按第 4.3 节配置 COUI 半屏页面。

| 能力 | 常用状态 | 动作或验收点 |
| --- | --- | --- |
| 电量 | `battery.left`、`battery.right`、`battery.case` | `battery.refresh`，同时检查充电标记和未知值 |
| 降噪 | `ancMode`、`ancLevel` | `anc.setMode`、`anc.setLevel`，逐项核对协议枚举与参数 |
| 佩戴 | `wear.left`、`wear.right`、`wear.both` | 摘戴后检查耳机上报和面板同步 |
| 手机侧空间音频（必含） | `manifest.capabilities` 含 `"spatial"` | 检查 Melody 的 `whitelist.function.spatialTypes` 为 `[0,1]` |
| 设备侧音效（按协议） | `eq.preset`、`audio.spatial` | 仅在有协议依据时实现 `eq.setPreset`、`audio.setSpatial` |

加入 [melody-standard](../packs/std/mixins/melody-standard.mixin.btdsl.json5) 或显式声明 [melody.support](../packs/sony.audio/_templates/melody.btdsl.json5)，核对品牌、UUID、产品 ID 和绑定。提供已获授权的 `assets/icon.png` 后验证设备卡片。没有佩戴数据时不要伪造双耳佩戴状态。

**架构限制**。厂商协议留在包内，通用核心、协议层、UI 和 Melody 不加厂商分支。第一方原生扩展必须隔离并显式注册。格式 1 的设备包只含 JSON 和资源，引用驱动也不能夹带脚本。独立驱动和格式 2 设备包各限一个经 SHA-256 校验的纯协议脚本，基础脚本最多 256 KiB，补丁最多 64 KiB。只能在受限 QuickJS 沙箱调用受控 API，禁止文件、网络、反射、Android API、蓝牙句柄和动态加载原生或 JVM 代码。

### 4.1 将多个型号编入同一个设备包

1. 参考[合集清单](../packs/examples/multi-device-earbuds/pack.btdsl.json5)新建下列目录。包 ID 用于安装、升级和卸载。各型号的 `manifest.id` 用于匹配、图标、会话和 Melody，必须全局唯一。迁移已有单包时先处理 ID 冲突，禁用旧包仍会保留其 ID。

```text
packs/<包ID>/
  pack.btdsl.json5
  _templates/earbuds.btdsl.json5
  assets/icon.png
  driver/shared.js
  devices/<型号ID>/
    device.btdsl.json5
    assets/icon.png
    fixtures/smoke.btfixture.json5
```

2. 在 `pack.btdsl.json5` 填写 `id`、`version`、`displayName` 和 1 至 64 个 `devices`。每项的 `source` 填相对于包根的子设备源码路径，如 `devices/example.alpha/device.btdsl.json5`。可选 `defaults.version` 和 `defaults.author` 优先于包级同名字段，子设备显式填写的值优先级最高。修改图标或共享资源也要提升包版本。
3. 每个型号分别设置匹配规则和 `priority`。用 `$extends` 引用 `../../_templates/earbuds.btdsl.json5`，用 `$params` 传入不同参数。可混用纯声明、外部驱动、带补丁的外部驱动和独立内联脚本。使用外部驱动时在子设备内声明 `driverRef.id` 和该型号的 `driverRef.config`。
4. 共享脚本用清单项的 `driver: { entry: "driver/shared.js", role: "overlay" }` 显式指定。所有引用必须同角色、同内容，编译器会计算 SHA-256 并只写入一份。私有脚本放在型号目录的 `driver/overlay.js` 或 `driver/driver.js`，编译器会在归档内用型号 ID 命名。一个型号只选一份包内脚本。覆盖脚本必须引用外部驱动，独立脚本不能同时引用外部驱动。脚本总计最多 1 MiB，各连接独占 QuickJS 会话。
5. 型号目录的 `assets/icon.png` 自动映射为 `assets/devices/<型号ID>/icon.png`。如需指定其他图标，在清单项的 `icon` 填归档内已有的 `assets/` 下 PNG 路径。未指定时先找型号图标，再找包级 `assets/icon.png`，均缺失则显示首字徽标。归档不允许未引用的 JS 或额外 JSON。

### 4.2 统一空间音频和降噪面板

单型号在已有能力数组中追加一次 `"spatial"`，例如 `"capabilities": ["battery", "anc", "spatial"]`。不要把它写进 `requires`。合集可复用 [Sony Audio 基础模板](../packs/sony.audio/_templates/base.btdsl.json5) 的写法。子型号在 `$params.capabilities` 只填自身的其他能力，模板统一追加手机侧入口。

```json5
{
    manifest: {
        capabilities: { $prepend: "$capabilities", $append: ["spatial"] },
    },
}
```

普通数组会覆盖继承值。检查各子定义展开后的结果，不能只看模板或索引汇总。保留 `sound` 分组和空间音频行，避免在 `melody.panel.hideSections`、`hideKeys`、`greyKeys` 中隐藏或禁用。手机侧开关由系统处理，不要为显示入口虚构耳机状态、动作或写命令。

支持主动降噪和环境声的耳机统一使用[三段模式表](../packs/sony.audio/_templates/anc.btdsl.json5)。保持 `ancMode` 枚举、`anc.setMode` 参数、`segmented.options` 和 `melody.anc.modes` 一致，保留 `noise` 分组。下表为面板映射，协议字节由驱动按代际编码。

| 按钮 | 状态值 | Melody modeType | protocolIndex |
| --- | --- | --- | --- |
| 降噪 | `anc` | 5 | 0 |
| 关闭 | `off` | 1 | 1 |
| 环境声 | `ambient` | 2 | 2 |

- **风噪上报**。WF-1000XM3 等机型曾因单独声明 `wind` 出现第四格。Sony Tandem 的三段配置不启用 `config.wind`，把耳机的风噪通知归入降噪。回放时检查关闭、收到风噪通知、切回降噪三个步骤。
- **能力不足**。像 [WF-C510](../packs/sony.audio/_templates/ambient.btdsl.json5) 这样只支持环境声的设备仅给出关闭和环境声。没有降噪能力时不生成降噪区。若 EQ 的 `off` 被误识别为降噪按钮，参考 [LinkBuds](../packs/sony.audio/devices/sony.linkbuds/device.btdsl.json5) 使用 `ui.mode: "merge"`，确认没有重复控件。
- **协议代际**。同一指令在不同代际可能含义相反。Sony Tandem V2 的电量查询码 `0x22` 在 V1 上可能触发关机。先握手确认代际，冲突时停止初始化。ACK 只证明收到命令，写入成功还需匹配回读。

### 4.3 将设备调节项放入 COUI 半屏页面

1. 保留 Melody 原生降噪模式按钮。把需要展开的滑块和关联开关放进同一个 `ui.children` 分区，移除原位置的重复控件。默认的 `inline` 会把普通滑块直接交给宿主选择器，宿主 COUI 不可用时可能回退到系统弹窗。
2. 在 `section` 上设置唯一的 `id`、能说明功能的 `title`、`melodyPresentation: "link"` 和明确的 `linkTarget`。分区路由要求 schema 6 及以上。通用设备设置用 `device`，均衡器用 `eq`，手势用 `gestures`，多点连接用 `multipoint`。同一设备的每个目标只对应一个可见分区。半屏按 `linkTarget` 找到首个匹配分区，`overview` 打开总览，不能用于直达调节项。不要自造 `anc` 等目标。
3. 沿用原有的可见条件、启用条件、状态和写入动作。以下为 [Sony Audio 环境声调节](../packs/sony.audio/_templates/anc.btdsl.json5) 的分区示例。这里的 `ancLevel` 控制环境声等级，范围为 1 至 20，步长为 1。其他设备按实际协议定义范围和含义。

```json5
{
    type: "section",
    id: "ambientLevel",
    title: "环境声调节",
    melodyPresentation: "link",
    linkTarget: "device",
    visibleWhen: { state: "available.anc" },
    children: [
        { type: "slider", state: "ancLevel", action: "anc.setLevel" },
        { type: "switch", state: "anc.voiceFocus", action: "anc.setFocusOnVoice" },
    ],
}
```

4. 分别模拟功能不可用和可用两种状态。不可用时核对隐藏或禁用条件。可用时检查 Melody 投影只有一个可点击的 `LINK` 入口，没有同一调节项的独立 `SLIDER` 行。按目标解析到分区后，核对滑块绑定和写入参数。回放只验证协议，仍须按第 6 步检查真机交互。

## 5. 用回放用例验收并编译候选包

在设备源码旁新增 `fixtures/smoke.btfixture.json5`。参照[完整回放用例](../packs/cleer.arc3/fixtures/smoke.btfixture.json5) 编写 `cases[].steps`。每个用例给出输入和可观察的结果。

| 场景 | 操作和断言 |
| --- | --- |
| 首次连接 | `connect`，按握手顺序交替 `assertTx` 和 `rx`，最后 `awaitReady` |
| 读取和控制 | `action` → `assertTx` → `rx` → `awaitAction` → `assertState`，同时核对通道和字节 |
| 通知和分帧 | 用 `rx.chunks` 拆开一帧，再用一次 `rx` 输入两帧。检查主动通知不会错误完成无关请求 |
| 异常 | 输入错误响应，或用 `advanceTimeMs` 推进超过超时时间。断言 `awaitAction` 的 `expect: "failure"` 和状态未被误改 |

下面用已发布的独立驱动加零脚本设备包演练。从索引确认版本后，直接指定对应归档回放。复制到候选目录是为了校验本地索引，发布时复用原归档。

```bash
DEVICE=cleer.arc3
DRIVER=cleer.v5.driver
ARCHIVE="$DRIVER-1.2.0.drpkg"
mkdir -p "$OUT/drivers/$DRIVER"
cp "repo/drivers/$DRIVER/$ARCHIVE" "$OUT/drivers/$DRIVER/"
btremix_cli "compile --input ../../packs/$DEVICE --out ../../$OUT/devices/$DEVICE --target-schema 7"
btremix_cli "test --input ../../packs/$DEVICE --driver-lib ../../$OUT/drivers/$DRIVER/$ARCHIVE"
btremix_cli "index-repo --repo ../../$OUT --repo-id local-check --name LocalCheck"
```

- 纯声明式设备沿用第 2 步的 `compile` 和 `test`，把输入换成目标目录，正式候选包输出到 `../../$OUT/devices/$DEVICE`。内联驱动使用 schema 7。两者均可跳过 `compile-driver` 和 `--driver-lib`。
- 仅在新建或修改驱动时执行 `btremix_cli "compile-driver --input ../../packs/drivers/$DRIVER --out ../../$OUT/drivers/$DRIVER"`，再用 `--driver-lib` 指向新版本归档。驱动 ID 只写在 `driverRef.id`，验证版本记录在测试报告中。
- 检查编译诊断，确认回放总数大于零、全部通过。找不到用例时检查文件后缀和源码同级的 `fixtures/`。找不到驱动时核对 `driverRef.id`、归档 ID 和路径。失败时定位首个不一致的步骤，对照原始证据更正，再重跑。
- 改动运行时、编译器或 App 时，补跑相关模块测试，如 `sh ./gradlew :tools:btxc:test :driver-runtime-quickjs:test :app:testDebugUnitTest assembleDebug`。有可用测试设备时可运行 `sh ./gradlew connectedAndroidTest`。

### 5.1 验收合集包

在第 2 步的 Bash 会话中，用 Sony Audio 1.0.4 演练复用驱动。换成自己的合集时，逐一准备依赖归档，将筛选条件改成目标型号。

```bash
BUNDLE=../../packs/sony.audio
DRIVER=sony.tandem.driver
ARCHIVE="$DRIVER-1.0.2.drpkg"
mkdir -p "$OUT/drivers/$DRIVER"
cp "repo/drivers/$DRIVER/$ARCHIVE" "$OUT/drivers/$DRIVER/"
LIB="../../$OUT/drivers/$DRIVER/$ARCHIVE"
btremix_cli "compile --input $BUNDLE --out ../../$OUT/devices/sony.audio --target-schema 7"
btremix_cli "test --input $BUNDLE --driver-lib $LIB"
btremix_cli "test --input $BUNDLE --driver-lib $LIB --filter sony.wf1000xm3/*"
sh ./gradlew :app:testDebugUnitTest --tests '*SonyAudioPackageTest'
btremix_cli "index-repo --repo ../../$OUT --repo-id local-check --name LocalCheck"
```

该版本覆盖 63 款设备、68 项回放，筛选 WF-1000XM3 后为 1 项。[面板回归测试](../app/src/test/java/com/Fusion/Btremix/definition/packages/SonyAudioPackageTest.kt) 逐型号检查空间音频投影、降噪按钮、写入参数和环境声半屏入口。预期 18 款三段、1 款两段、44 款无降噪区。其他产品按实际能力验收。确认只生成一个合集归档，索引的 `deviceCount`、型号摘要和 `driverRefs` 与归档相符。

### 5.2 检查候选索引

使用 Python 3 校验本地索引和归档。这里假设仓库自包含且使用项目生成的相对路径。核对输出中包含本次目标 ID 和版本，避免旧版本被误判为成功。

```bash
python3 - "$OUT" <<'PY'
import hashlib, json, pathlib, sys, zipfile
root = pathlib.Path(sys.argv[1])
index = json.loads((root / "index.json").read_text(encoding="utf-8"))
if not index["devices"] and not index["drivers"]:
    raise SystemExit("索引中没有候选包")
drivers = {item["id"] for item in index["drivers"]}
for item in index["drivers"] + index["devices"]:
    data = (root / item["url"]).read_bytes()
    if len(data) != item["sizeBytes"] or hashlib.sha256(data).hexdigest() != item["sha256"]:
        raise SystemExit("归档不一致 " + item["url"])
    refs = item.get("driverRefs") or ([item["driverRef"]] if item.get("driverRef") else [])
    for ref in refs:
        if ref not in drivers:
            raise SystemExit("缺少驱动 " + ref)
    if item.get("packageFormat") == 3 and len(item.get("devices", [])) != item.get("deviceCount"):
        raise SystemExit("型号数量与摘要不一致 " + item["id"])
    print(item["id"], item["version"], item["sha256"])
for item in index["devices"]:
    with zipfile.ZipFile(root / item["url"]) as archive:
        package = json.loads(archive.read("package.json"))
        models = package["devices"] if package["packageFormat"] == 3 else [package]
        if len(models) != item.get("deviceCount", 1):
            raise SystemExit("归档型号数不符 " + item["id"])
        for model in models:
            definition = json.loads(archive.read(model["entry"]))
            manifest = definition["manifest"]
            if "spatial" not in manifest.get("capabilities", []):
                raise SystemExit("缺少 spatial " + manifest["id"])
            melody = definition.get("melody", {})
            if not melody.get("support") or "sound" in melody.get("panel", {}).get("hideSections", []):
                raise SystemExit("检查 Melody 音质音效入口 " + manifest["id"])
        print(item["id"], len(models), "款已检查空间音频声明")
PY
```

## 6. 真机验证

1. 本地安装时在「定义」先导入依赖的驱动包，再导入设备包。在线安装时点「定义」右上角云下载图标，搜索目标设备，检查缺少的驱动能否自动安装。商品名相近的设备也要核对匹配结果。
2. 连接并绑定目标定义，确认会话由 `Initializing` 进入 `Ready`。分别测试冷启动、断开重连、后台恢复，检查旧会话是否影响新连接。
3. 比对左右耳、充电盒和充电状态。分别从 App 与耳机实体操作切换模式，观察设备实际反应及状态回读。检查未支持的功能不会误发写入。
4. 在目标手机确认「音质音效 → 空间音频」可见、可操作，返回后检查选中状态。记录系统版本和输出设备限制。逐档切换降噪，核对耳机、App、Melody 三端同步。检查卡片图标。点击调节入口，确认 COUI 半屏直接显示目标分区，没有独立弹窗或总览回退。拖动滑块并松手，核对设备回读和界面显示，关闭半屏后应回到原 Melody 页面。具备佩戴绑定及至少两种降噪模式时，长按音量条并测试重连。
5. 对合集使用有实测依据的型号分别连接，核对图标、驱动参数和状态隔离。在包详情关掉单个型号，确认同包其他型号仍能匹配。重启后核对开关，再测试包总开关。只升级包版本并替换图标，确认设备页和 Melody 均刷新。
6. 记录手机、系统、耳机、固件、包版本、步骤、预期与实际结果。无硬件时标明「离线回放通过，真机待验证」，列出待测项。将脱敏证据随交付回复提供。

## 7. 发布到包仓库

只在任务包含发布时执行。先查 [官方仓库说明](../repo/README.md)，核对设备包与驱动各自的版本。复用已发布版本时比对摘要，同版本内容不同就停止并修正版本号。保留旧归档。

1. 从 `$OUT` 仅复制本次要发布的归档到 `repo/devices/<包ID>/<包ID>-<版本>.dcpkg` 和 `repo/drivers/<驱动ID>/<驱动ID>-<版本>.drpkg`。已有相同归档直接复用。不要复制演练包、展开的 JSON、临时索引或调试材料。
2. 执行 `sh ./gradlew :tools:btxc:indexOfficialRepo`，检查 `git diff -- repo/index.json`。索引按 ID 选最高语义版本。将第 5 步校验命令首行中的 `"$OUT"` 替换为 `repo` 再运行，逐项确认目标版本、摘要和依赖。
3. 执行 `git status --short --branch`、`git diff --check`。按明确文件路径暂存源码、用例、归档和索引，检查 `git diff --cached --stat`。有其他暂存项时使用 `git commit --only -m "feat(packs): publish …" -- <本次文件路径列表>` 隔离提交，替换占位内容。
4. 已获推送授权时核对远端和目标分支，执行 `git push origin HEAD:<目标分支>`。用 `git ls-remote origin refs/heads/<目标分支>` 与 `git rev-parse HEAD` 对照。遇到分支分叉先检查新增提交，避免强推。上线后从客户端刷新源，复测搜索、安装和依赖解析。

## 8. 从 Git 生成纯文本测试群更新

仅整理更新时从这里开始，无需构建或编辑设备包。把 `BASE` 换成用户给出的提交，`END` 固定为目标构建对应的提交。下面演示从某次提交之后统计到当前分支最新提交。

```bash
BASE=d70293f02181694143ad2f2e5ebebb0c000d9fcb
END=$(git rev-parse HEAD)
git merge-base --is-ancestor "$BASE" "$END" &&
git log --reverse --format='%h %s' "$BASE..$END" &&
git diff --stat "$BASE" "$END"
git show "$END:repo/index.json"
```

1. 确认起点是终点的祖先。若不成立，先核对分支和提交范围。双点范围排除起点、包含终点。未提交改动不计入，已回滚的功能不宣传。
2. 用 `git diff "$BASE" "$END" -- <路径>` 核对最终行为。按功能合并重复提交，优先写用户能看到的变化。以截止提交的索引和归档确认实际上架的型号、版本和能力。没有包仓库的旧版本可跳过索引检查。
3. 分开写新增、优化、修复及待验证项。将实现细节改写为用户能执行的操作。例如把「重连时清除 ANC 缓存」写为「修复耳机断开重连后，音量面板降噪状态偶尔不刷新的问题」。避免将离线用例写成真机兼容结论。
4. 按下面的格式输出纯文本，去掉空项、占位符、Markdown 标记和表情。公告直接交付给用户，未经授权不代发。仓库 `doc/` 只存教程，生成的公告、日志和报告不写入该目录。

```text
BtRemix 内测更新

一、主要变化
1. [新增或改进了什么，用户从哪里进入]

二、设备适配
1. [型号、可测试功能、固件限制及是否需要更新设备包]

三、问题修复
1. [操作场景和原有异常]

四、测试重点
1. [具体操作和预期结果]
2. [尚未实测的机型或功能]

遇到异常请提供手机型号、系统版本、耳机型号与固件、设备包版本、复现步骤及脱敏日志或录屏。
```
