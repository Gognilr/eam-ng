<#
.SYNOPSIS
  重建开发数据库（WP-0.3）：删除库 eam 后按 db-up.ps1 重新建立，Flyway 在后端下次启动时从空库执行全部迁移。
.DESCRIPTION
  只作用于开发容器 eam-pg18，不会触碰其他数据库。库中的全部数据都会丢失，必须加 -Force 才会执行。
  -Volume：删除专用容器及数据卷后重建（口令文件保留，口令不变）。
.EXAMPLE
  powershell -ExecutionPolicy Bypass -File tools\dev\db-reset.ps1 -Force
#>
[CmdletBinding()]
param(
    [switch]$Force,
    [switch]$Volume,
    [string]$Container = 'eam-pg18'
)

$ErrorActionPreference = 'Stop'
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$secretFile = Join-Path $repoRoot '.tools\dev\db.local.json'

if (-not $Force) {
    Write-Host "将删除开发容器 $Container 中的库 eam（全部数据丢失）。确认后加 -Force 重新执行。" -ForegroundColor Yellow
    exit 1
}
if (-not (Test-Path $secretFile)) { throw '没有找到 .tools\dev\db.local.json：开发数据库还没有用 db-up.ps1 建立过。' }
$secret = Get-Content $secretFile -Raw -Encoding UTF8 | ConvertFrom-Json
$inspection = & docker inspect $Container 2>$null
if ($LASTEXITCODE -ne 0) { throw '未找到专用开发容器，拒绝重置。' }
$target = ($inspection | ConvertFrom-Json)[0]
if ($target.Config.Labels.'com.plant.eam.development-database' -ne 'true' -or
    $target.Config.Labels.'com.plant.eam.workspace' -ne $repoRoot -or
    @($target.Mounts | Where-Object { $_.Name -eq "$Container-data" -and $_.Destination -eq '/var/lib/postgresql' }).Count -ne 1 -or
    @($target.HostConfig.PortBindings.'5432/tcp' | Where-Object { $_.HostIp -eq '127.0.0.1' -and $_.HostPort -eq "$($secret.port)" }).Count -ne 1) {
    throw '目标容器不属于此工作树的专用开发数据库，拒绝重置。'
}

$previous = $ErrorActionPreference
$ErrorActionPreference = 'Continue'
try {
    if ($Volume) {
        Write-Host "删除容器 $Container 和数据卷 $Container-data……"
        & docker rm -f $Container 2>&1 | Out-Null
        if ($LASTEXITCODE -ne 0) { throw '删除专用开发容器失败。' }
        & docker volume rm "$Container-data" 2>&1 | Out-Null
        if ($LASTEXITCODE -ne 0) { throw '删除专用开发数据卷失败。' }
    } else {
        & docker start $Container 2>&1 | Out-Null
        if ($LASTEXITCODE -ne 0) { throw '启动专用开发容器失败。' }
        for ($i = 0; $i -lt 60; $i++) {
            & docker exec $Container pg_isready -U postgres -q 2>&1 | Out-Null
            if ($LASTEXITCODE -eq 0) { break }
            Start-Sleep -Seconds 1
        }
        if ($LASTEXITCODE -ne 0) { throw '专用开发数据库未就绪，拒绝删除。' }
        Write-Host '删除库 eam……'
        $out = ('drop database if exists eam with (force);' |
            & docker exec -i -e "PGPASSWORD=$($secret.superuser)" $Container psql -U postgres -d postgres -v ON_ERROR_STOP=1 -q -X 2>&1 | Out-String)
        if ($LASTEXITCODE -ne 0) { throw "删除库失败：$out" }
    }
} finally { $ErrorActionPreference = $previous }

& (Join-Path $PSScriptRoot 'db-up.ps1') -Container $Container
