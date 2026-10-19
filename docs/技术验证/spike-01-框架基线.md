# spike-01 框架基线验证

| 项 | 结果 |
|---|---|
| 日期 | 2026-09-27 |
| 环境 | Windows PowerShell 5.1；JDK 25.0.4.1+1；内嵌 PostgreSQL 18.6.0（Zonky） |
| 版本 | Spring Boot 4.1.1；Spring Modulith 2.1.1；MyBatis-Plus 3.5.17；Flyway 12.4.0；db-scheduler 16.12.0 Boot 4 starter |
| 结论 | **通过本地框架兼容性验证**。db-scheduler 使用官方 `db-scheduler-spring-boot-4-starter`；项目负责人已批准同步更新 `VERSIONS.md`。 |

## 验证范围

- Boot、Spring Modulith、MyBatis-Plus、Flyway、PostgreSQL 18 同一应用上下文启动。
- Flyway 执行公共模式和 Warm-Flow 引擎模式迁移。
- Spring Modulith 模块边界校验。
- db-scheduler Boot 4 自动配置和调度器启动。

## 自动化结果

命令（PowerShell）：

```powershell
$env:JAVA_HOME = 'C:\Users\Administrator\.jdks\jdk-25.0.4.1+1'
.\mvnw.cmd -B '-Dtest=com.plant.eam.foundation.scenario.FrameworkBaselineSpikeTest' test
```

原始 Surefire 结果：

```text
Tests run: 2, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

测试包括框架组件同上下文启动、Spring Modulith 边界校验。db-scheduler 切换至官方 Boot 4 starter 后，启动日志中的 `DataSourceAutoConfiguration` `TypeNotPresentException` 不再出现。

## 限制

- Docker Desktop 当前未运行，因此 `tools/dev/db-up.ps1` 和 `db-reset.ps1` 尚未实测；也未创建本机数据库口令文件。
- 本验证没有覆盖 Windows 服务安装和重启恢复；该项留待部署阶段。
- JDK 25 下出现 Maven Jansi 受限本地调用提示和测试工具动态加载 Java Agent 提示；测试结果为通过，不影响本次兼容性结论。
