# BtRemix 仓库规则

## 每次任务前的必读规则

在**每次修改代码、设备包、驱动、发布或排查连接问题前**，AI 必须先通读本文件与 [AI 设备适配与发布教程](doc/AI_DEVICE_ADAPTATION_SOP.md) 中对应的章节，确认约束后再动手，不得凭记忆跳过规则。

- **架构红线（核心零厂商化）**：`app/`（通用宿主、核心蓝牙层、UI、Melody）、`definition-core/`、`definition-runtime/`、`driver-runtime-*` 严禁写入任何厂商名、型号名、厂商 UUID、Company ID、广播后缀（如 `-APP` / `-BLE`）或厂商特判分支；厂商识别与协议逻辑一律留在 `packs/`（设备包与沙箱驱动）内。
- **最小变更与禁随意扩展协议**：优先复用现有 DSL Schema、现有 `manifest.matchers`、现有驱动与宿主通用机制；除非确有必要并经明确确认，禁止为单一机型扩展协议 Schema、新增 Capability 或扩展 QuickJS 宿主 API。
- **仓库与发布纪律**：改动 `repo/` 归档后必须执行 `sh ./gradlew :tools:btxc:indexOfficialRepo` 并校验 `repo/index.json`（及同步更新的 `README.md`）；禁止强推远端分支；禁止触碰用户未授权的本地配置（如 `.idea/`）。

## 仓库文档规则

仓库根目录的 `doc/` 只存放教程，包括可逐步执行的 SOP。设备适配、验证、发布及测试群更新说明的编写流程见 [AI 设备适配与发布教程](doc/AI_DEVICE_ADAPTATION_SOP.md)。

设计方案、研究记录、交接文档、更新公告和测试报告等非教程资料统一放在仓库外的 `../docs/`（即 `FusionBT/docs/`）。不要在仓库内创建 `docs/`，也不要将抓包、日志、构建产物或发布归档放入 `doc/`。
