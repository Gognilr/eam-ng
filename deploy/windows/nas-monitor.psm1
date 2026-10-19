Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'task-configuration.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'host-monitor.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'health-status-acl.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'health-reminder.psm1') -Force

function Invoke-EamNasCapacitySample {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$ExpectedTaskIdentitySid,
          [Parameter(Mandatory=$true)][string]$NasTaskConfigurationPath,
          [Parameter(Mandatory=$true)][ValidateRange(1,100)][int]$DiskWarnPercent,
          [ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ExpectedNasConfigurationSha256)
    # 规格：08第7节/Q-265/Q-336；只有实际低权身份可读既有受保护NAS配置。
    Assert-EamBackupTaskIdentity -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
    $result=[ordered]@{schemaVersion=1;state='UNAVAILABLE';observedAt=[DateTimeOffset]::UtcNow.ToString('o');basis='CALLER_QUOTA';thresholdPercent=$DiskWarnPercent;capacityBytes=$null;freeBytes=$null;volumeFreeBytes=$null;usedBytes=$null;usedPercent=$null;warning=$true}
    try {
        $sourceArguments=@{Path=$NasTaskConfigurationPath;ExpectedIdentitySid=$ExpectedTaskIdentitySid}
        if(-not [string]::IsNullOrEmpty($ExpectedNasConfigurationSha256)) { $sourceArguments['ExpectedSnapshotSha256']=$ExpectedNasConfigurationSha256 }
        $configuration=Read-EamTaskConfiguration @sourceArguments
        $job=[string]$configuration.Configuration.job
        $key=switch -CaseSensitive ($job) {
            'DB_NAS' { 'NasRoot' }
            'FILES' { 'BackupDirectory' }
            'ARCHIVED_FILES' { 'BackupRoot' }
            default { throw '容量来源不是已有NAS任务。' }
        }
        $unc=[string]$configuration.Parameters[$key]
        if($unc.Length -gt 1024 -or -not $unc.StartsWith('\\',[StringComparison]::Ordinal) -or
            $unc.StartsWith('\\?\',[StringComparison]::Ordinal) -or $unc.StartsWith('\\.\',[StringComparison]::Ordinal) -or
            $unc -match '[<>:"/|?*\x00-\x1f]') { throw 'NAS来源须为明确普通UNC。' }
        $parts=$unc.Substring(2).TrimEnd([char]'\').Split([char]'\')
        if($parts.Count -lt 2 -or $parts[0] -cnotmatch '^[A-Za-z0-9][A-Za-z0-9.-]{0,252}$' -or $parts[0].EndsWith('.')) { throw 'NAS主机或共享文字无效。' }
        foreach($segment in @($parts | Select-Object -Skip 1)) {
            if([string]::IsNullOrEmpty($segment) -or $segment -in @('.','..') -or $segment.EndsWith(' ') -or $segment.EndsWith('.')) { throw 'NAS路径含不明确段。' }
        }
        # 同一已交付UNC由Windows现有网络身份访问；不设凭据、映射盘、协议降级或后备。
        $directory=Assert-EamOrdinaryPath -Path $unc
        if(-not $directory.PSIsContainer) { throw 'NAS容量来源不是普通目录。' }
        Initialize-EamDeploymentJsonReader
        if(-not ('Eam.Deployment.WindowsNasCapacityProbe' -as [type])) { throw '旧宿主缺少NAS采样类型。' }
        $sample=[Eam.Deployment.WindowsNasCapacityProbe]::Sample($directory.FullName)
        if($sample.CapacityBytes -isnot [uint64] -or $sample.FreeBytes -isnot [uint64] -or $sample.VolumeFreeBytes -isnot [uint64] -or
            $sample.CapacityBytes -eq 0 -or $sample.FreeBytes -gt $sample.CapacityBytes -or $sample.FreeBytes -gt $sample.VolumeFreeBytes) { throw 'NAS空间返回值无效。' }
        $null=Assert-EamOrdinaryPath -Path $directory.FullName
        $null=Read-EamTaskConfiguration -Path $configuration.Path -ExpectedJob $job -ExpectedIdentitySid $ExpectedTaskIdentitySid -ExpectedSnapshotSha256 $configuration.SnapshotSha256
        [decimal]$capacity=$sample.CapacityBytes
        [decimal]$available=$sample.FreeBytes
        [decimal]$used=[decimal]::Subtract($capacity,$available)
        $result.state='AVAILABLE'
        $result.capacityBytes=$sample.CapacityBytes
        $result.freeBytes=$sample.FreeBytes
        $result.volumeFreeBytes=$sample.VolumeFreeBytes
        $result.usedBytes=[uint64]$used
        $result.usedPercent=$used*100/$capacity
        $result.warning=[bool]($used*100 -gt $capacity*$DiskWarnPercent)
        $result.observedAt=[DateTimeOffset]::UtcNow.ToString('o')
        return [pscustomobject]$result
    } catch {
        # 全部失败关闭；不把部分结果/旧值/零容量当正常，不返回UNC或原异常。
        $result.state='UNAVAILABLE'; $result.warning=$true
        foreach($key in @('capacityBytes','freeBytes','volumeFreeBytes','usedBytes','usedPercent')) { $result[$key]=$null }
        $result.observedAt=[DateTimeOffset]::UtcNow.ToString('o')
        return [pscustomobject]$result
    }
}
function Read-EamNasMonitorSourceConfiguration {
    param([Parameter(Mandatory=$true)][string]$Path,[Parameter(Mandatory=$true)][string]$IdentitySid,
          [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ExpectedSha256)
    if($Path -cnotmatch '^[A-Za-z]:\\' -or $Path -match '[\r\n\x22]') { throw 'NAS绑定源配置必须为本机普通绝对路径。' }
    $source=Read-EamTaskConfiguration -Path $Path -ExpectedIdentitySid $IdentitySid -ExpectedSnapshotSha256 $ExpectedSha256
    if($source.Configuration.job -cnotin @('DB_NAS','FILES','ARCHIVED_FILES')) { throw 'NAS监测来源必须是既有NAS同步任务，拒绝递归来源。' }
    return $source
}
function Invoke-EamNasMonitor {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$InstallRoot,
          [Parameter(Mandatory=$true)][string]$ExpectedTaskIdentitySid,
          [Parameter(Mandatory=$true)][string]$ExpectedReaderIdentitySid,
          [Parameter(Mandatory=$true)][string]$NasTaskConfigurationPath,
          [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$NasTaskConfigurationSha256,
          [Parameter(Mandatory=$true)][ValidateRange(1,100)][int]$DiskWarnPercent,
          [string]$ReminderConfigurationPath)
    Assert-EamBackupTaskIdentity -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
    $context=Get-EamHostStatusContext -InstallRoot $InstallRoot -MonitorSid $ExpectedTaskIdentitySid -ReaderSid $ExpectedReaderIdentitySid -StatusLeaf 'nas-status'
    Assert-EamHealthStatusAcl -Path $context.StatusDirectory -MonitorSid $ExpectedTaskIdentitySid -ReaderSid $context.ReaderSid
    $null=Read-EamNasMonitorSourceConfiguration -Path $NasTaskConfigurationPath -IdentitySid $ExpectedTaskIdentitySid -ExpectedSha256 $NasTaskConfigurationSha256
    $capacity=Invoke-EamNasCapacitySample -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid -NasTaskConfigurationPath $NasTaskConfigurationPath -ExpectedNasConfigurationSha256 $NasTaskConfigurationSha256 -DiskWarnPercent $DiskWarnPercent
    $notification=Invoke-EamHealthReminder -ConfigurationPath $ReminderConfigurationPath -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid -AlarmRequired ([bool]$capacity.warning)
    $result=[pscustomobject][ordered]@{schemaVersion=1;observedAt=[DateTimeOffset]::UtcNow.ToString('o');capacity=$capacity;alarmRequired=[bool]$capacity.warning;notification=$notification}
    $bytes=[Text.Encoding]::UTF8.GetBytes((ConvertTo-Json $result -Depth 6 -Compress))
    try {
        if($bytes.Length -eq 0 -or $bytes.Length -gt 65536) { throw 'NAS监测状态超过技术预算。' }
        $context=Get-EamHostStatusContext -InstallRoot $InstallRoot -MonitorSid $ExpectedTaskIdentitySid -ReaderSid $ExpectedReaderIdentitySid -StatusLeaf 'nas-status'
        Assert-EamHealthStatusAcl -Path $context.StatusDirectory -MonitorSid $ExpectedTaskIdentitySid -ReaderSid $context.ReaderSid
        Write-EamProtectedMonitorStatus -Directory $context.StatusDirectory -Prefix nas -Bytes $bytes -MonitorSid $ExpectedTaskIdentitySid -ReaderSid $context.ReaderSid
    } finally { [Array]::Clear($bytes,0,$bytes.Length) }
    return $result
}
Export-ModuleMember -Function Invoke-EamNasCapacitySample,Read-EamNasMonitorSourceConfiguration,Invoke-EamNasMonitor