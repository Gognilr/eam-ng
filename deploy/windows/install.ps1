[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'High')]
param(
    [Parameter(Mandatory = $true)][string]$InstallRoot,
    [Parameter(Mandatory = $true)][string]$FileRoot,
    [Parameter(Mandatory = $true)][string]$PackagePath,
    [Parameter(Mandatory = $true)][string]$ExpectedSha256,
    [Parameter(Mandatory = $true)][string]$StagingDirectory,
    [Parameter(Mandatory = $true)][string]$JavaPath,
    [Parameter(Mandatory = $true)][string]$WinSwPath,
    [Parameter(Mandatory = $true)][string]$WinSwSha256,
    [Parameter(Mandatory = $true)][string]$CaddyPath,
    [Parameter(Mandatory = $true)][string]$CaddySha256,
    [Parameter(Mandatory = $true)][string]$EamServiceAccount,
    [Parameter(Mandatory = $true)][string]$CaddyServiceAccount,
    [Parameter(Mandatory = $true)][string]$AppCertificatePath,
    [Parameter(Mandatory = $true)][string]$AppPrivateKeyPath,
    [Parameter(Mandatory = $true)][string]$CaddyCertificatePath,
    [Parameter(Mandatory = $true)][string]$CaddyPrivateKeyPath,
    [Parameter(Mandatory = $true)][string]$DeviceCaCertificatePath,
    [Parameter(Mandatory = $true)][Uri]$BaseUri,
    [Parameter(Mandatory = $true)][string[]]$TrustedProxyAddresses
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
if($WhatIfPreference) {
    $null=$PSCmdlet.ShouldProcess($InstallRoot,'仅预览安装参数；未校验制品、身份或实际环境，不计验收')
    return
}
Import-Module (Join-Path $PSScriptRoot 'common.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'native-tool-version.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'upgrade-package.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'service-registration.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'service-acl.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'initialize-config.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-copy.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'deployment-code.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'deployment-materials.psm1') -Force
function Write-EamInstallationMetadata {
    param([Parameter(Mandatory=$true)][string]$Path,
          [Parameter(Mandatory=$true)][string]$Text)
    # 规格：08 / Q-373；仅生成配置/准备报告，秘密材料走原专门入口。
    $bytes=$null
    $digest=$null
    $sha=$null
    $stream=$null
    try {
        if ($Text.Length -eq 0 -or $Text.Length -gt 1048576) { throw '安装元数据为空或超过上限。' }
        $bytes=(New-Object Text.UTF8Encoding($false,$true)).GetBytes($Text)
        if ($bytes.Length -eq 0 -or $bytes.Length -gt 1048576) { throw '安装元数据字节超过上限。' }
        $sha=[Security.Cryptography.SHA256]::Create()
        $digest=$sha.ComputeHash($bytes)
        $expected=([BitConverter]::ToString($digest)).Replace('-','').ToLowerInvariant()
        $null=Assert-EamOrdinaryPath -Path $Path -AllowMissingTail
        $stream=New-Object IO.FileStream($Path,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        $stream.Write($bytes,0,$bytes.Length)
        $stream.Flush($true)
        $stream.Dispose()
        $stream=$null
        $actual=Read-EamOrdinaryMetadataSnapshot -Path $Path -MaximumBytes 1048576
        if ($actual.Length -ne $bytes.Length -or $actual.Sha256 -cne $expected) { throw '安装元数据回读与本次生成字节不一致。' }
    } finally {
        try { if ($null -ne $stream) { $stream.Dispose() } }
        finally {
            try { if ($null -ne $sha) { $sha.Dispose() } }
            finally {
                if ($null -ne $digest) { [Array]::Clear($digest,0,$digest.Length) }
                if ($null -ne $bytes) { [Array]::Clear($bytes,0,$bytes.Length) }
            }
        }
    }
}
try {
    $operatorIdentity=[Security.Principal.WindowsIdentity]::GetCurrent()
    try {
        $operatorPrincipal=New-Object Security.Principal.WindowsPrincipal($operatorIdentity)
        if (-not $operatorPrincipal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
            throw '首次安装需要已提升的本机管理员令牌。'
        }
    } finally { $operatorIdentity.Dispose() }
    $os=Get-CimInstance Win32_OperatingSystem -ErrorAction Stop
    Assert-EamSupportedHost -ProductType ([int]$os.ProductType) -BuildNumber ([int]$os.BuildNumber)
    if ($BaseUri.Scheme -ne 'https' -or $BaseUri.Port -ne 443 -or $BaseUri.AbsolutePath -ne '/' -or $BaseUri.UserInfo -or $BaseUri.Query -or $BaseUri.Fragment) { throw '必须指定厂内受信 HTTPS 根地址。' }
    if (-not [IO.Path]::IsPathRooted($InstallRoot) -or $InstallRoot -match '[\r\n\x22\x27]') { throw '安装根路径无效。' }
    $installPath=[IO.Path]::GetFullPath($InstallRoot).TrimEnd('\')
    if ($installPath -eq [IO.Path]::GetPathRoot($installPath).TrimEnd('\')) { throw '不能安装到卷根。' }
    if ($InstallRoot -notmatch '^[A-Za-z]:\\' -or
        (New-Object IO.DriveInfo([IO.Path]::GetPathRoot($installPath))).DriveType -ne [IO.DriveType]::Fixed) {
        throw '首次安装根必须为本机固定盘绝对路径。'
    }
    $ancestor=[IO.Path]::GetPathRoot($installPath)
    $parent=[IO.Path]::GetDirectoryName($installPath)
    foreach($part in @('') + @($parent.Substring($ancestor.Length).Split('\'))) {
        if($part) { $ancestor=Join-Path $ancestor $part }
        $attributes=[IO.File]::GetAttributes($ancestor)
        if(($attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0 -or
            ($attributes -band [IO.FileAttributes]::Directory) -eq 0) { throw '安装祖先路径含重解析点或非目录。' }
    }
    if (Test-Path -LiteralPath $installPath) { throw '安装根已经存在，首次安装入口拒绝覆盖。' }
    $null=Assert-EamReleaseOrdinaryPath -Path ([IO.Path]::GetDirectoryName($installPath))
    $package=Expand-EamVerifiedReleasePackage -PackagePath $PackagePath -ExpectedSha256 $ExpectedSha256 -StagingDirectory $StagingDirectory
    $release=Get-EamVerifiedReleaseManifest -ReleaseRoot $package.RootPath
    $deploymentCode=Get-EamDeploymentCodeSnapshot -Files $package.Files
    $null=Assert-EamDeploymentCodeDirectory -Path $PSScriptRoot -Snapshot $deploymentCode
    $materialSnapshot=Get-EamInstallationMaterialSnapshot -Files $package.Files
    $deploymentRoot=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
    $null=Read-EamInstallationMaterials -DeploymentRoot $deploymentRoot -Snapshot $materialSnapshot
    $binaryHashes=@{}
    foreach ($binary in @(@{Path=$WinSwPath;Hash=$WinSwSha256},@{Path=$CaddyPath;Hash=$CaddySha256})) {
        $file=Assert-EamReleaseOrdinaryPath -Path $binary.Path
        if ($file.PSIsContainer -or $file.Length -le 0 -or $file.Length -gt 1073741824 -or $binary.Hash -notmatch '^[a-fA-F0-9]{64}$' -or
            (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256).Hash -ine $binary.Hash) { throw '离线前置程序摘要校验失败。' }
        $binaryHashes[$file.FullName]=[string]$binary.Hash
    }
    $java=Assert-EamReleaseOrdinaryPath -Path $JavaPath
    $javaVersion=Invoke-EamNativeToolVersion -Path $java.FullName -Mode JAVA_LEGACY
    if ($javaVersion -notmatch 'version "25\.') { throw '必须使用锁定 JDK 25。' }
    $caddyVersion=Invoke-EamNativeToolVersion -Path $CaddyPath -Mode CADDY
    if ($caddyVersion -notmatch '^v2\.11\.6(?:\s|$)') { throw 'Caddy 与锁定版本不一致。' }
    $winVersion=[Diagnostics.FileVersionInfo]::GetVersionInfo($WinSwPath).ProductVersion
    if ($winVersion -notmatch '^2\.12\.0(?:\D|$)') { throw 'WinSW 与锁定版本不一致。' }
    $eam=Get-EamVerifiedServiceCredential -Account $EamServiceAccount
    $caddy=Get-EamVerifiedServiceCredential -Account $CaddyServiceAccount
    if ($eam.Sid -eq $caddy.Sid) { throw 'EAM 和 Caddy 必须使用不同低权身份。' }
    $fileVolume=Assert-EamReleaseOrdinaryPath -Path $FileRoot
    $fileVolume=Assert-EamOrdinaryEmptyDirectory -Path $fileVolume.FullName
    if ([IO.Path]::GetFullPath($AppPrivateKeyPath) -ieq [IO.Path]::GetFullPath($CaddyPrivateKeyPath)) { throw 'EAM 与 Caddy 必须分别提供自身 TLS 私钥路径。' }
    foreach ($certificate in @($AppCertificatePath,$AppPrivateKeyPath,$CaddyCertificatePath,$CaddyPrivateKeyPath,$DeviceCaCertificatePath)) {
        $cert=Assert-EamReleaseOrdinaryPath -Path $certificate
        if ($cert.PSIsContainer -or $cert.FullName -match '[\r\n\x22]') { throw '信息中心提供的证书路径无效。' }
    }
    if (-not $PSCmdlet.ShouldProcess($installPath,'部署已验证制品，配置低权身份/ACL，并注册为停止状态的服务')) { return }
    $fileVolume=Assert-EamOrdinaryEmptyDirectory -Path $fileVolume.FullName
    $null=New-EamExclusiveDirectory -Path $installPath -ProtectedForAdministrators
    foreach ($relative in @('app','config','logs','logs\caddy','ops-status','scripts','caddy','caddy\runtime','postgres','release-catalog','maintenance-control','health-status')) {
        $path=if ($relative) { Join-Path $installPath $relative } else { $installPath }
        $null=New-EamExclusiveDirectory -Path $path
    }
    $control=[IO.File]::Open((Join-Path $installPath 'maintenance-control\control.lock'),[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
    try { $control.Flush($true) } finally { $control.Dispose() }
    $appPath=Join-Path $installPath 'app'
    $copyHashes=Get-EamVerifiedCopyHashes -ReleaseRoot $package.RootPath -Files $package.Files
    $copyBudget=@{MemberCount=0; TotalBytes=[long]0}
    Copy-EamOrdinaryPath -SourcePath (Join-Path $package.RootPath 'app') -DestinationPath $appPath `
        -Budget $copyBudget -ExpectedHashes $copyHashes -ExistingEmptyDirectory
    Copy-EamOrdinaryPath -SourcePath $WinSwPath -DestinationPath (Join-Path $appPath 'eam-service.exe') -Budget $copyBudget -ExpectedHashes $binaryHashes
    Copy-EamOrdinaryPath -SourcePath $CaddyPath -DestinationPath (Join-Path $installPath 'caddy\caddy.exe') -Budget $copyBudget -ExpectedHashes $binaryHashes
    Copy-EamOrdinaryPath -SourcePath $WinSwPath -DestinationPath (Join-Path $installPath 'caddy\caddy-service.exe') -Budget $copyBudget -ExpectedHashes $binaryHashes
    # Q-304：当前受信执行目录与同包完整快照相符后才复制，CreateNew且不执行解包源码。
    $scriptHashes=Assert-EamDeploymentCodeDirectory -Path $PSScriptRoot -Snapshot $deploymentCode
    foreach($name in $deploymentCode.Keys) {
        Copy-EamOrdinaryPath -SourcePath (Join-Path $PSScriptRoot $name) -DestinationPath (Join-Path $installPath ('scripts\'+$name)) `
            -Budget $copyBudget -ExpectedHashes $scriptHashes
    }
    $materials=Read-EamInstallationMaterials -DeploymentRoot $deploymentRoot -Snapshot $materialSnapshot
    foreach($relative in @('postgres/initialize-eam.sql','postgres/postgresql.conf.sample','postgres/pg_hba.conf.sample')) {
        Copy-EamOrdinaryPath -SourcePath $materials.Sources[$relative] -DestinationPath (Join-Path $installPath $relative.Replace('/','\')) `
            -Budget $copyBudget -ExpectedHashes $materials.Hashes
    }
    Copy-EamVerifiedCatalogArchive -SourcePath $PackagePath -DestinationPath (Join-Path $installPath ('release-catalog\' + $package.Sha256 + '.zip')) -ExpectedSha256 $package.Sha256
    Set-EamServiceDirectoryAcl -Path (Join-Path $installPath 'maintenance-control') -IdentitySid $eam.Sid -Rights ReadAndExecute
    Set-EamServiceDirectoryAcl -Path (Join-Path $installPath 'health-status') -IdentitySid $eam.Sid -Rights ReadAndExecute
    Set-EamServiceDirectoryAcl -Path $appPath -IdentitySid $eam.Sid -Rights ReadAndExecute
    Set-EamServiceDirectoryAcl -Path (Join-Path $installPath 'config') -IdentitySid $eam.Sid -Rights ReadAndExecute
    Set-EamServiceDirectoryAcl -Path (Join-Path $installPath 'logs') -IdentitySid $eam.Sid -Rights Modify
    $fileVolume=Assert-EamOrdinaryEmptyDirectory -Path $fileVolume.FullName
    Set-EamServiceDirectoryAcl -Path $fileVolume.FullName -IdentitySid $eam.Sid -Rights Modify
    Set-EamServiceDirectoryAcl -Path (Join-Path $installPath 'caddy') -IdentitySid $caddy.Sid -Rights ReadAndExecute
    Set-EamServiceDirectoryAcl -Path (Join-Path $installPath 'caddy\runtime') -IdentitySid $caddy.Sid -Rights Modify
    Set-EamServiceDirectoryAcl -Path (Join-Path $installPath 'logs\caddy') -IdentitySid $caddy.Sid -Rights Modify
    Set-EamServiceDirectoryAcl -Path (Join-Path $appPath 'web') -IdentitySid $caddy.Sid -Rights ReadAndExecute
    Set-EamServiceDirectoryAcl -Path (Join-Path $installPath 'scripts') -IdentitySid $eam.Sid -Rights ReadAndExecute
    foreach ($secret in @($AppPrivateKeyPath,$CaddyPrivateKeyPath)) {
        $identity=if ($secret -eq $AppPrivateKeyPath) { $eam.Sid } else { $caddy.Sid }
        Set-EamServiceFileAcl -Path $secret -IdentitySid $identity -Rights Read -IncludeSystem $false
    }
    Initialize-EamProductionConfiguration -InstallRoot $installPath -JavaPath $JavaPath -ServerCertificatePath $AppCertificatePath `
        -ServerPrivateKeyPath $AppPrivateKeyPath -InternalProxyCertificatePath $CaddyCertificatePath -FileRoot $FileRoot -TrustedProxyAddresses $TrustedProxyAddresses
    Set-EamServiceFileAcl -Path (Join-Path $installPath 'config\master.key') -IdentitySid $eam.Sid -Rights Read -IncludeSystem $false
    Set-EamServiceFileAcl -Path (Join-Path $installPath 'config\application-prod.yml') -IdentitySid $eam.Sid -Rights Read
    $escape={ param($value) [Security.SecurityElement]::Escape([string]$value) }
    $javaXml=& $escape $JavaPath
    $rootXml=& $escape $installPath
    $arguments='-Xms8g -Xmx8g -XX:+UseG1GC -XX:-HeapDumpOnOutOfMemoryError -Duser.timezone=Asia/Shanghai -jar "' + (Join-Path $appPath 'eam.jar') + '" --spring.profiles.active=prod --spring.config.additional-location="file:' + (Join-Path $installPath 'config\application-prod.yml').Replace('\','/') + '"'
    $argsXml=& $escape $arguments
    $eamXml=@"
<service><id>EAM-Server</id><name>EAM-Server</name><startmode>Manual</startmode>
<executable>$javaXml</executable><arguments>$argsXml</arguments><workingdirectory>$rootXml</workingdirectory>
<logpath>$rootXml\logs</logpath><onfailure action="restart" delay="10 sec"/><onfailure action="restart" delay="10 sec"/><onfailure action="restart" delay="10 sec"/><onfailure action="none"/></service>
"@
    Write-EamInstallationMetadata -Path (Join-Path $appPath 'eam-service.xml') -Text $eamXml
    Set-EamServiceFileAcl -Path (Join-Path $appPath 'eam-service.xml') -IdentitySid $eam.Sid -Rights Read
    $template=$materials.CaddyTemplate
    $template=$template.Replace('C:/EAM/app/web',('"' + (Join-Path $appPath 'web').Replace('\','/') + '"')).Replace('C:/EAM/certs/server.crt',('"' + $CaddyCertificatePath.Replace('\','/') + '"')).Replace('C:/EAM/certs/server.key',('"' + $CaddyPrivateKeyPath.Replace('\','/') + '"')).Replace('C:/EAM/certs/device-client-ca.pem',('"' + $DeviceCaCertificatePath.Replace('\','/') + '"'))
    $caddyConfigPath=Join-Path $installPath 'caddy\internal.Caddyfile'
    $template=$template.Replace('C:/EAM/logs/caddy/access.log',('"' + (Join-Path $installPath 'logs\caddy\access.log').Replace('\','/') + '"'))
    $template=$template.Replace('C:/EAM/logs/caddy/http-error.log',('"' + (Join-Path $installPath 'logs\caddy\http-error.log').Replace('\','/') + '"'))
    Write-EamInstallationMetadata -Path $caddyConfigPath -Text $template
    $hostXml=& $escape $BaseUri.DnsSafeHost
    $caddyXml=@"
<service><id>Caddy</id><name>Caddy</name><startmode>Manual</startmode>
<executable>$rootXml\caddy\caddy.exe</executable><arguments>run --config "$rootXml\caddy\internal.Caddyfile" --adapter caddyfile</arguments>
<workingdirectory>$rootXml\caddy\runtime</workingdirectory><env name="APPDATA" value="$rootXml\caddy\runtime"/>
<env name="EAM_INTERNAL_HOST" value="$hostXml"/><logpath>$rootXml\logs\caddy</logpath>
<onfailure action="restart" delay="10 sec"/><onfailure action="restart" delay="10 sec"/><onfailure action="restart" delay="10 sec"/><onfailure action="none"/></service>
"@
    Write-EamInstallationMetadata -Path (Join-Path $installPath 'caddy\caddy-service.xml') -Text $caddyXml
    Set-EamServiceFileAcl -Path (Join-Path $installPath 'caddy\caddy-service.xml') -IdentitySid $caddy.Sid -Rights Read
    # Q-311：根在创建时已保护，这里只再次确认，不迟设保护ACL。
    Assert-EamAdministrativeDirectoryAcl -Path $installPath
    $administrators=New-Object Security.Principal.SecurityIdentifier('S-1-5-32-544')
    foreach($entry in @((Join-Path $installPath 'caddy'),(Join-Path $installPath 'caddy\caddy-service.xml'))) {
        $entryAcl=Get-Acl -LiteralPath $entry -ErrorAction Stop
        $entryAcl.SetOwner($administrators)
        Set-Acl -LiteralPath $entry -AclObject $entryAcl -ErrorAction Stop
    }
    Set-EamServiceFileAcl -Path $caddyConfigPath -IdentitySid $caddy.Sid -Rights Read
    Assert-EamServiceDirectoryAcl -Path $appPath -IdentitySid $eam.Sid -Rights ReadAndExecute -IncludeChildren $false
    Assert-EamServiceDirectoryAcl -Path (Join-Path $appPath 'web') -IdentitySid $caddy.Sid -Rights ReadAndExecute
    Register-EamWinSwService -ServiceName EAM-Server -WrapperPath (Join-Path $appPath 'eam-service.exe') -VerifiedIdentity $eam
    Register-EamWinSwService -ServiceName Caddy -WrapperPath (Join-Path $installPath 'caddy\caddy-service.exe') -VerifiedIdentity $caddy
    $report=[ordered]@{ state='PREPARED_NOT_INSTALLED'; artifactVersion=$release.artifactVersion; buildId=$release.buildId; servicesStarted=$false; tasksEnabled=$false; unresolved=@('真实 IAM 初始化、Web 强制改密及受认证运行验收（源码入口已写，未执行）','数据库账号/配置实机检查','Defender/防火墙规则与 DMZ 来源确认','任务真实身份/NAS 验收') }
    Write-EamInstallationMetadata -Path (Join-Path $installPath 'installation-preparation.json') -Text (ConvertTo-Json $report -Depth 4)
    Write-Output '安装安全准备已写入；服务保持停止/手动。首次可信初始化及实机检查未完成，不能计为安装完成。'
    exit 2
} catch { [Console]::Error.WriteLine('安装未完成；保留制品、目录和停止状态服务，不覆盖既有环境。'); exit 1 }
finally {
    foreach ($name in @('eam','caddy')) {
        $variable=Get-Variable -Name $name -ErrorAction SilentlyContinue
        if ($null -ne $variable -and $null -ne $variable.Value) { $variable.Value.Credential=$null }
    }
}
