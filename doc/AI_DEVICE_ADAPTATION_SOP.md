# BtRemix AI 设备适配与验证 SOP

本文件是给编码 AI 执行的规范，不是背景介绍。开始任何设备包、驱动、匹配、验证或连接排障工作前，必须完整读取本文件和仓库根目录 `AGENTS.md`。

执行原则：

- **先找证据，再改文件。** 不得凭品牌、相似型号、默认 UUID、示例字节或记忆补协议。
- **优先复用，再做最小差异。** 能改配置就不复制驱动；能改设备包就不改宿主。
- **先离线闭环，再声称真机可用。** 离线回放只证明回放覆盖的模型行为。
- **源码是工程事实。** 文档用于定位，不覆盖当前解码器、校验器、编译器和测试的实际行为。
- **保留用户工作。** 不清理、不重排、不提交与本任务无关的现有改动。

## 0. 原材料优先级

### 0.1 硬规则

在目标型号、固件、传输通道和操作范围可比时，原材料权威顺序固定为：

```text
现有项目 > 从官方 App 提取的协议 > Android 抓包
```

- **现有项目**包括：当前源码中的编码器/解码器/校验器、已注册驱动、现有设备包、已发布 `.drpkg`/`.dcpkg`、已有夹具、测试和仓库索引。
- **从官方 App 提取的协议**包括：官方 Android App 的版本与摘要、对应类/方法/资源、命令构造、响应解析、状态机、枚举和常量。
- **Android 抓包**包括：HCI btsnoop、BLE/GATT、SPP/RFCOMM、L2CAP 日志，以及每个操作对应的精确时间区间和帧。

同一类材料内部再按以下顺序采用：

1. 当前可执行源码、Schema、校验器及通过测试的包；
2. 当前版本的已发布归档与索引；
3. 可复现的测试、夹具和日志；
4. 设计稿、交接文档和注释。

### 0.2 适用性门槛

优先级只在证据适用范围可比时生效：

- 型号、固件代际、传输、通道和控制动作必须对应；
- 合成示例、模板占位 UUID、演示命令和 `fixtures` 中的虚构字节只能证明工具链，不能证明真实设备；
- 另一固件、另一硬件代际或另一传输的经验只能用于筛选候选，不能直接沿用写命令；
- 官方 App 协议可以说明“App 预期如何工作”，但不能单独证明某个 App 版本一定向目标固件执行了该分支；
- Android 抓包可以证明某次实际操作观察到什么，但未抓到的失败码、并发行为和其他功能不能自动补全。

### 0.3 冲突处理

当高优先级材料与低优先级材料矛盾时：

1. 停止写入真机，不把两套字节拼接成猜测命令；
2. 记录双方的文件、版本、固件、帧号、时间段和冲突点；
3. 判定是型号/固件/传输不适用，还是现有项目实现缺陷；
4. 优先寻找高优先级材料中的同范围实现或校验证据；
5. 仍不能解释时，只交付证据支持的只读功能、候选草稿和待补测步骤。

不得因为低优先级抓包看起来“更新”就静默覆盖高优先级实现；也不得因为高优先级示例是合成的就把它当真实协议证据。

## 1. 任务路由

先判断任务类型，只执行对应范围。

| 任务类型 | 必须完成的阶段 | 默认不授权 |
| --- | --- | --- |
| 仅调查/诊断 | 0、2、3；给出原因与证据 | 修改代码或包 |
| 新增或修复适配 | 0、2 至 10 的离线验证与成品检查 | 修改宿主或扩展 Schema |
| 真机验证 | 0、2、3、5、6、10、11 | 未经要求修改协议 |

## 2. 输入合同与开场检查

### 2.1 从任务提取字段

开始工作前整理以下字段；已有值直接用，缺失项只问会影响下一安全动作的问题。

```text
TARGET_MODEL=
TARGET_FIRMWARE=
ADVERTISED_NAME=
TRANSPORT=unknown | gatt | rfcomm | l2cap | dual
REQUIRED_READS=
REQUIRED_CONTROLS=
KNOWN_DEVICE_ID=
KNOWN_DRIVER_ID_AND_VERSION=
PROVIDED_MATERIALS=
CAPTURE_OPERATIONS_AND_TIME_RANGES=
ANDROID_PHONE_AND_OS=
MELODY_TEST_ENVIRONMENT=
TASK_SCOPE=investigate | adapt | device-test | publish | release-notes
PUBLISH_BRANCH_AND_AUTHORIZATION=
UPDATE_COMMIT_RANGE=
```

