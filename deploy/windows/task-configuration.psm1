Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force

function Assert-EamNasTarget {
    param([Parameter(Mandatory=$true)][string]$Path)
    if ($Path -cnotmatch '^\\\\[^\\]+\\[^\\]+(?:\\[^\\]+)*\\?\z' -or
        $Path -match '[\x00-\x1f/:*?"<>|]') {
        throw '无人值守 NAS 目标必须为明确 UNC，不接受映射盘或本地回退。'
    }
    foreach ($part in $Path.Substring(2).TrimEnd('\').Split('\')) {
        if ([string]::IsNullOrWhiteSpace($part) -or $part.EndsWith('.') -or $part.EndsWith(' ')) {
            throw 'NAS 共享不得包含相对段或不明确的目标。'
        }
    }
}

function Read-EamTaskConfiguration {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Path,
          [string]$ExpectedJob,
          [string]$ExpectedIdentitySid,
          [ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ExpectedSnapshotSha256)
    $file = Assert-EamReleaseOrdinaryPath -Path $Path
    if ($file.PSIsContainer -or $file.Length -le 0 -or $file.Length -gt 65536) { throw '任务配置文件无效。' }
    $snapshot=Read-EamOrdinaryMetadataSnapshot -Path $file.FullName -MaximumBytes 65536
    if($ExpectedSnapshotSha256 -and $snapshot.Sha256 -ine $ExpectedSnapshotSha256) { throw '任务配置与本次预检原字节快照不符。' }
    if(-not $snapshot.Text.TrimStart().StartsWith('{')) { throw '任务配置JSON根必须为对象。' }
    $config=ConvertFrom-EamMetadataJsonObject -Text $snapshot.Text
    if($config -isnot [pscustomobject] -or $config.parameters -isnot [pscustomobject]) { throw '任务配置及parameters必须为对象。' }
    if ($config.job -isnot [string] -or $config.expectedIdentitySid -isnot [string]) {
        throw '任务类型和低权身份必须是文本。'
    }
    $job = [string]$config.job
    $definitions = @{
        DB_FULL = @('BackupRoot','StatusDirectory','TargetId','PgBaseBackupPath','PgVerifyBackupPath','ReleasePackagePath','ExpectedReleaseSha256','StagingDirectory','InstalledJarPath')
        DB_INCR = @('BackupRoot','StatusDirectory','TargetId','PgBaseBackupPath','PgVerifyBackupPath','ReleasePackagePath','ExpectedReleaseSha256','StagingDirectory','InstalledJarPath','ReferenceManifestPath')
        RESTORE_TEST = @('BackupArchiveRoot','TargetBackupId','RestoreRoot','Port','StagingDirectory','PgCombineBackupPath','PgVerifyBackupPath','PgCtlPath','PsqlPath','RestorePgpassPath','StatusDirectory','TargetId')
        PREPARE_ROLLBACK = @('BackupArchiveRoot','RestoreRoot','Port','StagingDirectory','PgCombineBackupPath','PgVerifyBackupPath','PgCtlPath','PsqlPath','RestorePgpassPath','StatusDirectory','TargetId')
        FILES = @('OnlineDirectory','BackupDirectory','StatusDirectory','RobocopyPath')
        ARCHIVED_FILES = @('ArchiveDirectory','BackupRoot','StatusDirectory','RobocopyPath','Year')
        CLEANUP = @('BackupDirectory','StatusDirectory','TargetId')
        DB_NAS = @('BackupArchiveRoot','NasRoot','RobocopyPath','StatusDirectory','TargetId')
        WAL_MONITOR = @('PsqlPath','PgpassPath','MaxArchiveAgeMinutes','StatusDirectory','TargetId')
        HEALTH_MONITOR = @('InstallRoot','FailureThreshold','DiskWarnPercent','MaxObservationGapMinutes','CheckTimeoutSeconds','ServiceWaitSeconds','ReminderConfigurationPath')
        HOST_MONITOR = @('InstallRoot','HostRole','ExpectedReaderIdentitySid','PeerAddress','TimeWarnSeconds','TimeMaxAgeSeconds','DiskWarnPercent','ReminderConfigurationPath')
        NAS_MONITOR = @('InstallRoot','ExpectedReaderIdentitySid','NasTaskConfigurationPath','NasTaskConfigurationSha256','DiskWarnPercent','ReminderConfigurationPath')
    }
    if ($config.schemaVersion -isnot [int] -or $config.schemaVersion -ne 1 -or @($definitions.Keys) -cnotcontains $job -or
        ($ExpectedJob -and $job -cne $ExpectedJob)) { throw '任务配置类型不一致或未知。' }
    $sid = [string]$config.expectedIdentitySid
    if ($sid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$' -or
        ($ExpectedIdentitySid -and $sid -cne $ExpectedIdentitySid) -or
        $config.account -isnot [string] -or [string]::IsNullOrWhiteSpace([string]$config.account)) { throw '任务配置缺少明确低权身份。' }
    Assert-EamPgpassFileAcl -Path $file.FullName -ExpectedTaskIdentitySid $sid
    $keys = @('schemaVersion','job','account','expectedIdentitySid','parameters')
    if ($job -in @('DB_FULL','DB_INCR')) { $keys += @('pgpassFile','backupArchiveRoot') }
    if ($job -in @('RESTORE_TEST','PREPARE_ROLLBACK')) { $keys += 'releaseCatalogRoot' }
    if ($job -eq 'PREPARE_ROLLBACK') { $keys += @('requestPath','resultPath') }
    foreach ($property in $config.PSObject.Properties) {
        if ($keys -cnotcontains $property.Name) { throw '任务配置包含未知字段。' }
    }
    foreach ($key in $keys) {
        if ($null -eq $config.PSObject.Properties[$key] -or $null -eq $config.$key -or
            ($key -ne 'parameters' -and [string]::IsNullOrWhiteSpace([string]$config.$key))) { throw '任务配置缺少必需字段。' }
    }
    $parameters = @{}
    foreach ($property in $config.parameters.PSObject.Properties) {
        if ($definitions[$job] -cnotcontains $property.Name -or $null -eq $property.Value -or
            $property.Value -is [Array] -or $property.Value -is [pscustomobject] -or
            ([string]::IsNullOrWhiteSpace([string]$property.Value) -and -not ($job -ceq 'HOST_MONITOR' -and $property.Name -ceq 'PeerAddress' -and $property.Value -is [string] -and $property.Value.Length -eq 0))) { throw '任务参数名称或类型无效。' }
        if ($property.Name -eq 'Port') {
            if ($property.Value -isnot [int] -or $property.Value -lt 1024 -or $property.Value -gt 65535) { throw '隔离恢复端口无效。' }
        } elseif ($property.Name -eq 'NasTaskConfigurationSha256') {
            if($property.Value -isnot [string] -or $property.Value -cnotmatch '^[a-fA-F0-9]{64}$') { throw 'NAS原配置摘要须为明确64位hex。' }
        } elseif ($property.Name -eq 'TimeMaxAgeSeconds') {
            if($property.Value -isnot [int] -or $property.Value -lt 1 -or $property.Value -gt 300) { throw '主机时间采样有效期无效。' }
        } elseif ($property.Name -eq 'TimeWarnSeconds') {
            [decimal]$threshold=0
            if($property.Value -isnot [string] -or $property.Value -cnotmatch '^(?:0|[1-9][0-9]{0,27})(?:\.[0-9]{1,28})?$' -or
                $property.Value.Replace('.','').Length -gt 28 -or
                -not [decimal]::TryParse($property.Value,[Globalization.NumberStyles]::AllowDecimalPoint,[Globalization.CultureInfo]::InvariantCulture,[ref]$threshold) -or $threshold -le 0) {
                throw '主机时间偏差阈值须为精确正十进制文本。'
            }
        } elseif ($property.Name -eq 'HostRole') {
            if($property.Value -isnot [string] -or $property.Value -cnotin @('BACKUP','DMZ')) { throw '独立主机角色无效。' }
        } elseif ($property.Name -eq 'ExpectedReaderIdentitySid') {
            if($property.Value -isnot [string] -or $property.Value -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$' -or $property.Value -ceq $sid) { throw '独立主机读者身份未分离。' }
        } elseif ($property.Name -eq 'MaxArchiveAgeMinutes') {
            if ($property.Value -isnot [int] -or $property.Value -lt 1 -or $property.Value -gt 1440) { throw 'WAL 监控阈值无效。' }
        } elseif ($property.Name -eq 'MaxObservationGapMinutes') {
            if ($property.Value -isnot [int] -or $property.Value -lt 5 -or $property.Value -gt 1440) { throw '健康连续观察间隔无效。' }
        } elseif ($property.Name -eq 'DiskWarnPercent') {
            if ($property.Value -isnot [int] -or $property.Value -lt 1 -or $property.Value -gt 100) { throw '磁盘告警比例无效。' }
        } elseif ($property.Name -in @('FailureThreshold','CheckTimeoutSeconds','ServiceWaitSeconds')) {
            $upper = if ($property.Name -eq 'FailureThreshold') {100} elseif ($property.Name -eq 'CheckTimeoutSeconds') {30} else {300}
            $lower = if ($property.Name -eq 'ServiceWaitSeconds') {10} else {1}
            if ($property.Value -isnot [int] -or $property.Value -lt $lower -or $property.Value -gt $upper) { throw '健康任务参数无效。' }
        } elseif ($property.Value -isnot [string]) { throw '任务文本参数类型无效。' }
        $parameters[$property.Name] = $property.Value
    }
    foreach ($key in $definitions[$job]) {
        if ($key -notin @('TargetBackupId','ReferenceManifestPath','ReminderConfigurationPath') -and -not $parameters.ContainsKey($key)) { throw '任务参数不完整。' }
    }
    foreach ($key in @('pgpassFile','backupArchiveRoot','releaseCatalogRoot','requestPath','resultPath')) {
        if ($keys -contains $key -and (-not [IO.Path]::IsPathRooted([string]$config.$key) -or [string]$config.$key -match '[\r\n\x22]')) {
            throw '任务配置路径必须为明确绝对路径。'
        }
    }
    if ($job -in @('DB_FULL','DB_INCR')) {
        $expectedRoot = Join-Path $config.backupArchiveRoot $(if ($job -eq 'DB_FULL') { 'base' } else { 'incr' })
        if ([IO.Path]::GetFullPath($expectedRoot) -ine [IO.Path]::GetFullPath($parameters['BackupRoot'])) { throw '备份任务目标不在声明归档根。' }
    }
    if ($job -eq 'PREPARE_ROLLBACK' -and [IO.Path]::GetFullPath($config.requestPath) -ieq [IO.Path]::GetFullPath($config.resultPath)) {
        throw '恢复请求和结果不能共用文件。'
    }
    $nasParameter = if ($job -eq 'FILES') { 'BackupDirectory' } elseif ($job -eq 'ARCHIVED_FILES') { 'BackupRoot' } elseif ($job -eq 'DB_NAS') { 'NasRoot' } else { $null }
    if ($nasParameter) { Assert-EamNasTarget -Path $parameters[$nasParameter] }
    return [pscustomobject]@{ Path=$file.FullName; Configuration=$config; Parameters=$parameters; SnapshotSha256=$snapshot.Sha256; Length=$snapshot.Length }
}

Export-ModuleMember -Function Read-EamTaskConfiguration
