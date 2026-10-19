[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'High')]
param([Parameter(Mandatory = $true)][string]$InstallRoot,
      [Parameter(Mandatory = $true)][string]$DataDirectory,
      [Parameter(Mandatory = $true)][string]$WalDirectory,
      [Parameter(Mandatory = $true)][string]$FileRoot,
      [Parameter(Mandatory = $true)][string[]]$InternalSourceNetworks,
      [Parameter(Mandatory = $true)][string[]]$DmzProxyAddresses,
      [Parameter(Mandatory = $true)][ValidateSet('Domain','Private','Public')][string[]]$FirewallProfiles)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'common.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force

function Get-EamHostExclusionSnapshot {
    param([string]$RootPath,[string]$DataPath,[string]$WalPath,[string]$FilesPath)
    # 规格：08 / Q-372；目录标记不是实际PG身份或服务关联证明。
    $root=Assert-EamReleaseOrdinaryPath -Path $RootPath
    $data=Assert-EamReleaseOrdinaryPath -Path $DataPath
    $wal=Assert-EamReleaseOrdinaryPath -Path $WalPath
    $files=Assert-EamReleaseOrdinaryPath -Path $FilesPath
    foreach ($directory in @($root,$data,$wal,$files)) {
        if (-not $directory.PSIsContainer) { throw '主机规则目录必须为普通目录。' }
    }
    if ($data.FullName.TrimEnd('\') -ieq [IO.Path]::GetPathRoot($data.FullName).TrimEnd('\')) { throw '不能将整个卷作为数据库排除目录。' }
    $version=Read-EamOrdinaryMetadataSnapshot -Path (Join-Path $data.FullName 'PG_VERSION') -MaximumBytes 64
    $control=Assert-EamReleaseOrdinaryPath -Path (Join-Path $data.FullName 'global\pg_control')
    if ($version.Length -eq 0 -or $version.Text.Trim() -cne '18' -or $control.PSIsContainer -or $control.Length -le 0) { throw '数据库排除目标不是明确 PG18 数据目录。' }
    if ($wal.Name -cne 'wal' -or $wal.FullName.StartsWith('\\')) { throw 'WAL 排除必须指向专用本地 wal 目录。' }
    $filePrefix=$files.FullName.TrimEnd('\')+'\'
    foreach ($excluded in @($data,$wal)) {
        $prefix=$excluded.FullName.TrimEnd('\')+'\'
        if ($prefix.StartsWith($filePrefix,[StringComparison]::OrdinalIgnoreCase) -or
            $filePrefix.StartsWith($prefix,[StringComparison]::OrdinalIgnoreCase)) { throw '不能排除业务文件卷或上传临时目录。' }
    }
    return [pscustomobject]@{ Root=$root; Data=$data; Wal=$wal; Files=$files; Version=$version }
}

function Assert-EamHostExclusionUnchanged {
    param([Parameter(Mandatory=$true)]$Snapshot)
    $current=Get-EamHostExclusionSnapshot -RootPath $Snapshot.Root.FullName -DataPath $Snapshot.Data.FullName -WalPath $Snapshot.Wal.FullName -FilesPath $Snapshot.Files.FullName
    if ($current.Version.Length -ne $Snapshot.Version.Length -or $current.Version.Sha256 -cne $Snapshot.Version.Sha256) { throw '数据库版本标记在确认期间变化，拒绝继续主机规则。' }
}
function Assert-ExplicitNetwork {
    param([string]$Value,[bool]$AllowPrefix)
    $parts=$Value.Split('/')
    $parsed=$null
    if ($Value -ne $Value.Trim() -or $parts.Count -gt 2 -or (-not $AllowPrefix -and $parts.Count -ne 1) -or
        -not [Net.IPAddress]::TryParse($parts[0],[ref]$parsed) -or
        [Net.IPAddress]::IsLoopback($parsed) -or $parsed.Equals([Net.IPAddress]::Any) -or
        $parsed.Equals([Net.IPAddress]::IPv6Any) -or $parsed.Equals([Net.IPAddress]::Broadcast) -or
        $parsed.IsIPv6Multicast -or $Value.Contains('%')) { throw '防火墙来源必须为信息中心给出的明确地址。' }
    if ($parts.Count -eq 2) {
        $bits=$parsed.GetAddressBytes().Length*8
        $prefix=0
        if (-not [int]::TryParse($parts[1],[ref]$prefix) -or $prefix -lt 1 -or $prefix -gt $bits) { throw '防火墙网段前缀无效。' }
    }
}

try {
    $os=Get-CimInstance Win32_OperatingSystem -ErrorAction Stop
    Assert-EamSupportedHost -ProductType ([int]$os.ProductType) -BuildNumber ([int]$os.BuildNumber)
    $identity=[Security.Principal.WindowsIdentity]::GetCurrent()
    try {
        $principal=New-Object Security.Principal.WindowsPrincipal($identity)
        if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw '主机规则准备需要受信本机管理员。' }
    } finally { $identity.Dispose() }
    $exclusions=Get-EamHostExclusionSnapshot -RootPath $InstallRoot -DataPath $DataDirectory -WalPath $WalDirectory -FilesPath $FileRoot
    $root=$exclusions.Root
    $data=$exclusions.Data
    $wal=$exclusions.Wal
    if ($InternalSourceNetworks.Count -eq 0 -or $DmzProxyAddresses.Count -eq 0 -or $FirewallProfiles.Count -eq 0) { throw '网络来源和防火墙配置不得为空。' }
    foreach ($network in $InternalSourceNetworks) { Assert-ExplicitNetwork -Value $network -AllowPrefix $true }
    foreach ($address in $DmzProxyAddresses) { Assert-ExplicitNetwork -Value $address -AllowPrefix $false }
    foreach ($profile in $FirewallProfiles) {
        $actual=Get-NetFirewallProfile -Name $profile -PolicyStore ActiveStore -ErrorAction Stop
        if ([string]$actual.Enabled -ne 'True' -or [string]$actual.DefaultInboundAction -ne 'Block') { throw '既有防火墙 profile 未满足启用/默认拒绝；不自动改系统策略。' }
    }
    foreach ($name in @('EAM-Internal-HTTPS','EAM-DMZ-Upstream-HTTPS')) {
        if (Get-NetFirewallRule -Name $name -ErrorAction SilentlyContinue) { throw 'EAM 同名规则已存在，拒绝覆盖。' }
    }
    $defender=Get-MpComputerStatus -ErrorAction Stop
    if (-not $defender.AMServiceEnabled -or -not $defender.AntivirusEnabled) { throw 'Defender 不可用；不更换安全产品或改变启用策略。' }
    if (-not $PSCmdlet.ShouldProcess($root.FullName,'按明确来源追加 EAM 443/8443 入站及 PG/WAL Defender 排除')) { return }
    Assert-EamHostExclusionUnchanged -Snapshot $exclusions
    $null=New-NetFirewallRule -Name 'EAM-Internal-HTTPS' -DisplayName 'EAM 内网 HTTPS' -Direction Inbound -Action Allow -Protocol TCP -LocalPort 443 -RemoteAddress $InternalSourceNetworks -Profile $FirewallProfiles -ErrorAction Stop
    $null=New-NetFirewallRule -Name 'EAM-DMZ-Upstream-HTTPS' -DisplayName 'EAM DMZ 上游 HTTPS' -Direction Inbound -Action Allow -Protocol TCP -LocalPort 8443 -RemoteAddress $DmzProxyAddresses -Profile $FirewallProfiles -ErrorAction Stop
    Assert-EamHostExclusionUnchanged -Snapshot $exclusions
    Add-MpPreference -ExclusionPath @($data.FullName,$wal.FullName) -ErrorAction Stop
    Write-Output 'EAM 规则请求已写入；端口/路由/既有冲突与实际防护仍待实机验收，不代表安装完成。'
} catch { [Console]::Error.WriteLine('主机规则准备未完成；保留已有规则，不改默认策略或自动回退。'); exit 1 }