不要向用户询问仓库里已经能查到的事实。先检查索引、源码、测试和现有包。

### 2.2 只读基线检查

在 `BtRemix` 仓库根目录执行：

```bash
git status --short --branch
git rev-parse HEAD
```

同时检查：

```text
repo/index.json
packs/drivers/
packs/<candidate-device>/
packs/std/
packs/examples/
repo/drivers/
repo/devices/
```

记录：

- 当前提交和已有未提交改动；
- 目标型号是否已有设备包、合集项或归档；
- 是否有可复用驱动、兼容版本和引用方；
- 现有夹具覆盖了哪些成功、失败和超时路径；
- 现有仓库索引是否需要在本次适配范围内更新。

禁止覆盖、格式化或删除与本任务无关的现有改动。

## 3. 建立证据台账

### 3.1 最低记录格式

每个拟实现或修改的行为至少有一条台账：

| 字段 | 要求 |
| --- | --- |
| `feature` | 功能，例如“读取左耳电量”“设置 ANC 模式” |
| `direction` | TX / RX / notification / state mapping |
| `channel` | GATT、RFCOMM、L2CAP、dual 或驱动逻辑通道 |
| `encoding` | 命令、字段偏移、长度、字节序、位掩码、枚举、校验、序号 |
| `source_level` | `PROJECT` / `OFFICIAL_APP` / `ANDROID_CAPTURE` |
| `source_locator` | 文件与符号、App 版本与方法、日志帧号与时间段 |
| `observation` | 实际看到或从实现确认的事实 |
| `inference` | 推断内容；没有证据时必须留空 |
| `assertion` | 对应 TX/RX/state/action 断言 |
| `status` | implemented / replayed / device-verified / pending |

至少保留一张以下形式的表：

```text
feature | dir | channel | bytes/offset | source | assertion | status
```

### 3.2 证据准入

- 写命令必须同时有命令作用、参数编码、预期响应或回读方式；只有命令码不能直接发真机。
- 枚举必须能对应到用户可见动作和真实字节；不得按数组下标猜。
- 多字节字段必须确认大小端、符号、缩放和未知值。
- 变长帧必须确认长度覆盖范围、转义、序号、校验覆盖区间和错误恢复。
- 主动通知与请求响应共用通道时，必须有命令/载荷/序号等区分条件。
- “当前状态”和“命令已接受”不是同一事实；不能只凭链路 ACK 声称物理设置成功。
- 缺少依据时只实现能确认的只读项，并在交付中列出需要补测的操作。

## 4. 架构红线与制作前检查

以下规则优先级高于“模板能这样写”或“编译器目前不报错”。

1. **核心零厂商化。** `app/`、`definition-core/`、`definition-runtime/`、`driver-runtime-*`、通用协议层、UI 和 Melody 不得写厂商名、型号名、厂商 UUID、Company ID、广播后缀或机型特判。
2. **不随意扩展协议。** 优先用现有 `manifest.matchers`、DSL、通用传输和 QuickJS API。为单机型新增 Schema、Capability 或宿主 API 前必须得到用户明确确认。
3. **可执行内容只允许沙箱 JS。** 设备/驱动包禁止 `.so`、`.dex`、`.jar`、`.class` 或动态加载器。格式 1 设备包只能是 JSON 和资源；独立 `.drpkg` 与含脚本设备包只能携带一个受限 QuickJS 脚本或设备私有 overlay。
4. **空间音频必含。** 新建、修改或迁移的每个官方设备定义，最终 `manifest.capabilities` 必须包含 `"spatial"`。合集逐型号检查，包括只读设备和音箱。不要把它写进 `manifest.requires`。
5. **保留 Melody 入口。** 最终定义必须有 `melody.support`，且 `sound` 分组和空间音频行不得被 `hideSections`、`hideKeys` 或 `greyKeys` 隐藏、禁用。
6. **COUI 半屏。** 从 Melody 打开降噪强度、环境声等级、均衡器等调节区时，使用 section 的 `melodyPresentation: "link"` 和明确的合法 `linkTarget`；不要留下重复 inline 控件。
7. **未知值诚实表达。** 没有佩戴、电量或设备侧空间音频协议证据时，不凭 UI 需要伪造状态。

