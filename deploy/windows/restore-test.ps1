[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$BackupArchiveRoot,
    [string]$TargetBackupId,
    [Parameter(Mandatory = $true)][string]$RestoreRoot,
    [Parameter(Mandatory = $true)][ValidateRange(1024, 65535)][int]$Port,
    [Parameter(Mandatory = $true)][string]$ReleasePackagePath,
    [Parameter(Mandatory = $true)][string]$ExpectedReleaseSha256,
    [Parameter(Mandatory = $true)][string]$StagingDirectory,
    [Parameter(Mandatory = $true)][string]$PgCombineBackupPath,
    [Parameter(Mandatory = $true)][string]$PgVerifyBackupPath,
    [Parameter(Mandatory = $true)][string]$PgCtlPath,
    [Parameter(Mandatory = $true)][string]$PsqlPath,
    [Parameter(Mandatory = $true)][string]$RestorePgpassPath,
    [Parameter(Mandatory = $true)][string]$ExpectedTaskIdentitySid,
    [Parameter(Mandatory = $true)][string]$StatusDirectory,
    [Parameter(Mandatory = $true)][string]$TargetId
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'restore-test.psm1') -Force
try { $null = Invoke-EamIsolatedRestoreTest @PSBoundParameters; Write-Output '隔离恢复平台结构检查完成；业务数据检查不在本包验收范围。' }
catch { [Console]::Error.WriteLine('隔离恢复测试失败；请检查受控状态文件及保留现场。'); exit 1 }
