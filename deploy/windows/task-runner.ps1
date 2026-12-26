[CmdletBinding()]
param([Parameter(Mandatory = $true)][string]$ConfigurationPath,
      [string]$PlannedDay,[string]$PlanRunId,
      [string]$FullSchedule,[string]$RetryPlannedDay)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
# Q-641。嵌套模块的 -Force 会撤销已导出的命令。保留本次从固定路径加载的句柄，最后在入口作用域重新绑定。
$taskModules = @(
    Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'common.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'restore-test.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'backup-association.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'file-backup.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'backup-retention.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'service-acl.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'database-nas.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'task-configuration.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'wal-monitor.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'health-monitor.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'host-monitor.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'nas-monitor.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'backup-lock.psm1') -Force -PassThru
)
foreach($taskModule in $taskModules){Import-Module -ModuleInfo $taskModule -Scope Local -ErrorAction Stop}
$priorPgpass = [Environment]::GetEnvironmentVariable('PGPASSFILE','Process')
$taskArchiveMutex = $null
$scheduleRun = $null
try {
    $validated = Read-EamTaskConfiguration -Path $ConfigurationPath
    $configuration = $validated.Configuration
    $sid = [string]$configuration.expectedIdentitySid
    Assert-EamBackupTaskIdentity -ExpectedTaskIdentitySid $sid
    $parameters = $validated.Parameters
    $scheduled=$PSBoundParameters.ContainsKey('FullSchedule')
    if($scheduled -or $PSBoundParameters.ContainsKey('RetryPlannedDay')){
        if($configuration.job -cne 'DB_FULL' -or -not $FullSchedule -or $PSBoundParameters.ContainsKey('PlannedDay') -or $PSBoundParameters.ContainsKey('PlanRunId')){
            throw '周期调度不可混用显式原日和执行号。'
        }
        if([TimeZoneInfo]::Local.GetUtcOffset([DateTimeOffset]::UtcNow) -ne [TimeSpan]::FromHours(8)){throw '全备计划时区已改变。'}
    }elseif($configuration.job -ceq 'DB_FULL'){
        $journal=Join-Path $parameters['StatusDirectory'] ('DB_FULL-'+$parameters['TargetId']+'.schedule')
        if($null -ne (Assert-EamOrdinaryPath -Path $journal -AllowMissingTail)){throw '已登记周期计划，不得无绑定执行。'}
    }
    if ($PSBoundParameters.ContainsKey('PlannedDay') -or $PSBoundParameters.ContainsKey('PlanRunId')) {
        if ($configuration.job -cne 'DB_FULL' -or -not $PlannedDay -or -not $PlanRunId) { throw '全备调度绑定不完整。' }
        $parameters['PlannedDay']=$PlannedDay
        $parameters['PlanRunId']=$PlanRunId
    }
    if ($configuration.job -in @('DB_FULL','DB_INCR')) {
        $taskArchiveMutex = Enter-EamBackupArchiveMutex -BackupArchiveRoot $configuration.backupArchiveRoot
    } elseif ($configuration.job -in @('RESTORE_TEST','PREPARE_ROLLBACK')) {
        $taskArchiveMutex = Enter-EamBackupArchiveMutex -BackupArchiveRoot $parameters['BackupArchiveRoot']
    }
    switch ($configuration.job) {
        { $_ -in @('DB_FULL','DB_INCR') } {
            [Environment]::SetEnvironmentVariable('PGPASSFILE',[string]$configuration.pgpassFile,'Process')
            $parameters['Kind'] = $configuration.job
            $parameters['ExpectedTaskIdentitySid'] = $sid
            if ($configuration.job -eq 'DB_INCR' -and -not $parameters.ContainsKey('ReferenceManifestPath')) {
                $chain = @(Get-EamRestoreChain -BackupArchiveRoot $configuration.backupArchiveRoot)
                $parameters['ReferenceManifestPath'] = Join-Path $chain[$chain.Count - 1].Path 'backup_manifest'
            }
            if($scheduled){
                $plan=@{
                    FullSchedule=$FullSchedule; ExpectedSid=$sid; TargetId=$parameters['TargetId']
                    StatusDirectory=$parameters['StatusDirectory']; ObservedAt=[DateTimeOffset]::UtcNow
                }
                if($PSBoundParameters.ContainsKey('RetryPlannedDay')){$plan['RetryPlannedDay']=$RetryPlannedDay}
                $scheduleRun=Open-EamFullRun @plan
                if($null -eq $scheduleRun){exit 0}
                $parameters['ScheduleRun']=$scheduleRun
            }
            $null = New-EamDatabaseBackup @parameters
        }
        { $_ -in @('RESTORE_TEST','PREPARE_ROLLBACK') } {
            if ($configuration.job -eq 'PREPARE_ROLLBACK') {
                $requestFile = Assert-EamReleaseOrdinaryPath -Path $configuration.requestPath
                Assert-EamPgpassFileAcl -Path $requestFile.FullName -ExpectedTaskIdentitySid $sid
                if ($requestFile.PSIsContainer -or $requestFile.Length -gt 65536) { throw '恢复请求文件无效。' }
                $snapshot=Read-EamOrdinaryMetadataSnapshot -Path $requestFile.FullName -MaximumBytes 65536
                if(-not $snapshot.Text.TrimStart().StartsWith('{')) { throw '恢复请求JSON根必须为对象。' }
                $request=ConvertFrom-EamMetadataJsonObject -Text $snapshot.Text
                Assert-EamRestorePreparationRequest -Request $request -ObservedAt ([DateTimeOffset]::UtcNow)
                $parameters['TargetBackupId'] = $request.targetBackupId
            }
            $chain = @(
                if ($parameters.ContainsKey('TargetBackupId')) {
                    Get-EamRestoreChain -BackupArchiveRoot $parameters['BackupArchiveRoot'] -TargetBackupId $parameters['TargetBackupId']
                } else {
                    Get-EamRestoreChain -BackupArchiveRoot $parameters['BackupArchiveRoot']
                }
            )
            $record = $chain[$chain.Count - 1].Record
            $parameters['TargetBackupId'] = $record.backupId
            if ($configuration.job -eq 'PREPARE_ROLLBACK' -and $record.releasePackageSha256 -cne $request.expectedPackageSha256) {
                throw '恢复请求与备份关联制品不一致。'
            }
            $catalog = Assert-EamReleaseOrdinaryPath -Path $configuration.releaseCatalogRoot
            $parameters['ReleasePackagePath'] = Join-Path $catalog.FullName ($record.releasePackageSha256 + '.zip')
            $parameters['ExpectedReleaseSha256'] = $record.releasePackageSha256
            $parameters['ExpectedTaskIdentitySid'] = $sid
            $result = Invoke-EamIsolatedRestoreTest @parameters
            if ($configuration.job -eq 'PREPARE_ROLLBACK') {
                $resultPath = [IO.Path]::GetFullPath([string]$configuration.resultPath)
                $parent = Assert-EamReleaseOrdinaryPath -Path ([IO.Path]::GetDirectoryName($resultPath))
                if (Test-Path -LiteralPath $resultPath) { throw '旧恢复结果仍存在，拒绝覆盖。' }
                Assert-EamRestorePreparationResult -Result $result -ExpectedBackupId $record.backupId -ExpectedManifest $record.releaseManifest
                $bytes = [Text.Encoding]::UTF8.GetBytes((ConvertTo-Json $result -Depth 12))
                if ($bytes.Length -eq 0 -or $bytes.Length -gt 1048576) { throw '恢复结果超过1MiB读取预算。' }
                $stream = New-Object IO.FileStream($resultPath,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::Read)
                try {
                    $stream.Write($bytes,0,$bytes.Length); $stream.Flush($true)
                } finally { $stream.Dispose() }
                Set-EamServiceFileAcl -Path $resultPath -IdentitySid $sid -Rights Modify
            }
        }
        'FILES' { $null = Invoke-EamOnlineFileBackup @parameters }
        'DB_NAS' { $parameters['ExpectedTaskIdentitySid']=$sid; $null=Copy-EamDatabaseBackupsToNas @parameters }
        'HEALTH_MONITOR' {
            $parameters['ExpectedTaskIdentitySid']=$sid
            $monitor=Invoke-EamHealthMonitor @parameters
            if ($monitor.status -notin @('UP','SKIPPED_MAINTENANCE')) { throw '健康探针未通过或维护状态需人工处理。' }
        }
        'HOST_MONITOR' {
            $parameters['ExpectedTaskIdentitySid']=$sid
            $monitor=Invoke-EamHostMonitor @parameters
            if($monitor.alarmRequired) { throw '独立主机监测异常已保留在受保护状态。' }
        }
        'NAS_MONITOR' {
            $parameters['ExpectedTaskIdentitySid']=$sid
            $monitor=Invoke-EamNasMonitor @parameters
            if($monitor.alarmRequired) { throw 'NAS容量异常状态已保留。' }
        }
        'WAL_MONITOR' { $parameters['ExpectedTaskIdentitySid']=$sid; $null=Invoke-EamWalArchiveMonitor @parameters }
        'ARCHIVED_FILES' { $null = Invoke-EamArchivedFileBackup @parameters }
        'CLEANUP' { $null = Invoke-EamBackupRetention @parameters }
    }
    exit 0
} catch { [Console]::Error.WriteLine('低权运维任务失败，请检查受控状态与保留现场。'); exit 1 }
finally {
    if ($null -ne $scheduleRun) { $scheduleRun.Stream.Dispose() }
    [Environment]::SetEnvironmentVariable('PGPASSFILE',$priorPgpass,'Process')
    if ($null -ne $taskArchiveMutex) { $taskArchiveMutex.ReleaseMutex(); $taskArchiveMutex.Dispose() }
}