这些是交付门禁。`btxc` 能编译不等于官方成品检查通过。

## 5. 工具准备和工具链自检

### 5.1 环境

需要可用的 Android Studio JBR 或兼容 JDK、Android SDK、CMake 和 C/C++ 工具链。macOS 示例：

```bash
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
export PATH="$JAVA_HOME/bin:$PATH"
sh ./gradlew -q :tools:btxc:run --args="list-templates"
```

Windows 用 `gradlew.bat`；Linux 换成本机 JDK 路径。`sh ./gradlew` 可用于干净检出没有执行位的情况。

工作目录是 `BtRemix` 仓库根目录。`btxc` 由 Gradle `run` 启动后，其相对输入/输出路径从 `BtRemix/tools/btxc/` 解析：

- 仓库 `packs/`：`../../packs`
- `BtRemix/build/...`：`../../build/...`
- 仓库外 `FusionBT/docs/...`：`../../../docs/...`

为减少误判，脚本可使用绝对路径或固定 `OUT` 绝对目录。

### 5.2 最小工具自检

每次开始适配先复现仓库已有合成样例，不拿新建空夹具证明成功：

```bash
btxc() {
  sh ./gradlew -q :tools:btxc:run --args="$1"
}

mkdir -p build
OUT="$(mktemp -d "$PWD/build/btremix-sop.XXXXXX")"

btxc "list-templates"
btxc "compile --input ../../packs/examples/standard-earbuds --out $OUT/demo --target-schema 6"
btxc "test --input ../../packs/examples/standard-earbuds"
```

这里 `OUT` 是绝对路径，不能再拼 `../../`。预期样例编译成功且回放全部通过。若失败，先修环境或记录基线阻塞，不继续生成依赖它的候选包。

## 6. 选择实现方式

### 6.1 决策顺序

按以下顺序检查，命中即停止向下选择：

1. **已有兼容 `.drpkg`**：用 v7 `driverRef.id`，通过 `driverRef.config` 配型号差异，设备包格式 1。
2. **只需少量动作切回 DSL**：把动作列入 `driverRef.overrideActions` 并在设备 `actions` 用 transaction/script 实现。
3. **仅一个型号需改写既有驱动行为**：格式 2，`driverRef` + `driver/overlay.js`。
4. **固定帧、消息、事务、通知能完整声明**：v6、runtimeApi 2、纯声明式设备包格式 1。
5. **单型号自包含复杂状态机**：v7、runtimeApi 3、`requires:["driver.sandbox.v1"]`、`driver/driver.js` standalone，格式 2；不能同时写 `driverRef`。
6. **多型号共用新状态机**：独立 `.drpkg` 格式 1，由多个 v7 设备引用。
7. **多型号统一安装/升级/启停**：格式 3 合集，`pack.btdsl.json5` 管理子设备和可选共享脚本。

比较驱动是否兼容时必须比较传输、握手代际、帧格式、查询、写入和回读；相同品牌或 UUID 不足以确认。

### 6.2 修改共享驱动的规则

- 先查所有 `driverRef.id` 引用方和已发布版本。
- 兼容修复通常提升驱动版本；不得用同版本不同内容覆盖已发布归档。
- 改动共享驱动必须回放所有引用它的设备，至少覆盖受影响功能。
- 仅设备差异优先 config，不复制整份驱动。

## 7. 实现设备与驱动

### 7.1 先实现只读

顺序一般为：

```text
匹配与连接 → 握手/代际识别 → Ready → 只读状态 → 控件 → 写后回读 → 失败/超时/重连
```

在没有可靠写命令前，不为了“功能完整”添加猜测按钮。

### 7.2 设备定义

