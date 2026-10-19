[CmdletBinding(SupportsShouldProcess=$true,ConfirmImpact='High')]
param([Parameter(Mandatory=$true)][string]$InstallRoot,
      [Parameter(Mandatory=$true)][string]$PackagePath,
      [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ExpectedSha256,
      [Parameter(Mandatory=$true)][string]$StagingDirectory)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
# Q-335：WhatIf不加载代码、不解包、不查身份或真实主机，不计验收。
if($WhatIfPreference) {
    $null=$PSCmdlet.ShouldProcess($InstallRoot,'仅预览独立主机监测准备参数；未校验制品或环境')
    return
}
Import-Module (Join-Path $PSScriptRoot 'common.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-copy.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'upgrade-package.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'deployment-code.psm1') -Force

function Assert-EamHostPreparationTarget {
    param([Parameter(Mandatory=$true)][string]$Path,[Parameter(Mandatory=$true)][string[]]$ExcludedPaths)
    if($Path -cnotmatch '^[A-Za-z]:\\' -or $Path -match '[\r\n\x22\x27]') { throw '监测准备根须为明确本机绝对路径。' }
    $target=[IO.Path]::GetFullPath($Path).TrimEnd('\')
    $volume=[IO.Path]::GetPathRoot($target)
    if($target -ieq $volume.TrimEnd('\') -or (New-Object IO.DriveInfo($volume)).DriveType -ne [IO.DriveType]::Fixed) { throw '监测准备根须在本机固定盘且不能是卷根。' }
    $parent=Assert-EamOrdinaryPath -Path ([IO.Path]::GetDirectoryName($target))
    if(-not $parent.PSIsContainer) { throw '监测准备根的普通父目录须已存在。' }
    foreach($excluded in $ExcludedPaths) {
        $other=[IO.Path]::GetFullPath($excluded).TrimEnd('\')
        if($target -ieq $other -or ($target+'\').StartsWith($other+'\',[StringComparison]::OrdinalIgnoreCase) -or
            ($other+'\').StartsWith($target+'\',[StringComparison]::OrdinalIgnoreCase)) { throw '监测根不能与受信源或暂存路径重合或互为祖先。' }
    }
    $existing=Assert-EamOrdinaryPath -Path $target -AllowMissingTail
    if($null -ne $existing) { Assert-EamAdministrativeDirectoryAcl -Path $existing.FullName }
    foreach($name in @('host-status','nas-status','task-config','host-monitor-preparation.json')) {
        if($null -ne (Assert-EamOrdinaryPath -Path (Join-Path $target $name) -AllowMissingTail)) { throw '监测状态、配置或准备记录已存在，拒绝覆盖或重新授信。' }
    }
    return [pscustomobject]@{Path=$target;Exists=($null -ne $existing)}
}
function Set-EamNewDeploymentAdministrativeAcl {
    param([Parameter(Mandatory=$true)][string]$Path,[Parameter(Mandatory=$true)][bool]$Directory)
    $item=Assert-EamOrdinaryPath -Path $Path
    if($item.PSIsContainer -ne $Directory) { throw '新监测准备对象类型变化。' }
    $acl=if($Directory){New-Object Security.AccessControl.DirectorySecurity}else{New-Object Security.AccessControl.FileSecurity}
    $acl.SetAccessRuleProtection($true,$false)
    $acl.SetOwner((New-Object Security.Principal.SecurityIdentifier('S-1-5-32-544')))
    foreach($sid in @('S-1-5-18','S-1-5-32-544')) {
        $principal=New-Object Security.Principal.SecurityIdentifier($sid)
        $rule=if($Directory){New-Object Security.AccessControl.FileSystemAccessRule($principal,[Security.AccessControl.FileSystemRights]::FullControl,([Security.AccessControl.InheritanceFlags]::ContainerInherit -bor [Security.AccessControl.InheritanceFlags]::ObjectInherit),[Security.AccessControl.PropagationFlags]::None,[Security.AccessControl.AccessControlType]::Allow)}else{New-Object Security.AccessControl.FileSystemAccessRule($principal,[Security.AccessControl.FileSystemRights]::FullControl,[Security.AccessControl.AccessControlType]::Allow)}
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $item.FullName -AclObject $acl -ErrorAction Stop
}
try {
    if($env:OS -cne 'Windows_NT' -or $PSVersionTable.PSVersion.Major -ne 5 -or $PSVersionTable.PSVersion.Minor -ne 1) { throw '监测准备仅支持Windows PowerShell 5.1。' }
    $operatorIdentity=[Security.Principal.WindowsIdentity]::GetCurrent()
    try {
        $principal=New-Object Security.Principal.WindowsPrincipal($operatorIdentity)
        if(-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw '监测准备需要已提升的本机管理员令牌。' }
    } finally { $operatorIdentity.Dispose() }
    $os=CimCmdlets\Get-CimInstance -ClassName Win32_OperatingSystem -ErrorAction Stop
    Assert-EamSupportedHost -ProductType ([int]$os.ProductType) -BuildNumber ([int]$os.BuildNumber)
    $excluded=@($PSScriptRoot,$StagingDirectory,$PackagePath)
    $initial=Assert-EamHostPreparationTarget -Path $InstallRoot -ExcludedPaths $excluded
    $package=Expand-EamVerifiedReleasePackage -PackagePath $PackagePath -ExpectedSha256 $ExpectedSha256 -StagingDirectory $StagingDirectory
    $null=Get-EamVerifiedReleaseManifest -ReleaseRoot $package.RootPath
    $snapshot=Get-EamDeploymentCodeSnapshot -Files $package.Files
    foreach($required in @('prepare-host-monitor.ps1','register-tasks.ps1','task-configuration.psm1','task-runner.ps1','host-monitor.psm1','nas-monitor.psm1','time-monitor.psm1','disk-monitor.psm1','health-reminder.psm1','health-status-acl.psm1','database-backup.psm1')) {
        if(-not $snapshot.ContainsKey($required)) { throw '受信发布包缺少完整独立主机监测源码。' }
    }
    $sourceHashes=Assert-EamDeploymentCodeDirectory -Path $PSScriptRoot -Snapshot $snapshot
    $excluded+=@($package.StagingPath,$package.RootPath)
    $initial=Assert-EamHostPreparationTarget -Path $initial.Path -ExcludedPaths $excluded
    $scriptPath=Join-Path $initial.Path 'scripts'
    $scripts=Assert-EamOrdinaryPath -Path $scriptPath -AllowMissingTail
    if($null -ne $scripts) {
        $null=Assert-EamDeploymentCodeDirectory -Path $scriptPath -Snapshot $snapshot
        Assert-EamDeploymentCodeReadAcl -Path $scriptPath
    }
    $hadScripts=$null -ne $scripts
    if(-not $PSCmdlet.ShouldProcess($initial.Path,'准备受信监测脚本及空保护目录，不注册任务或安装应用')) { return }
    # 授权确认后核对同一当前源码和既有根，不把预检对象当持续有效的事实。
    $sourceHashes=Assert-EamDeploymentCodeDirectory -Path $PSScriptRoot -Snapshot $snapshot
    $current=Assert-EamHostPreparationTarget -Path $initial.Path -ExcludedPaths $excluded
    if($current.Exists -ne $initial.Exists) { throw '确认期间监测根存在性变化。' }
    $scripts=Assert-EamOrdinaryPath -Path $scriptPath -AllowMissingTail
    if(($null -ne $scripts) -ne $hadScripts) { throw '确认期间脚本目录存在性变化。' }
    if($hadScripts) {
        $null=Assert-EamDeploymentCodeDirectory -Path $scriptPath -Snapshot $snapshot
        Assert-EamDeploymentCodeReadAcl -Path $scriptPath
    }
    if(-not $current.Exists) { $null=New-EamExclusiveDirectory -Path $current.Path -ProtectedForAdministrators }
    Assert-EamAdministrativeDirectoryAcl -Path $current.Path
    if(-not $hadScripts) {
        $null=New-EamExclusiveDirectory -Path $scriptPath -ProtectedForAdministrators
        $budget=@{MemberCount=0;TotalBytes=[long]0}
        foreach($name in $snapshot.Keys) {
            $null=Copy-EamOrdinaryPath -SourcePath (Join-Path $PSScriptRoot $name) -DestinationPath (Join-Path $scriptPath $name) -Budget $budget -ExpectedHashes $sourceHashes
        }
        $null=Assert-EamDeploymentCodeDirectory -Path $scriptPath -Snapshot $snapshot
        # 只保护本次排他复制且完整摘要一致的新代码；旧目录绝不走此写权限路径。
        foreach($item in @(Get-EamOrdinaryTree -Path $scriptPath)) { Set-EamNewDeploymentAdministrativeAcl -Path $item.FullName -Directory ([bool]$item.PSIsContainer) }
    }
    $null=Assert-EamDeploymentCodeDirectory -Path $scriptPath -Snapshot $snapshot
    Assert-EamDeploymentCodeReadAcl -Path $scriptPath
    foreach($name in @('host-status','nas-status','task-config')) { $null=New-EamExclusiveDirectory -Path (Join-Path $current.Path $name) -ProtectedForAdministrators }
    $record=[ordered]@{schemaVersion=1;observedAt=[DateTimeOffset]::UtcNow.ToString('o');status='HOST_MONITOR_PREPARED_NOT_REGISTERED';releasePackageSha256=$package.Sha256;scriptCount=$snapshot.Count}
    $bytes=[Text.Encoding]::UTF8.GetBytes((ConvertTo-Json $record -Compress))
    if($bytes.Length -gt 4096) { throw '监测准备记录超过技术预算。' }
    $recordPath=Join-Path $current.Path 'host-monitor-preparation.json'
    $stream=New-Object IO.FileStream($recordPath,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
    try { $stream.Write($bytes,0,$bytes.Length); $stream.Flush($true) } finally { $stream.Dispose() }
    Set-EamNewDeploymentAdministrativeAcl -Path $recordPath -Directory $false
    $null=Assert-EamDeploymentCodeDirectory -Path $scriptPath -Snapshot $snapshot
    Assert-EamDeploymentCodeReadAcl -Path $scriptPath
    foreach($name in @('host-status','nas-status','task-config')) {
        $path=Join-Path $current.Path $name
        Assert-EamAdministrativeDirectoryAcl -Path $path
        if(@(Get-ChildItem -LiteralPath $path -Force | Select-Object -First 1).Count -ne 0) { throw '准备完成前空目录状态变化。' }
    }
    Assert-EamAdministrativeDirectoryAcl -Path $current.Path
    $recordFile=Assert-EamOrdinaryPath -Path $recordPath
    if($recordFile.PSIsContainer -or $recordFile.Length -le 0 -or $recordFile.Length -gt 4096) { throw '准备记录类型或字节预算无效。' }
    $recordSnapshot=Read-EamOrdinaryMetadataSnapshot -Path $recordPath -MaximumBytes 4096
    $sha=[Security.Cryptography.SHA256]::Create()
    try { $expectedRecordSha=([BitConverter]::ToString($sha.ComputeHash($bytes))).Replace('-','').ToLowerInvariant() } finally { $sha.Dispose() }
    if($recordSnapshot.Sha256 -cne $expectedRecordSha) { throw '准备记录与本次原始字节不一致。' }
    # 固定记录位于受保护根，核对其两主体ACL；不以准备记录代替任务验收。
    $acl=Get-Acl -LiteralPath $recordPath -ErrorAction Stop
    $rules=@($acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]))
    if(-not $acl.AreAccessRulesProtected -or $acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -cne 'S-1-5-32-544' -or $rules.Count -ne 2) { throw '准备记录ACL无效。' }
    $seen=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
    foreach($rule in $rules) {
        if($rule.IsInherited -or $rule.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow -or
            $rule.IdentityReference.Value -notin @('S-1-5-18','S-1-5-32-544') -or -not $seen.Add($rule.IdentityReference.Value) -or
            $rule.FileSystemRights -ne [Security.AccessControl.FileSystemRights]::FullControl -or
            $rule.InheritanceFlags -ne [Security.AccessControl.InheritanceFlags]::None -or $rule.PropagationFlags -ne [Security.AccessControl.PropagationFlags]::None) { throw '准备记录保护主体无效。' }
    }
    Write-Output 'HOST_MONITOR_PREPARED_NOT_REGISTERED：监测脚本与空保护目录已准备，任务尚未注册或启用。'
    exit 2
} catch { [Console]::Error.WriteLine('独立主机监测准备未完成；保留现场，不覆盖代码或旧状态，不自动注册任务。'); exit 1 }