[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'High')]
param([Parameter(Mandatory = $true)][string]$CertificatePath,
      [Parameter(Mandatory = $true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ExpectedSha256,
      [Parameter(Mandatory = $true)][ValidateSet('CurrentUser','LocalMachine')][string]$TargetStore)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
# 规格：08 3.5 / Q-321；预览仅参数，不读取材料或打开库。
if($WhatIfPreference) {
    Write-Output '根证书导入预览：未读取材料、编译助手或修改信任库。'
    return
}

function Read-ApprovedBrowserRoot {
    if($CertificatePath -notmatch '^[A-Za-z]:\\') { throw '根证书必须由本机普通文件交付。' }
    $file=Assert-EamOrdinaryPath -Path $CertificatePath
    if($file.PSIsContainer -or $file.Extension -notin @('.cer','.crt') -or
        (New-Object IO.DriveInfo([IO.Path]::GetPathRoot($file.FullName))).DriveType -ne [IO.DriveType]::Fixed) { throw '根证书材料形式无效。' }
    $input=[IO.File]::Open($file.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
    try { return [Eam.Deployment.BrowserRootCertificateReader]::Read($input,$ExpectedSha256,[DateTimeOffset]::UtcNow) }
    finally { $input.Dispose() }
}

$certificate=$null; $rechecked=$null; $store=$null; $identity=$null
try {
    Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
    Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force
    if($TargetStore -eq 'LocalMachine') {
        $identity=[Security.Principal.WindowsIdentity]::GetCurrent()
        $principal=New-Object Security.Principal.WindowsPrincipal($identity)
        if(-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw '全机信任库写入要求已提升管理员。' }
    }
    Initialize-EamDeploymentJsonReader
    $certificate=Read-ApprovedBrowserRoot
    if(-not $PSCmdlet.ShouldProcess($TargetStore+'\Root SHA256='+$ExpectedSha256,'追加独立摘要批准的私有公有根证书')) { return }
    $rechecked=Read-ApprovedBrowserRoot
    if(-not [Eam.Deployment.BrowserRootCertificateReader]::SameRaw($certificate,$rechecked)) { throw '确认期间根材料变化。' }
    $location=[Enum]::Parse([Security.Cryptography.X509Certificates.StoreLocation],$TargetStore,$false)
    $store=New-Object Security.Cryptography.X509Certificates.X509Store([Security.Cryptography.X509Certificates.StoreName]::Root,$location)
    $store.Open([Security.Cryptography.X509Certificates.OpenFlags]::ReadWrite -bor [Security.Cryptography.X509Certificates.OpenFlags]::OpenExistingOnly)
    $alreadyPresent=$false
    $existing=$store.Certificates
    try {
        foreach($item in $existing) {
            if($item.Thumbprint -ieq $rechecked.Thumbprint) {
                if(-not [Eam.Deployment.BrowserRootCertificateReader]::SameRaw($item,$rechecked)) { throw '根证书指纹冲突。' }
                $alreadyPresent=$true
            }
        }
    } finally { foreach($item in $existing) { $item.Dispose() } }
    if(-not $alreadyPresent) { $store.Add($rechecked) }
    $matched=$false
    $after=$store.Certificates
    try {
        foreach($item in $after) {
            if($item.Thumbprint -ieq $rechecked.Thumbprint) {
                if(-not [Eam.Deployment.BrowserRootCertificateReader]::SameRaw($item,$rechecked)) { throw '根证书写后指纹冲突。' }
                $matched=$true
            }
        }
    } finally { foreach($item in $after) { $item.Dispose() } }
    if(-not $matched) { throw '根证书写后未确认，保留现场。' }
    Write-Output ([pscustomobject]@{state=$(if($alreadyPresent){'ALREADY_PRESENT'}else{'ROOT_IMPORTED_NOT_BROWSER_ACCEPTED'});targetStore=$TargetStore;browserHandshakeVerified=$false})
} catch {
    [Console]::Error.WriteLine('根证书导入未确认完成；请核对批准材料与目标库，保留现场。')
    exit 1
} finally {
    try { if($null -ne $store) { $store.Dispose() } }
    finally {
        try { if($null -ne $rechecked) { $rechecked.Dispose() } }
        finally {
            try { if($null -ne $certificate) { $certificate.Dispose() } }
            finally { if($null -ne $identity) { $identity.Dispose() } }
        }
    }
}
