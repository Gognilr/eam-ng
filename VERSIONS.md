# VERSIONS — 版本清单（草稿）

> 状态：**草稿，spike 1 后锁定**（01-项目开发计划 WP-0.7；02-架构与工程规范第 1 节）。
> 查证：2026-09-27，逐项在 Maven Central（`repo1.maven.org/maven2/.../maven-metadata.xml`）、Google Maven（`dl.google.com/android/maven2`）、npm（`registry.npmjs.org`）、Adoptium API 上确认该版本已发布。
> 规则：锁定后升级大版本要登记决策；各模块的构建文件只引用本表的版本（Maven 在 `server/pom.xml` 的 `<properties>`，App 在 `gradle/libs.versions.toml`，Web 在 `web/package.json`）。
> “由 Boot 管理”表示版本由 `spring-boot-dependencies` 决定，括号内为 Boot 4.1.3 管理的版本。第 2 节单列通过父 POM 属性锁定的例外。

## 1. 运行时与构建工具

| 组件 | 版本 | 查证来源 | 状态 |
|---|---|---|---|
| JDK（Eclipse Temurin） | 25.0.4.1+1 | Adoptium API：`OpenJDK25U-jdk_x64_windows_hotspot_25.0.4.1_1.zip` | spike 1 后锁定 |
| Maven（Wrapper） | 3.9.15 | Maven Central `org/apache/maven/apache-maven` | spike 1 后锁定 |
| Maven Wrapper | 3.3.4 | Maven Central `org/apache/maven/wrapper/maven-wrapper` | spike 1 后锁定 |
| PostgreSQL | 18（生产用 Windows 安装包；测试用 Zonky 二进制 18.6.0；开发可用 `postgres:18` 容器） | Maven Central `io/zonky/test/postgres/embedded-postgres-binaries-*`；Docker Hub `library/postgres:18` | spike 1 后锁定 |
| Caddy | 2.11.6 | [官方 Windows 发布页](https://github.com/caddyserver/caddy/releases/tag/v2.11.6) | Apache-2.0；Windows amd64 ZIP 18,451,523 字节；官方 Release API SHA-256 07429393375227eb669e449764c5245eaac8fc69fc68b2f867717af794cc1153；高于 GHSA-6365-7ppr-5r92 修复版本 2.11.5；仍按 Q-245 禁止未经批准的 forward_auth 路由方案 |
| WinSW | 2.12.0 | [官方发布页](https://github.com/winsw/winsw/releases/tag/v2.12.0) | 最新稳定 2.x；3.x 仍为预发布；MIT |
| Node.js | 24 LTS（本机 24.14.1） | nodejs.org | spike 1 后锁定 |
| pnpm | 10.34.5 | npm `pnpm` | spike 1 后锁定 |

## 2. 后端（server/）

| 组件 | 坐标 | 版本 | 状态 |
|---|---|---|---|
| Spring Boot | `org.springframework.boot:spring-boot-starter-parent`、`spring-boot-dependencies` | 4.1.3 | Q-675，含 Spring Boot Security |
| Spring Modulith | `org.springframework.modulith:spring-modulith-bom` | 2.1.1 | spike 1 后锁定 |
| Spring Security | 由 Boot 管理 | （7.1.3） | Q-675，含 spring-security-web |
| Spring Session JDBC | `spring-session.version` | 4.1.1 | 保留原版本 |
| Spring WebSocket、Messaging | 由 Boot 管理 | （Spring Framework 7.0.11） | WP-1.11 App 通知 WebSocket |
| Tomcat Embed | `tomcat.version` | 11.0.29 | Q-675，core、el、websocket 同版 |
| Jackson 2、3 | `jackson-2-bom.version`、`jackson-bom.version` | 2.21.7、3.1.7 | Q-675，各线使用对应 BOM，annotations 仍为 2.21 |
| MyBatis-Plus | `com.baomidou:mybatis-plus-spring-boot4-starter` | 3.5.17 | spike 1 后锁定 |
| Flyway | 由 Boot 管理 | （12.4.0） | spike 1 后锁定 |
| PostgreSQL JDBC | `postgresql.version` | 42.7.13 | 保留原版本 |
| WebJars Locator Lite、Byte Buddy | `webjars-locator-lite.version`、`byte-buddy.version` | 1.1.4、1.18.11 | 保留原版本，Byte Buddy 仅用于测试 |
| Warm-Flow | `org.dromara.warm:warm-flow-mybatis-plus-sb4-starter` | 1.8.9（该版本按 Boot 4.0.2、MyBatis-Plus 3.5.12 构建，与 Boot 4.1 的兼容性由 spike 2 验证） | spike 2 后锁定 |
| Warm-Flow JSON 插件 | `org.dromara.warm:warm-flow-plugin-json-jackson3` | 1.8.9 | spike 2 后锁定 |
| db-scheduler | `com.github.kagkarlsson:db-scheduler-spring-boot-4-starter` | 16.12.0 | 项目负责人 2026-09-27 决定采用官方 Boot 4 starter；spike 1 已通过 |
| Caffeine | 由 Boot 管理 | （3.2.4） | spike 1 后锁定 |
| Resilience4j | `io.github.resilience4j:resilience4j-spring-boot4` | 2.4.0 | spike 1 后锁定 |
| springdoc-openapi | `org.springdoc:springdoc-openapi-starter-webmvc-ui` | 3.1.1 | spike 1 后锁定 |
| MapStruct | `org.mapstruct:mapstruct` | 1.6.3 | spike 1 后锁定 |
| uuid-creator | `com.github.f4b6a3:uuid-creator` | 6.1.1 | spike 1 后锁定 |
| Apache POI | `org.apache.poi:poi-ooxml` | 5.5.1 | spike 1 后锁定 |
| poi-tl | `com.deepoove:poi-tl` | 1.12.2 | spike 1 后锁定 |
| Handlebars.java | `com.github.jknack:handlebars` | 4.5.5 | spike 1 后锁定；受限变量及 Java 白名单函数；Q-205 排除 Nashorn 脚本引擎 |
| jsoup | `org.jsoup:jsoup` | 1.23.2 | Q-675，MIT，WP-1.14 打印 HTML 结构白名单 |
| Playwright for Java | `com.microsoft.playwright:playwright` | 1.63.0 | spike 8 后锁定 |
| ZXing | `com.google.zxing:core` | 3.5.4 | spike 1 后锁定 |
| Apache Tika（core） | `org.apache.tika:tika-core` | 3.3.2（02 第 1.1 节要求 3.x；4.0.0 已发布，不采用） | spike 1 后锁定 |
| Thumbnailator | `net.coobird:thumbnailator` | 0.4.21 | spike 1 后锁定 |
| HanLP 便携版 | `com.hankcs:hanlp` | portable-1.8.6 | spike 12 后锁定 |
| Bouncy Castle | `org.bouncycastle:bcprov-jdk18on`、`bcpkix-jdk18on`、`bcutil-jdk18on`（bcpkix 传递依赖） | 1.86 | spike 4 后锁定；Bouncy Castle Licence |
| Microsoft JDBC Driver for SQL Server | `com.microsoft.sqlserver:mssql-jdbc` | 13.6.0.jre11 | spike 5 后锁定 |
| JUnit、AssertJ、Mockito | 由 Boot 管理 | （JUnit 6.0.3、AssertJ 3.27.7、Mockito 5.23.0） | spike 1 后锁定 |
| ArchUnit | `com.tngtech.archunit:archunit-junit5` | 1.5.1 | spike 1 后锁定 |
| Zonky embedded-postgres | `io.zonky.test:embedded-postgres` | 2.2.2 | spike 1 后锁定 |
| Zonky PostgreSQL 二进制 | `io.zonky.test.postgres:embedded-postgres-binaries-bom` | 18.6.0 | spike 1 后锁定 |
| WireMock | `org.wiremock:wiremock-standalone` | 3.13.2 | spike 1 后锁定 |
| Spotless（Maven 插件） | `com.diffplug.spotless:spotless-maven-plugin` | 3.10.3 | spike 1 后锁定 |
| google-java-format（AOSP 风格） | `com.google.googlejavaformat:google-java-format` | 1.36.1 | spike 1 后锁定 |

## 3. Web 前端（web/）

| 组件 | npm 包 | 版本 | 状态 |
|---|---|---|---|
| Vue | `vue` | 3.5.43 | spike 1 后锁定 |
| TypeScript | `typescript` | 5.9.3（02 第 1.2 节要求 5.x；7.0.2 已发布，不采用；typescript-eslint 8.73.0 要求 `<6.1.0`） | spike 1 后锁定 |
| Vite | `vite` | 8.3.7 | Q-675 |
| Vue 插件 | `@vitejs/plugin-vue` | 6.0.9 | spike 1 后锁定 |
| vue-tsc | `vue-tsc` | 3.3.11 | spike 1 后锁定 |
| Element Plus | `element-plus` | 2.14.6 | spike 1 后锁定 |
| Pinia | `pinia` | 4.0.3 | spike 1 后锁定 |
| Vue Router | `vue-router` | 5.3.1 | spike 1 后锁定 |
| TanStack Query | `@tanstack/vue-query` | 5.104.0 | spike 1 后锁定 |
| vxe-table | `vxe-table` | 4.22.2 | spike 1 后锁定 |
| ECharts | `echarts` | 6.1.0 | spike 1 后锁定 |
| DOMPurify | `dompurify` | 3.4.16 | spike 1 后锁定 |
| openapi-typescript | `openapi-typescript` | 7.13.0 | spike 1 后锁定 |
| openapi-fetch | `openapi-fetch` | 0.17.0 | spike 1 后锁定 |
| Vitest | `vitest` | 5.0.3 | Q-675 |
| Vue Test Utils | `@vue/test-utils` | 2.5.1 | spike 1 后锁定 |
| Vue 测试工具文件匹配（间接依赖） | `glob`、`path-scurry` | 15.0.14、4.1.5 | Q-710 |
| 文件名匹配（间接依赖） | `minimatch` | 11.0.26，Redocly 保留 5.1.9 | Q-710 |
| Redocly 的 YAML 解析（间接依赖） | `js-yaml` | 4.3.3 | Q-710 |
| jsdom | `jsdom` | 30.1.1 | spike 1 后锁定 |
| jsdom 的 HTML 解析（间接依赖） | `parse5`、`entities` | 8.1.1、9.0.0 | Q-679 |
| Playwright | `@playwright/test` | 1.63.0 | spike 1 后锁定 |
| ESLint | `eslint` | 10.15.0 | Q-676 |
| typescript-eslint | `typescript-eslint` | 8.73.0 | Q-676 |
| eslint-plugin-vue | `eslint-plugin-vue` | 10.11.1 | spike 1 后锁定 |
| Prettier | `prettier` | 3.9.9 | spike 1 后锁定 |
| 字体（离线打包，SIL OFL） | `@fontsource/noto-sans-sc`、`@fontsource/noto-serif-sc`、`@fontsource/ibm-plex-mono` | 5.3.0 | spike 1 后锁定 |
| 后台模板 | pure-admin-thin（MIT），只取布局、路由、权限指令、主题 | 取用时记录提交号 | 待定 |

## 4. 安卓 App（app/）

| 组件 | 坐标 | 版本 | 状态 |
|---|---|---|---|
| Gradle（Wrapper） | services.gradle.org | 9.8.0 | spike 7 后锁定 |
| Android Gradle Plugin | `com.android.tools.build:gradle` | 9.4.1 | spike 7 后锁定 |
| Kotlin | `org.jetbrains.kotlin:kotlin-stdlib` | 2.4.20 | spike 7 后锁定 |
| Compose BOM | `androidx.compose:compose-bom` | 2026.09.00 | spike 7 后锁定 |
| Room | `androidx.room:room-runtime` | 2.8.5 | spike 7 后锁定 |
| SQLCipher for Android | `net.zetetic:sqlcipher-android` | 4.19.0 | spike 7 后锁定 |
| OkHttp | `com.squareup.okhttp3:okhttp` | 5.5.0 | spike 7 后锁定 |
| Retrofit | `com.squareup.retrofit2:retrofit` | 3.0.0 | spike 7 后锁定 |
| ZXing core | `com.google.zxing:core` | 3.5.4 | spike 7 后锁定 |
| OpenAPI Generator（Kotlin 客户端） | `org.openapitools:openapi-generator-maven-plugin` | 7.25.0 | spike 7 后锁定 |
| WorkManager、CameraX、kotlinx.serialization | Google Maven、Maven Central | App 开工时查证 | 待定 |
| minSdk / targetSdk | — | 暂定 26 / 当前 Google 要求（按样机确定） | spike 3 后锁定 |

## 5. 变更记录

| 日期 | 变更 |
|---|---|
| 2026-09-27 | 草稿（WP-0.1），版本逐项查证 |
| 2026-10-01 | WP-1.18 开始前补齐 08 要求的 Caddy 与 WinSW 稳定版及许可证锁定；当日二进制缓存与 Windows Server 冒烟仍待核验 |
| 2026-10-02 | 按官方最新稳定发布将 Caddy 更新至 2.11.6；Windows amd64 ZIP 的官方摘要已核验并保存在忽略缓存，WinSW 继续锁定稳定 2.12.0 |
| 2026-12-26 | Q-675 按 Maven Central 发行版修复后端 8 个依赖。Boot 4.1.3 默认的 Tomcat 11.0.27 仍受影响，改锁 11.0.29。两条 Jackson 线按各自最低修复版整组锁定。 |
| 2026-12-26 | Q-675、Q-676 按 npm 官方发行版更新 Web 工具链。ESLint、typescript-eslint 与 @eslint/config-array 使用支持 minimatch 11 的首个同系列稳定版。editorconfig 3.0.2 限定使用 minimatch 11.0.10，@redocly/openapi-core 保留 5.1.9。 |
| 2026-12-26 | Q-679 仅将 js-beautify 2.0.3 的 glob 13 依赖覆盖为 14.0.6，移除旧 glob 的 minimatch 覆盖。glob 14 原生支持已锁定的 minimatch 11.0.10。jsdom 按原声明范围锁定 parse5 8.1.1，Vue 编译器仍使用 entities 7.0.1。 |
| 2026-12-31 | Q-710 按推送检查的 7 条报告更新 Web 工具链。js-beautify 2.0.3 使用 glob 15.0.5，editorconfig 3.0.2 使用 minimatch 11.0.25。仅将 @redocly/openapi-core 1.34.20 固定的 js-yaml 4.3.2 覆盖为 4.3.3。minimatch 11 所需的 @isaacs/nonrecursive-glob-match 和 brace-expansion 分别锁定 1.1.13、5.1.6。 |
| 2026-12-31 | Q-710 跟进推送检查报告 GHSA-w4g8-mp59-hhc3。js-beautify 2.0.3 使用 glob 15.0.14，按其依赖范围锁定 minimatch 11.0.26 和 path-scurry 4.1.5。editorconfig 3.0.2 共用 minimatch 11.0.26，Redocly 保留 5.1.9。 |
