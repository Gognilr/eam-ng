[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [ValidateSet('DB_FULL', 'DB_INCR')]
    [string]$Kind,
    [Parameter(Mandatory = $true)]
    [string]$BackupRoot,
    [Parameter(Mandatory = $true)]
    [string]$StatusDirectory,
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[A-Za-z0-9_.-]{1,128}$')]
    [string]$TargetId,
    [Parameter(Mandatory = $true)]
    [string]$PgBaseBackupPath,
    [Parameter(Mandatory = $true)]
    [string]$PgVerifyBackupPath,
    [Parameter(Mandatory = $true)]
    [string]$ExpectedTaskIdentitySid,
    [string]$ReferenceManifestPath,
    [Parameter(Mandatory = $true)][string]$ReleasePackagePath,
    [Parameter(Mandatory = $true)][string]$ExpectedReleaseSha256,
    [Parameter(Mandatory = $true)][string]$StagingDirectory,
    [Parameter(Mandatory = $true)][string]$InstalledJarPath
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

try {
    Import-Module -Name (Join-Path $PSScriptRoot 'database-backup.psm1') -Force
    $null = New-EamDatabaseBackup @PSBoundParameters
    exit 0
} catch {
    [Console]::Error.WriteLine('数据库备份失败；请检查受控状态文件。')
    exit 1
}
