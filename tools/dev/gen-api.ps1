<#
.SYNOPSIS
  由后端 OpenAPI 生成前端接口类型（WP-0.3；04 第 1 节“不手写接口类型”）。
.DESCRIPTION
  OpenAPI 来源（按顺序取第一个可用的）：
    1. -Source 指定的文件或 URL；
    2. server\target\openapi\openapi.json（后端测试导出，不需要启动后端）；
    3. http://localhost:8080/api/v1/openapi.json（运行中的 dev 后端）。
  输出：web\src\api\generated\openapi.json（原样保存）和 schema.d.ts（openapi-typescript 生成）。这两个文件不手改。
  App 的 Kotlin 客户端（OpenAPI Generator）在 App 工程建立（WP-1.17）后接入；目前 app\ 下没有工程时跳过。
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File tools\dev\gen-api.ps1
#>
[CmdletBinding()]
param(
    [string]$Source
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$webDir = Join-Path $repoRoot 'web'
$outDir = Join-Path $webDir 'src\api\generated'
$exported = Join-Path $repoRoot 'server\target\openapi\openapi.json'
$devUrl = 'http://localhost:8080/api/v1/openapi.json'

if (-not (Test-Path (Join-Path $webDir 'package.json'))) { throw '前端工程尚未建立（web\package.json 不存在）。' }
if (-not (Test-Path (Join-Path $webDir 'node_modules'))) { throw '前端依赖尚未安装：先在 web 目录执行 pnpm install。' }

if (-not $Source) { $Source = if (Test-Path $exported) { $exported } else { $devUrl } }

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
[System.IO.File]::WriteAllText($specFile, $text, (New-Object System.Text.UTF8Encoding($false)))

Push-Location $webDir
try {
    & pnpm exec openapi-typescript 'src/api/generated/openapi.json' -o 'src/api/generated/schema.d.ts'
    if ($LASTEXITCODE -ne 0) { throw 'openapi-typescript 生成失败' }
} finally { Pop-Location }
Write-Host "已生成 web\src\api\generated\schema.d.ts"

if (Test-Path (Join-Path $repoRoot 'app\gradlew.bat')) {
    Write-Host 'App 工程已建立，但 Kotlin 客户端生成尚未接入（WP-1.17）。' -ForegroundColor Yellow
} else {
    Write-Host 'App 工程尚未建立，跳过 Kotlin 客户端生成。'
}
