[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$SourcePath,
    [Parameter(Mandatory = $true)]
    [string]$FileName,
    [Parameter(Mandatory = $true)]
    [string]$ArchiveDirectory,
    [Parameter(Mandatory = $true)]
    [string]$StatusDirectory,
    [Parameter(Mandatory = $true)]
    [string]$TargetId
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
Import-Module -Name (Join-Path $PSScriptRoot 'backup.psm1') -Force

try {
    $null = Copy-EamWalSegment -SourcePath $SourcePath -FileName $FileName -ArchiveDirectory $ArchiveDirectory -StatusDirectory $StatusDirectory -TargetId $TargetId
    exit 0
} catch {
    [Console]::Error.WriteLine('WAL 归档失败；PostgreSQL 将保留源段并稍后重试。')
    exit 1
}
