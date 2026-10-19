<#
.SYNOPSIS
  启动开发数据库（WP-0.3）：Docker 容器中的 PostgreSQL 18，只在开发机使用，生产不用容器。
.DESCRIPTION
  - 容器 eam-pg18，数据卷 eam-pg18-data，只监听 127.0.0.1:<Port>（默认 55432，避开本机已有的 5432）。
  - 按 03-数据库设计规范第 1 节：库 eam（UTF8，ICU 排序 zh-Hans-CN）；账号 eam_owner（迁移，拥有模式）、
    eam_app（运行，增删改查，无 DDL）、eam_report_ro（只读报表视图）。
  - 口令在第一次运行时随机生成，保存在 .tools\dev\db.local.json（已被 .gitignore 排除，不进仓库）；
    同时生成 .tools\dev\application-dev.local.yml，供后端 dev 配置导入。
  - 可以重复执行：已存在的容器、账号、库不会重建。
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File tools\dev\db-up.ps1
#>
[CmdletBinding()]
param(
    [int]$Port = 55432,
    [string]$Container = 'eam-pg18',
    [string]$Image = 'postgres:18'
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$devDir = Join-Path $repoRoot '.tools\dev'
$secretFile = Join-Path $devDir 'db.local.json'
$springFile = Join-Path $devDir 'application-dev.local.yml'
$volume = "$Container-data"

function Invoke-Docker([string[]]$arguments, [switch]$AllowFail) {
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $out = (& docker @arguments 2>&1 | Out-String).Trim()
        if ($LASTEXITCODE -ne 0 -and -not $AllowFail) { throw "docker $($arguments[0]) 失败：$out" }
        return $out
    } finally { $ErrorActionPreference = $previous }
}

function New-Password {
    $bytes = New-Object byte[] 24
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    return ([Convert]::ToBase64String($bytes) -replace '[+/=]', 'x')
}

function Write-Utf8NoBom([string]$path, [string]$content) {
    [System.IO.File]::WriteAllText($path, $content, (New-Object System.Text.UTF8Encoding($false)))
}

# ---- Docker 可用
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { throw '未找到 docker。请安装 Docker Desktop，或改用本机 PostgreSQL 18。' }
Invoke-Docker @('info', '--format', '{{.ServerVersion}}') -AllowFail | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'Docker 未运行：请先启动 Docker Desktop，再重新执行本脚本。' }

# ---- 口令（只在本机）
New-Item -ItemType Directory -Force -Path $devDir | Out-Null
if (Test-Path $secretFile) {
    $secret = Get-Content $secretFile -Raw -Encoding UTF8 | ConvertFrom-Json
} else {
    $secret = [pscustomobject]@{
        port = $Port; superuser = (New-Password); eam_owner = (New-Password); eam_app = (New-Password); eam_report_ro = (New-Password)
    }
    Write-Utf8NoBom $secretFile ($secret | ConvertTo-Json)
    Write-Host "已生成本机口令文件 $secretFile（不进仓库）"
}
if ($secret.port -ne $Port) { Write-Host "口令文件中的端口为 $($secret.port)，以它为准。"; $Port = [int]$secret.port }

# ---- 容器
$state = Invoke-Docker @('inspect', '-f', '{{.State.Status}}', $Container) -AllowFail
if ($LASTEXITCODE -ne 0) {
    $volumeInspection = Invoke-Docker @('volume', 'inspect', $volume) -AllowFail
    if ($LASTEXITCODE -eq 0) {
        $existingVolume = ($volumeInspection | ConvertFrom-Json)[0]
        if ($existingVolume.Labels.'com.plant.eam.development-database' -ne 'true' -or
            $existingVolume.Labels.'com.plant.eam.workspace' -ne $repoRoot) {
            throw '同名数据卷没有本工作树归属标签，拒绝创建容器使用未知数据。'
        }
    } else {
        Invoke-Docker @('volume', 'create', '--label', 'com.plant.eam.development-database=true',
            '--label', "com.plant.eam.workspace=$repoRoot", $volume) | Out-Null
    }
    Write-Host "创建容器 $Container（$Image，127.0.0.1:$Port）……"
    Invoke-Docker @('run', '-d', '--name', $Container, '-p', "127.0.0.1:${Port}:5432",
        '--label', 'com.plant.eam.development-database=true', '--label', "com.plant.eam.workspace=$repoRoot",
        '-e', "POSTGRES_PASSWORD=$($secret.superuser)", '-e', 'POSTGRES_INITDB_ARGS=--encoding=UTF8',
        '-e', 'TZ=Asia/Shanghai', '-v', "${volume}:/var/lib/postgresql", $Image) | Out-Null
} else {
    $inspection = Invoke-Docker @('inspect', $Container) | ConvertFrom-Json
    $target = $inspection[0]
    if ($target.Config.Labels.'com.plant.eam.development-database' -ne 'true' -or
        $target.Config.Labels.'com.plant.eam.workspace' -ne $repoRoot -or
        @($target.Mounts | Where-Object { $_.Name -eq $volume -and $_.Destination -eq '/var/lib/postgresql' }).Count -ne 1 -or
        @($target.HostConfig.PortBindings.'5432/tcp' | Where-Object { $_.HostIp -eq '127.0.0.1' -and $_.HostPort -eq "$Port" }).Count -ne 1) {
        throw '目标容器的项目标签、工作树、数据卷或监听地址不匹配，拒绝接管。'
    }
    if ($state -ne 'running') {
    Write-Host "启动已有容器 $Container……"
    Invoke-Docker @('start', $Container) | Out-Null
    }
}

