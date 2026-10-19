Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force

function Invoke-EamNativeToolVersion {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Path,
          [Parameter(Mandatory=$true)][ValidateSet('JAVA_LEGACY','JAVA','CADDY','POSTGRES')][string]$Mode)
    $file=Assert-EamOrdinaryPath -Path $Path
    if ($file.PSIsContainer) { throw '工具版本入口需要普通程序文件。' }
    $argument=switch($Mode) { 'JAVA_LEGACY' { '-version' } 'CADDY' { 'version' } default { '--version' } }
    Initialize-EamDeploymentJsonReader
    try { return [Eam.Deployment.PgBackupManifestReader]::ReadNativeVersion($file.FullName,$argument,($Mode -eq 'JAVA_LEGACY')) }
    catch { throw '工具版本读取失败、超时或格式无效，拒绝当次操作。' }
}

function Invoke-EamRobocopy {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Path,
          [Parameter(Mandatory=$true)][string[]]$Arguments)
    $file=Assert-EamOrdinaryPath -Path $Path
    if($file.PSIsContainer){throw 'Robocopy必须是普通系统程序。'}
    Initialize-EamDeploymentJsonReader
    try { return [Eam.Deployment.PgBackupManifestReader]::RunRobocopy($file.FullName,$Arguments) }
    catch { throw 'Robocopy未完成；保留目标并检查受控状态。' }
}
function Invoke-EamPostgresBackupCommand {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Path,
          [Parameter(Mandatory=$true)][string[]]$Arguments)
    $file=Assert-EamOrdinaryPath -Path $Path
    if($file.PSIsContainer -or @('pg_basebackup.exe','pg_verifybackup.exe','pg_combinebackup.exe') -inotcontains $file.Name){throw 'PG备份工具不在固定清单内。'}
    Initialize-EamDeploymentJsonReader
    try { return [Eam.Deployment.PgBackupManifestReader]::RunPostgresBackupTool($file.FullName,$Arguments) }
    catch { throw 'PG备份工具未完成；保留目标并检查受控状态。' }
}
function Invoke-EamPostgresControl {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Path,
          [Parameter(Mandatory=$true)][string[]]$Arguments)
    $file=Assert-EamOrdinaryPath -Path $Path
    if($file.PSIsContainer -or $file.Name -ine 'pg_ctl.exe'){throw '隔离PG控制工具必须为普通pg_ctl程序。'}
    Initialize-EamDeploymentJsonReader
    try { return [Eam.Deployment.PgBackupManifestReader]::RunPostgresControl($file.FullName,$Arguments) }
    catch { throw '隔离PG控制未完成；保留现场并检查实例状态。' }
}
Export-ModuleMember -Function Invoke-EamNativeToolVersion, Invoke-EamRobocopy, Invoke-EamPostgresBackupCommand, Invoke-EamPostgresControl