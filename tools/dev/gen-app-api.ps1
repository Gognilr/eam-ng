<# Q-422：接续保留平台客户端生成，输入及输出限定本工作树，离线串行，不复制BODY日志。 #>
[CmdletBinding()]
param(
    [Parameter(Mandatory=$true)][string]$Source,
    [string]$AppProject,
    [switch]$ValidateOnly
)
$ErrorActionPreference='Stop'
$repoRoot=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
if(-not $AppProject) { $AppProject=Join-Path $repoRoot 'app' }
function Assert-WorkspacePath {
    param([string]$Path)
    $full=[IO.Path]::GetFullPath($Path)
    if(-not $full.StartsWith($repoRoot+[IO.Path]::DirectorySeparatorChar,[StringComparison]::OrdinalIgnoreCase)) { throw '生成路径必须位于当前工作树内。' }
    $cursor=$full
    while($cursor.Length -gt $repoRoot.Length) {
        if(Test-Path -LiteralPath $cursor) {
            if(((Get-Item -LiteralPath $cursor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw '生成路径不允许重解析点。' }
        }
        $cursor=[IO.Path]::GetDirectoryName($cursor)
    }
    return $full
}
$Source=Assert-WorkspacePath $Source
$AppProject=Assert-WorkspacePath $AppProject
if(-not (Test-Path -LiteralPath $Source -PathType Leaf)) { throw '缺少明确的OpenAPI输入文件。' }
if(-not (Test-Path -LiteralPath (Join-Path $AppProject 'gradlew.bat') -PathType Leaf) -or
   -not (Test-Path -LiteralPath (Join-Path $AppProject 'settings.gradle.kts') -PathType Leaf)) { throw '指定目录缺少保留Android工程。' }
$destinationRoot=Assert-WorkspacePath (Join-Path $AppProject 'app\src\main\java\com\plant\eam\app\generated')
$text=[IO.File]::ReadAllText($Source,[Text.Encoding]::UTF8)
$document=$text | ConvertFrom-Json
$paths=@('/mapi/v1/iam/auth/quick-login','/mapi/v1/iam/auth/login','/mapi/v1/iam/auth/refresh','/mapi/v1/iam/auth/logout','/mapi/v1/iam/auth/me','/mapi/v1/iam/auth/change-password','/mapi/v1/iam/devices/enroll','/mapi/v1/iam/devices/renew','/mapi/v1/iam/devices/wiped','/mapi/v1/sync/status','/mapi/v1/sync/pull','/mapi/v1/sync/push','/mapi/v1/file/uploads','/mapi/v1/file/uploads/{fileId}/chunks/{number}','/mapi/v1/file/uploads/{fileId}/complete','/mapi/v1/asset/scan','/mapi/v1/asset/verify-target','/mapi/v1/asset/verify-models','/mapi/v1/asset/verify-records/{entityId}','/mapi/v1/inspection/checkpoints','/mapi/v1/inspection/checkpoints/{id}/bind-nfc','/mapi/v1/inspection/tasks/{id}/execution','/mapi/v1/inspection/anomalies','/mapi/v1/inspection/anomalies/{id}','/mapi/v1/inspection/anomalies/target','/mapi/v1/inspection/anomalies/{id}/photos/{fileId}','/mapi/v1/maint/desk','/mapi/v1/maint/desk/target','/mapi/v1/maint/desk/similar','/mapi/v1/maint/desk/{id}','/mapi/v1/maint/desk/{id}/photos/{fileId}','/mapi/v1/maint/desk/{id}/actions/{action}','/mapi/v1/asset/run-events','/mapi/v1/inspection/switches','/mapi/v1/inspection/switches/{id}/actions/complete','/mapi/v1/inspection/special-checks','/mapi/v1/inspection/special-subtasks/{id}/actions/record','/mapi/v1/inspection/care-units','/mapi/v1/inspection/care-units/{id}/actions/record','/mapi/v1/hazard/hazards','/mapi/v1/hazard/tools','/mapi/v1/hazard/hazards/{id}/photos/{fileId}','/mapi/v1/hazard/hazards/{id}','/mapi/v1/hazard/governance/{id}/actions/{action}','/mapi/v1/hazard/my-reports','/mapi/v1/hazard/hazards/{id}/actions/{action}','/mapi/v1/contractor/companies','/mapi/v1/contractor/companies/{id}','/mapi/v1/contractor/exam-schemes','/mapi/v1/contractor/notices','/mapi/v1/contractor/consents','/mapi/v1/contractor/persons','/mapi/v1/contractor/persons/{id}/actions/verify','/mapi/v1/contractor/exam-schemes/{id}/course','/mapi/v1/contractor/exams/start','/mapi/v1/contractor/exams/pending','/mapi/v1/contractor/exams/{id}/actions/submit','/mapi/v1/knowledge/documents/{id}','/mapi/v1/knowledge/drawings','/mapi/v1/knowledge/drawings/{id}','/mapi/v1/knowledge/drawings/{id}/media','/mapi/v1/knowledge/help','/mapi/v1/knowledge/my-reading','/mapi/v1/knowledge/read-campaigns/{id}/actions/{action}','/mapi/v1/knowledge/release-notes/unread','/mapi/v1/knowledge/release-notes/{id}/actions/mark-read','/mapi/v1/knowledge/documents/{id}/media','/mapi/v1/knowledge/search','/mapi/v1/contractor/rights','/mapi/v1/contractor/gate/window','/mapi/v1/contractor/gate/record','/mapi/v1/contractor/passes/verify','/mapi/v1/specialty/tasks','/mapi/v1/specialty/records','/mapi/v1/specialty/records/{id}/actions/{action}','/mapi/v1/project/projects','/mapi/v1/project/projects/{id}','/mapi/v1/project/projects/{id}/actions/{action}','/mapi/v1/project/projects/{id}/pass','/mapi/v1/project/projects/{id}/sign','/mapi/v1/project/projects/{id}/site','/mapi/v1/project/projects/{id}/site/actions/{action}','/mapi/v1/specialty/tasks/{id}/actions/record','/mapi/v1/pm/lube-tasks','/mapi/v1/pm/lube-tasks/{id}/actions/record','/mapi/v1/pm/deferrals','/mapi/v1/pm/procedures/{id}','/mapi/v1/permits','/mapi/v1/permits/{id}','/mapi/v1/permits/{id}/actions/{action}','/mapi/v1/permits/{id}/pass','/mapi/v1/specialty/energy','/mapi/v1/specialty/energy/{id}','/mapi/v1/specialty/energy/{id}/actions/{action}')
foreach($path in $paths) { if(-not $document.paths.PSObject.Properties[$path]) { throw "缺少移动接口：$path" } }
$fields=@{EnrollmentResponse=@('deviceKind','mode','renewAt'); IamMobileTokenResponse=@('sharedSessionIdleSeconds'); PullResult=@('credentialsValidUntil','sharedSessionIdleSeconds')}
foreach($schemaName in $fields.Keys) {
    $schema=$document.components.schemas.PSObject.Properties[$schemaName]
    if(-not $schema) { throw "缺少平台模型：$schemaName" }
    foreach($field in $fields[$schemaName]) { if(-not $schema.Value.properties.PSObject.Properties[$field]) { throw "缺少Q-421字段：$schemaName.$field" } }
}
if($ValidateOnly) { Write-Output 'Android当前契约及工程预检通过；未写入或执行Maven。'; return }
$liveMaven=@(Get-CimInstance Win32_Process -Filter "name='java.exe'" | Where-Object { $_.CommandLine -match 'org\.apache\.maven\.wrapper\.MavenWrapperMain|org\.codehaus\.plexus\.classworlds\.launcher\.Launcher' })
if($liveMaven.Count -gt 0) { throw '已有Maven进程，拒绝并行生成。' }
$appWorkingDir=Join-Path $repoRoot ('.tools\dev\openapi-app\'+[Guid]::NewGuid().ToString('N'))
$null=[IO.Directory]::CreateDirectory($appWorkingDir)
$appSpecFile=Join-Path $appWorkingDir 'openapi.json'
$appGeneratorOutput=Join-Path $appWorkingDir 'generator-output'
$appSourceDir=Join-Path $appWorkingDir 'candidate'
$appPackage='com.plant.eam.app.generated'
$modelPackage="$appPackage.model"
$apiPackage="$appPackage.api"
$requiredJdk='C:\Users\Administrator\.jdks\jdk-25.0.4.1+1'
$sourceHash=(Get-FileHash -LiteralPath $Source -Algorithm SHA256).Hash
# 清除 KDoc 尾部横向空白，沿用原换行风格，只留一个文件结尾换行。
function Remove-KotlinDocTrailingWhitespace {
    param([string]$Text)
    $source = [regex]::Replace($Text, '(?ms)^[ \t]*/\*\*(?=\s).*?\*/(?:[ \t]+(?=\r?$))?', [System.Text.RegularExpressions.MatchEvaluator]{
        param($block)
        [regex]::Replace($block.Value, '(?m)[ \t]+(?=\r?$)', '')
    })
    $newline = [regex]::Match($Text, '\r\n|\n|\r').Value
    if (-not $newline) { $newline = [string][char]10 }
    return $source.TrimEnd([char[]]"`r`n") + $newline
}

function Get-SchemaReferenceNames {
    param([object]$Node)
    if ($null -eq $Node -or $Node -is [string]) { return }
    if ($Node.GetType().IsPrimitive) { return }
    if ($Node -is [System.Collections.IEnumerable] -and $Node -isnot [pscustomobject]) {
        foreach ($item in $Node) { Get-SchemaReferenceNames -Node $item }
        return
    }
    foreach ($property in $Node.PSObject.Properties) {
        if ($property.Name -eq '$ref' -and $property.Value -match '^#/components/schemas/([^/]+)$') {
            [System.Uri]::UnescapeDataString($matches[1].Replace('~1', '/').Replace('~0', '~'))
        } else {
            Get-SchemaReferenceNames -Node $property.Value
        }
    }
}

function Add-ModelClosure {
    param(
        [string]$Name,
        [System.Collections.Generic.HashSet[string]]$Seen,
        [System.Collections.Generic.Queue[string]]$Queue
    )
    if ($Seen.Add($Name)) { $Queue.Enqueue($Name) }
}

function Rewrite-OpenJsonValues {
    param([object]$Node)
    if ($null -eq $Node -or $Node -is [string] -or $Node.GetType().IsPrimitive) { return }
    if ($Node -is [System.Collections.IEnumerable] -and $Node -isnot [pscustomobject]) {
        foreach ($item in $Node) { Rewrite-OpenJsonValues -Node $item }
        return
    }
    foreach ($property in $Node.PSObject.Properties) {
        if ($property.Name -eq 'additionalProperties' -and
            $property.Value -is [pscustomobject] -and
            @($property.Value.PSObject.Properties).Count -eq 0) {
            $property.Value = [pscustomobject]@{ '$ref' = '#/components/schemas/JsonNode' }
        } else {
            Rewrite-OpenJsonValues -Node $property.Value
        }
    }
}

$appSpec = $text | ConvertFrom-Json
$appPathAllowList = @(
    '/mapi/v1/iam/auth/quick-login',
    '/mapi/v1/iam/auth/login',
    '/mapi/v1/iam/auth/refresh',
    '/mapi/v1/iam/auth/logout',
    '/mapi/v1/iam/auth/me',
    '/mapi/v1/iam/auth/change-password',
    '/mapi/v1/iam/devices/enroll',
    '/mapi/v1/iam/devices/renew',
    '/mapi/v1/iam/devices/wiped',
    '/mapi/v1/sync/status',
    '/mapi/v1/sync/pull',
    '/mapi/v1/sync/push',
    '/mapi/v1/file/uploads',
    '/mapi/v1/file/uploads/{fileId}/chunks/{number}',
    '/mapi/v1/file/uploads/{fileId}/complete',
    '/mapi/v1/asset/scan',
    '/mapi/v1/asset/verify-target','/mapi/v1/asset/verify-models',
    '/mapi/v1/asset/verify-records/{entityId}',
    '/mapi/v1/inspection/checkpoints',
    '/mapi/v1/inspection/checkpoints/{id}/bind-nfc',
    '/mapi/v1/inspection/tasks/{id}/execution',
    '/mapi/v1/inspection/anomalies',
    '/mapi/v1/inspection/anomalies/{id}',
    '/mapi/v1/inspection/anomalies/target',
    '/mapi/v1/inspection/anomalies/{id}/photos/{fileId}',
    '/mapi/v1/maint/execution/{id}',
    '/mapi/v1/maint/execution/{id}/actions/{action}',
    '/mapi/v1/maint/desk',
    '/mapi/v1/maint/desk/target',
    '/mapi/v1/maint/desk/similar',
    '/mapi/v1/maint/desk/{id}',
    '/mapi/v1/maint/desk/{id}/photos/{fileId}',
    '/mapi/v1/maint/desk/{id}/actions/{action}','/mapi/v1/asset/run-events','/mapi/v1/inspection/switches','/mapi/v1/inspection/switches/{id}/actions/complete','/mapi/v1/inspection/special-checks','/mapi/v1/inspection/special-subtasks/{id}/actions/record','/mapi/v1/inspection/care-units','/mapi/v1/inspection/care-units/{id}/actions/record','/mapi/v1/hazard/hazards','/mapi/v1/hazard/tools','/mapi/v1/hazard/hazards/{id}/photos/{fileId}','/mapi/v1/hazard/hazards/{id}','/mapi/v1/hazard/governance/{id}/actions/{action}','/mapi/v1/hazard/my-reports','/mapi/v1/hazard/hazards/{id}/actions/{action}','/mapi/v1/contractor/companies','/mapi/v1/contractor/companies/{id}','/mapi/v1/contractor/exam-schemes','/mapi/v1/contractor/notices','/mapi/v1/contractor/consents','/mapi/v1/contractor/persons','/mapi/v1/contractor/persons/{id}/actions/verify','/mapi/v1/contractor/exam-schemes/{id}/course','/mapi/v1/contractor/exams/start','/mapi/v1/contractor/exams/pending','/mapi/v1/contractor/exams/{id}/actions/submit','/mapi/v1/knowledge/documents/{id}','/mapi/v1/knowledge/drawings','/mapi/v1/knowledge/drawings/{id}','/mapi/v1/knowledge/drawings/{id}/media','/mapi/v1/knowledge/help','/mapi/v1/knowledge/my-reading','/mapi/v1/knowledge/read-campaigns/{id}/actions/{action}','/mapi/v1/knowledge/release-notes/unread','/mapi/v1/knowledge/release-notes/{id}/actions/mark-read','/mapi/v1/knowledge/documents/{id}/media','/mapi/v1/knowledge/search','/mapi/v1/contractor/rights','/mapi/v1/contractor/gate/window','/mapi/v1/contractor/gate/record','/mapi/v1/contractor/passes/verify','/mapi/v1/specialty/tasks','/mapi/v1/specialty/records','/mapi/v1/specialty/records/{id}/actions/{action}','/mapi/v1/project/projects','/mapi/v1/project/projects/{id}','/mapi/v1/project/projects/{id}/actions/{action}','/mapi/v1/project/projects/{id}/pass','/mapi/v1/project/projects/{id}/sign','/mapi/v1/project/projects/{id}/site','/mapi/v1/project/projects/{id}/site/actions/{action}','/mapi/v1/specialty/tasks/{id}/actions/record','/mapi/v1/pm/lube-tasks','/mapi/v1/pm/lube-tasks/{id}/actions/record','/mapi/v1/pm/deferrals','/mapi/v1/pm/procedures/{id}','/mapi/v1/permits','/mapi/v1/permits/{id}','/mapi/v1/permits/{id}/actions/{action}','/mapi/v1/permits/{id}/pass','/mapi/v1/specialty/energy','/mapi/v1/specialty/energy/{id}','/mapi/v1/specialty/energy/{id}/actions/{action}'
)
foreach ($path in $appPathAllowList) {
    if (-not $appSpec.paths.PSObject.Properties[$path]) { throw "OpenAPI 缺少 WP-1.17 客户端路径：$path" }
}
foreach ($path in @($appSpec.paths.PSObject.Properties.Name)) {
    if ($path -notin $appPathAllowList) { [void]$appSpec.paths.PSObject.Properties.Remove($path) }
}
Rewrite-OpenJsonValues -Node $appSpec.paths
Rewrite-OpenJsonValues -Node $appSpec.components.schemas

$schemaNames = New-Object 'System.Collections.Generic.HashSet[string]'
$schemaQueue = New-Object 'System.Collections.Generic.Queue[string]'
foreach ($name in Get-SchemaReferenceNames -Node $appSpec.paths) {
    Add-ModelClosure -Name $name -Seen $schemaNames -Queue $schemaQueue
}
while ($schemaQueue.Count -gt 0) {
    $name = $schemaQueue.Dequeue()
    $schema = $appSpec.components.schemas.PSObject.Properties[$name]
    if (-not $schema) { throw "OpenAPI 引用了缺失的模型：$name" }
    foreach ($dependency in Get-SchemaReferenceNames -Node $schema.Value) {
        Add-ModelClosure -Name $dependency -Seen $schemaNames -Queue $schemaQueue
    }
}
foreach ($name in @($appSpec.components.schemas.PSObject.Properties.Name)) {
    if (-not $schemaNames.Contains($name)) { [void]$appSpec.components.schemas.PSObject.Properties.Remove($name) }
}
New-Item -ItemType Directory -Force -Path $appWorkingDir | Out-Null
$appSpecJson = $appSpec | ConvertTo-Json -Depth 100
[System.IO.File]::WriteAllText($appSpecFile, $appSpecJson, (New-Object System.Text.UTF8Encoding($false)))

if (-not (Test-Path (Join-Path $requiredJdk 'bin\java.exe'))) { throw "锁定的 JDK 不存在：$requiredJdk" }
$env:JAVA_HOME = $requiredJdk
$env:PATH = "$requiredJdk\bin;$env:PATH"
$env:JAVA_TOOL_OPTIONS = "-Djdk.net.unixdomain.tmpdir=$(Join-Path $repoRoot '.tools\s')"
$serverDir = Join-Path $repoRoot 'server'
$generatorArguments = @(
    '-o',
    '-B',
    'org.openapitools:openapi-generator-maven-plugin:7.25.0:generate',
    "-Dopenapi.generator.maven.plugin.inputSpec=$appSpecFile",
    '-Dopenapi.generator.maven.plugin.generatorName=kotlin',
    "-Dopenapi.generator.maven.plugin.output=$appGeneratorOutput",
    "-Dopenapi.generator.maven.plugin.packageName=$appPackage",
    "-Dopenapi.generator.maven.plugin.apiPackage=$apiPackage",
    "-Dopenapi.generator.maven.plugin.modelPackage=$modelPackage",
    '-Dopenapi.generator.maven.plugin.library=jvm-retrofit2',
    '-Dopenapi.generator.maven.plugin.schemaMappings=JsonNode=kotlinx.serialization.json.JsonElement',
    '-Dopenapi.generator.maven.plugin.importMappings=JsonNode=kotlinx.serialization.json.JsonElement',
    '-Dopenapi.generator.maven.plugin.additionalProperties=serializationLibrary=kotlinx_serialization,useCoroutines=true,dateLibrary=java8,hideGenerationTimestamp=true',
    '-Dopenapi.generator.maven.plugin.generateApis=true',
    '-Dopenapi.generator.maven.plugin.generateModels=true',
    '-Dopenapi.generator.maven.plugin.generateApiTests=false',
    '-Dopenapi.generator.maven.plugin.generateModelTests=false',
    '-Dopenapi.generator.maven.plugin.generateApiDocumentation=false',
    '-Dopenapi.generator.maven.plugin.generateModelDocumentation=false',
    '-Dopenapi.generator.maven.plugin.cleanupOutput=false'
)
Push-Location $serverDir
try {
    & '.\mvnw.cmd' @generatorArguments
    if ($LASTEXITCODE -ne 0) { throw "Kotlin OpenAPI Generator 失败，退出码：$LASTEXITCODE" }
} finally { Pop-Location }

$generatedRoot = Join-Path $appGeneratorOutput 'src\main\kotlin\com\plant\eam\app\generated'
$generatedApiDir = Join-Path $generatedRoot 'api'
$generatedModelDir = Join-Path $generatedRoot 'model'
$generatedInfrastructureDir = Join-Path $generatedRoot 'infrastructure'
$requiredApis = @('MobileAuthControllerApi.kt', 'MobileDeviceControllerApi.kt', 'MobileSyncControllerApi.kt', 'FileUploadControllerApi.kt', 'AssetScanControllerApi.kt', 'VerificationControllerApi.kt', 'InspectionApi.kt', 'MaintApi.kt', 'FieldrunApi.kt', 'HazardApi.kt', 'MobileKnowledgeApi.kt', 'MobileContractorApi.kt')
foreach ($apiFile in $requiredApis) {
    if (-not (Test-Path (Join-Path $generatedApiDir $apiFile))) { throw "Kotlin Generator 未生成要求的 API：$apiFile" }
}
if (-not (Test-Path $appSourceDir)) { New-Item -ItemType Directory -Force -Path $appSourceDir | Out-Null }
$apiDestination = Join-Path $appSourceDir 'api'
$modelDestination = Join-Path $appSourceDir 'model'
$infrastructureDestination = Join-Path $appSourceDir 'infrastructure'
New-Item -ItemType Directory -Force -Path $apiDestination, $modelDestination, $infrastructureDestination | Out-Null

$modelSeen = New-Object 'System.Collections.Generic.HashSet[string]'
$modelQueue = New-Object 'System.Collections.Generic.Queue[string]'
foreach ($apiFile in $requiredApis) {
    $generatedFileSource = Join-Path $generatedApiDir $apiFile
    $contents = [System.IO.File]::ReadAllText($generatedFileSource)
    if ($contents -match 'org\.openapitools\.client\.infrastructure\.ApiClient' -or $contents -match 'loggingInterceptor') {
        throw "生成的 API 不应依赖通用 ApiClient 或请求/响应日志：$apiFile"
    }
    $contents = $contents.Replace(
        'org.openapitools.client.infrastructure.CollectionFormats',
        "$appPackage.infrastructure.CollectionFormats"
    )
    $destination = Join-Path $apiDestination $apiFile
    $contents = Remove-KotlinDocTrailingWhitespace -Text $contents
    [System.IO.File]::WriteAllText($destination, $contents, (New-Object System.Text.UTF8Encoding($false)))
    foreach ($match in [System.Text.RegularExpressions.Regex]::Matches($contents, 'import\s+' + [regex]::Escape($modelPackage) + '\.([A-Za-z0-9_]+)')) {
        Add-ModelClosure -Name $match.Groups[1].Value -Seen $modelSeen -Queue $modelQueue
    }
}

while ($modelQueue.Count -gt 0) {
    $name = $modelQueue.Dequeue()
    $generatedFileSource = Join-Path $generatedModelDir "$name.kt"
    if (-not (Test-Path $generatedFileSource)) { throw "Kotlin Generator 缺少 API 依赖模型：$name" }
    $contents = [System.IO.File]::ReadAllText($generatedFileSource)
    $contents = Remove-KotlinDocTrailingWhitespace -Text $contents
    [System.IO.File]::WriteAllText(
        (Join-Path $modelDestination "$name.kt"),
        $contents,
        (New-Object System.Text.UTF8Encoding($false))
    )
    foreach ($match in [System.Text.RegularExpressions.Regex]::Matches($contents, 'import\s+' + [regex]::Escape($modelPackage) + '\.([A-Za-z0-9_]+)')) {
        Add-ModelClosure -Name $match.Groups[1].Value -Seen $modelSeen -Queue $modelQueue
    }
}

$infrastructureFiles = @(
    'CollectionFormats.kt',
    'Serializer.kt',
    'AtomicBooleanAdapter.kt',
    'AtomicIntegerAdapter.kt',
    'AtomicLongAdapter.kt',
    'BigDecimalAdapter.kt',
    'BigIntegerAdapter.kt',
    'LocalDateAdapter.kt',
    'LocalDateTimeAdapter.kt',
    'OffsetDateTimeAdapter.kt',
    'StringBuilderAdapter.kt',
    'URIAdapter.kt',
    'URLAdapter.kt',
    'UUIDAdapter.kt'
)
foreach ($file in $infrastructureFiles) {
    $generatedFileSource = Join-Path $generatedInfrastructureDir $file
    if (-not (Test-Path $generatedFileSource)) { throw "Kotlin Generator 缺少序列化适配器：$file" }
    Copy-Item -LiteralPath $generatedFileSource -Destination (Join-Path $infrastructureDestination $file) -Force
}
Write-Host "已生成 Android 平台客户端：$($requiredApis.Count) 个 API，$($modelSeen.Count) 个传递模型。"
Write-Host '未复制 ApiClient；请勿在生成代码中记录口令、PIN、令牌、业务正文或 HTTP BODY。'
# 先完整生成及校验候选，再备份已有文件并发布；不删除任何已有源码。
if((Get-FileHash -LiteralPath $Source -Algorithm SHA256).Hash -cne $sourceHash) { throw '生成期间输入改变，保留候选，拒绝更新客户端。' }
$previousRoot=Join-Path $appWorkingDir 'previous'
if(Test-Path -LiteralPath $destinationRoot) {
    foreach($file in Get-ChildItem -LiteralPath $destinationRoot -File -Recurse) {
        $relative=$file.FullName.Substring($destinationRoot.Length+1)
        $null=Assert-WorkspacePath $file.FullName
        $backup=Join-Path $previousRoot $relative
        $null=[IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($backup))
        [IO.File]::Copy($file.FullName,$backup,$false)
    }
}
foreach($file in Get-ChildItem -LiteralPath $appSourceDir -File -Recurse) {
    $relative=$file.FullName.Substring($appSourceDir.Length+1)
    $target=Assert-WorkspacePath (Join-Path $destinationRoot $relative)
    $null=[IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($target))
    [IO.File]::Copy($file.FullName,$target,$true)
}
[IO.File]::WriteAllText((Join-Path $appWorkingDir 'source.sha256'),$sourceHash+"`n",(New-Object Text.UTF8Encoding($false)))
Write-Output "Android客户端已更新；原始契约SHA256=$sourceHash；候选/原文件备份=$appWorkingDir"
Write-Output '生成不等客户端运行、mTLS或业务验收。'