- 创建 `packs/<设备ID>/device.btdsl.json5`；ID 唯一，版本与包清单一致。
- `manifest.matchers` 证明目标命中且近似型号不误命中。
- GATT 确认 service、write、notify、withResponse、MTU 和分包方式。
- RFCOMM 确认 SDP UUID 或固定信道、配对要求与安全条件。
- L2CAP 确认 PSM、LE CoC/Classic 模式和安全来源。
- 协议值必须能回溯到阶段 3 的台账。
- `states`、`actions`、参数类型和 enum 与用户可见语义一致。
- 先读取，再添加控制；参数范围和步长按真实协议定义。
- 需要多字段原子更新时用 `inboundDecoders`，不要让 UI 看到半帧状态。

### 7.3 QuickJS 驱动

- 共享驱动放 `packs/drivers/<driverId>/`，包含 `driver.btdsl.json5` 和入口脚本。
- 注册 `onConnected`、`onBytes`、`onDisconnected`、`action.on`。
- 所有入站数据进入持久缓冲，按长度/定界拆帧，正确处理半帧和一块多帧。
- 多阶段握手先识别代际，再发代际敏感命令；不能确认时 `failInit(code,message)`。
- 必需的初始读取和版本识别完成后再 `markReady()`。
- 同一设备控制请求串行化或维护明确的请求队列；匹配 ACK 必须检查序号和错误码。
- 写入效果只有 ACK + 回读/通知一致才算确认。若采用乐观 UI，错误、超时和断开必须回滚旧值。
- ACK 若只证明链路收到，不得标记为物理设置成功。
- `onDisconnected` 清理 rx、请求、序列、定时器、缓冲与阶段，并结算所有未完成 Promise。
- 资源限制按当前源码：基础脚本 256 KiB、overlay 64 KiB、设备包驱动总量 1 MiB、配置 32 KiB；QuickJS 堆和单轮 CPU 也受限。
- 不访问文件、网络、反射、Android API、`BluetoothGatt`、UI 或 Melody。

### 7.4 合集包

- `pack.btdsl.json5` 的包 ID 用于安装升级；各子型号 `manifest.id` 必须唯一用于匹配和状态隔离。
- 型号源文件放 `devices/<deviceId>/`，公共模板放 `_templates/`。
- 共享脚本在清单项显式声明同一路径和角色；私有脚本放型号目录，编译器按型号 ID 命名。
- 覆盖脚本必须同时引用 `.drpkg`；standalone 内联脚本不能引用 `.drpkg`。
- 每个型号单独检查 `"spatial"`、Melody、匹配、图标和驱动参数。
- 迁移单包为合集前处理已有 `manifest.id` 冲突；禁用旧包仍可能保留 ID。

### 7.5 图标

使用有授权的 PNG。格式 3 的默认查找顺序：

```text
清单项显式 icon
> assets/devices/<deviceId>/icon.png
> 包根 assets/icon.png
> 首字徽标
```

## 8. 界面、Melody 与特殊匹配

### 8.1 标准能力

以 `definition-core/.../StandardCapabilityCatalog.kt` 为准：

| 能力 | 标准状态 | 动作/注意点 |
| --- | --- | --- |
| 电量 | `battery.left/right/case` 与对应 `*Charging` | `battery.refresh`；未知值策略按协议，不套用别的机型 |
| 降噪 | `ancMode`、`ancLevel` | `anc.setMode`、`anc.setLevel`；enum、UI options、Melody 表一致 |
| 佩戴 | `wear.left/right/both` | 没有证据不伪造 `wear.both` |
| 触控 | `controls.*` | `controls.set<Name>`，按证据声明 |
| 均衡器/设备音效 | `eq.preset`、`audio.*` | 只有设备侧有协议证据才添加写动作 |
| 空间音频入口 | `manifest.capabilities` 含 `"spatial"` | 系统侧入口无需虚构设备状态或写命令 |

### 8.2 COUI

- 把要展开的 slider、switch 放进同一个 `ui.children` 下的 `section`。
- 分区设置唯一 `id`、明确 `title`、`melodyPresentation:"link"` 和合法 `linkTarget`。
- 合法目标：`device`、`eq`、`gestures`、`multipoint`、`overview`；`overview` 不能用于直达具体调节项。
- 同一设备每个目标只保留一个可见分区；删除原位置重复控件。
- 保留 Melody 原生降噪模式按钮。
- 验证不可用/可用状态下的 visible/enabled 和唯一入口。

