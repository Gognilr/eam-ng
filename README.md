# 新 EAM 系统

针状焦化工企业的设备资产管理系统（EAM）。开发主要由 AI 模型完成，人工负责评审和业务确认。

- 开发约定：[AGENTS.md](AGENTS.md)（与 `CLAUDE.md` 内容相同）
- 文档总纲：[docs/开发规划/README.md](docs/开发规划/README.md)
- 业务规格：[docs/新系统规划/](docs/新系统规划/)
- 目录与命名：[docs/开发规划/14-目录与命名规范.md](docs/开发规划/14-目录与命名规范.md)
- 版本清单：[VERSIONS.md](VERSIONS.md)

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

（WP-0.3 补充）
