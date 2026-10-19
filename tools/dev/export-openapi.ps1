<# Q-288：只编译及生成当前Springdoc契约，不执行测试、DB或业务；失败不替换已有Web产物。 #>
[CmdletBinding()]
param()
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
[Console]::OutputEncoding=New-Object Text.UTF8Encoding($false)
$OutputEncoding=[Console]::OutputEncoding
$repoRoot=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$server=Join-Path $repoRoot 'server'
$tool=Join-Path $PSScriptRoot 'EamOpenApiExport.java'
$out=Join-Path $server 'target\openapi'
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jdk-25.0.4.1+1'
$env:PATH=(Join-Path $env:JAVA_HOME 'bin')+';'+$env:PATH
function Get-SourceFingerprint {
    $files=@(Get-ChildItem -LiteralPath (Join-Path $server 'src\main') -File -Recurse -Force) +
        @((Get-Item -LiteralPath (Join-Path $server 'pom.xml')), (Get-Item -LiteralPath $tool), (Get-Item -LiteralPath (Join-Path $PSScriptRoot 'export-openapi.ps1')), (Get-Item -LiteralPath (Join-Path $PSScriptRoot 'gen-api.ps1')))
    $lines=foreach($file in $files | Sort-Object FullName) {
        if(($file.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw '当前源码不允许重解析点。' }
        $relative=$file.FullName.Substring($repoRoot.Length+1).Replace('\','/')
        $relative+' '+(Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
    }
    return ($lines -join "`n")
}
$before=Get-SourceFingerprint
$null=[IO.Directory]::CreateDirectory($out)
$classPathFile=Join-Path $out 'export-classpath.txt'
Push-Location $server
try {
    # compile不包含测试阶段；不设置skipTests或修改任何测试配置。
    & .\mvnw.cmd -o -B compile org.apache.maven.plugins:maven-dependency-plugin:3.11.0:build-classpath '-Dmaven.compiler.useIncrementalCompilation=false' '-DincludeScope=test' "-Dmdep.outputFile=$classPathFile"
    if($LASTEXITCODE -ne 0) { throw '当前源码编译或缓存classpath解析失败；未生成新客户端。' }
} finally { Pop-Location }
$candidate=Join-Path $out ('current-source-'+[Guid]::NewGuid().ToString('N')+'.json')
$classPath=(Join-Path $server 'target\classes')+';'+[IO.File]::ReadAllText($classPathFile).Trim()
& (Join-Path $env:JAVA_HOME 'bin\java.exe') '-Dfile.encoding=UTF-8' '-Dstdout.encoding=UTF-8' '-Dstderr.encoding=UTF-8' --class-path $classPath $tool (Join-Path $server 'src\main\java') $candidate
if($LASTEXITCODE -ne 0) { throw '当前Springdoc元数据导出失败，保留诊断，不消费旧导出。' }
$after=Get-SourceFingerprint
if($before -cne $after) { throw '编译/导出期间源码改变；候选导出保留，不更新客户端。' }
$document=ConvertFrom-Json ([IO.File]::ReadAllText($candidate))
foreach($required in @('/api/v1/ops/health-monitor','/api/v1/ops/maintenance-notices/current','/api/v1/iam/devices','/api/v1/demo/requests')) {
    if($null -eq $document.paths.PSObject.Properties[$required]) { throw '当前导出缺少已声明平台接口，拒绝更新。' }
}
foreach($required in @('DemoRequestPage','DemoRequestView','ApproverOption','ActionInfo')) {
    if($null -eq $document.components.schemas.PSObject.Properties[$required]) { throw '当前开发态导出缺少已有客户端必需模型，拒绝更新。' }
}
$target=Join-Path $out 'current-source.json'
[IO.File]::Copy($candidate,$target,$true)
[IO.File]::WriteAllText((Join-Path $out 'current-source.sha256'),$before+"`n",(New-Object Text.UTF8Encoding($false)))
Write-Output $target