### 8.3 三段降噪

支持降噪和环境声的耳机统一使用：

| 用户按钮 | 状态 key | Melody `modeType` | Melody `protocolIndex` |
| --- | --- | ---: | ---: |
| 降噪 | `anc` | 5 | 0 |
| 关闭 | `off` | 1 | 1 |
| 环境声 | `ambient` | 2 | 2 |

协议字节由驱动/事务按协议代际编码，不直接等于 `protocolIndex`。只有环境声的设备只给关闭和环境声，不伪造降噪。

### 8.4 双 MAC / 伴随 BLE

当系统配对的是 Classic 地址而 GATT 控制服务在伴随 BLE 地址：

1. 用 `manifest.matchers` 同时覆盖 Classic 音频端点和伴随 BLE 端点；条件尽量是确切名称、服务 UUID、厂商数据或其 `allOf`，避免过宽前缀吞掉近似型号。
2. 不写入任何型号后缀特判；由宿主 `GattCompanionResolver`/`DeviceSessionOpener` 按通用顺序解析。
3. 记录 Classic 地址、BLE 广播名、Service UUID/厂商数据与人工绑定的伴随地址是否命中 matcher。
4. 驱动只在 GATT 建连和服务发现后加载。持续连接中或 `driver.fault: timeout` 时先区分宿主匹配/建连/CCCD 问题与驱动问题；只升级 `.drpkg` 不能修复宿主层失败。
5. 广播名无法安全纳入通用 matcher 时，使用应用“设备覆写设置 → 伴随 BLE 地址”的人工绑定兜底，并在报告标注这是用户配置。

## 9. 夹具验收

### 9.1 必须存在

在设备源码旁新增或更新 `fixtures/*.btfixture.json5`。至少覆盖：

| 场景 | 必需断言 |
| --- | --- |
| 正常握手 | `connect` → 有序 `assertTx`/`rx` → `awaitReady` |
| 只读 | RX 通知或响应 → `assertState`，包含未知值 |
| 控制 | `action` → TX 字节 → 响应/回读 → `awaitAction` → 状态 |
| 拆包 | `rx.chunks` 在帧中间拆开 |
| 粘包 | 一次 RX 输入多帧，断言最终状态不丢帧 |
| 干扰 | 主动通知不错误完成无关事务 |
| 失败 | 错误响应或状态码导致 action failure，状态不被误改或正确回滚 |
| 超时 | `advanceTimeMs` 超过协议 timeout → failure + 回滚/保持旧值 |
| 断开 | 清理后重连重新握手，无旧 timer/请求/缓冲污染 |

夹具中的十六进制输入必须来自合成证据或脱敏真实证据。真实地址、序列号、密钥不得提交。

### 9.2 编译与回放

声明式设备：

```bash
btxc "compile --input ../../packs/<device> --out $OUT/devices/<device> --target-schema 6"
btxc "test --input ../../packs/<device>"
```

外部驱动设备：

```bash
btxc "compile-driver --input ../../packs/drivers/<driver> --out $OUT/drivers/<driver>"
btxc "compile --input ../../packs/<device> --out $OUT/devices/<device> --target-schema 7"
btxc "test --input ../../packs/<device> --driver-lib $OUT/drivers/<driver>/<driver>-<version>.drpkg"
```

内联脚本设备直接 `compile --target-schema 7`，不需要 `compile-driver`。

合集：

```bash
btxc "compile --input ../../packs/<bundle> --out $OUT/devices/<bundle> --target-schema 7"
btxc "test --input ../../packs/<bundle> --driver-lib <absolute-driver-lib>"
btxc "test --input ../../packs/<bundle> --driver-lib <absolute-driver-lib> --filter <deviceId>/*"
```

验收门槛：

- 编译零错误；默认 v6/v7 编译还会把 warning 当失败，不要靠降级关闭；
- 回放文件被实际发现，case 数大于 0；
- 全部 case 通过；
- 新驱动版本至少回放所有引用方；
- 输出归档的 packageFormat、驱动 role、SHA-256、型号数和依赖符合预期。

## 10. 成品检查

离线通过后、真机前检查解包结果，不只看源码：

