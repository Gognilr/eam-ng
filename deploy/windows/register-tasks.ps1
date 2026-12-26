[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'High')]
param([Parameter(Mandatory = $true)][string]$InstallRoot,
      [Parameter(Mandatory = $true)][string]$TaskConfigurationsDirectory)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
# Q-641。嵌套模块的 -Force 会撤销已导出的命令。保留本次从固定路径加载的句柄，最后在入口作用域重新绑定。
$taskModules = @(
    Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'service-registration.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'common.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'service-acl.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'task-configuration.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'health-monitor.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'health-reminder.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'health-status-acl.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'host-monitor.psm1') -Force -PassThru
    Import-Module (Join-Path $PSScriptRoot 'nas-monitor.psm1') -Force -PassThru
)
foreach($taskModule in $taskModules){Import-Module -ModuleInfo $taskModule -Scope Local -ErrorAction Stop}
# Q-323：仅读取CIM原生字段并冻结标量；不在回读阶段重新构造时间。
function Get-EamScheduleFields {
    param([Parameter(Mandatory=$true)]$Instance,[Parameter(Mandatory=$true)][string[]]$Names)
    if($Instance -isnot [Microsoft.Management.Infrastructure.CimInstance]) { throw '任务调度对象不是原生CIM实例。' }
    $fields=@{}
    foreach($name in $Names) {
        $property=$Instance.CimInstanceProperties[$name]
        if($null -eq $property) { throw '任务调度必需字段缺失。' }
        $value=$property.Value
        if($null -ne $value -and $value -isnot [string] -and $value -isnot [bool] -and
            $value -isnot [byte] -and $value -isnot [uint16] -and $value -isnot [uint32] -and $value -isnot [uint64]) {
            throw '任务调度字段类型不受支持。'
        }
        $fields[$name]=@{ Type=[string]$property.CimType; Value=$value }
    }
    return $fields
}
function Get-EamScheduleSnapshot {
    param([Parameter(Mandatory=$true)]$Task)
    $settings=Get-EamScheduleFields -Instance $Task.Settings -Names @('Enabled','StartWhenAvailable','MultipleInstances','ExecutionTimeLimit','AllowDemandStart','AllowHardTerminate')
    $triggers=@(foreach($item in @($Task.Triggers | Where-Object { $null -ne $_ })) {
        if($item -isnot [Microsoft.Management.Infrastructure.CimInstance]) { throw '任务触发器不是原生CIM实例。' }
        $class=[string]$item.CimClass.CimClassName
        $names=@('Enabled','StartBoundary','EndBoundary','ExecutionTimeLimit','RandomDelay')
        switch -CaseSensitive ($class) {
            'MSFT_TaskDailyTrigger' { $names+='DaysInterval' }
            'MSFT_TaskWeeklyTrigger' { $names+=@('WeeksInterval','DaysOfWeek') }
            'MSFT_TaskTimeTrigger' { }
            default { throw '任务触发器类型不受支持。' }
        }
        $repetitionProperty=$item.CimInstanceProperties['Repetition']
        if($null -eq $repetitionProperty) { throw '任务触发器重复字段缺失。' }
        $repetition=$null
        if($null -ne $repetitionProperty.Value) {
            if([string]$repetitionProperty.Value.CimClass.CimClassName -cne 'MSFT_TaskRepetitionPattern') { throw '任务重复对象类型不受支持。' }
            $repetition=Get-EamScheduleFields -Instance $repetitionProperty.Value -Names @('Interval','Duration','StopAtDurationEnd')
        }
        @{ Class=$class; Fields=(Get-EamScheduleFields -Instance $item -Names $names); Repetition=$repetition }
    })
    return @{ Settings=$settings; Triggers=$triggers }
}
function Assert-EamScheduleFields {
    param([hashtable]$Expected,[hashtable]$Actual)
    if($Expected.Count -ne $Actual.Count) { throw '注册后任务调度字段集合不匹配。' }
    foreach($name in $Expected.Keys) {
        if(-not $Actual.ContainsKey($name) -or $Expected[$name].Type -cne $Actual[$name].Type) { throw '注册后任务调度字段类型不匹配。' }
        $left=$Expected[$name].Value; $right=$Actual[$name].Value
        if($name -in @('ExecutionTimeLimit','RandomDelay','Interval','Duration')) {
            # 不把空值提升为零/无限；合法非空ISO持续时间按语义比较。
            if([string]::IsNullOrEmpty([string]$left) -or [string]::IsNullOrEmpty([string]$right)) {
                if([string]$left -cne [string]$right) { throw '注册后任务持续时间缺失或变化。' }
            } elseif([Xml.XmlConvert]::ToTimeSpan([string]$left) -ne [Xml.XmlConvert]::ToTimeSpan([string]$right)) {
                throw '注册后任务持续时间不匹配。'
            }
        } elseif($left -cne $right) { throw '注册后任务调度字段不匹配。' }
    }
}
function Assert-EamScheduleSnapshot {
    param([hashtable]$Expected,[hashtable]$Actual)
    Assert-EamScheduleFields -Expected $Expected.Settings -Actual $Actual.Settings
    if($Expected.Triggers.Count -ne $Actual.Triggers.Count) { throw '注册后任务触发器数量不匹配。' }
    for($index=0;$index -lt $Expected.Triggers.Count;$index++) {
        $left=$Expected.Triggers[$index]; $right=$Actual.Triggers[$index]
        if($left.Class -cne $right.Class) { throw '注册后任务触发器类型不匹配。' }
        Assert-EamScheduleFields -Expected $left.Fields -Actual $right.Fields
        if(($null -eq $left.Repetition) -ne ($null -eq $right.Repetition)) { throw '注册后任务重复对象不匹配。' }
        if($null -ne $left.Repetition) { Assert-EamScheduleFields -Expected $left.Repetition -Actual $right.Repetition }
    }
}
try {
    $root = Assert-EamReleaseOrdinaryPath -Path $InstallRoot
    $configs = Assert-EamReleaseOrdinaryPath -Path $TaskConfigurationsDirectory
    $runner = Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'scripts\task-runner.ps1')
    if(-not $root.PSIsContainer -or -not $configs.PSIsContainer -or $runner.PSIsContainer) { throw '安装根/配置根必须为普通目录，固定runner必须为普通文件。' }
    $map = @{
        DB_FULL='EAM-FullBackup'; DB_INCR='EAM-UpgradeBackup'; FILES='EAM-FileBackup';
        ARCHIVED_FILES='EAM-ArchivedFiles'; CLEANUP='EAM-BackupCleanup';
        RESTORE_TEST='EAM-WeeklyRestore'; PREPARE_ROLLBACK='EAM-PrepareRollback'; DB_NAS='EAM-DatabaseNasSync'; WAL_MONITOR='EAM-WalMonitor'; HEALTH_MONITOR='EAM-HealthMonitor'; HOST_MONITOR='EAM-HostMonitor'; NAS_MONITOR='EAM-NasCapacityMonitor'
    }
    $validatedTasks = @{}
    foreach ($file in @(Get-ChildItem -LiteralPath $configs.FullName -File -Filter '*.json' -Force)) {
        $validated = Read-EamTaskConfiguration -Path $file.FullName
        $job = [string]$validated.Configuration.job
        if ($validatedTasks.ContainsKey($job)) { throw '同一任务类型有重复配置，拒绝注册。' }
        if (Get-ScheduledTask -TaskPath '\EAM\' -TaskName $map[$job] -ErrorAction SilentlyContinue) { throw '同名任务已经存在，预检拒绝覆盖。' }
        $validatedTasks[$job] = $validated
    }
    if ($validatedTasks.Count -eq 0) { throw '没有受保护的实际任务配置；样例不能注册。' }
    if ($validatedTasks.ContainsKey('CLEANUP')) {
        $cleanupSid = [string]$validatedTasks['CLEANUP'].Configuration.expectedIdentitySid
        foreach ($job in @('DB_NAS','FILES','ARCHIVED_FILES','NAS_MONITOR')) {
            if ($validatedTasks.ContainsKey($job) -and $validatedTasks[$job].Configuration.expectedIdentitySid -ceq $cleanupSid) { throw 'NAS 日常同步身份不能与有删除权限的清理身份共用。' }
        }
    }
    if ($validatedTasks.ContainsKey('HEALTH_MONITOR')) {
        $health=$validatedTasks['HEALTH_MONITOR']
        if ([IO.Path]::GetFullPath($health.Parameters['InstallRoot']) -ine $root.FullName) { throw '健康任务安装根不匹配。' }
        $null=Get-EamHealthReaderSid -InstallRoot $root.FullName -MonitorSid $health.Configuration.expectedIdentitySid
        if($health.Parameters.ContainsKey('ReminderConfigurationPath')) {
            $null=Read-EamHealthReminderConfiguration -Path $health.Parameters['ReminderConfigurationPath'] -ExpectedTaskIdentitySid $health.Configuration.expectedIdentitySid
        }
        foreach ($serviceName in @('EAM-Server','Caddy')) {
            $actualService=Get-CimInstance Win32_Service -Filter ("Name='"+$serviceName+"'") -ErrorAction Stop
            if ($null -eq $actualService) { throw '健康任务登记缺少实际服务身份。' }
            $actualSid=(New-Object Security.Principal.NTAccount($actualService.StartName)).Translate([Security.Principal.SecurityIdentifier]).Value
            if ($actualSid -ceq $health.Configuration.expectedIdentitySid) { throw '健康任务不能复用 EAM/Caddy 服务身份。' }
        }
        foreach ($other in $validatedTasks.Keys) {
            if ($other -ne 'HEALTH_MONITOR' -and $validatedTasks[$other].Configuration.expectedIdentitySid -ceq $health.Configuration.expectedIdentitySid) {
                throw '健康服务控制身份必须与备份/NAS/清理任务分离。'
            }
        }
    }
    if($validatedTasks.ContainsKey('HOST_MONITOR')) {
        $hostTask=$validatedTasks['HOST_MONITOR']
        if([IO.Path]::GetFullPath($hostTask.Parameters['InstallRoot']) -ine $root.FullName) { throw '独立主机任务安装根不匹配。' }
        $hostContext=Get-EamHostStatusContext -InstallRoot $root.FullName -MonitorSid $hostTask.Configuration.expectedIdentitySid -ReaderSid $hostTask.Parameters['ExpectedReaderIdentitySid']
        Assert-EamAdministrativeDirectoryAcl -Path $hostContext.StatusDirectory
        if(@(Get-ChildItem -LiteralPath $hostContext.StatusDirectory -Force | Select-Object -First 1).Count -ne 0) { throw '首次注册独立主机任务要求空状态目录，拒绝修改旧材料权限。' }
        foreach($other in $validatedTasks.Keys) {
            if($other -cne 'HOST_MONITOR' -and $validatedTasks[$other].Configuration.expectedIdentitySid -ceq $hostTask.Configuration.expectedIdentitySid) { throw '独立主机监测身份不得与其他任务共用。' }
        }
        foreach($serviceName in @('EAM-Server','Caddy')) {
            $service=Get-CimInstance Win32_Service -Filter ("Name='"+$serviceName+"'") -ErrorAction Stop
            if($null -ne $service) {
                $serviceSid=(New-Object Security.Principal.NTAccount($service.StartName)).Translate([Security.Principal.SecurityIdentifier]).Value
                if($serviceSid -ceq $hostTask.Configuration.expectedIdentitySid) { throw '独立主机监测不得复用已有服务身份。' }
            }
        }
        if($hostTask.Parameters.ContainsKey('ReminderConfigurationPath')) {
            $null=Read-EamHealthReminderConfiguration -Path $hostTask.Parameters['ReminderConfigurationPath'] -ExpectedTaskIdentitySid $hostTask.Configuration.expectedIdentitySid
        }
    }
    if($validatedTasks.ContainsKey('NAS_MONITOR')) {
        $nasTask=$validatedTasks['NAS_MONITOR']
        if([IO.Path]::GetFullPath($nasTask.Parameters['InstallRoot']) -ine $root.FullName) { throw 'NAS监测安装根不匹配。' }
        $null=Read-EamNasMonitorSourceConfiguration -Path $nasTask.Parameters['NasTaskConfigurationPath'] -IdentitySid $nasTask.Configuration.expectedIdentitySid -ExpectedSha256 $nasTask.Parameters['NasTaskConfigurationSha256']
        $nasContext=Get-EamHostStatusContext -InstallRoot $root.FullName -MonitorSid $nasTask.Configuration.expectedIdentitySid -ReaderSid $nasTask.Parameters['ExpectedReaderIdentitySid'] -StatusLeaf 'nas-status'
        Assert-EamAdministrativeDirectoryAcl -Path $nasContext.StatusDirectory
        if(@(Get-ChildItem -LiteralPath $nasContext.StatusDirectory -Force | Select-Object -First 1).Count -ne 0) { throw 'NAS首次注册必须为空保护目录，拒绝修改旧状态权限。' }
        foreach($other in @('HEALTH_MONITOR','HOST_MONITOR','CLEANUP')) {
            if($validatedTasks.ContainsKey($other) -and $validatedTasks[$other].Configuration.expectedIdentitySid -ceq $nasTask.Configuration.expectedIdentitySid) { throw 'NAS监测身份不得复用服务控制、独立主机或清理身份。' }
        }
        foreach($serviceName in @('EAM-Server','Caddy')) {
            $service=Get-CimInstance Win32_Service -Filter ("Name='"+$serviceName+"'") -ErrorAction Stop
            if($null -ne $service -and (New-Object Security.Principal.NTAccount($service.StartName)).Translate([Security.Principal.SecurityIdentifier]).Value -ceq $nasTask.Configuration.expectedIdentitySid) { throw 'NAS监测不得复用应用或代理服务身份。' }
        }
        if($nasTask.Parameters.ContainsKey('ReminderConfigurationPath')) {
            $null=Read-EamHealthReminderConfiguration -Path $nasTask.Parameters['ReminderConfigurationPath'] -ExpectedTaskIdentitySid $nasTask.Configuration.expectedIdentitySid
        }
    }
    if (-not $PSCmdlet.ShouldProcess($root.FullName,'注册经预检的独立低权计划任务，保持禁用状态')) { return }
    # Q-322：确认后先完整集合复核；不能用旧对象替代当前受保护文件。
    $currentFiles=@(Get-ChildItem -LiteralPath $configs.FullName -File -Filter '*.json' -Force)
    if($currentFiles.Count -ne $validatedTasks.Count) { throw '确认期间任务配置集合变化。' }
    $expectedPaths=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
    foreach($validated in $validatedTasks.Values) { $null=$expectedPaths.Add($validated.Path) }
    foreach($file in $currentFiles) {
        if(-not $expectedPaths.Contains($file.FullName)) { throw '确认期间任务配置路径变化。' }
    }
    foreach($validated in $validatedTasks.Values) {
        $null=Read-EamTaskConfiguration -Path $validated.Path -ExpectedJob $validated.Configuration.job `
            -ExpectedIdentitySid $validated.Configuration.expectedIdentitySid -ExpectedSnapshotSha256 $validated.SnapshotSha256
    }
    foreach ($validated in $validatedTasks.Values) {
        $fresh=Read-EamTaskConfiguration -Path $validated.Path -ExpectedJob $validated.Configuration.job `
            -ExpectedIdentitySid $validated.Configuration.expectedIdentitySid -ExpectedSnapshotSha256 $validated.SnapshotSha256
        $file = Assert-EamReleaseOrdinaryPath -Path $fresh.Path
        $config = $validated.Configuration
        if ($config.schemaVersion -ne 1 -or -not $map.ContainsKey([string]$config.job) -or
            $file.FullName -match '[\r\n\x22]' -or $runner.FullName -match '[\r\n\x22]') { throw '任务配置不受支持。' }
        if($config.job -ceq 'NAS_MONITOR') { $null=Read-EamNasMonitorSourceConfiguration -Path $validated.Parameters['NasTaskConfigurationPath'] -IdentitySid $config.expectedIdentitySid -ExpectedSha256 $validated.Parameters['NasTaskConfigurationSha256'] }
        $identity = Get-EamVerifiedServiceCredential -Account $config.account -LogonKind Batch
        if ($identity.Sid -ne $config.expectedIdentitySid) { throw '任务实际登录身份与配置不一致。' }
        $null=Read-EamTaskConfiguration -Path $validated.Path -ExpectedJob $config.job `
            -ExpectedIdentitySid $identity.Sid -ExpectedSnapshotSha256 $validated.SnapshotSha256
        Assert-EamPgpassFileAcl -Path $file.FullName -ExpectedTaskIdentitySid $identity.Sid
        Add-EamDirectoryReader -Path (Join-Path $root.FullName 'scripts') -IdentitySid $identity.Sid
        if ($config.job -eq 'HEALTH_MONITOR') {
            $readerSid=Get-EamHealthReaderSid -InstallRoot $root.FullName -MonitorSid $identity.Sid
            Set-EamHealthServiceControlGrant -IdentitySid $identity.Sid
            Set-EamServiceDirectoryAcl -Path (Join-Path $root.FullName 'maintenance-control') -IdentitySid $identity.Sid -Rights Modify
            Set-EamHealthStatusAcl -Path (Join-Path $root.FullName 'health-status') -MonitorSid $identity.Sid -ReaderSid $readerSid
            Add-EamDirectoryReader -Path (Join-Path $root.FullName 'ops-status') -IdentitySid $identity.Sid
        }
        if($config.job -ceq 'HOST_MONITOR') {
            $hostContext=Get-EamHostStatusContext -InstallRoot $root.FullName -MonitorSid $identity.Sid -ReaderSid $validated.Parameters['ExpectedReaderIdentitySid']
            Assert-EamAdministrativeDirectoryAcl -Path $hostContext.StatusDirectory
            if(@(Get-ChildItem -LiteralPath $hostContext.StatusDirectory -Force | Select-Object -First 1).Count -ne 0) { throw '确认期间独立主机状态目录变化，拒绝授予权限。' }
            Set-EamHealthStatusAcl -Path $hostContext.StatusDirectory -MonitorSid $identity.Sid -ReaderSid $hostContext.ReaderSid
            Assert-EamHealthStatusAcl -Path $hostContext.StatusDirectory -MonitorSid $identity.Sid -ReaderSid $hostContext.ReaderSid
        }
        if($config.job -ceq 'NAS_MONITOR') {
            $null=Read-EamNasMonitorSourceConfiguration -Path $validated.Parameters['NasTaskConfigurationPath'] -IdentitySid $identity.Sid -ExpectedSha256 $validated.Parameters['NasTaskConfigurationSha256']
            $nasContext=Get-EamHostStatusContext -InstallRoot $root.FullName -MonitorSid $identity.Sid -ReaderSid $validated.Parameters['ExpectedReaderIdentitySid'] -StatusLeaf 'nas-status'
            Assert-EamAdministrativeDirectoryAcl -Path $nasContext.StatusDirectory
            if(@(Get-ChildItem -LiteralPath $nasContext.StatusDirectory -Force | Select-Object -First 1).Count -ne 0) { throw '确认期间NAS保护状态目录变化。' }
            Set-EamHealthStatusAcl -Path $nasContext.StatusDirectory -MonitorSid $identity.Sid -ReaderSid $nasContext.ReaderSid
            Assert-EamHealthStatusAcl -Path $nasContext.StatusDirectory -MonitorSid $identity.Sid -ReaderSid $nasContext.ReaderSid
        }
        $name = $map[[string]$config.job]
        if (Get-ScheduledTask -TaskPath '\EAM\' -TaskName $name -ErrorAction SilentlyContinue) { throw '同名任务已经存在，拒绝覆盖。' }
        $scheduleArgument=''
        if($config.job -ceq 'DB_FULL'){
            # 现有触发器使用主机本地日历。偏移或夏令时不能保证北京时间时拒绝登记。
            if([TimeZoneInfo]::Local.BaseUtcOffset -ne [TimeSpan]::FromHours(8) -or [TimeZoneInfo]::Local.SupportsDaylightSavingTime -and [TimeZoneInfo]::Local.Id -ne 'China Standard Time'){throw '请核对全备触发器时区。'}
            $fullSchedule=New-EamFullScheduleToken -ObservedAt ([DateTimeOffset]::UtcNow)
            $first=[datetime]::ParseExact($fullSchedule.Substring(37),'yyyy-MM-dd',[Globalization.CultureInfo]::InvariantCulture).AddHours(1)
            $scheduleArgument=' -FullSchedule '+$fullSchedule
        }
        $action = New-ScheduledTaskAction -Execute (Join-Path $env:WINDIR 'System32\WindowsPowerShell\v1.0\powershell.exe') `
            -Argument ('-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + $runner.FullName + '" -ConfigurationPath "' + $file.FullName + '"' + $scheduleArgument)
        $trigger = switch ($config.job) {
            'DB_FULL' { New-ScheduledTaskTrigger -Daily -At $first }
            'FILES' { New-ScheduledTaskTrigger -Daily -At '03:00' }
            'DB_NAS' { New-ScheduledTaskTrigger -Daily -At '03:00' }
            'CLEANUP' { New-ScheduledTaskTrigger -Daily -At '04:00' }
            'RESTORE_TEST' { New-ScheduledTaskTrigger -Weekly -DaysOfWeek Wednesday -At '02:00' }
            'HEALTH_MONITOR' { New-ScheduledTaskTrigger -Once -At ([DateTime]::Now.AddMinutes(1)) -RepetitionInterval ([TimeSpan]::FromMinutes(5)) }
            'HOST_MONITOR' { New-ScheduledTaskTrigger -Once -At ([DateTime]::Now.AddMinutes(1)) -RepetitionInterval ([TimeSpan]::FromMinutes(5)) }
            'NAS_MONITOR' { New-ScheduledTaskTrigger -Once -At ([DateTime]::Now.AddMinutes(1)) -RepetitionInterval ([TimeSpan]::FromMinutes(5)) }
            'WAL_MONITOR' { New-ScheduledTaskTrigger -Once -At ([DateTime]::Now.AddMinutes(1)) -RepetitionInterval ([TimeSpan]::FromMinutes(10)) }
            default { $null }
        }
        $limit = if ($config.job -eq 'HEALTH_MONITOR') { [TimeSpan]::FromSeconds(2*$validated.Parameters['ServiceWaitSeconds']+3*$validated.Parameters['CheckTimeoutSeconds']+65) } elseif ($config.job -in @('WAL_MONITOR','HOST_MONITOR','NAS_MONITOR')) { [TimeSpan]::FromMinutes(2) } else { [TimeSpan]::FromHours(2) }
        $settings = New-ScheduledTaskSettingsSet -Disable -StartWhenAvailable -MultipleInstances IgnoreNew -ExecutionTimeLimit $limit -DisallowHardTerminate:$false
        $principal = New-ScheduledTaskPrincipal -UserId $identity.Account -LogonType Password -RunLevel Limited
        $taskArgs = @{ Action=$action; Settings=$settings; Principal=$principal }
        if ($null -ne $trigger) { $taskArgs['Trigger']=$trigger }
        $task = New-ScheduledTask @taskArgs
        $expectedSchedule=Get-EamScheduleSnapshot -Task $task
        $null=Read-EamTaskConfiguration -Path $validated.Path -ExpectedJob $config.job `
            -ExpectedIdentitySid $identity.Sid -ExpectedSnapshotSha256 $validated.SnapshotSha256
        # 调度器通过受保护 API 保存普通账号凭据；凭据不进入动作/进程参数/配置。
        $password = $identity.Credential.GetNetworkCredential().Password
        try { $null = Register-ScheduledTask -TaskPath '\EAM\' -TaskName $name -InputObject $task -User $identity.Account -Password $password -ErrorAction Stop }
        finally { $password=$null; $identity.Credential=$null }
        $actual = Get-ScheduledTask -TaskPath '\EAM\' -TaskName $name -ErrorAction Stop
        Assert-EamScheduleSnapshot -Expected $expectedSchedule -Actual (Get-EamScheduleSnapshot -Task $actual)
        if ([string]$actual.State -ne 'Disabled' -or [string]$actual.Principal.LogonType -ne 'Password' -or
            [string]$actual.Principal.RunLevel -ne 'Limited') { throw '注册后任务身份/禁用状态不匹配。' }
        if([string]$actual.TaskPath -cne '\EAM\' -or [string]$actual.TaskName -cne $name -or @($actual.Actions).Count -ne 1) { throw '注册后任务名称或动作集合不匹配。' }
        $actualUser=[string]$actual.Principal.UserId
        if([string]::IsNullOrWhiteSpace($actualUser)) { throw '注册后实际任务账号缺失。' }
        $actualSid=if($actualUser -match '^S-1-') {
            (New-Object Security.Principal.SecurityIdentifier($actualUser)).Value
        } else { (New-Object Security.Principal.NTAccount($actualUser)).Translate([Security.Principal.SecurityIdentifier]).Value }
        if($actualSid -cne $identity.Sid) { throw '注册后实际任务账号SID不匹配。' }
        $actualAction=@($actual.Actions)[0]
        if([string]$actualAction.Execute -ine [string]$action.Execute -or
            [string]$actualAction.Arguments -cne [string]$action.Arguments -or
            [string]$actualAction.WorkingDirectory -cne [string]$action.WorkingDirectory) { throw '注册后实际任务动作与固定入口不符。' }
        $null=Read-EamTaskConfiguration -Path $validated.Path -ExpectedJob $config.job `
            -ExpectedIdentitySid $identity.Sid -ExpectedSnapshotSha256 $validated.SnapshotSha256
        if($config.job -ceq 'DB_FULL'){
            Initialize-EamFullSchedule -StatusDirectory $validated.Parameters['StatusDirectory'] -TargetId $validated.Parameters['TargetId'] -ExpectedSid $identity.Sid -FullSchedule $fullSchedule
        }
    }
    Write-Output '低权任务已注册为禁用；只有 Server 2022 真实身份、无人登录和 NAS ACL 验收通过后才可启用。'
} catch { [Console]::Error.WriteLine('任务注册未完成；不回退到高权/S4U/交互登录，不覆盖既有任务。'); exit 1 }
