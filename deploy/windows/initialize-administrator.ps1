[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'High')]
param([Parameter(Mandatory = $true)][string]$InstallRoot,
      [Parameter(Mandatory = $true)][string]$JavaPath,
      [Parameter(Mandatory = $true)][string]$ReleasePackagePath,
      [Parameter(Mandatory = $true)][string]$ExpectedReleaseSha256,
      [Parameter(Mandatory = $true)][string]$StagingDirectory)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
if ($WhatIfPreference) {
    $null=$PSCmdlet.ShouldProcess($InstallRoot,'仅预览首次管理员初始化参数，未验证身份或材料')
    return
}
Import-Module (Join-Path $PSScriptRoot 'native-tool-version.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'upgrade-package.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'service-acl.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force

function Assert-EamBootstrapSecretAcl {
    param([string]$Path, [string]$ServiceSid, [bool]$IncludeSystem)
    $file = Assert-EamReleaseOrdinaryPath -Path $Path
    if ($file.PSIsContainer) { throw '初始化材料必须是普通文件。' }
    $acl = Get-Acl -LiteralPath $file.FullName
    if (-not $acl.AreAccessRulesProtected -or $acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -cne 'S-1-5-32-544') { throw '初始化材料 ACL 必须保护且由管理员拥有。' }
    $expected = @('S-1-5-32-544', $ServiceSid)
    if ($IncludeSystem) { $expected += 'S-1-5-18' }
    $rules = @($acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]))
    if ($rules.Count -ne $expected.Count) { throw '初始化材料包含额外权限主体。' }
    $seen = @{}
    foreach ($rule in $rules) {
        $sid = $rule.IdentityReference.Value
        $allowed = if ($sid -eq $ServiceSid) { [Security.AccessControl.FileSystemRights]::Read } else { [Security.AccessControl.FileSystemRights]::FullControl }
        $extra = [int]$rule.FileSystemRights -band (-bnot ([int]$allowed -bor [int][Security.AccessControl.FileSystemRights]::Synchronize))
        if ($expected -notcontains $sid -or $seen.ContainsKey($sid) -or $rule.IsInherited -or
            $rule.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow -or $extra -ne 0 -or
            ([int]$rule.FileSystemRights -band [int]$allowed) -ne [int]$allowed) { throw '初始化材料权限不符合最小权限要求。' }
        $seen[$sid] = $true
    }
}

