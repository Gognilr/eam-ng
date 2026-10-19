[CmdletBinding(SupportsShouldProcess=$true,ConfirmImpact='High')]
param([Parameter(Mandatory=$true)][string]$InstallRoot,
      [Parameter(Mandatory=$true)][string]$PackagePath,
      [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ExpectedSha256,
      [Parameter(Mandatory=$true)][string]$StagingDirectory,
      [Parameter(Mandatory=$true)][string]$TaskConfigurationPath,
      [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$TaskConfigurationSha256,
      [Parameter(Mandatory=$true)][string]$CaddyPath,
      [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$CaddySha256,
      [Parameter(Mandatory=$true)][string]$WinSwPath,
      [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$WinSwSha256,
      [Parameter(Mandatory=$true)][string]$ServiceAccount,
      [Parameter(Mandatory=$true)][string]$ListenAddress,
      [Parameter(Mandatory=$true)][ValidateRange(1,65535)][int]$ListenPort,
      [Parameter(Mandatory=$true)][string]$ServerCertificatePath,
      [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ServerCertificateFileSha256,
      [Parameter(Mandatory=$true)][string]$ServerPrivateKeyPath,
      [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ServerPrivateKeyFileSha256,
      [Parameter(Mandatory=$true)][string]$ClientCaCertificatePath,
      [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ClientCaFileSha256,
      [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ServerLeafSha256,
      [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$AllowedClientCertificateSha256)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
if($WhatIfPreference) {
    $null=$PSCmdlet.ShouldProcess($InstallRoot,'仅预览主机监测服务安装参数，未读取材料或验证身份')
    return
}
foreach($name in @('common','ordinary-path','ordinary-copy','upgrade-package','release-manifest','deployment-code',
    'native-tool-version','service-registration','service-acl','task-configuration','health-status-acl',
    'host-monitor-service','host-monitor-materials')) { Import-Module (Join-Path $PSScriptRoot ($name+'.psm1')) -Force }

function Get-EamHostServiceBinaryHash {
    param([Parameter(Mandatory=$true)][string]$Path)
    $file=Assert-EamOrdinaryPath -Path $Path
    if($Path -cnotmatch '^[A-Za-z]:\\' -or $file.PSIsContainer -or
        (New-Object IO.DriveInfo([IO.Path]::GetPathRoot($file.FullName))).DriveType -ne [IO.DriveType]::Fixed) { throw '主机服务程序须为本机普通文件。' }
    $stream=$null; $sha=$null; $buffer=$null; $digest=$null
    try {
        $stream=New-Object IO.FileStream($file.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
        $length=$stream.Length
        if($length -le 0 -or $length -gt 1073741824) { throw '主机服务程序超过发布预算。' }
        $sha=[Security.Cryptography.SHA256]::Create(); $buffer=New-Object byte[] 65536; $count=[long]0
        while(($read=$stream.Read($buffer,0,$buffer.Length)) -ne 0) {
            $count+=$read
            if($count -gt $length -or $count -gt 1073741824) { throw '主机程序读取期间超限。' }
            $null=$sha.TransformBlock($buffer,0,$read,$buffer,0)
        }
        if($count -ne $length -or $stream.Length -ne $length) { throw '主机程序读取期间长度变化。' }
        $null=$sha.TransformFinalBlock($buffer,0,0); $digest=$sha.Hash
        return ([BitConverter]::ToString($digest)).Replace('-','').ToLowerInvariant()
    } finally {
        try { if($null -ne $stream) { $stream.Dispose() } }
        finally {
            try { if($null -ne $sha) { $sha.Dispose() } }
            finally {
                if($null -ne $digest) { [Array]::Clear($digest,0,$digest.Length) }
                if($null -ne $buffer) { [Array]::Clear($buffer,0,$buffer.Length) }
            }
        }
    }
}
function Write-EamHostServiceMetadata {
    param([Parameter(Mandatory=$true)][string]$Path,[Parameter(Mandatory=$true)][string]$Text)
    $bytes=$null; $sha=$null; $digest=$null; $stream=$null
    try {
        if($Text.Length -eq 0 -or $Text.Length -gt 65536) { throw '主机服务配置超过预算。' }
        $bytes=(New-Object Text.UTF8Encoding($false,$true)).GetBytes($Text)
        if($bytes.Length -eq 0 -or $bytes.Length -gt 65536) { throw '主机服务配置字节超过预算。' }
        $sha=[Security.Cryptography.SHA256]::Create(); $digest=$sha.ComputeHash($bytes)
        $expected=([BitConverter]::ToString($digest)).Replace('-','').ToLowerInvariant()
        $null=Assert-EamOrdinaryPath -Path $Path -AllowMissingTail
        $stream=New-Object IO.FileStream($Path,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        $stream.Write($bytes,0,$bytes.Length); $stream.Flush($true); $stream.Dispose(); $stream=$null
        $actual=Read-EamOrdinaryMetadataSnapshot -Path $Path -MaximumBytes 65536
        if($actual.Length -ne $bytes.Length -or $actual.Sha256 -cne $expected) { throw '主机服务配置回读失败。' }
        return $actual
    } finally {
        try { if($null -ne $stream) { $stream.Dispose() } }
        finally {
            try { if($null -ne $sha) { $sha.Dispose() } }
            finally {
                if($null -ne $digest) { [Array]::Clear($digest,0,$digest.Length) }
                if($null -ne $bytes) { [Array]::Clear($bytes,0,$bytes.Length) }
            }
        }
    }
}
function Get-EamHostServiceCimField {
    param([Parameter(Mandatory=$true)]$Instance,[Parameter(Mandatory=$true)][string]$Name)
    if($Instance -isnot [Microsoft.Management.Infrastructure.CimInstance]) { throw '主机任务必须为实际原生CIM。' }
    $property=$Instance.CimInstanceProperties[$Name]
    if($null -eq $property) { throw '主机任务实际字段缺失。' }
    return $property.Value
}
function Assert-EamHostServiceTask {
    param([Parameter(Mandatory=$true)]$Configuration,[Parameter(Mandatory=$true)][string]$Root)
    $config=Read-EamTaskConfiguration -Path $Configuration.Path -ExpectedJob HOST_MONITOR -ExpectedSnapshotSha256 $TaskConfigurationSha256
    if([IO.Path]::GetFullPath($config.Parameters['InstallRoot']) -ine $Root -or
        $config.Parameters['HostRole'] -cnotin @('BACKUP','DMZ') -or
        $config.Parameters['ExpectedReaderIdentitySid'] -cne $identity.Sid -or
        $config.Configuration.expectedIdentitySid -ceq $identity.Sid) { throw '主机任务与服务读者或安装根不匹配。' }
    $tasks=@(ScheduledTasks\Get-ScheduledTask -TaskPath '\EAM\' -TaskName 'EAM-HostMonitor' -ErrorAction Stop)
    if($tasks.Count -ne 1) { throw '实际主机任务不唯一。' }
    $task=$tasks[0]
    if((Get-EamHostServiceCimField $task 'TaskPath') -cne '\EAM\' -or
        (Get-EamHostServiceCimField $task 'TaskName') -cne 'EAM-HostMonitor' -or
        (Get-EamHostServiceCimField $task 'State') -ne 1 -or
        (Get-EamHostServiceCimField $task.Settings 'Enabled') -isnot [bool] -or $task.Settings.Enabled -or
        (Get-EamHostServiceCimField $task.Principal 'LogonType') -ne 1 -or
        (Get-EamHostServiceCimField $task.Principal 'RunLevel') -ne 0 -or
        (Get-EamHostServiceCimField $task.Settings 'MultipleInstances') -ne 2 -or
        (Get-EamHostServiceCimField $task.Settings 'ExecutionTimeLimit') -cne 'PT2M') { throw '实际主机任务须为禁用的低权Password单实例任务。' }
    $user=[string](Get-EamHostServiceCimField $task.Principal 'UserId')
    $sid=if($user -match '^S-1-5-21-\d+-\d+-\d+-\d+$'){$user}else{(New-Object Security.Principal.NTAccount($user)).Translate([Security.Principal.SecurityIdentifier]).Value}
    if($sid -cne $config.Configuration.expectedIdentitySid) { throw '实际主机任务SID与受信配置不符。' }
    $actions=@($task.Actions); $triggers=@($task.Triggers)
    if($actions.Count -ne 1 -or $triggers.Count -ne 1 -or
        (Get-EamHostServiceCimField $triggers[0].Repetition 'Interval') -cne 'PT5M') { throw '实际主机任务动作或周期不匹配。' }
    $runner=Join-Path $Root 'scripts\task-runner.ps1'
    $arguments='-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "'+$runner+'" -ConfigurationPath "'+$config.Path+'"'
    if((Get-EamHostServiceCimField $actions[0] 'Execute') -ine (Join-Path $env:WINDIR 'System32\WindowsPowerShell\v1.0\powershell.exe') -or
        (Get-EamHostServiceCimField $actions[0] 'Arguments') -cne $arguments -or
        -not [string]::IsNullOrEmpty([string](Get-EamHostServiceCimField $actions[0] 'WorkingDirectory'))) { throw '实际主机任务未绑定固定受信入口。' }
    Assert-EamHealthStatusAcl -Path (Join-Path $Root 'host-status') -MonitorSid $sid -ReaderSid $identity.Sid
    return $config
}
function Set-EamHostServiceRootTraversal {
    param([string]$Root,[string]$MonitorSid,[string]$ReaderSid)
    Assert-EamAdministrativeDirectoryAcl -Path $Root
    $acl=New-Object Security.AccessControl.DirectorySecurity
    $acl.SetAccessRuleProtection($true,$false)
    $acl.SetOwner((New-Object Security.Principal.SecurityIdentifier('S-1-5-32-544')))
    foreach($sid in @('S-1-5-18','S-1-5-32-544',$MonitorSid,$ReaderSid)) {
        $admin=$sid -in @('S-1-5-18','S-1-5-32-544')
        $rights=if($admin){[Security.AccessControl.FileSystemRights]::FullControl}else{[Security.AccessControl.FileSystemRights]::ReadAndExecute}
        $flags=if($admin){[Security.AccessControl.InheritanceFlags]::ContainerInherit -bor [Security.AccessControl.InheritanceFlags]::ObjectInherit}else{[Security.AccessControl.InheritanceFlags]::None}
        $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule((New-Object Security.Principal.SecurityIdentifier($sid)),$rights,$flags,[Security.AccessControl.PropagationFlags]::None,[Security.AccessControl.AccessControlType]::Allow)))
    }
    $null=Assert-EamOrdinaryPath -Path $Root
    Set-Acl -LiteralPath $Root -AclObject $acl -ErrorAction Stop
    Assert-EamHostServiceRootTraversal -Root $Root -MonitorSid $MonitorSid -ReaderSid $ReaderSid
}
function Assert-EamHostServiceRootTraversal {
    param([string]$Root,[string]$MonitorSid,[string]$ReaderSid)
    $null=Assert-EamOrdinaryPath -Path $Root
    $acl=Get-Acl -LiteralPath $Root -ErrorAction Stop
    if(-not $acl.AreAccessRulesProtected -or $acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -cne 'S-1-5-32-544') { throw '主机根保护无效。' }
    $rules=@($acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]))
    $seen=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
    if($rules.Count -ne 4) { throw '主机根读取主体数量不符。' }
    foreach($rule in $rules) {
        $sid=$rule.IdentityReference.Value; $admin=$sid -in @('S-1-5-18','S-1-5-32-544')
        $rights=if($admin){[Security.AccessControl.FileSystemRights]::FullControl}else{[Security.AccessControl.FileSystemRights]::ReadAndExecute}
        $flags=if($admin){[Security.AccessControl.InheritanceFlags]::ContainerInherit -bor [Security.AccessControl.InheritanceFlags]::ObjectInherit}else{[Security.AccessControl.InheritanceFlags]::None}
        if(-not $seen.Add($sid) -or $sid -notin @('S-1-5-18','S-1-5-32-544',$MonitorSid,$ReaderSid) -or $rule.IsInherited -or
            $rule.AccessControlType -ne 'Allow' -or $rule.InheritanceFlags -ne $flags -or $rule.PropagationFlags -ne 'None' -or
            ($rule.FileSystemRights -band (-bnot [Security.AccessControl.FileSystemRights]::Synchronize)) -ne ($rights -band (-bnot [Security.AccessControl.FileSystemRights]::Synchronize))) { throw '主机根遍历ACL与受控主体不符。' }
    }
}
function Assert-EamHostServiceMaterialAcl {
    param([string]$Path,[string]$ReaderSid,[bool]$IncludeSystem)
    $item=Assert-EamOrdinaryPath -Path $Path
    if($item.PSIsContainer) { throw '主机材料不是普通文件。' }
    $acl=Get-Acl -LiteralPath $item.FullName -ErrorAction Stop
    if(-not $acl.AreAccessRulesProtected -or $acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -cne 'S-1-5-32-544') { throw '主机材料管理保护无效。' }
    $expected=@('S-1-5-32-544',$ReaderSid)
    if($IncludeSystem) { $expected+= 'S-1-5-18' }
    $rules=@($acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]))
    $seen=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
    if($rules.Count -ne $expected.Count) { throw '主机材料保护主体数量不符。' }
    foreach($rule in $rules) {
        $sid=$rule.IdentityReference.Value
        $rights=if($sid -ceq $ReaderSid){[Security.AccessControl.FileSystemRights]::Read}else{[Security.AccessControl.FileSystemRights]::FullControl}
        if(-not $seen.Add($sid) -or $sid -notin $expected -or $rule.IsInherited -or $rule.AccessControlType -ne 'Allow' -or
            $rule.InheritanceFlags -ne 'None' -or $rule.PropagationFlags -ne 'None' -or
            ($rule.FileSystemRights -band (-bnot [Security.AccessControl.FileSystemRights]::Synchronize)) -ne ($rights -band (-bnot [Security.AccessControl.FileSystemRights]::Synchronize))) { throw '主机材料保护权限不符。' }
    }
}
$identity=$null
try {
    $operator=[Security.Principal.WindowsIdentity]::GetCurrent()
    try { if(-not (New-Object Security.Principal.WindowsPrincipal($operator)).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw '主机服务安装需要提升的管理员令牌。' } }
    finally { $operator.Dispose() }
    $os=CimCmdlets\Get-CimInstance Win32_OperatingSystem -ErrorAction Stop
    Assert-EamSupportedHost -ProductType ([int]$os.ProductType) -BuildNumber ([int]$os.BuildNumber)
    $root=Assert-EamOrdinaryPath -Path $InstallRoot
    if($InstallRoot -cnotmatch '^[A-Za-z]:\\' -or -not $root.PSIsContainer -or
        (New-Object IO.DriveInfo([IO.Path]::GetPathRoot($root.FullName))).DriveType -ne [IO.DriveType]::Fixed) { throw '主机安装根须为已准备的普通固定盘根。' }
    $staging=[IO.Path]::GetFullPath($StagingDirectory).TrimEnd('\')
    if($StagingDirectory -cnotmatch '^[A-Za-z]:\\' -or $staging -ieq $root.FullName -or
        ($staging+'\').StartsWith($root.FullName+'\',[StringComparison]::OrdinalIgnoreCase) -or
        ($root.FullName+'\').StartsWith($staging+'\',[StringComparison]::OrdinalIgnoreCase)) { throw '主机安装暂存与安装根必须分离。' }
    Assert-EamAdministrativeDirectoryAcl -Path $root.FullName
    if(Get-Service -Name EAM-HostMonitor -ErrorAction SilentlyContinue) { throw '主机服务已存在，拒绝覆盖。' }
    $target=Join-Path $root.FullName 'host-monitor-service'
    if(Test-Path -LiteralPath $target) { throw '主机服务目录已存在，拒绝接管。' }
    $package=Expand-EamVerifiedReleasePackage -PackagePath $PackagePath -ExpectedSha256 $ExpectedSha256 -StagingDirectory $StagingDirectory
    $null=Get-EamVerifiedReleaseManifest -ReleaseRoot $package.RootPath
    $code=Get-EamDeploymentCodeSnapshot -Files $package.Files
    $null=Assert-EamDeploymentCodeDirectory -Path $PSScriptRoot -Snapshot $code
    $null=Assert-EamDeploymentCodeDirectory -Path (Join-Path $root.FullName 'scripts') -Snapshot $code
    Assert-EamDeploymentCodeReadAcl -Path (Join-Path $root.FullName 'scripts')
    $templates=@($package.Files | Where-Object {$_.Path -ceq 'deploy/windows/caddy/host-monitor.Caddyfile'})
    if($templates.Count -ne 1) { throw '受信完整包缺少唯一主机服务模板。' }
    $template=Join-Path $package.RootPath 'deploy\windows\caddy\host-monitor.Caddyfile'
    $binaryHashes=@{}
    foreach($binary in @(@{Path=$CaddyPath;Hash=$CaddySha256},@{Path=$WinSwPath;Hash=$WinSwSha256})) {
        $file=Assert-EamOrdinaryPath -Path $binary.Path
        if((Get-EamHostServiceBinaryHash -Path $file.FullName) -ine $binary.Hash -or $binaryHashes.ContainsKey($file.FullName)) { throw '主机服务前置程序摘要或路径无效。' }
        $binaryHashes[$file.FullName]=$binary.Hash
    }
    if((Invoke-EamNativeToolVersion -Path $CaddyPath -Mode CADDY) -notmatch '^v2\.11\.6(?:\s|$)' -or
        [Diagnostics.FileVersionInfo]::GetVersionInfo($WinSwPath).ProductVersion -notmatch '^2\.12\.0(?:\D|$)') { throw '主机服务程序与锁定版本不符。' }
    $identity=Get-EamVerifiedServiceCredential -Account $ServiceAccount
    $configuration=Read-EamTaskConfiguration -Path $TaskConfigurationPath -ExpectedJob HOST_MONITOR -ExpectedSnapshotSha256 $TaskConfigurationSha256
    $configuration=Assert-EamHostServiceTask -Configuration $configuration -Root $root.FullName
    $materialArguments=@{ServerCertificatePath=$ServerCertificatePath;ServerCertificateFileSha256=$ServerCertificateFileSha256;
        ServerPrivateKeyPath=$ServerPrivateKeyPath;ServerPrivateKeyFileSha256=$ServerPrivateKeyFileSha256;
        ClientCaCertificatePath=$ClientCaCertificatePath;ClientCaFileSha256=$ClientCaFileSha256;ServerLeafSha256=$ServerLeafSha256;ListenAddress=$ListenAddress}
    Assert-EamHostMonitorMaterials @materialArguments
    $generated=New-EamHostMonitorServiceConfiguration -TemplatePath $template -ExpectedTemplateSha256 $templates[0].Sha256 -InstallRoot $root.FullName `
        -HostRole $configuration.Parameters['HostRole'] -ListenAddress $ListenAddress -ListenPort $ListenPort -ServerCertificatePath $ServerCertificatePath `
        -ServerPrivateKeyPath $ServerPrivateKeyPath -ClientCaCertificatePath $ClientCaCertificatePath -AllowedClientCertificateSha256 $AllowedClientCertificateSha256 -ReaderSid $identity.Sid
    if(-not $PSCmdlet.ShouldProcess($root.FullName,'安装独立低权主机监测读取服务并授予明确遍历/材料权限；服务保持手动停止，不启用任务')) { return }
    Assert-EamAdministrativeDirectoryAcl -Path $root.FullName
    if(Test-Path -LiteralPath $target) { throw '确认期间主机服务目标出现。' }
    if(Get-Service -Name EAM-HostMonitor -ErrorAction SilentlyContinue) { throw '确认期间主机服务出现。' }
    $configuration=Assert-EamHostServiceTask -Configuration $configuration -Root $root.FullName
    Assert-EamHostMonitorMaterials @materialArguments
    $null=Assert-EamDeploymentCodeDirectory -Path $PSScriptRoot -Snapshot $code
    $null=Assert-EamDeploymentCodeDirectory -Path (Join-Path $root.FullName 'scripts') -Snapshot $code
    $null=New-EamExclusiveDirectory -Path $target -ProtectedForAdministrators
    $runtime=Join-Path $target 'runtime'; $logs=Join-Path $target 'logs'
    foreach($path in @($runtime,$logs)) { $null=New-EamExclusiveDirectory -Path $path -ProtectedForAdministrators }
    $budget=@{MemberCount=0;TotalBytes=[long]0}
    $caddy=Join-Path $target 'caddy.exe'; $wrapper=Join-Path $target 'host-monitor-service.exe'
    $null=Copy-EamOrdinaryPath -SourcePath $CaddyPath -DestinationPath $caddy -Budget $budget -ExpectedHashes $binaryHashes
    $null=Copy-EamOrdinaryPath -SourcePath $WinSwPath -DestinationPath $wrapper -Budget $budget -ExpectedHashes $binaryHashes
    $caddyConfig=Join-Path $target 'host-monitor.Caddyfile'; $xml=Join-Path $target 'host-monitor-service.xml'
    $configSnapshot=Write-EamHostServiceMetadata -Path $caddyConfig -Text $generated.CaddyConfiguration
    $xmlSnapshot=Write-EamHostServiceMetadata -Path $xml -Text $generated.ServiceConfiguration
    Set-EamServiceDirectoryAcl -Path $target -IdentitySid $identity.Sid -Rights ReadAndExecute
    foreach($path in @($runtime,$logs)) { Set-EamServiceDirectoryAcl -Path $path -IdentitySid $identity.Sid -Rights Modify }
    Set-EamServiceFileAcl -Path $ServerPrivateKeyPath -IdentitySid $identity.Sid -Rights Read -IncludeSystem $false
    foreach($path in @($ServerCertificatePath,$ClientCaCertificatePath)) { Set-EamServiceFileAcl -Path $path -IdentitySid $identity.Sid -Rights Read }
    Set-EamHostServiceRootTraversal -Root $root.FullName -MonitorSid $configuration.Configuration.expectedIdentitySid -ReaderSid $identity.Sid
    $readPaths=[string[]]@($caddy,$wrapper,$caddyConfig,$xml,$ServerCertificatePath,$ServerPrivateKeyPath,$ClientCaCertificatePath)
    [Eam.Deployment.ServiceIdentity]::AssertReadable($identity.Account,$identity.Credential.Password,$identity.Sid,$readPaths)
    if((Get-EamHostServiceBinaryHash -Path $caddy) -ine $CaddySha256 -or (Get-EamHostServiceBinaryHash -Path $wrapper) -ine $WinSwSha256) { throw '复制后程序与批准摘要不符。' }
    Assert-EamHostServiceMaterialAcl -Path $ServerPrivateKeyPath -ReaderSid $identity.Sid -IncludeSystem $false
    foreach($path in @($ServerCertificatePath,$ClientCaCertificatePath)) { Assert-EamHostServiceMaterialAcl -Path $path -ReaderSid $identity.Sid -IncludeSystem $true }
    $validate=[Eam.Deployment.PgBackupManifestReader]::RunHostMonitorCaddyValidate($caddy,$caddyConfig,$runtime)
    if($validate -isnot [int] -or $validate -ne 0) { throw '主机服务配置及证书私钥配对检查未通过。' }
    foreach($path in @($runtime,$logs)) {
        Set-EamServiceDirectoryAcl -Path $path -IdentitySid $identity.Sid -Rights Modify
        Assert-EamServiceDirectoryAcl -Path $path -IdentitySid $identity.Sid -Rights Modify
    }
    Assert-EamServiceDirectoryAcl -Path $target -IdentitySid $identity.Sid -Rights ReadAndExecute -IncludeChildren $false
    foreach($path in @($caddy,$wrapper,$caddyConfig,$xml)) { Assert-EamServiceDirectoryAcl -Path $path -IdentitySid $identity.Sid -Rights ReadAndExecute }
    foreach($pair in @(@{Path=$caddyConfig;Snapshot=$configSnapshot},@{Path=$xml;Snapshot=$xmlSnapshot})) {
        $actual=Read-EamOrdinaryMetadataSnapshot -Path $pair.Path -MaximumBytes 65536
        if($actual.Length -ne $pair.Snapshot.Length -or $actual.Sha256 -cne $pair.Snapshot.Sha256) { throw '配置检查后生成文件改变。' }
    }
    Assert-EamHostMonitorMaterials @materialArguments
    $configuration=Assert-EamHostServiceTask -Configuration $configuration -Root $root.FullName
    Assert-EamHostServiceRootTraversal -Root $root.FullName -MonitorSid $configuration.Configuration.expectedIdentitySid -ReaderSid $identity.Sid
    $null=Assert-EamDeploymentCodeDirectory -Path $PSScriptRoot -Snapshot $code
    $null=Assert-EamDeploymentCodeDirectory -Path (Join-Path $root.FullName 'scripts') -Snapshot $code
    Assert-EamDeploymentCodeReadAcl -Path (Join-Path $root.FullName 'scripts')
    [Eam.Deployment.ServiceIdentity]::AssertReadable($identity.Account,$identity.Credential.Password,$identity.Sid,$readPaths)
    Assert-EamHostServiceMaterialAcl -Path $ServerPrivateKeyPath -ReaderSid $identity.Sid -IncludeSystem $false
    foreach($path in @($ServerCertificatePath,$ClientCaCertificatePath)) { Assert-EamHostServiceMaterialAcl -Path $path -ReaderSid $identity.Sid -IncludeSystem $true }
    foreach($path in @($caddy,$wrapper,$caddyConfig,$xml)) {
        $acl=Get-Acl -LiteralPath (Assert-EamOrdinaryPath -Path $path).FullName -ErrorAction Stop
        if($acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -cne 'S-1-5-32-544') { throw '主机服务固定文件owner改变。' }
    }
    if((Get-EamHostServiceBinaryHash -Path $caddy) -ine $CaddySha256 -or (Get-EamHostServiceBinaryHash -Path $wrapper) -ine $WinSwSha256) { throw '注册前程序与批准摘要不符。' }
    Register-EamWinSwService -ServiceName EAM-HostMonitor -WrapperPath $wrapper -VerifiedIdentity $identity
    Write-Output 'HOST_MONITOR_SERVICE_INSTALLED_STOPPED_NOT_ACCEPTED：服务已注册为手动停止；任务未启用，真实低权mTLS与三机验收尚未完成。'
    exit 2
} catch { [Console]::Error.WriteLine('主机监测服务安装未完成；保留全部文件、权限和可能注册的服务，不自动启动或重试。'); exit 1 }
finally {
    if($null -ne $identity -and $null -ne $identity.Credential) { $identity.Credential.Password.Dispose(); $identity.Credential=$null }
}
