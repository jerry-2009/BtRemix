# BtRemix 静态包仓库

本目录可直接部署到 HTTPS 静态文件服务。客户端只读取索引及用户选择安装的归档。官方源优先访问 [GitHub Raw](https://raw.githubusercontent.com/jerry-2009/BtRemix/master/repo/index.json)，网络或 HTTP 请求失败时尝试 [jsDelivr](https://cdn.jsdelivr.net/gh/jerry-2009/BtRemix@master/repo/index.json)。两者都指向 `master` 分支。

## 文件布局

```text
repo/
├── README.md
├── index.json
├── drivers/<driverId>/<driverId>-<version>.drpkg
└── devices/<packageId>/<packageId>-<version>.dcpkg
```

归档文件名应包含版本。发布新版本时保留旧归档，避免仍缓存旧索引的客户端无法下载。示例、测试包和编译中间文件不放进官方仓库。

## 生成与发布

在项目根目录执行以下命令。示例使用当前正式包，更新时请替换源路径、ID 和版本号。Gradle 的 `run` 任务以 `tools/btxc` 为工作目录。

```bash
./gradlew :tools:btxc:run --args="compile-driver --input ../../packs/drivers/xiaomi.mma.driver --out build/repo-staging/drivers"
./gradlew :tools:btxc:run --args="compile --input ../../packs/xiaomi.mma --out build/repo-staging/devices"
mkdir -p repo/drivers/xiaomi.mma.driver repo/devices/xiaomi.mma
cp tools/btxc/build/repo-staging/drivers/xiaomi.mma.driver-3.0.0.drpkg repo/drivers/xiaomi.mma.driver/
cp tools/btxc/build/repo-staging/devices/xiaomi.mma-3.1.0.dcpkg repo/devices/xiaomi.mma/
./gradlew :tools:btxc:indexOfficialRepo
```

索引任务递归扫描并校验所有归档，按 ID 选取最高语义版本，拒绝同类型、同 ID、同版本的重复包。检查索引中的路径、版本和驱动引用后发布整个目录。如果分步上传，请先上传归档，最后更新索引。

自建仓库可使用相同目录结构，并通过命令行设置名称等信息。

```bash
btxc index-repo --repo ./repo --repo-id my-repo --name "我的仓库" --description "设备定义与协议驱动" --homepage https://example.org/
```

## 索引字段

| 字段 | 含义 |
| --- | --- |
| `schemaVersion`、`repoId`、`name` | 索引格式固定为 1，另需填写仓库 ID 和名称 |
| `description`、`homepage`、`updatedAt` | 可选简介和主页，以及必填的 ISO 8601 更新时间（UTC） |
| `drivers`、`devices` | 驱动包和设备包数组，无条目时使用空数组 |
| `id`、`displayName`、`version` | 包 ID、显示名和版本，如 `1.2.0-beta.1` |
| `author`、`description`、`minRuntime` | 可选作者、简介和最低运行环境 |
| `url`、`sizeBytes`、`sha256` | 相对于实际索引地址的路径或绝对 HTTPS 地址、归档字节数、整个归档的 64 位小写十六进制摘要 |
| `driverFormat` | 驱动包容器版本 |
| `packageFormat`、`schemaVersion` | 设备包容器版本和设备定义版本，独立于索引版本 |
| `deviceType`、`capabilities`、`driverRef` | 可选设备类型、能力字符串数组、可选依赖驱动 ID |

索引和驱动包各限 2 MiB，设备包限 10 MiB。生成器始终写入 SHA-256。自定义索引省略或留空摘要时，客户端仍检查大小、包内元数据及包格式。摘要不匹配会停止安装。摘要只能验证文件与索引是否一致，请仅添加可信来源。

## 在应用中使用

打开「定义」右上角的云下载图标，选择「管理源」→「添加源」。输入 `https://example.org/repo/` 或完整索引地址，例如 `https://example.org/repo/index.json`。名称留空会在同步成功后采用索引名称。官方源可停用，自定义源还可删除。

安装设备包时，如果本地缺少引用的驱动，客户端先在当前源查找，再查找其他已启用源。找到后先安装驱动，再安装设备包。若设备包随后安装失败，已安装的独立驱动会保留。

## 协议来源与开源致谢

本仓库中多个驱动包与设备包参考了以下开源项目（均按其开源协议标明来源并遵循 GNU GPL v3.0 发布）：

- **[HyperEars](https://github.com/silverpoetry/HyperEars)**（`silverpoetry` · GNU GPL-3.0-only，参考基线 `v4.1.0` / `4b5ab1a`）
- **[HuaweiPods](https://github.com/Nshpiter/HuaweiPods)**（`Nshpiter` · GNU GPL-3.0）
- **[SonyPods ColorOS](https://github.com/nicochanyo/sonypods-coloros)**（`nicochanyo` · GNU GPL-3.0）与 **[BudsLink](https://github.com/maniacx/BudsLink)**（`maniacx` · GNU GPL-3.0）
- **[MiEarphonePC](https://github.com/Tomiya233/MiEarphonePC)**（`Tomiya233`）

完整驱动/设备包来源对照、修改说明及上游许可证原文请见 [`../THIRD_PARTY_NOTICES.md`](../THIRD_PARTY_NOTICES.md)。
