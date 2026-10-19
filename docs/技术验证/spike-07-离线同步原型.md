# Spike 07：离线同步原型（预检阶段，未通过）

## 1. 范围和原验收要求

依据：01-项目开发计划WP-0.7；平台技术方案-v1第11节；06-移动端设计；P1终端身份与P4同步协议。属于App技术验证前置，不是WP-1.18交付的替代品。

| 原要求 | 当前证据 | 状态 |
|---|---|---|
| 样机一个班次的任务30秒内同步完成 | 无当前真实样机/任务容量/链路运行证据 | 未验 |
| 弱网下照片断点续传 | 无当前客户端执行和服务端文件协议联合证据 | 未验 |
| 重复上传不重复记录 | 服务端历史场景不能代替当前样机原型端到端运行 | 未验 |
| 候选Android技术栈可构建并实际运行 | 保留App当前契约离线编译、84项JVM单测及调试/APK测试制品构建通过；设备侧instrumented、数据库和App运行未执行 | 部分预检 |
| 样机版本及硬件边界 | spike03当前样机证据未取得 | 未验 |

不能以缓存、旧build生成物、help成功、模拟器或受控HTTP/SPI把以上原标准改为通过。

## 2. 当前源码和候选版本

2026-10-07，唯一工作树C:\Users\Administrator\.codex\worktrees\wp-1-1-shared-kernel\eam-ng。分支feat/WP-1.18-deployment-ops，HEAD 5d75efad810e831a6ab19e1b6739f3621b580978；预检期间未改变App正式工程或server源码。App排除build/.gradle/.kotlin后无kt/kts/AndroidManifest.xml/gradle-wrapper.properties工程源文件；旧生成物及wp117日志不证明当前实现。

VERSIONS.md仍为候选/待锁定：Gradle9.8.0、AGP9.4.1、Kotlin2.4.20、Compose BOM2026.09.00、Room2.8.5、SQLCipher4.19.0。第11节补记保留App审核副本的运行时许可资产坐标门禁通过，但这不等于全部坐标的许可来源已独立核准，也不证明依赖完整性、加密数据库/迁移、AndroidKeyStore、instrumented或运行兼容；不得据此锁定版本或换技术栈。

## 3. 已执行预检和失败记录

