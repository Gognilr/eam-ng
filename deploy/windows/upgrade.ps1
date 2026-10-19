[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'High')]
param(
    [Parameter(Mandatory = $true)][Uri]$BaseUri,
    [Parameter(Mandatory = $true)][string]$InstallRoot,
    [Parameter(Mandatory = $true)][string]$PackagePath,
    [Parameter(Mandatory = $true)][string]$ExpectedSha256,
    [Parameter(Mandatory = $true)][string]$CurrentPackagePath,
    [Parameter(Mandatory = $true)][string]$CurrentPackageSha256,
    [Parameter(Mandatory = $true)][string]$StagingDirectory,
    [Parameter(Mandatory = $true)][string]$BackupArchiveRoot,
    [Parameter(Mandatory = $true)][string]$BackupTaskIdentitySid,
    [Parameter(Mandatory = $true)][string]$RollbackParametersPath,
    [Parameter(Mandatory = $true)][string]$Title,
    [Parameter(Mandatory = $true)][DateTimeOffset]$PlannedStartAt,
    [Parameter(Mandatory = $true)][DateTimeOffset]$ExpectedEndAt,
    [Parameter(Mandatory = $true)][string]$ExpectedImpact,
    [Parameter(Mandatory = $true)][string]$SecurityNote
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
if($WhatIfPreference) {
    $null=$PSCmdlet.ShouldProcess($InstallRoot,'仅预览升级参数；未校验制品、身份或实际环境，不计验收')
    return
}
Import-Module (Join-Path $PSScriptRoot 'upgrade.psm1') -Force
try {
    $result = Invoke-EamUpgrade @PSBoundParameters
    if ($null -eq $result) { Write-Output '升级未执行，不计运行验收完成。'; return }
    if ($result.Completed -ne $true) { throw '升级未产生完成结果。' }
    Write-Output '升级与运行验收完成。'
}
catch { [Console]::Error.WriteLine('升级未完成，请按 journal 和实际公告确认回滚结果；状态未知时保持维护封锁。'); exit 1 }
