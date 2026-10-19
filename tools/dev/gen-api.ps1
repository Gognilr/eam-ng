<#
.SYNOPSIS
  由后端 OpenAPI 生成前端接口类型（WP-0.3；04 第 1 节“不手写接口类型”）。
.DESCRIPTION
  -CurrentSource：离线编译当前源码并直接调用锁定Springdoc元数据导出（Q-288），不执行测试。
  未显式指定Source时默认CurrentSource；历史/运行导出只允许显式Source：
    1. -Source 指定的文件或 URL；
    2. -Source server\target\openapi\openapi.json（明确指定后端测试导出）；
    3. -Source http://localhost:8080/api/v1/openapi.json（明确指定运行中的 dev 后端）。
  输出：web\src\api\generated\openapi.json（原样保存）和 schema.d.ts（openapi-typescript 生成）。这两个文件不手改。
  App 经 gen-app-api.ps1 生成平台移动客户端；-AppProject 可指定本工作树内已核的保留审核副本（Q-422）。
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File tools\dev\gen-api.ps1
#>
[CmdletBinding()]
param(
    [string]$Source,
    [switch]$CurrentSource,
    [string]$AppProject
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$webDir = Join-Path $repoRoot 'web'
$outDir = Join-Path $webDir 'src\api\generated'

if (-not (Test-Path (Join-Path $webDir 'package.json'))) { throw '前端工程尚未建立（web\package.json 不存在）。' }
if (-not (Test-Path (Join-Path $webDir 'node_modules'))) { throw '前端依赖尚未安装：先在 web 目录执行 pnpm install。' }

if(-not $Source) { $CurrentSource=$true }
if($CurrentSource) {
    if($Source) { throw 'CurrentSource不能与Source同时使用。' }
    & (Join-Path $PSScriptRoot 'export-openapi.ps1')
    if(-not $?) { throw '当前源码契约导出失败。' }
    $Source=Join-Path $repoRoot 'server\target\openapi\current-source.json'
}


New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$specFile = Join-Path $outDir 'openapi.json'
if ($Source -match '^https?://') {
    Write-Host "从 $Source 读取 OpenAPI……"
    try { $text = (Invoke-WebRequest -Uri $Source -UseBasicParsing -TimeoutSec 30).Content }
    catch { throw "无法读取 ${Source}：请先启动 dev 后端，或先运行后端测试导出 OpenAPI。$($_.Exception.Message)" }
} else {
    if (-not (Test-Path $Source)) { throw "找不到 OpenAPI 文件：$Source" }
    Write-Host "从文件 $Source 读取 OpenAPI……"
    $text = [System.IO.File]::ReadAllText((Resolve-Path $Source).Path, [System.Text.Encoding]::UTF8)
}
# 统一为 UTF-8（无 BOM）、LF，保证重复生成时没有差异
$text = $text -replace "`r`n", "`n"
$stage=Join-Path $repoRoot ('.tools\dev\api-generation\'+[Guid]::NewGuid().ToString('N'))
$null=[IO.Directory]::CreateDirectory($stage)
$stageSpec=Join-Path $stage 'openapi.json'
$stageSchema=Join-Path $stage 'schema.d.ts'
[System.IO.File]::WriteAllText($stageSpec,$text,(New-Object System.Text.UTF8Encoding($false)))

Push-Location $webDir
try {
    $previousNetwork=$env:COREPACK_ENABLE_NETWORK
    try {
        $env:COREPACK_ENABLE_NETWORK='0'
        $expected=(ConvertFrom-Json ([IO.File]::ReadAllText((Join-Path $webDir 'package.json')))).packageManager.Split('@')[1]
        $actual=(& corepack pnpm --version).Trim()
        if($LASTEXITCODE -ne 0 -or $actual -cne $expected) { throw '项目pnpm缓存与锁定版本不匹配，不隐式下载。' }
        & corepack pnpm exec openapi-typescript $stageSpec -o $stageSchema
        if($LASTEXITCODE -ne 0) { throw '当前类型生成失败，保留旧产物。' }
    } finally { $env:COREPACK_ENABLE_NETWORK=$previousNetwork }
    if ($LASTEXITCODE -ne 0) { throw 'openapi-typescript 生成失败' }
} finally { Pop-Location }
[IO.File]::Copy($stageSpec,$specFile,$true)
[IO.File]::Copy($stageSchema,(Join-Path $outDir 'schema.d.ts'),$true)
Write-Host '已从明确来源生成web接口类型；不代表HTTP或客户端验收通过。'

if ($AppProject -or (Test-Path (Join-Path $repoRoot 'app\gradlew.bat'))) {
    $androidArguments=@{Source=$specFile}
    if($AppProject) { $androidArguments.AppProject=$AppProject }
    & (Join-Path $PSScriptRoot 'gen-app-api.ps1') @androidArguments
    if(-not $?) { throw 'Android客户端生成失败；保留诊断及已有源码。' }
} else {
    Write-Host '当前正式目录未接续Android工程，跳过生成；保留源码仍须按Q-420核实。'
}