function Get-EamBootstrapServiceSnapshot {
    param([Parameter(Mandatory=$true)][string]$RootPath)
    $sids=@{}
    foreach ($name in @('EAM-Server','Caddy')) {
        $services=@(Get-CimInstance Win32_Service -Filter ("Name='"+$name+"'") -ErrorAction Stop)
        if ($services.Count -ne 1) { throw '初始化实际服务缺失或不唯一。' }
        $actual=$services[0]
        $relative=if ($name -ceq 'EAM-Server') {'app\eam-service.exe'} else {'caddy\caddy-service.exe'}
        $wrapper=Assert-EamReleaseOrdinaryPath -Path (Join-Path $RootPath $relative)
        if ($wrapper.PSIsContainer -or $actual.Name -cne $name -or $actual.PathName -isnot [string] -or
            ($actual.PathName -ine $wrapper.FullName -and $actual.PathName -ine ('"'+$wrapper.FullName+'"')) -or
            $actual.State -ne 'Stopped' -or $actual.StartMode -ne 'Manual' -or
            [string]::IsNullOrWhiteSpace($actual.StartName)) { throw '初始化要求本安装根固定服务手动停止。' }
        $sid=(New-Object Security.Principal.NTAccount($actual.StartName)).Translate([Security.Principal.SecurityIdentifier]).Value
        if ($sid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$') { throw '初始化服务身份必须为实际预建账号。' }
        $sids[$name]=$sid
    }
    if ($sids['EAM-Server'] -ceq $sids['Caddy']) { throw '初始化要求两服务身份独立。' }
    return [pscustomobject]@{ EamSid=$sids['EAM-Server']; CaddySid=$sids['Caddy'] }
}
function Assert-EamBootstrapServiceUnchanged {
    param([string]$RootPath,$Snapshot)
    $current=Get-EamBootstrapServiceSnapshot -RootPath $RootPath
    if ($current.EamSid -cne $Snapshot.EamSid -or $current.CaddySid -cne $Snapshot.CaddySid) {
        throw '初始化服务身份在交互期间变化。'
    }
    Assert-EamBootstrapSecretAcl -Path (Join-Path $RootPath 'config\application-prod.yml') -ServiceSid $current.EamSid -IncludeSystem $true
    Assert-EamBootstrapSecretAcl -Path (Join-Path $RootPath 'config\master.key') -ServiceSid $current.EamSid -IncludeSystem $false
}
$credential = $null
$payload = $null
try {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    try {
        $principal = New-Object Security.Principal.WindowsPrincipal($identity)
        if ($identity.IsSystem -or -not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator) -or
            $identity.User.Value -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$') { throw '初始化必须由真实本机管理员交互执行。' }
    } finally { $identity.Dispose() }
    foreach ($name in @('JAVA_TOOL_OPTIONS','_JAVA_OPTIONS','JDK_JAVA_OPTIONS','CLASSPATH')) {
        if (-not [string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($name,'Process'))) { throw '初始化进程含额外 Java 注入选项，拒绝执行。' }
    }
    $root = Assert-EamReleaseOrdinaryPath -Path $InstallRoot
    $java = Assert-EamReleaseOrdinaryPath -Path $JavaPath
    $jar = Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'app\eam.jar')
    $configuration = Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'config\application-prod.yml')
    foreach ($path in @($java.FullName,$jar.FullName,$configuration.FullName)) {
        if ($path -match '[\r\n\x22]') { throw '初始化路径无效。' }
    }
    $version = Invoke-EamNativeToolVersion -Path $java.FullName -Mode JAVA
    if ($version -notmatch '(?:openjdk|java) 25\.') { throw '初始化要求锁定 JDK 25。' }
    $serviceSnapshot=Get-EamBootstrapServiceSnapshot -RootPath $root.FullName
    $serviceSid=$serviceSnapshot.EamSid
    Assert-EamServiceDirectoryAcl -Path (Join-Path $root.FullName 'app') -IdentitySid $serviceSid -Rights ReadAndExecute -IncludeChildren $false
    Assert-EamBootstrapSecretAcl -Path $configuration.FullName -ServiceSid $serviceSid -IncludeSystem $true
    Assert-EamBootstrapSecretAcl -Path (Join-Path $root.FullName 'config\master.key') -ServiceSid $serviceSid -IncludeSystem $false
    $package = Expand-EamVerifiedReleasePackage -PackagePath $ReleasePackagePath -ExpectedSha256 $ExpectedReleaseSha256 -StagingDirectory $StagingDirectory
    $release = Get-EamVerifiedReleaseManifest -ReleaseRoot $package.RootPath
    if ((Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash.ToLowerInvariant() -cne $release.jarSha256) {
        throw '首次初始化 JAR 与受信发布包不匹配。'
    }
    if (-not $PSCmdlet.ShouldProcess($root.FullName,'离线迁移全新专用数据库并一次性建立 SYSTEM 初始管理员')) { return }
    Assert-EamBootstrapServiceUnchanged -RootPath $root.FullName -Snapshot $serviceSnapshot
    Initialize-EamDeploymentJsonReader
    $credential = Get-Credential -Message '输入首个 SYSTEM 管理员账号与新口令；口令不保存，首次 Web 登录必须改密。'
    if ($null -eq $credential) { throw '管理员取消首次初始化。' }
    $payload = (New-Object Text.UTF8Encoding($false,$true)).GetBytes((ConvertTo-Json -Compress @{username=$credential.UserName; password=$credential.GetNetworkCredential().Password}))
    $start = New-Object Diagnostics.ProcessStartInfo
    $start.FileName = $java.FullName
    $start.Arguments = '-Dloader.main=com.plant.eam.InitialAdministratorCli -cp "' + $jar.FullName + '" org.springframework.boot.loader.launch.PropertiesLauncher "' + $configuration.FullName + '"'
    $start.WorkingDirectory = $root.FullName
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    # 子进程不继承 Java/Spring 注入环境或外部代理；仅固定 Windows 运行时环境。
    $start.EnvironmentVariables.Clear()
    $start.EnvironmentVariables['SystemRoot'] = 'C:\Windows'
    $start.EnvironmentVariables['WINDIR'] = 'C:\Windows'
    $start.EnvironmentVariables['PATH'] = 'C:\Windows\System32'
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    Assert-EamBootstrapServiceUnchanged -RootPath $root.FullName -Snapshot $serviceSnapshot
    [Eam.Deployment.PgBackupManifestReader]::RunInitialAdministratorTool($start,$payload)
    [Array]::Clear($payload,0,$payload.Length)
    $credential = $null
    Write-Output '首个管理员已建立并封存初始化入口；服务仍停止，尚未执行强制改密、受认证安装验收或启用任务。'
} catch { [Console]::Error.WriteLine('首次管理员初始化未完成；保留现场，不打印凭据、身份或底层输出。'); exit 1 }
finally {
    if ($null -ne $payload) { [Array]::Clear($payload,0,$payload.Length) }
    $credential = $null

}
