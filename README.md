# 新 EAM 系统

针状焦化工企业的设备资产管理系统（EAM）。开发主要由 AI 模型完成，人工负责评审和业务确认。

- 开发约定：[AGENTS.md](AGENTS.md)（与 `CLAUDE.md` 内容相同）
- 文档总纲：[docs/开发规划/README.md](docs/开发规划/README.md)
- 业务规格：[docs/新系统规划/](docs/新系统规划/)
- 目录与命名：[docs/开发规划/14-目录与命名规范.md](docs/开发规划/14-目录与命名规范.md)
- 版本清单：[VERSIONS.md](VERSIONS.md)

## 当前开发现场

2026-10-08按负责人要求，开发已统一到 `E:\GitHub\eam-ng`；旧工作树仅保留恢复副本。当前包、分支、未提交改动和证据以[最新交接](docs/开发规划/15-开发交接记录.md)及实际Git状态为准，现场迁移规则见Q-442。不要沿历史交接在旧工作树继续开发。
## 仓库结构

| 目录 | 内容 |
|---|---|
| `server/` | 后端（Spring Boot，单个 Maven 工程） |
| `web/` | Web 前端（Vue 3 + Vite） |
| `app/` | 安卓 App（Kotlin + Compose） |
| `deploy/` | Windows 部署脚本、PostgreSQL 配置样例、U8 视图脚本、私有 CA 说明 |
| `tools/` | 自定义检查（`checks/`）、开发机脚本（`dev/`）、脚手架、容量数据生成器 |
| `docs/` | 业务规格、开发规划、技术验证、运维手册、发布说明 |

## 开发环境

开发机为 Windows。版本以 [VERSIONS.md](VERSIONS.md) 为准；脚本只检查和提示，**不修改系统环境变量和系统设置**。

| 工具 | 版本 | 用途 | 必需 |
|---|---|---|---|
| Git | 最新 | 版本控制；需要 `core.longpaths true` | 是 |
| JDK（Eclipse Temurin） | 25 | 后端 | 是 |
| Maven | 3.9.15，由 Maven Wrapper（`server/mvnw.cmd`）自动下载 | 后端构建；不需要单独安装 | — |
| Node.js | 24 LTS | Web 前端、`tools/checks` | 是 |
| pnpm | 10 | Web 前端 | 是 |
| Docker Desktop | 最新 | **只用于**开发数据库（PostgreSQL 18 容器）；生产不用容器。也可以改用本机安装的 PostgreSQL 18 | 否 |
| Android Studio 和 Android SDK | 最新 | 安卓 App（WP-1.17 起） | 否 |

### 1. 取得代码

```powershell
git clone <仓库地址> E:\GitHub\eam-ng
cd E:\GitHub\eam-ng
git config core.longpaths true
```

仓库路径不要用 `E:\GitHub\eam`：Windows 不区分大小写，会与旧仓库 `E:\GitHub\EAM` 冲突。

### 2. 安装 JDK 25

把 Temurin 25 的 Windows x64 压缩包（Adoptium 官网）解压到 `%USERPROFILE%\.jdks\`，例如 `C:\Users\<用户>\.jdks\jdk-25.0.4.1+1`。不改系统的 `JAVA_HOME`，每个终端会话单独设置：

```powershell
$env:JAVA_HOME = "$env:USERPROFILE\.jdks\jdk-25.0.4.1+1"
```

### 3. 安装 Node.js 24 和 pnpm 10

```powershell
npm install -g pnpm@10
```

### 4. 检查环境

```powershell
powershell -ExecutionPolicy Bypass -File tools\dev\check-env.ps1
```

必需项（Git、JDK 25、Node.js 24、pnpm 10）全部“通过”后继续。JDK 显示“需处理”时，按提示在当前会话设置 `JAVA_HOME`。

### 5. 开发数据库

先启动 Docker Desktop，然后：

```powershell
powershell -ExecutionPolicy Bypass -File tools\dev\db-up.ps1          # 建立或启动
powershell -ExecutionPolicy Bypass -File tools\dev\db-reset.ps1 -Force # 删除库 eam 后重建（数据全部丢失）
```

- 容器 `eam-pg18`（`postgres:18`），只监听 `127.0.0.1:55432`，避开本机已有的 5432。
- 库 `eam`（UTF8，ICU 排序 `zh-Hans-CN`）；账号 `eam_owner`（迁移）、`eam_app`（运行）、`eam_report_ro`（报表只读），见 03-数据库设计规范第 1 节。
- 口令在第一次运行时随机生成，保存在 `.tools\dev\db.local.json`；后端 dev 配置读取 `.tools\dev\application-dev.local.yml`。`.tools/` 不进仓库。
- 表结构由后端启动时的 Flyway 迁移建立，脚本不建表。

### 6. 后端（WP-1.0 建立后可用）

```powershell
cd server
.\mvnw.cmd verify                                              # 编译、测试、Modulith 和 ArchUnit 校验、格式检查
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"    # 在 8080 端口启动
```

测试使用嵌入式 PostgreSQL 18（Zonky），不需要开发数据库。

### 7. Web 前端（WP-1.0 建立后可用）

```powershell
cd web
pnpm install
pnpm dev                                                       # 开发服务器，接口转发到 localhost:8080
pnpm typecheck; pnpm lint; pnpm test; pnpm build
```

### 8. 生成接口类型

后端接口变化后重新生成前端类型（不手写接口类型，04 第 1 节）：

```powershell
powershell -ExecutionPolicy Bypass -File tools\dev\gen-api.ps1
```

OpenAPI 优先取后端测试导出的 `server\target\openapi\openapi.json`，其次取运行中的 dev 后端 `http://localhost:8080/api/v1/openapi.json`。

### 9. 提交前检查

```powershell
node tools\checks\run-all.mjs --self-test     # 或 tools\checks\run-all.cmd；Git Bash 中为 tools/checks/run-all
```

全部检查见 [AGENTS.md](AGENTS.md) 第 5 节；提交信息格式见 02-架构与工程规范第 6 节。

### 常见问题

| 现象 | 处理 |
|---|---|
| PowerShell 提示“禁止运行脚本” | 按上面的写法加 `-ExecutionPolicy Bypass`，不要修改系统的执行策略 |
| 脚本中文乱码 | `.ps1` 必须是 UTF-8 带 BOM（Windows PowerShell 5.1 的限制，见开发问题 Q-027）；用编辑器保存时保持 BOM |
| `db-up.ps1` 提示 Docker 未运行 | 启动 Docker Desktop，等托盘图标显示运行后重试 |
| 55432 端口被占用 | `db-up.ps1 -Port <其他端口>`（第一次运行前指定；之后以 `.tools\dev\db.local.json` 中的端口为准） |
