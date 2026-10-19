[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$BackupDirectory,
    [Parameter(Mandatory = $true)]
    [string]$StatusDirectory,
    [ValidatePattern('^[A-Za-z0-9_.-]{1,128}$')]
    [string]$TargetId = 'backup-retention'
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

try {
    Import-Module -Name (Join-Path $PSScriptRoot 'backup-retention.psm1') -Force
    $null = Invoke-EamBackupRetention -BackupDirectory $BackupDirectory -StatusDirectory $StatusDirectory -TargetId $TargetId
    exit 0
} catch {
    [Console]::Error.WriteLine('备份保留清理失败；请检查受控状态文件。')
    exit 1
}
