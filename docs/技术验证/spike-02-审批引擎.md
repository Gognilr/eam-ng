# spike-02 审批引擎兼容性验证

| 项 | 结果 |
|---|---|
| 日期 | 2026-09-27 |
| 环境 | Windows PowerShell 5.1；JDK 25.0.4.1+1；内嵌 PostgreSQL 18.6.0（Zonky） |
| 版本 | Spring Boot 4.1.1；MyBatis-Plus 3.5.17；Warm-Flow 1.8.9 SB4 starter；Jackson 3 插件 |
| 结论 | **通过本地兼容性 POC**：流程定义可保存、发布；一个审批节点可创建待办、按办理人完成并持久化历史。 |

## 验证范围

- Boot 4.1.1 下 Warm-Flow SB4 starter 与 Jackson 3 JSON 插件可启动并注入服务。
- PostgreSQL 18 执行引擎模式迁移。
- 创建并发布 start → review → end 流程，启动实例、查到一个待办，以 `FlowParams.handler` 指定办理人完成审批，并确认历史任务已持久化。
- 此验证只证明引擎依赖和最小流转 POC 可运行；正式实现仍须把 Warm-Flow 调用封装在 `approval.infra.engine`，业务模块只使用 `approval.api`。

## 自动化结果

命令（PowerShell）：

```powershell
$env:JAVA_HOME = 'C:\Users\Administrator\.jdks\jdk-25.0.4.1+1'
.\mvnw.cmd -B '-Dtest=com.plant.eam.approval.scenario.WarmFlowCompatibilitySpikeTest' test
```

原始 Surefire 结果：

```text
Tests run: 2, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

一个测试验证服务启动；另一个测试验证单节点实例创建和审批完成。测试用户、流程编码和业务编号均为运行时生成的合成数据；测试数据库连接不设置固定密码。

## 限制

- 本 POC 不覆盖 Warm-Flow 全部能力（会签、转办、退回、撤回、审批人策略、业务待办镜像和审批事件）。
- 审批人解析、权限、审计、数据范围和业务状态推进需由 WP-1.0 正式实现及验收场景覆盖。
