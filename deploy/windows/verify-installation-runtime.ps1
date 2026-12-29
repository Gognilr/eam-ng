[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$InstallRoot,
    [Parameter(Mandatory = $true)][string]$PackagePath,
    [Parameter(Mandatory = $true)][string]$ExpectedSha256,
    [Parameter(Mandatory = $true)][string]$StagingDirectory,
    [Parameter(Mandatory = $true)][Uri]$BaseUri
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'common.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'upgrade-package.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'service-acl.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'service-registration.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ops-session.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'maintenance-lock.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'deployment-code.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'runtime-report.psm1') -Force
$lease = $null
$session = $null
try {
    # 规格：08 / Q-283；仅验收既有运行现场，不代替安装、改密或任务授权。
    $os = Get-CimInstance Win32_OperatingSystem -ErrorAction Stop
    Assert-EamSupportedHost -ProductType ([int]$os.ProductType) -BuildNumber ([int]$os.BuildNumber)
    if ($BaseUri.Scheme -ne 'https' -or $BaseUri.AbsolutePath -ne '/' -or $BaseUri.UserInfo -or $BaseUri.Query -or $BaseUri.Fragment) {
        throw '必须指定厂内受信 HTTPS 根地址。'
    }
    $root = Assert-EamReleaseOrdinaryPath -Path $InstallRoot
    if (-not $root.PSIsContainer) { throw '安装根不是普通目录。' }
    $lease = Enter-EamMaintenanceFileLease -InstallRoot $root.FullName
    if ($null -eq $lease) { throw '维护或健康操作正在进行，拒绝记录安装运行验收。' }
    $eam = Get-CimInstance Win32_Service -Filter "Name='EAM-Server'" -ErrorAction Stop
    $caddy = Get-CimInstance Win32_Service -Filter "Name='Caddy'" -ErrorAction Stop
    if ($null -eq $eam -or $null -eq $caddy -or $eam.State -ne 'Running' -or $caddy.State -ne 'Running' -or
        $eam.PathName.Trim('"') -ine (Join-Path $root.FullName 'app\eam-service.exe') -or
        $caddy.PathName.Trim('"') -ine (Join-Path $root.FullName 'caddy\caddy-service.exe')) {
        throw '实际运行服务与本安装根不匹配。'
    }
    # Q-399：先绑定同包脚本，再索取真实服务凭据；不执行解包代码。
    $package = Expand-EamVerifiedReleasePackage -PackagePath $PackagePath -ExpectedSha256 $ExpectedSha256 -StagingDirectory $StagingDirectory
    $manifest = Get-EamVerifiedReleaseManifest -ReleaseRoot $package.RootPath
    Assert-EamCatalogArchive -CatalogRoot (Join-Path $root.FullName 'release-catalog') -ExpectedSha256 $package.Sha256
    $deploymentCode = Get-EamDeploymentCodeSnapshot -Files $package.Files
    $null = Assert-EamDeploymentCodeDirectory -Path $PSScriptRoot -Snapshot $deploymentCode
    $null = Assert-EamDeploymentCodeDirectory -Path (Join-Path $root.FullName 'scripts') -Snapshot $deploymentCode
    $serviceSids = @()
    foreach ($service in @($eam,$caddy)) {
        $sid = (New-Object Security.Principal.NTAccount($service.StartName)).Translate([Security.Principal.SecurityIdentifier]).Value
        if ($sid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$') { throw '服务不是独立低权身份。' }
        $verified = $null
        try {
            $verified = Get-EamVerifiedServiceCredential -Account $service.StartName
            if ($verified.Sid -ne $sid) { throw '真实低权服务登录令牌与运行身份不匹配。' }
        } finally { if ($null -ne $verified) { $verified.Credential = $null }; $verified = $null }
        $serviceSids += $sid
    }
    if ($serviceSids[0] -eq $serviceSids[1]) { throw 'EAM 与 Caddy 不能共用服务身份。' }
    Assert-EamServiceDirectoryAcl -Path (Join-Path $root.FullName 'app') -IdentitySid $serviceSids[0] -Rights ReadAndExecute -IncludeChildren $false
    Assert-EamServiceDirectoryAcl -Path (Join-Path $root.FullName 'app\web') -IdentitySid $serviceSids[1] -Rights ReadAndExecute
    $statusRoot = Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'ops-status')
    if (-not $statusRoot.PSIsContainer) { throw '验收状态目录不是普通目录。' }

    $jar = Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'app\eam.jar')
    if ($jar.PSIsContainer -or (Get-FileHash -LiteralPath $jar.FullName -Algorithm SHA256).Hash.ToLowerInvariant() -cne $manifest.jarSha256) {
        throw '已安装 JAR 与受信发布制品不匹配。'
    }
    $session = New-EamOpsSession -InstallRoot $root.FullName -BaseUri $BaseUri
    $notice = (Get-EamCurrentMaintenanceNotice -Session $session)
    if ($null -ne $notice) { throw '活动维护公告尚未收口，不能记录安装运行验收。' }
    Assert-EamUpgradeRuntime -Session $session -Manifest $manifest
    Assert-EamWebRelease -Session $session -ReleaseRoot $package.RootPath
    # 再次回读真实身份、权限及维护状态，避免长资源核验期间撤权/进入维护。
    Assert-EamUpgradeRuntime -Session $session -Manifest $manifest
    if ($null -ne (Get-EamCurrentMaintenanceNotice -Session $session)) {
        throw '验收期间维护状态已改变。'
    }
    # 凭据交互和HTTP核对后再次核同一受信快照，不按新文件重建信任。
    $null = Assert-EamDeploymentCodeDirectory -Path $PSScriptRoot -Snapshot $deploymentCode
    $null = Assert-EamDeploymentCodeDirectory -Path (Join-Path $root.FullName 'scripts') -Snapshot $deploymentCode
    $report = [ordered]@{
        schemaVersion = 1
        state = 'RUNTIME_VERIFIED_NOT_INSTALLED'
        observedAt = [DateTimeOffset]::UtcNow.ToString('o')
        artifactVersion = $manifest.artifactVersion
        buildId = $manifest.buildId
        releasePackageSha256 = $package.Sha256
        authenticatedRuntime = $true
        migrationsVerified = $true
        webVerified = $true
        anonymousAccessRejected = $true
        tasksChanged = $false
        unaccepted = @('主机安全/Defender/防火墙/DMZ实际边界','任务真实无人值守身份/NAS权限及副本','数据库/文件备份与隔离恢复演练','真实终端/App及厂内环境联调')
    }
    $reportPath = Join-Path $statusRoot.FullName ('installation-runtime-' + [Guid]::NewGuid().ToString('N') + '.json')
    # Q-400：回执只在完整持久写入并回读一致后输出，失败残留文件不计证据。
    Write-EamRuntimeVerificationReport -ReportPath $reportPath -Report $report
    Write-Output 'RUNTIME_VERIFIED_NOT_INSTALLED：受认证运行验收已记录，完整安装及任务/NAS/恢复/DMZ/客户端验收仍未完成。'
    exit 2
} catch {
    [Console]::Error.WriteLine('安装运行验收失败；保留现场和可能的未确认报告，不计有效验收记录，不打印凭据、身份或底层响应。')
    exit 1
} finally {
    $session = $null
    if ($null -ne $lease) { $lease.Dispose() }
}