1. 指定JDK25.0.4.1+1及进程PATH，调用缓存Gradle9.8.0 --offline --version，exit0，日志.tools/dev/app-spike07-gradle-runtime.log。Launcher JVM25.0.4.1，Gradle内嵌Kotlin2.4.10不等App候选Kotlin2.4.20。
2. 忽略.tools/dev/app-spike07-buildprobe仅含settings.gradle.kts/build.gradle.kts，不含App源码或APK目标。初次--offline --no-daemon help exit1；完整--stacktrace复验exit1，日志app-spike07-plugin-resolution.log及app-spike07-plugin-resolution-stacktrace.log。原因PipeImpl/WEPollSelector的UnixDomainSockets.connect0：Invalid argument: connect；尚未进入插件解析。
3. 先在Q-411登记复用Q-228进程级短socket目录，不修改系统环境或网络。JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=<本树>\.tools\s后，app-spike07-plugin-resolution-rerun.log exit1，BUILD FAILED in 12s：org.jetbrains.kotlin.android插件marker2.4.20离线不可解析；KGP本体缓存存在不代表marker可用。
4. 依据[Android官方内置Kotlin迁移说明](https://developer.android.com/build/migrate-to-built-in-kotlin)，AGP9默认内置Kotlin，移除探针独立android Kotlin插件声明；buildscript明确请求候选KGP2.4.20，保留AGP9.4.1和Compose插件2.4.20，不停用内置Kotlin、不降级版本、不下载。最终app-spike07-builtin-kotlin-preflight.log exit0，原样：BUILD SUCCESSFUL in 13s；1 actionable task: 1 executed。只证明该无Android模块探针配置入口成功，不证明Android插件实际应用、编译或运行。

## 4. 可复现命令

在唯一工作树用Windows PowerShell执行，先设置本进程变量：

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jdk-25.0.4.1+1'
$env:PATH=$env:JAVA_HOME+'\bin;'+$env:PATH
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Users\Administrator\.codex\worktrees\wp-1-1-shared-kernel\eam-ng\.tools\s'
& 'C:\Users\Administrator\.gradle\wrapper\dists\gradle-9.8.0-bin\3m7h6ceboy5k31n8kzwzuxssm\gradle-9.8.0\bin\gradle.bat' --offline --no-daemon --console=plain -p '.tools/dev/app-spike07-buildprobe' help
```

探针与原始日志保留于忽略目录，不提交缓存/二进制/个人材料；后续正式工程需形成可版本管理的构建配置和验证，不能仅依赖本机探针路径。

## 5. 结论和下一步

**Spike07未通过，Q-411未解决，版本未锁定。** 当前已完成离线配置和Android library编译/类型链接预检。后续按06/P1/P4接续Q-420核实的WP-1.17保留实现，验Android实际运行及Room/SQLCipher加密数据库/迁移、离线凭据/队列/上传失败和幂等；样机通过标准须保留并实际执行。真实证书私钥、生产终端与厂内数据授权独立，不能为绿灯制造身份/业务提供方或APK。

## 6. Android编译及类型链接预检追加

同一忽略探针增加:probe Android library模块，compileSdk36/minSdk26仅是缓存探针条件，未锁定样机版本；AGP9.4.1内置Kotlin，候选stdlib2.4.20、Room2.8.5、SQLCipher4.19.0，JUnit4.13.2仅测试。无App模块APK目标、业务数据、生产提供方或数据库实例。

先写AndroidCompilerProbeTest四断言再实现AndroidCompilerProbe。首跑app-spike07-android-compile-red.log exit1：BUILD FAILED in 26s；compileDebugUnitTestKotlin报缺待实现AndroidCompilerProbe，原四断言保留。实现后app-spike07-android-compile-green.log exit0：compileDebugKotlin、compileDebugUnitTestKotlin实际执行；BUILD SUCCESSFUL in 20s；15 actionable tasks: 7 executed, 8 up-to-date。实际JUnit XML：tests=4 failures=0 errors=0 skipped=0 time=0.011。

四项分别验证KotlinVersion.CURRENT=2.4.20、android.os.Build类型、androidx.room.RoomDatabase类型、net.zetetic.database.sqlcipher.SupportOpenHelperFactory可赋给AndroidX SupportSQLiteOpenHelper.Factory。仅类型链接：未验证SQLCipher JNI加载/数据库加密、Room数据库生成/迁移、AndroidKeyStore、Compose/UI或同步业务，不把类名测试替代运行或样机验收。

:probe:buildEnvironment exit0，BUILD SUCCESSFUL in 10s，仅该子模块buildscript入口；不能据空子模块classpath证明根插件版本。根buildEnvironment另取实际解析树，不从声明或Kotlin stdlib运行值推断编译器版本。

复现沿第4节相同本进程JDK25/PATH/JAVA_TOOL_OPTIONS和缓存Gradle路径，将末尾help改为:probe:testDebugUnitTest；仍--offline --no-daemon。Gradle10弃用告警保留，不换锁定Gradle或禁用警告。

依赖证据：Room与AGP缓存POM为Apache2.0；[SQLCipher官方许可说明](https://www.zetetic.net/sqlcipher/license/)区分BSD式Community、Commercial与Trial，要求保留对应授权/声明。当前探针仅已有Maven缓存类型编译，不赋予商业授权；真实发布包应逐项核实际依赖许可及SBOM，不能由通用官网说明推断所有集成组件已审查。本轮无下载或发布。

根buildEnvironment终态：app-spike07-root-build-environment.log exit0，BUILD SUCCESSFUL in 10s；实际树com.android.tools.build:gradle:9.4.1、org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.20，AGP请求KGP2.2.10实际解析为2.4.20。此为本次探针构建classpath证据，不推及正式App/样机或其他候选组件已锁定。

## 7. 保留App实现核实与当次复验（纠正工程缺席的推断）

实际Git stash a97f1a53a35d5de700431ae9447f54ab1e7fcc9a（WP-1.17-WIP-Q-257-pending）第三父树含150个App文件、121个Kotlin文件、30个test/androidTest辅助及场景源码文件，包括已有同步/文件队列、Room schema1至4、终端注册/离线身份/擦除和生成客户端。当前工作目录无工程文件不代表没有保留实现；后续接续这份代码，不重复建设。原三个stash均保留，未pop/drop/apply。

按Q-420先登记边界，用git archive仅导出第三父树app路径至本工作树忽略.tools/dev/wp117-preserved-source-review-<GUID>/source/app；实际根记wp117-preserved-source-review-path.txt。逐文件git hash-object --no-filters对照原树150个blob，150一致/0不符；只追加忽略local.properties指向既有SDK，不改150源码。不是新Git工作树，不覆盖当前App/server/文档。

首次离线:app:testDebugUnitTest（wp117-preserved-source-review-unit.log）exit0 BUILD SUCCESSFUL in 28s，138 actionable tasks: 43 executed, 95 from cache，testDebugUnitTest FROM-CACHE；不把该缓存结果计为当次单测运行。随后--offline --no-daemon --no-build-cache --rerun-tasks :app:testDebugUnitTest（wp117-preserved-source-review-unit-fresh.log）session92831终态exit0：BUILD SUCCESSFUL in 58s；138 actionable tasks: 138 executed。实际JUnit XML25份，tests84 failures0 errors0 skipped0；汇总wp117-preserved-source-review-unit-counts.json。AppApiConverterTest三个unchecked cast及Gradle10弃用警告保留。

此84项证明指定保留源码当次JVM单测，不证明当前后端联合运行、instrumented、样机或业务集成。保留现场含7份既有server差异和1份新增后端测试，尚未应用：当前sync pull缺credentialsValidUntil/sharedSessionIdleSeconds，与保留客户端的离线快照契约有差异；不能以客户端单测代替接口已同步。Q-257撤证后擦除确认重试仍在保留登记中待确认；保留登记Q-258至Q-262与当前编号冲突，按Q-420逐项核对后续接，不覆盖现登记簿。

本机emulator -accel-check实际exit0，WHPX(10.0.26200) is installed and usable，日志app-spike07-emulator-accel.log；缓存API33/36/37.0系统镜像目录可见，仅环境预检，不等启动或样机。既有非项目AVD没有启动、复制用户数据或修改。本报告状态仍未通过、版本未锁定，后续重点为保留代码/现平台契约接续与受控Android运行验证。

## 8. 保留App格式与调试制品当次构建

使用第7节相同已逐blob核实审核源，Gradle --offline --no-daemon --no-build-cache --rerun-tasks ktlintCheck assembleDebug assembleDebugAndroidTest，wp117-preserved-source-review-build-fresh.log（session11966）终态exit0：BUILD SUCCESSFUL in 1m 19s；539 actionable tasks: 539 executed。格式检查没有改写源文件，真实保留实现完成调试应用及instrumentation制品构建，不使用空壳占位APK。

九个APK（应用/应用测试及库instrumentation制品）的实际路径、字节数和SHA256记wp117-preserved-source-review-apks.json；全部仍在忽略审核目录，无发布、安装或真实证书材料注入。构建通过不等测试APK已运行，也不等当前后端同源发布包成立。当前EnrollmentResponse缺deviceKind/mode/renewAt、IamMobileTokenResponse缺sharedSessionIdleSeconds、PullResult缺credentialsValidUntil/sharedSessionIdleSeconds，已在Q-421及P1/P4/06先登记接续契约，源实现要在当前后端验证终态后接续，并重新生成/验证客户端。保留7份后端差异git apply --check在当前树exit0，仅干运行，没有实际修改server。

## 9. 当前平台分支与Android专用运行前置追加

Q-421当前服务器元信息/负向/个人密码登录/个人注册续期参数变化专项14/0/0/0通过；Q-422当前源码Web/Android同源生成及保留App当次84 JVM测试/格式/调试构建通过，306任务全部执行。以上仍是服务/嵌入PG受控身份及本机编译/JVM证据，不能替真实mTLS或原班次/弱网/去重样机验收。

2026-10-07 Q-421响应分支补验：AC-IAM-005现通过MockMvc调用移动端注册/续期控制器，覆盖SHARED与PERSONAL设备的响应deviceKind、mode、renewAt及PERSONAL服务端续期参数变化；PERSONAL证书继续用于真实登录服务验证`/mapi/v1/iam/auth/login`密码和`/refresh`响应的sharedSessionIdleSeconds为null。全局Jackson `non_null`使null字段在线上省略，按生成模型的可空响应映射检查，不把显式JSON null另立为规则。命令在server目录设置JDK25、短socket目录后离线执行`.\mvnw.cmd -o -B spotless:apply test '-Dtest=AC_IAM_005_DeviceDisableWipeTest,AC_IAM_002_QuickLoginScopeTest,AC_IAM_003_OfflineCredentialValidityTest'`：exit0，14 tests、0失败/错误/跳过，BUILD SUCCESS，54.943s。证书由测试CA签发，MockMvc固定回环测试代理及证书指纹；这未执行实际TLS握手、正式App、instrumented或厂内验收。

Q-423补齐官方SDK CLI，下载155655386字节与官方摘要一致，仅工作树忽略目录保存/解压。项目专用API36/google_apis/x86_64 AVD创建完成，目标与用户目录均本树忽略目录，不使用现有用户AVD/数据、不更新共享SDK或系统；首次根路径解析失败与镜像devices.xml提示原样保留。尚未启动或执行instrumented/SQLCipher/JNI，不把AVD存在或工具exit0当Android运行通过。后续按06补实际设备侧验证，spike07继续未通过、版本不锁定。

## 10. 当前契约离线构建及版本锁定前置复核

2026-10-07在WP-1.18完整后端验证结束后重新执行当前源码导出与两个客户端生成。每条Maven命令使用本进程指定JDK25/PATH及Q-228短socket目录、`-o -B`串行运行。当前OpenAPI导出和Web生成JSON SHA256均为`BF42869DE0DE5F4E2A4099C9CB9368D46C07E1C01DEC02E3968DC65E43375F1C`；App移动子集生成4个API/23个传递模型。41个Kotlin生成文件逐项与生成前文件对照，41相同/0差异。

同步当前后端的完整验证原样结果：`.\mvnw.cmd -o -B clean verify`，exit0；`Tests run: 335, Failures: 0, Errors: 0, Skipped: 0`；`BUILD SUCCESS`；总耗时38:46，Finished at `2026-10-07T15:43:40+09:00`；Spotless 984文件、0需修复。详细原始日志为忽略文件`.tools/dev/wp118-current-clean-verify4.log`。本报告不把后续仅限开发工具和文档的修改说成服务器源码变更。

在第7节同一个忽略审核副本再次执行指定JDK25的Gradle9.8.0命令`--offline --no-daemon --no-build-cache --rerun-tasks ktlintCheck :app:testDebugUnitTest assembleDebug assembleDebugAndroidTest`，exit0；`BUILD SUCCESSFUL in 1m 21s`，547 actionable tasks全部执行；本次JUnit XML25份，84项通过/0失败/0错误/0跳过。调试APK 29,354,846字节，SHA256 `386CFC1DC95C4CCB16056BD54206C3FF63B1BA09E244B0328B611B41F98EB79E`；androidTest APK 1,318,212字节，SHA256 `33351BC04E6D45791F91ED011DA38CBC47766984C10BD7135930C47DDC45203B`。测试APK已构建、未安装或执行instrumented。保留Compose测试API弃用、unchecked cast、Gradle10弃用和原生库未strip提示，不为消除警告改变候选栈。

对应Web端在重新生成后执行`COREPACK_ENABLE_NETWORK=0 corepack pnpm typecheck`、`lint`、`test`、`build`，均exit0；Vitest 16文件/36项通过，Vite 8.3.1完成1770模块构建。打包保留“大于500kB的chunk”警告，未扩大范围做分包改造。`node tools/checks/run-all.mjs`复跑exit0，原样末行“结果：全部通过”；其覆盖输出为300场景/101已有测试映射，属于仓库静态覆盖检查，不能读成300场景全被实现。

候选Gradle/AGP/Kotlin/Compose/Room/SQLCipher版本可在这份保留App快照的离线构建中解析并编译；这更新了离线构建证据，但不能推出SQLCipher JNI、数据库创建/迁移、AndroidKeyStore、instrumented或样机性能/弱网场景可运行，不能锁定`VERSIONS.md`。安装和运行设备本需项目专用API36 AVD；2026-10-07用于启动隔离ADB及模拟器的`exec_command`调用被平台自动审批拒绝，命令未运行，详见Q-424。没有通过其他执行器绕过该拒绝，未触碰用户AVD、系统或生产。30秒班次同步、弱网照片续传、重复上传幂等与样机型号/硬件仍未验，Spike07继续未通过。

## 11. 候选App运行时许可资产坐标复核

2026-10-07在`.tools/dev/wp117-preserved-source-review-6bcb7a12474f4bf2891f4d94a0a658a1/source/app`保留审核副本中，先核`app/build.gradle.kts`的`verifyReleaseRuntimeLicenseInventory`实现，再用本进程JDK25/PATH及Q-228短socket目录运行Gradle9.8.0离线任务：

```powershell
$repoRoot='C:\Users\Administrator\.codex\worktrees\wp-1-1-shared-kernel\eam-ng'
$appRoot=Join-Path $repoRoot '.tools\dev\wp117-preserved-source-review-6bcb7a12474f4bf2891f4d94a0a658a1\source\app'
Set-Location $appRoot
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jdk-25.0.4.1+1'
$env:PATH="$env:JAVA_HOME\bin;$env:PATH"
$env:JAVA_TOOL_OPTIONS='-Djdk.net.unixdomain.tmpdir=C:\Users\Administrator\.codex\worktrees\wp-1-1-shared-kernel\eam-ng\.tools\s'
.\gradlew.bat --offline --no-daemon --no-build-cache --rerun-tasks :app:verifyReleaseRuntimeLicenseInventory
```

终态exit0，原样关键输出：`RELEASE_RUNTIME_LICENSE_COMPONENTS=121`、`RELEASE_RUNTIME_LICENSE_INVENTORY=PASS`、`BUILD SUCCESSFUL in 9s`、`1 actionable task: 1 executed`。该任务通过`releaseRuntimeClasspath`的`artifactView`比较坐标集合，验证121个唯一外部运行时坐标与本地`app/src/main/assets/open-source-licenses.txt`完全一致，并检查Apache 2.0、SQLCipher Community版权/免责声明及camera-core内libyuv归属文本。资产分类为116个Apache 2.0、3个Bouncy Castle MIT、1个Checker Qual MIT、1个SQLCipher Community BSD-style；另列camera-core内libyuv BSD-3-Clause归属。`OpenSourceLicensesScreen.kt`从本地资产展示许可，不需要访问列出的来源网址。原JVM测试构建没有执行此任务，本节仅记录本次针对性门禁。

该任务验证坐标集合和若干必需文本存在，不会逐坐标核验许可分类、上游发布归属或最终发布包内容。对这121个精确坐标的本机缓存POM复核为102项有直接许可声明、3项由本机缓存父POM继承Apache 2.0（AutoValue、Guava、ZXing），另16项缓存中未取得直接许可声明：8项旧版AndroidX、`com.google.code.findbugs:jsr305:3.0.2`、Guava的`failureaccess:1.0.2`和`listenablefuture:9999.0-empty-to-avoid-conflict-with-guava`、`com.google.j2objc:j2objc-annotations:3.0.0`、`javax.inject:javax.inject:1`、`org.jetbrains:annotations:23.0.0`、`org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.9.0`及`org.checkerframework:checker-qual:3.43.0`。Checker Qual实际缓存JAR内有MIT许可文本；其余缺POM项不能按“无许可”处理，需以对应上游/发布资料复核。JSR-305的许可来源仍需谨慎：FindBugs项目曾记录Maven构件POM的Apache 2.0声明与FindBugs项目总体LGPL声明之间的疑问（[issue #128](https://github.com/findbugsproject/findbugs/issues/128)）；本审核副本当前资产将其列为Apache 2.0，但此任务不会判定该争议。

本地许可资产已包含SQLCipher Community完整BSD-style许可和版权/免责声明，符合其官方社区版许可资料列出的随发布包提供许可与归属文本要求（[SQLCipher license](https://www.zetetic.net/sqlcipher/license/)、[Community Edition requirements](https://www.zetetic.net/sqlcipher/community/)）。这只证明忽略审核副本中的文本及坐标门禁，不证明正式App工程、release APK/AAB、最终通知界面或法律审查已通过。旧`.tools/dev/app-license-candidate-runtime-license-audit.txt`来自Gradle依赖树文本解析，102项不是本门禁使用的实际制品坐标集；精确坐标与本地资产应以本节任务输出为准。Spike07和Q-411仍未通过；设备instrumented/AndroidKeyStore/SQLCipher JNI数据库实测及样机同步标准保持未验。

## 12. 运行时许可来源初核（2026-10-07）

本节承接第11节的16个“本机Gradle缓存未取得直接/父POM许可声明”坐标。只记录官方上游源代码仓库或发行页可见的许可线索，不把仓库级LICENSE自动当作每个二进制版本的法律结论，不修改候选许可资产，也不锁定版本。

| 缓存坐标数 | 官方来源线索 | 本次判断范围 |
|---:|---|---|
| 8 个 AndroidX 坐标 | [AndroidX官方源码仓库根LICENSE](https://github.com/androidx/androidx/blob/androidx-main/LICENSE.txt) 为Apache-2.0 | 当前源码仓库许可证有记录；未逐个对应旧版AAR源标签、POM或发布包，仍需逐制品复核。 |
| 2 个 Guava拆分坐标 | [Guava官方failureaccess源码文件](https://github.com/google/guava/blob/master/futures/failureaccess/src/com/google/common/util/concurrent/internal/InternalFutureFailureAccess.java)头部标Apache-2.0；[Guava官方仓库](https://github.com/google/guava)标Apache-2.0，官方说明存在failureaccess运行时依赖 | 当前上游源码线索支持Apache-2.0归属，但未匹配本地failureaccess:1.0.2与listenablefuture:9999.0-empty-to-avoid-conflict-with-guava的确切源码提交/制品摘要。 |
| 1 个 J2ObjC annotations | [Google j2objc官方annotations源码文件](https://github.com/google/j2objc/blob/master/annotations/src/main/java/com/google/j2objc/annotations/ReflectionSupport.java)头部标Apache-2.0 | 只核到当前源文件；未核实j2objc-annotations:3.0.0制品与该源码版本的精确映射，项目聚合LICENSE也含其它第三方许可，不能代替制品核验。 |
| 1 个 javax.inject | [JSR-330官方javax-inject源码仓库](https://github.com/javax-inject/javax-inject)的许可说明为Apache-2.0 | 与标准注解项目来源相符；仍需将运行时制品哈希/发布资料纳入最终SBOM或锁定材料。 |
| 1 个 JetBrains annotations | [23.0.0官方发行页](https://github.com/JetBrains/java-annotations/releases/tag/23.0.0)与[项目仓库](https://github.com/JetBrains/java-annotations)；项目标注Apache-2.0 | 项目与发行版本已对应；本地缓存仍没有该POM许可字段，最终以确切发布制品和随包文本为准。 |
| 1 个 kotlinx.coroutines | [1.9.0标签下LICENSE.txt](https://github.com/Kotlin/kotlinx.coroutines/blob/1.9.0/LICENSE.txt)为Apache-2.0 | 版本标签与运行时坐标对应；还需最终APK/AAB及发布归属复核。 |
| 1 个 Checker Qual | [Checker Framework 3.43.0的checker-qual LICENSE](https://github.com/typetools/checker-framework/blob/checker-framework-3.43.0/checker-qual/LICENSE.txt)为MIT；本地对应JAR内也有META-INF/LICENSE.txt | 版本级上游与缓存JAR文本一致；仍不替代正式包核验。 |
| 1 个 JSR-305 | [FindBugs issue #128](https://github.com/findbugsproject/findbugs/issues/128)指出jsr305:3.0.1制品POM标Apache-2.0与FindBugs项目总体LGPL声明之间的问题 | 该issue讨论的是3.0.1，不直接判定缓存坐标jsr305:3.0.2；争议未消解，当前资产标注不可据此视为已审核。 |

本次浏览的官方来源包括AndroidX、Guava、Google j2objc、JSR-330、JetBrains与Kotlin上游；其中多数只证明项目级或源码文件级许可线索，不能证明本机解析到的二进制字节与上游源码对应，也不是法律意见。javax.inject:1、Guava拆分制品和J2ObjC的准确制品来源/摘要仍需登记到最终SBOM或锁定材料。不得仅凭这次初核宣称没有GPL/LGPL/AGPL组件：jsr305:3.0.2许可争议尤其未解决。不得修改资产中的许可分类来消除差异；先保留证据，待逐制品和发布包检查完成再判Q-411。缓存门禁原结果102直接POM / 3父POM继承 / 16无POM许可不变。

可复核本地证据：.tools/dev/app-spike07-license-cache-audit-current.json（只读Gradle模块缓存及保留App快照的121个唯一运行时坐标）；此前RELEASE_RUNTIME_LICENSE_COMPONENTS=121任务只核坐标全集和若干资产必需文本。本节没有下载依赖或许可文件，没有生成APK/AAB，没有改候选资产。

## 13. 精确坐标发布POM许可字段补核（2026-10-07）

按负责人既有“全部下载”授权，只取本节列出的16个精确运行时坐标POM及其共同Guava父POM，下载到忽略目录，不取JAR/AAR、源码包、APK/AAB或其它开发依赖。来源为Google Maven与Maven Central；17个POM共45,993字节，全部HTTP 200，逐项SHA-256和原始URL保存在.tools/dev/app-spike07-license-source-poms-5f0d6b3d67334867a0e1148dc566d208/summary-final.json，同目录保留POM原文。XML以禁止DTD/外部解析器的方式读取，仅提取许可名称和父坐标。

原样摘要：COORDINATE_POMS=16；DIRECT_LICENSE_DECLARATIONS=14；GUAVA_PARENT_INHERITED=2；UNLICENSED_OR_UNRESOLVED_POM_COUNT=0；TOTAL_POM_BYTES=45993；ALL_COORDINATE_POMS_HAVE_SHA256=True。8个旧版AndroidX POM声明Apache-2.0；jsr305:3.0.2的精确POM声明Apache-2.0；j2objc-annotations:3.0.0、javax.inject:1、JetBrains annotations:23.0.0和kotlinx-coroutines-core-jvm:1.9.0精确POM均声明Apache-2.0；checker-qual:3.43.0精确POM声明MIT。failureaccess:1.0.2和listenablefuture:9999.0-empty-to-avoid-conflict-with-guava本身POM没有license元素，但两者都指向guava-parent:26.0-android；该父POM声明Apache-2.0。因此，缓存原审计“102直接 / 3本地父POM继承 / 16缓存未命中”保持原样；合并精确发布POM来源后121坐标均能找到直接或父POM许可声明。

POM字段是发行元数据声明，不是对二进制内容的密码学源代码映射或法律意见。特别是，jsr305:3.0.2精确POM的Apache-2.0声明与FindBugs issue #128讨论的3.0.1 Maven制品声明/FindBugs项目总体LGPL问题仍需逐制品及法务确认；没有据此认定该组件符合项目无GPL/LGPL/AGPL发布限制。不能仅据POM字段批准许可资产、SBOM或候选版本锁定。保留原资产，不改版本。后续仍须核对最终依赖制品摘要及最终APK/AAB和NOTICE内容，并完成设备instrumented、AndroidKeyStore、SQLCipher运行和样机原验收场景。

独立复核命令：powershell.exe -NoProfile -ExecutionPolicy Bypass -File .tools/dev/app-spike07-license-source-poms-5f0d6b3d67334867a0e1148dc566d208/verify-summary.ps1。Windows PowerShell 5.1 exit0，原样COORDINATE_POMS=16、DIRECT_LICENSE_DECLARATIONS=14、GUAVA_PARENT_INHERITED=2、POM_CHAIN_LICENSE_DECLARATION_MISSING=0、TOTAL_POM_BYTES=45993、ALL_SHA256_MATCH=True、RESULT=PASS。该脚本仅对已保存POM与摘要逐项核SHA/计数，不联网；抽取不是Gradle/Maven build任务或App发布验收。

## 14. JSR-305精确源包与二进制内容复核（2026-10-07）

为追查第13节未解决的jsr305:3.0.2许可证来源差异，按既有下载授权仅取Maven Central该坐标的sources JAR和binary JAR，未取其它依赖或构建APK/AAB。官方目录：[Maven Central jsr305 3.0.2](https://repo.maven.apache.org/maven2/com/google/code/findbugs/jsr305/3.0.2/)。忽略目录.tools/dev/app-spike07-license-source-poms-5f0d6b3d67334867a0e1148dc566d208/保留两包、来源摘要和复核脚本。

复核原样：SOURCE_BYTES=18102；SOURCE_SHA256=1C9E85E272D0708C6A591DC74828C71603053B48CC75AE83CCE56912A2AA063B；CC_BY_25_SOURCE_FILES=4；SOURCE_LICENSE_NOTICE_ENTRIES=0；BINARY_BYTES=19936；BINARY_SHA256=766AD2A0783F2687962C8AD74CEECC38A28B9F72A2D085EE438B7813E928D0C7；BUNDLED_CLASSES=4/4；BINARY_LICENSE_NOTICE_ENTRIES=0；CANDIDATE_ASSET_CC_BY_25_PRESENT=False；ARTIFACT_CONTENT_CHECK=PASS；LICENSE_REVIEW=OPEN。四个源码文件javax/annotation/concurrent/GuardedBy.java、Immutable.java、NotThreadSafe.java、ThreadSafe.java的头部均标注Creative Commons Attribution License 2.5；binary JAR含对应四个.class条目。两个JAR都没有独立LICENSE/NOTICE/COPYING条目；保留审核副本的open-source-licenses.txt没有CC BY 2.5、Creative Commons或Brian Goetz相关文本。

因此存在需解决的证据差异：精确3.0.2 POM声明Apache-2.0，而精确sources JAR内这四个源码头标注CC BY 2.5，binary JAR含对应类文件且两包均未带独立许可通知。该比对只建立归档摘要、文件名和头部文字的客观对应，不判断许可适用、兼容性或法律结论，也不证明binary由这些源文件以特定构建过程生成。FindBugs issue #128讨论3.0.1 Maven声明与项目级LGPL问题，仍不能裁决3.0.2。未改许可资产、保留源码快照或版本；Q-411/Spike07及VERSIONS.md锁定保持开放，待确切制品来源/许可审查与最终APK/AAB/NOTICE复核。

可复核命令：powershell.exe -NoProfile -ExecutionPolicy Bypass -File .tools/dev/app-spike07-license-source-poms-5f0d6b3d67334867a0e1148dc566d208/verify-jsr305-artifacts.ps1。Windows PowerShell 5.1 exit0，原样输出如本节首段摘要；脚本断言本地JAR哈希、四个确切源路径和对应CC BY 2.5 URL头、二进制类与归档许可通知条目，并检查候选资产文本；不联网、不改审核副本。本结果不等Android工程构建、法律审核或发布验收。

## 15. JSR-305逐源文件及实际Gradle缓存身份复核（2026-10-08）

沿Q-411，仅离线读取第14节已保存源包/二进制和本机Gradle同坐标缓存，不下载、不构建App、不修改候选资产或版本。明确Windows PowerShell5.1执行忽略脚本 `.tools/dev/wp118-jsr305-full-source-inventory.ps1`；精确源包与binary SHA先核第14节固定摘要，再逐项枚举全部.java文件，最终JSON `.tools/dev/wp118-jsr305-full-source-inventory.json` 保留路径/字节/匹配的许可头/作者及实际缓存JAR摘要。

最终exit0，原样 `JSR305_SOURCE_FILES=31`、`APACHE_SOURCE_HEADERS=0`、`CC_BY_25_SOURCE_HEADERS=4`、`UNMATCHED_SOURCE_HEADERS=27`、`MATCHING_CACHED_BINARY_ARTIFACTS=1`、`LEGAL_REVIEW=OPEN; BINARY_SOURCE_BUILD_MAPPING=NOT_PROVEN`；日志 `.tools/dev/wp118-jsr305-full-source-inventory-final.log`。缓存坐标路径 `C:\Users\Administrator\.gradle\caches\modules-2\files-2.1\com.google.code.findbugs\jsr305\3.0.2` 中实际JAR与第14节Maven Central binary SHA256 `766AD2A0783F2687962C8AD74CEECC38A28B9F72A2D085EE438B7813E928D0C7` 相同，建立候选实际制品与已查二进制的字节身份对应；不能证明源包是该binary的可复现构建输入或裁决法律适用。

四个CC BY匹配路径与第14节完全一致，脚本显式断言源文件总数31/匹配4及路径全集。Apache匹配特征只检查源文件中的 `Licensed under the Apache License, Version 2.0` 文字；27个未匹配不等于无许可或受限许可，也不能据此以POM Apache声明覆盖全部源文件。候选NOTICE缺失对应归属的原差异未改变，不锁版本、不批准发布。

首轮脚本以单行连写的“Creative Commons Attribution License 2.5”查找源文本，实际版本在下一行URL，因此错误记录四文件为未匹配，exit0仅代表脚本执行结束，不能计分类正确；原日志 `.tools/dev/wp118-jsr305-full-source-inventory.log` 和原JSON `-initial.json` 保留。修正为许可证名称及确切2.5 URL双特征并加入已知四路径断言后才取得上述最终结果。这个方法修正不改变项目许可标准或候选分类。Q-411/Spike07完整标准仍未通过，实际设备入口及原样机场景继续待验。