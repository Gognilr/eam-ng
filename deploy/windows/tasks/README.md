# 受控 Windows 任务配置

这些 `.json.sample` 是待信息中心填写的样例，不是可运行身份或生产配置。所有部署代码当前仍待集中验证；真实 Server 2022、非交互身份、NAS ACL 和恢复环境须另行验收。

## 配置交付

1. 在仓库外复制所需样例为 `.json`，填写实际账号、经登录验证的 SID、获准路径和制品摘要。不得填写密码，pgpass 文件由信息中心单独保护交付。
2. 配置文件关闭 DACL 继承，精确授予 SYSTEM/Administrators 完全控制和目标任务身份只读；任务身份不能修改配置。pgpass 同样按 Q-244 保护。
3. 每个目录只放一个 job 的配置；数据库备份的当前发布 ZIP/SHA-256 必须与实际安装 JAR 同源。升级后重新交付当前包配置，不因备份任务名称而自动信任旧包。
4. `releaseCatalogRoot` 以实际受信 ZIP 摘要命名 `<sha256>.zip`，保存所需恢复版本；不从网络取包，也不生成不存在的 APK。
5. `RestoreRoot` 必须为独立普通目录，精确授予恢复任务身份 Modify，关闭继承；自动回滚的恢复根须与 PG 正式数据目录同卷。请求/结果控制目录亦由信息中心预设受控 ACL；每次回滚独占新建文件，历史请求/结果须人工受控归档，脚本不覆盖。
6. 日常 NAS 同步账号不得有删除/改 ACL 权限，清理身份必须分离。NAS 不可用时失败，不回退本地路径。日常任务不能把未完成目录当有效备份。

## 注册入口

在获准的 Server 2022 环境，以管理员交互运行仓库的固定 `register-tasks.ps1 -InstallRoot <安装根> -TaskConfigurationsDirectory <仓库外实际配置目录>`。脚本先校验全部配置，再保护交互读取账号凭据，注册为禁用任务。普通账号使用 Password 登录和 Limited 权限，任务动作不包含密码；gMSA/虚拟账号仍需对应实机契约验收，不在该入口假定支持。

启用前验证任务实际身份、无人登录运行、PGPASSFILE 权限、NAS 访问与不能删除/改 ACL。不能用管理员手工执行成功代替上述验收，也不能通过修改配置或启用 S4U 绕过拒绝。

## 任务对应

| job | 任务 | 时间/触发 |
|---|---|---|
| DB_FULL | EAM-FullBackup | 每日 01:00 |
| DB_INCR | EAM-UpgradeBackup | 升级编排触发 |
| FILES | EAM-FileBackup | 每日 03:00 |
| DB_NAS | EAM-DatabaseNasSync | 每日 03:00 |
| CLEANUP | EAM-BackupCleanup | 每日 04:00 |
| RESTORE_TEST | EAM-WeeklyRestore | 备用服务器每周三 02:00 |
| PREPARE_ROLLBACK | EAM-PrepareRollback | 已确认维护回滚触发 |
| ARCHIVED_FILES | EAM-ArchivedFiles | 年度归档后受控触发 |
| WAL_MONITOR | EAM-WalMonitor | 每 10 分钟 |

备份任务统一经 `task-runner.ps1 -ConfigurationPath <受保护实际 JSON>` 执行。健康任务认证 Q-274、可信首个 IAM 身份 Q-273、恢复只读身份预配 Q-278 已按负责人安全标准委托采纳；真实材料、实现统一验证及实机验收仍未完成，不能因样例或源码存在标记安装/恢复完成。

## 健康固定任务（Q-274/Q-282）

