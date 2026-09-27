<#
.SYNOPSIS
  检查开发机环境（WP-0.3）：JDK 25、Node.js 24、pnpm 10、Git、Docker（开发数据库）、Android SDK（App）。
.DESCRIPTION
  只检查、不修改任何系统设置或环境变量。需要设置 JAVA_HOME 时，脚本给出只对当前会话生效的命令。
  必需项不满足时退出码为 1。版本要求见仓库根目录的 VERSIONS.md。
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File tools\dev\check-env.ps1
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$results = New-Object System.Collections.Generic.List[object]

function Add-Result([string]$item, [string]$status, [string]$detail, [bool]$required) {
    $results.Add([pscustomobject]@{ 项目 = $item; 结果 = $status; 必需 = $(if ($required) { '是' } else { '否' }); 说明 = $detail })
}

function Invoke-Quiet([string]$exe, [string[]]$arguments) {
    # 原生命令的输出（含 stderr）合并为字符串；命令不存在时返回 $null
    if (-not (Get-Command $exe -ErrorAction SilentlyContinue)) { return $null }
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try { return ((& $exe @arguments 2>&1) | Out-String).Trim() } finally { $ErrorActionPreference = $previous }
}

function Get-JavaMajor([string]$javaHome) {
    $java = Join-Path $javaHome 'bin\java.exe'
    if (-not (Test-Path $java)) { return $null }
    $text = Invoke-Quiet $java @('-version')
    if ($text -match 'version "(\d+)') { return [int]$Matches[1] }
    return $null
}

# ---- Git
$gitVersion = Invoke-Quiet 'git' @('--version')
if ($gitVersion) {
    $longPaths = Invoke-Quiet 'git' @('-C', $repoRoot, 'config', '--get', 'core.longpaths')
    if ($longPaths -eq 'true') { Add-Result 'Git' '通过' "$gitVersion；core.longpaths=true" $true }
    else { Add-Result 'Git' '需处理' "$gitVersion；请执行 git config core.longpaths true（14 第 1 节）" $true }
} else { Add-Result 'Git' '缺少' '未找到 git' $true }

# ---- JDK 25：优先 JAVA_HOME，其次 %USERPROFILE%\.jdks\jdk-25*
$jdkRequired = 25
$javaHomeMajor = if ($env:JAVA_HOME) { Get-JavaMajor $env:JAVA_HOME } else { $null }
if ($javaHomeMajor -eq $jdkRequired) {
    Add-Result 'JDK' '通过' "JAVA_HOME=$($env:JAVA_HOME)（$javaHomeMajor）" $true
} else {
    $candidate = Get-ChildItem (Join-Path $env:USERPROFILE '.jdks') -Directory -Filter "jdk-$jdkRequired*" -ErrorAction SilentlyContinue |
        Where-Object { (Get-JavaMajor $_.FullName) -eq $jdkRequired } | Sort-Object Name -Descending | Select-Object -First 1
    if ($candidate) {
        Add-Result 'JDK' '需处理' ("当前 JAVA_HOME 不是 JDK $jdkRequired；已找到 $($candidate.FullName)。在当前会话执行：" +
            "`$env:JAVA_HOME = '$($candidate.FullName)'") $true
    } else {
        Add-Result 'JDK' '缺少' "未找到 JDK $jdkRequired；把 Temurin $jdkRequired 解压到 $env:USERPROFILE\.jdks\（README 开发环境第 2 步）" $true
    }
}

# ---- Maven Wrapper（后端工程建立后才有）
$mvnw = Join-Path $repoRoot 'server\mvnw.cmd'
if (Test-Path $mvnw) { Add-Result 'Maven Wrapper' '通过' 'server\mvnw.cmd' $true }
else { Add-Result 'Maven Wrapper' '跳过' '后端工程尚未建立（WP-1.0）' $false }

# ---- Node.js 24、pnpm 10
$nodeVersion = Invoke-Quiet 'node' @('--version')
if ($nodeVersion -match '^v24\.') { Add-Result 'Node.js' '通过' $nodeVersion $true }
elseif ($nodeVersion) { Add-Result 'Node.js' '需处理' "当前 $nodeVersion，需要 24 LTS" $true }
else { Add-Result 'Node.js' '缺少' '未找到 node' $true }

$pnpmVersion = Invoke-Quiet 'pnpm' @('--version')
if ($pnpmVersion -match '^10\.') { Add-Result 'pnpm' '通过' $pnpmVersion $true }
elseif ($pnpmVersion) { Add-Result 'pnpm' '需处理' "当前 $pnpmVersion，需要 10.x" $true }
else { Add-Result 'pnpm' '缺少' '未找到 pnpm（npm install -g pnpm@10）' $true }

# ---- Docker：只用于开发数据库（生产不用容器）
$dockerServer = Invoke-Quiet 'docker' @('version', '--format', '{{.Server.Version}}')
if ($null -eq $dockerServer) { Add-Result 'Docker' '缺少' '未找到 docker；开发数据库也可以改用本机 PostgreSQL 18' $false }
elseif ($LASTEXITCODE -ne 0 -or $dockerServer -match 'error|cannot|failed') { Add-Result 'Docker' '需处理' 'Docker 未运行：请启动 Docker Desktop' $false }
else {
    $state = Invoke-Quiet 'docker' @('inspect', '-f', '{{.State.Status}}', 'eam-pg18')
    $dbNote = if ($LASTEXITCODE -eq 0) { "开发数据库容器 eam-pg18：$state" } else { '开发数据库尚未建立（tools\dev\db-up.ps1）' }
    Add-Result 'Docker' '通过' "Docker $dockerServer；$dbNote" $false
}

# ---- Android SDK（只有开发 App 时需要）
$sdk = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, (Join-Path $env:LOCALAPPDATA 'Android\Sdk')) |
    Where-Object { $_ -and (Test-Path (Join-Path $_ 'platform-tools')) } | Select-Object -First 1
if ($sdk) { Add-Result 'Android SDK' '通过' $sdk $false }
else { Add-Result 'Android SDK' '缺少' '只有开发 App（WP-1.17 起）时需要' $false }

$results | Format-Table -AutoSize -Wrap | Out-String -Width 200 | Write-Host
$failed = @($results | Where-Object { $_.必需 -eq '是' -and $_.结果 -ne '通过' })
if ($failed.Count -gt 0) {
    Write-Host "必需项未满足：$($failed.项目 -join '、')" -ForegroundColor Yellow
    exit 1
}
Write-Host '必需项全部满足。'
exit 0