```bash
btxc "index-repo --repo $OUT --repo-id local-candidate --name LocalCandidate"

python3 - "$OUT" <<'PY'
import hashlib, json, pathlib, sys, zipfile

root = pathlib.Path(sys.argv[1])
index = json.loads((root / "index.json").read_text(encoding="utf-8"))
drivers = {item["id"] for item in index["drivers"]}

for item in index["drivers"] + index["devices"]:
    data = (root / item["url"]).read_bytes()
    assert len(data) == item["sizeBytes"], item["url"]
    assert hashlib.sha256(data).hexdigest() == item["sha256"], item["url"]
    refs = item.get("driverRefs") or ([item["driverRef"]] if item.get("driverRef") else [])
    assert all(ref in drivers for ref in refs), item["id"]

for item in index["devices"]:
    with zipfile.ZipFile(root / item["url"]) as archive:
        package = json.loads(archive.read("package.json"))
        models = package["devices"] if package["packageFormat"] == 3 else [package]
        assert len(models) == item.get("deviceCount", 1), item["id"]
        for model in models:
            definition = json.loads(archive.read(model["entry"]))
            manifest = definition["manifest"]
            assert "spatial" in manifest.get("capabilities", []), manifest["id"]
            melody = definition.get("melody", {})
            assert melody.get("support"), manifest["id"]
            assert "sound" not in melody.get("panel", {}).get("hideSections", []), manifest["id"]

print("candidate packages verified")
PY
```

先对候选输出执行 `index-repo`，再运行检查脚本。

## 11. 真机验证

只有获得真机操作授权时才执行。

1. 先安装依赖 `.drpkg`，再安装设备 `.dcpkg`。
2. 核对命中定义，不只核对商品名。
3. 连接后确认 `Initializing → Ready`。
4. 测冷启动、断开重连、后台恢复，确认没有旧会话/timer/缓冲污染。
5. 逐项验证台账中的读数和控制；比较 App、耳机实体和主动通知。
6. 对写操作检查回读；未支持功能不得误发命令。
7. 验证错误/超时路径时，优先离线；真机不做可能关机、恢复出厂或改绑定的试探。
8. ColorOS 环境检查空间音频入口、Melody 页面、COUI 半屏、降噪三段同步和重连。
9. 多设备合集分别测每个有证据的型号，确认图标、参数、状态和单型号开关隔离。

交付时记录手机、系统、耳机、固件、包版本、驱动版本、步骤、预期、实际和证据。无硬件时只能写：

```text
离线回放通过；真机待验证。
```

## 12. 最终交付格式

编码 AI 的最终回复必须自包含，至少包含：

```text
结果：完成 / 部分完成 / 被证据或权限阻塞

采用的材料优先级：
- PROJECT:
- OFFICIAL_APP:
- ANDROID_CAPTURE:

实现：
- 修改文件
- 包 ID / 驱动 ID / 版本 / 格式
- 可复用驱动及版本

证据台账：
feature | direction | channel | value/offset | source | assertion | status

验证：
- 编译命令与结果
- 回放 case 数与结果
- JVM/Android 测试（若执行）
- 真机验证（若执行）

成品门禁：
- spatial / melody / COUI / 打包与 SHA

未完成或待验证：
- 缺失证据
- 仅离线通过项
- 需要用户决定的 Schema 或宿主扩展
```

不得把“未运行”“未验证”“推断”写成“已支持”。不得只说“应该可以”，必须给出状态和下一步所需的最小证据。

### 开源协议署名要求

任何参考了上游开源项目（如 HyperEars、HuaweiPods、SonyPods ColorOS 等）的驱动包或设备包，在提交或发布前必须完成以下署名：

1. 在 `driver/driver.js` 文件头部添加 SPDX 许可标识（如 `// SPDX-License-Identifier: GPL-3.0-only`）、上游仓库 URL、固定提交/版本、许可证与修改/移植说明。
2. 在仓库根目录 `THIRD_PARTY_NOTICES.md` 的对照表中登记驱动 ID、设备包 ID、上游项目、提交哈希、许可证与参考范围，并保留上游要求的许可证全文或致谢（如 Apache-2.0 / MIT）。
3. 如有新增上游项目，同步更新 `README.md` 与 `repo/README.md` 的「协议参考与开源致谢」列表。