health-monitor.json.sample 的占位身份必须由信息中心替换为独立低权账号，不能复用 EAM/Caddy、备份、NAS 或清理身份。登记预检同名任务并拒绝覆盖；经 ShouldProcess 只追加 EAM-Server 的0x35服务权限，保护 maintenance-control 共享锁和 health-status；任务仍禁用。每5分钟，连续失败阈值由配置给出。升级/回滚持共享文件锁时跳过，未收口 journal 阻止自动重启；失败序列只尝试一次重启；异常restartBlocked保留至真实UP，锁忙只返回跳过、不写历史清除失败计数或封锁。health-status 只含本机无业务信息状态；提醒投递未配置时明确 NOT_CONFIGURED，不冒报报警已送达。真实最小服务控制权与无人登录运行仍需统一验收。

## 健康状态站内消费（Q-284，源码未验收）

登记 HEALTH_MONITOR 时将 health-status 调整为四主体保护ACL：SYSTEM/Administrators全权、健康任务Modify、实际EAM服务只读ReadAndExecute；owner为Administrators，新状态文件owner为健康任务。服务读取方不得取得写入或所有者权限。真实任务仍禁用，注册源码存在不代表权限或无人值守已通过。

安装后通过既有受认证参数管理配置 `ops.health.status-dir` 为实际目录，`ops.health.monitor-account` 为真实健康任务账号、`ops.health.reader-account` 为真实EAM服务账号。账号默认空，因此未配置时控制台显示不可用并记录站内告警，不能默认采信安装者/管理员读取状态。`ops.health.max-age-min` 从参数取值，默认15、允许5–1440。

后端固定Windows低权读取进程验证实际令牌、路径、四主体ACL、owner和状态结构；告警扫描周期5分钟。站内记录经NotifyApi提交，不代表推送送达；后端停止时无法投递，外部提醒仍NOT_CONFIGURED。重启字段只代表最新可信记录，过期状态不得当作当前成功。临时.pending材料和历史均保留，不用于刷新健康。

### Q-322 注册快照与实际动作回读（未验收）

任务配置返回同字节SnapshotSha256/Length；确认后完整文件集合复核，凭据和注册关键点按原SHA/job/SID重读，变化失败关闭。登记后核对固定单一动作/实际SID与Disabled/Password/Limited，不自动启用/删除或重试，不把注册等同无人值守身份/NAS通过。详见11 Q-322，原配置样例和调度时点不变。

### Q-323 注册后调度回读（未验收）

注册前冻结本次原生任务的触发器及关键执行设置，注册后按类/数量/边界/周期/重复/禁用/并发策略/限时/按需许可核对；按需任务必须零触发器。保留现有时点与默认设置，缺失或漂移失败关闭，不启用或自动修复任务。详见11 Q-323；真实Scheduler规范化及全部负向场景集中待验。
### Q-324 宕机独立健康提醒（未验收）

HEALTH_MONITOR可选受保护ReminderConfigurationPath；样例关闭。启用须明确内网IPv4 HTTP代理/超时及仓库外同Batch身份CurrentUser DPAPI材料，固定群机器人HTTPS加签，仅发送固定无业务信息短句。缺失/失败不直连、不放宽TLS、不用管理员材料，API受理仅ACKNOWLEDGED不等成员收到。通知枚举与健康九字段读取同步，站内标记独立；真实代理/身份/机器人送达及集中场景待验，详见11 Q-324。
Q-324 接入说明：原health-monitor.json.sample不增加必需字段，默认不提供ReminderConfigurationPath时NOT_CONFIGURED、零提醒网络请求。启用前由信息中心在仓库外创建保护配置；关闭形状参见health-reminder.json.sample（不得直接把.sample当生产材料）。启用JSON仅含schemaVersion、enabled=true、proxyUri（如信息中心明确批准的http://<内网IPv4>:<端口>）、timeoutSeconds、secretFile绝对路径；禁止填系统代理/DNS/公网代理/业务文本。

