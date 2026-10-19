[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$ArchiveDirectory,
    [Parameter(Mandatory = $true)]
    [string]$BackupRoot,
    [Parameter(Mandatory = $true)]
    [string]$StatusDirectory,
    [Parameter(Mandatory = $true)]
    [string]$RobocopyPath,
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[0-9]{4}$')]
    [string]$Year
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

try {
    Import-Module -Name (Join-Path $PSScriptRoot 'file-backup.psm1') -Force
    $null = Invoke-EamArchivedFileBackup @PSBoundParameters
    exit 0
} catch {
    [Console]::Error.WriteLine('归档文件一次性备份失败；请检查受控状态文件。')
    exit 1
}
