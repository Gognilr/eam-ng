$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$modulePath = Join-Path $PSScriptRoot '..\health-status-acl.psm1'
Import-Module -Name $modulePath -Force
$script:assertions = 0
function Assert-True([bool]$Condition,[string]$Message) {
    $script:assertions++
    if (-not $Condition) { throw $Message }
}
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..'))
$devRoot = Join-Path $repoRoot '.tools\dev'
if (-not [IO.Directory]::Exists($devRoot)) { New-Item -ItemType Directory -Path $devRoot | Out-Null }
$devInfo = Get-Item -LiteralPath $devRoot -Force
if (($devInfo.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw 'Refusing a redirected test artifact directory.' }
$devRoot = [IO.Path]::GetFullPath($devInfo.FullName).TrimEnd('\')
$tempRoot = Join-Path $devRoot ('wp118-health-status-acl-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
try {
    $monitorSid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    if ($monitorSid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$') {
        throw 'The test token does not have a supported account SID.'
    }
    $domainSid = $monitorSid.Substring(0,$monitorSid.LastIndexOf('-'))
    $readerSid = $domainSid + '-2147483000'
    if ($readerSid -ceq $monitorSid) { throw 'The test SID values must be distinct.' }

    $filePath = Join-Path $tempRoot 'host-status.json'
    [IO.File]::WriteAllBytes($filePath,[Text.Encoding]::UTF8.GetBytes('{}'))
    Set-EamHealthStatusAcl -Path $filePath -MonitorSid $monitorSid -ReaderSid $readerSid
    Assert-EamHealthStatusAcl -Path $filePath -MonitorSid $monitorSid -ReaderSid $readerSid

    $acl = Get-Acl -LiteralPath $filePath -ErrorAction Stop
    Assert-True ($acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -ceq $monitorSid) 'The owned test file must retain the current test SID as owner.'
    Assert-True $acl.AreAccessRulesProtected 'The file DACL must be protected from inheritance.'
    $rules = @($acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]))
    Assert-True ($rules.Count -eq 4) 'The file DACL must contain exactly four explicit principals.'
    $expected = @{
        'S-1-5-18' = [Security.AccessControl.FileSystemRights]::FullControl
        'S-1-5-32-544' = [Security.AccessControl.FileSystemRights]::FullControl
    }
    $expected[$monitorSid] = [Security.AccessControl.FileSystemRights]::Modify
    $expected[$readerSid] = [Security.AccessControl.FileSystemRights]::ReadAndExecute
    $seen = @{}
    foreach ($rule in $rules) {
        $sid = $rule.IdentityReference.Value
        Assert-True (-not $seen.ContainsKey($sid)) 'The file DACL must not duplicate a principal.'
        $seen[$sid] = $true
        Assert-True (-not $rule.IsInherited) 'No principal rule may be inherited.'
        Assert-True ($rule.AccessControlType -eq [Security.AccessControl.AccessControlType]::Allow) 'Every principal rule must be an Allow rule.'
        Assert-True ($expected.ContainsKey($sid)) 'The file DACL must reject unexpected principals.'
        $actualRights = $rule.FileSystemRights -band (-bnot [Security.AccessControl.FileSystemRights]::Synchronize)
        $expectedRights = $expected[$sid] -band (-bnot [Security.AccessControl.FileSystemRights]::Synchronize)
        Assert-True ($actualRights -eq $expectedRights) 'Each principal must have only its contracted rights.'
    }
    Assert-True ($seen.Count -eq 4) 'All four contracted principals must be present.'
    $sameSidRejected = $false
    try { Assert-EamHealthStatusAcl -Path $filePath -MonitorSid $monitorSid -ReaderSid $monitorSid } catch { $sameSidRejected = $true }
    Assert-True $sameSidRejected 'The monitor and reader identities must remain distinct.'

    Write-Output ('PASS: host status NTFS file ACL contract ('+$script:assertions+' assertions)')
} finally {
    $full=[IO.Path]::GetFullPath($tempRoot).TrimEnd('\')
    $currentDevInfo = Get-Item -LiteralPath $devRoot -Force
    if (($currentDevInfo.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw 'Refusing cleanup after test artifact directory redirection.' }
    if ([IO.Path]::GetDirectoryName($full).TrimEnd('\') -ceq $devRoot -and [IO.Path]::GetFileName($full) -like 'wp118-health-status-acl-*') {
        Remove-Item -LiteralPath $full -Recurse -Force
    } else {
        throw 'Refusing cleanup outside this test-owned temporary directory'
    }
}