secretFile由真实健康任务身份的用户DPAPI保护：原始UTF8对象恰好accessToken、signingSecret，经ProtectedData.Protect(bytes,null,CurrentUser)得到二进制；由受控材料流程预置并施加SYSTEM/Administrators FullControl及健康任务Read|Synchronize的三主体保护ACL。不得把实际token/密钥、保护文件、明文生成命令、环境变量或终端输出提交；当前没有代表IT材料交付的初始化入口，不临时开放任务账号交互登录或用管理员保护材料替代。无人登录DPAPI用户配置/凭据与解密环境是独立实机验收前置。

ACKNOWLEDGED只证明官方接口返回HTTP200和整型errcode=0，不是人员已读或App/站内送达；失败不会改变重启判断或回退直连。健康九字段notification允许NOT_CONFIGURED/DISABLED/NOT_REQUIRED/ACKNOWLEDGED/FAILED，API的站内通知标记不复用外部受理结果。模块与示例随现有psm1/tasks/*.json.sample发布白名单交付，真实配置和DPAPI材料不打包。
### Q-332 Windows本机固定卷兜底（未验收）

低权HEALTH_MONITOR新增必需外部DiskWarnPercent整数1..100（样例80，无代码副本），disk-monitor.psm1实际本机Win32_Volume固定卷含无盘符，完整uint64/唯一性/128卷与5秒CIM请求验证，decimal严格超限；失败整体不可用告警，无路径/卷ID。原服务重启决策结束后将磁盘warning OR入九字段alarmRequired，仅告警不因磁盘重启；维护跳过不采样。沿四主体ACL及原可选安全提醒，健康总时限余量65秒。UP有alarm文案区分服务存活和监测异常；不改原reader/HTTP类型。仅本机固定卷，NAS/备用/DMZ独立兜底及真实Windows通知仍未验。详见11 Q-332，原完整断言集中待验。

### Q-333 无应用Windows主机只读时间来源（未验收）

time-monitor.psm1 Invoke-EamLocalTimeSample使用独立实际非管理员token和明确私网PeerAddress，WindowsNtpProbe置已有精确C#辅助源；不依赖EAM应用/服务、不校时/配置网络。协议与估计边界同Q-330，空目标/无效包不可用，六字段只安全数值和时间。此为真实测量源码入口，备用/DMZ独立任务/受保护状态/质量告警/可信控制台接入及真实身份网络仍待补，不以stdout代替信任提供方或计三机覆盖完成。详见11 Q-333，全部集中待验。

### Q-334 备用及DMZ独立主机监测（未验收）

HOST_MONITOR沿原受保护配置/Disabled Password Limited注册，每5分钟、2分钟总时限、独立实际低权身份，无EAM服务存在或控制权限依赖。外部必需HostRole(BACKUP/DMZ)、独立读者SID、PeerAddress(可空)、时间正十进制阈值/有效期及磁盘比例，样例1秒/10秒/80%，无代码默认副本。host-monitor.psm1实时调用Windows NTP/CIM采样，以Q-331区间规则只确认有效阈值内，失败/过期/跨界均报警；固定host-status本机预建根四主体ACL、64KiB安全JSON/.pending/CreateNew/同目录发布保留历史。可选提醒沿Q-324默认关闭。当前仅本机生产源码，远程可信传输/控制台及站内周期/真实三机/实际预建目录流程未完成，不把HostRole/复制文件当可信远程身份。详见11 Q-334，集中待验。
Q-334 配置交付：host-monitor-backup.json.sample与host-monitor-dmz.json.sample分别属于备用和DMZ本机；同一个实际配置目录只放本机角色的一份HOST_MONITOR JSON，不能把两个样例同时改为.json交给同一注册流程。实际account/SID、独立读者SID、已批准厂内PeerAddress由信息中心交付，空PeerAddress保持不可用；不提交实际材料，不自动启用任务。

独立主机只需要受校验的部署scripts源码及受保护实际任务配置、普通本机InstallRoot和预建host-status，不要求EAM服务启动或存在。host-status首次注册必须为空、Administrators拥有、仅SYSTEM和Administrators FullControl保护ACL；注册预检及确认后再核对，随后施加分离任务写/读者读权限。不用现有含旧JSON的目录重新授信，不删除旧记录腾空。脚本/辅助源必须来自受信发布制品。Q-335已编写prepare-host-monitor.ps1受信包校验与独立目录准备入口，见下节；真实跨主机交付、目录ACL与低权运行仍未验，不用临时复制命令代替制品验证。

可运行入口（仅在未来信息中心交付真实低权身份、制品、目录、保护配置并获准系统操作后执行；当前未执行）：Windows PowerShell 5.1运行已安装scripts/register-tasks.ps1 -InstallRoot <该机实际根> -TaskConfigurationsDirectory <该机受保护实际JSON目录>，注册为Disabled；统一验收后才由负责人启用。运行时固定task-runner.ps1 -ConfigurationPath <同一受保护实际JSON>分派HOST_MONITOR，正常exit0，告警保留host-*.json并exit1；失败的计划任务记录不能代替通知受理或真实用户收件。

发布仅本机七字段安全状态；四主体ACL/角色字段不等跨机认证。后续Q-379至Q-387已编写受保护角色绑定的mTLS采样、RemoteHostMonitorService周期及控制台host.backup/host.dmz指标接入；不接受HTTP客户端自报角色或上传JSON。NAS容量、站内周期和跨机可信消费须结合08后续契约及当前源码核对，不能由本段历史缺口推定尚无实现。实际三服务器PKI、NAS权限、通知送达和完整HTTP/OpenAPI门禁仍未验。
### Q-335 独立主机受信监测准备（未验收）

prepare-host-monitor.ps1从完整受信发布包锚定当前完整部署源码，支持新普通固定盘根或只管理员保护的既有根；已有scripts只有同包完整摘要及逐项只读ACL通过才复用，不覆盖/补缺/改旧权限。新scripts/host-status/task-config以排他管理员保护创建，状态和配置为空；五字段准备记录CreateNew，成功exit2明确未注册，失败留现场。WhatIf只预览。无应用/证书/私钥/服务/任务/网络/数据库操作，真实系统操作仍须具体授权。完整包/真实APK及所有原门禁保留，远程可信消费、NAS兜底和三机真实验收未完成。详见11 Q-335。
Q-335 交付接续：未来信息中心获准具体主机/目录系统操作后，以Windows PowerShell 5.1从已受信的发布源码目录运行prepare-host-monitor.ps1，显式给-InstallRoot <该机普通固定盘根> -PackagePath <完整离线ZIP> -ExpectedSha256 <包外受信SHA256> -StagingDirectory <专用普通暂存根>。它验证完整包/实际JAR清单及当前源码集合，不运行应用。成功exit2仅为HOST_MONITOR_PREPARED_NOT_REGISTERED，不属于安装或任务验收成功。

新根准备scripts/host-status/task-config；既有应用根只有根仍为管理员保护、scripts完整同包且非管理员只有读权限、host-status/task-config/准备记录均不存在时可接续。不得覆盖已有代码、复制部分脚本凑齐、修改原任务配置目录或删除状态腾空。已有备用根不满足此条件时保留现场，按批准流程另选本机专用监测根；这不是另建Git工作树或重装备用应用。主机配置的InstallRoot须指向该实际准备根。

准备入口不创建实际.json任务配置、不采样、不读取秘密、不登记/启用任务、不设置Caddy/PG/防火墙/时间。信息中心后续将本机的一份实际受保护HOST_MONITOR配置交付到task-config，再走register-tasks.ps1的原身份/快照/Disabled流程。准备记录的存在或包SHA并不证明真实三机监测/远程读取身份或完整部署成功，当前入口未运行，统一验收账保留。
### Q-336 NAS只读容量来源（未验收）

nas-monitor.psm1从已有保护DB_NAS/FILES/ARCHIVED_FILES配置和相同实际低权SID取得唯一获准UNC，配置原SHA前后复核，不新增目标/身份/路由或DMZ访问。现有C#辅助源GetDiskFreeSpaceExW只读量标CALLER_QUOTA：caller总量/可用可能受配额影响，VolumeFreeBytes仅诊断，不能拼物理总量；decimal严格外部比例，失败数值空且告警。无映射/凭据/递归文件/IOCTL/写NAS，原生调用无独立硬超时，未来任务总时限/可信状态与通知仍待接。真实目标/域认证和厂内边界须信息中心交付及验收，不凭模块存在算NAS兜底完成。详见11 Q-336，集中待验。
### Q-337 NAS独立定时容量兜底（未验收）

NAS_MONITOR绑定既有保护NAS任务同实际低权SID和明确原字节SHA，默认样例80只在外部配置。EAM-NasCapacityMonitor每5分钟/2分钟/硬终止允许回读、Disabled Password Limited IgnoreNew；固定nas-status首次空管理员保护后四主体，五字段安全状态64KiB/.pending/CreateNew/原提醒默认关闭。Q-335准备新增空nas-status，原五字段未注册记录不变，不改旧准备现场。缺配置/源漂移/超时不能复用旧正常；跨机消费、站内周期和真实NAS挂起/身份/权限仍待验，不称完整兜底完成。详见11 Q-337。
Q-337 接续配置：nas-monitor.json.sample仅作形状参考，实际NAS_MONITOR必须由信息中心填写与既有DB_NAS/FILES/ARCHIVED_FILES源同SID的账号，以及源本机保护JSON原始字节SHA256。不要把样例字符串替换为临时猜测值，也不要每轮自动重算摘要来跟随源配置变化。源变更后应走受控配置/登记流程，不能覆盖已有同名任务。

最新prepare-host-monitor.ps1会排他准备nas-status，旧准备结果不自动补目录或改记录。NAS_MONITOR和HOST_MONITOR使用各自目录及不同实际身份；NAS监测允许与其已有获准NAS同步源共用实际SID，禁止与清理/服务控制/HOST身份共用，不增加NAS写或删除权限。缺少实际低权NAS材料时保持未部署；无需在DMZ注册NAS_MONITOR，也不新增DMZ到NAS通道。

获准真实系统操作后仍从实际InstallRoot/scripts/register-tasks.ps1 -InstallRoot <实际根> -TaskConfigurationsDirectory <本机保护配置目录>注册为Disabled。固定runner按NAS_MONITOR调用真实容量，原文件SHA固定绑定，超比例/不可用状态发布后exit1；源在调用前不合法则拒绝采样，新状态缺失不能解读为恢复。5分钟重复/2分钟时限/AllowHardTerminate回读为源码契约，真实Scheduler在SMB挂起时的截止、状态过期与通知均须统一验收，不把设置存在称终止已经发生。
### Q-338 NAS控制台消费接续（未验收）

应用实际低权Windows服务账号只能读取当前机nas-status的四主体保护状态；ops.nas.monitor-account/reader-account须由信息中心填写真实账号并映射实际SID，默认空值拒绝。status-dir必须解析到当前机固定盘普通nas-status叶目录，max-age-min默认15（5..1440），与独立任务真实目录保持一致，不自动猜InstallRoot。容量协议须最新十一字段含任务外部thresholdPercent，旧十字段只视为不可用，不改旧历史/权限或复制备用/DMZ JSON。

ops健康页增加调用者配额视图MiB/比例/保护阈值/采样与站内记录；只读消费不访问共享，五分钟周期异常只发一次安全站内提醒，只有新鲜可信正常恢复。通知记录不是送达，真实Windows token/ACL/撤权/挂起时限/无人登录NAS/跨机可信传输和OpenAPI客户端/数据库/原完整门禁均集中未验。该说明不是已运行命令或生产配置授权。
