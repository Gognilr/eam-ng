[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$OnlineDirectory,
    [Parameter(Mandatory = $true)]
    [string]$BackupDirectory,
    [Parameter(Mandatory = $true)]
    [string]$StatusDirectory,
    [Parameter(Mandatory = $true)]
    [string]$RobocopyPath
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

try {
    Import-Module -Name (Join-Path $PSScriptRoot 'file-backup.psm1') -Force
    $null = Invoke-EamOnlineFileBackup @PSBoundParameters
    exit 0
} catch {
    [Console]::Error.WriteLine('在线文件备份失败；请检查受控状态文件。')
    exit 1
}