# ---- 等待就绪
$ready = $false
for ($i = 0; $i -lt 60; $i++) {
    Invoke-Docker @('exec', $Container, 'pg_isready', '-U', 'postgres', '-q') -AllowFail | Out-Null
    if ($LASTEXITCODE -eq 0) { $ready = $true; break }
    Start-Sleep -Seconds 1
}
if (-not $ready) { throw "数据库 60 秒内没有就绪；查看日志：docker logs $Container" }

function Invoke-Psql([string]$database, [string]$sql, [hashtable]$vars = @{}) {
    $arguments = @('exec', '-i', '-e', "PGPASSWORD=$($secret.superuser)", $Container, 'psql', '-U', 'postgres', '-d', $database,
        '-v', 'ON_ERROR_STOP=1', '-q', '-X')
    foreach ($k in $vars.Keys) { $arguments += @('-v', "$k=$($vars[$k])") }
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $out = ($sql | & docker @arguments 2>&1 | Out-String).Trim()
        if ($LASTEXITCODE -ne 0) { throw "psql 执行失败：$out" }
    } finally { $ErrorActionPreference = $previous }
}

# ---- 账号与库（口令以 psql 变量传入，由 format(%L) 转义）
$rolesSql = @'
select format('create role %I login password %L', r.name, r.pw)
  from (values ('eam_owner', :'owner_pw'), ('eam_app', :'app_pw'), ('eam_report_ro', :'report_pw')) as r(name, pw)
 where not exists (select 1 from pg_roles where rolname = r.name)
\gexec
select format('alter role %I login password %L', r.name, r.pw)
  from (values ('eam_owner', :'owner_pw'), ('eam_app', :'app_pw'), ('eam_report_ro', :'report_pw')) as r(name, pw)
\gexec
select 'create database eam owner eam_owner template template0 encoding ''UTF8'' locale_provider icu icu_locale ''zh-Hans-CN'' locale ''C.UTF-8'''
 where not exists (select 1 from pg_database where datname = 'eam')
\gexec
'@
Invoke-Psql 'postgres' $rolesSql @{ owner_pw = $secret.eam_owner; app_pw = $secret.eam_app; report_pw = $secret.eam_report_ro }

# 03 第 1.1 节：eam_app 只有增删改查，不能执行 DDL；模式和表由 eam_owner 通过 Flyway 创建
$grantSql = @'
revoke all on database eam from public;
grant connect, temporary on database eam to eam_app;
grant connect on database eam to eam_report_ro;
revoke create on schema public from public;
alter default privileges for role eam_owner grant usage on schemas to eam_app;
alter default privileges for role eam_owner grant select, insert, update, delete on tables to eam_app;
alter default privileges for role eam_owner grant usage, select on sequences to eam_app;
alter default privileges for role eam_owner grant execute on functions to eam_app;
'@
Invoke-Psql 'eam' $grantSql

# ---- 后端 dev 配置导入的本机文件（不进仓库）
$jdbc = "jdbc:postgresql://127.0.0.1:$Port/eam"
$yaml = @"
# 由 tools/dev/db-up.ps1 生成，只在本机使用，不进仓库。
spring:
  datasource:
    url: $jdbc
    username: eam_app
    password: $($secret.eam_app)
  flyway:
    url: $jdbc
    user: eam_owner
    password: $($secret.eam_owner)
"@
Write-Utf8NoBom $springFile $yaml

Write-Host ''
Write-Host "开发数据库已就绪：$jdbc"
Write-Host '  运行账号 eam_app，迁移账号 eam_owner，报表只读账号 eam_report_ro（口令见 .tools\dev\db.local.json）'
Write-Host "  后端 dev 配置：$springFile"
