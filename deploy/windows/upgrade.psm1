Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'restore-test.psm1') -Force -Function Get-EamRestoreChain
Import-Module (Join-Path $PSScriptRoot 'upgrade-journal.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ops-session.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'upgrade-package.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'backup-association.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'common.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'service-acl.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'task-configuration.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'maintenance-lock.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-copy.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'deployment-code.psm1') -Force

function Publish-EamAppReleaseDescriptor {
    param([Parameter(Mandatory=$true)][string]$Path,
          [Parameter(Mandatory=$true)]$Distribution,
          [Parameter(Mandatory=$true)][Uri]$BaseUri)
    # 规格：08 / Q-376；HTTPS实际内容通过后才可继续维护完成链。
    $bytes=$null
    $digest=$null
    $sha=$null
    $stream=$null
    $reply=$null
    try {
        $text=ConvertTo-Json $Distribution
        if ($text.Length -eq 0 -or $text.Length -gt 1048576) { throw '发行描述为空或超过上限。' }
        $bytes=(New-Object Text.UTF8Encoding($false,$true)).GetBytes($text)
        if ($bytes.Length -eq 0 -or $bytes.Length -gt 1048576) { throw '发行描述字节超过上限。' }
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
        if ($actual.Length -ne $bytes.Length -or $actual.Sha256 -cne $expected) { throw '发行描述落盘内容不一致。' }
        $uri=New-Object Uri($BaseUri,'/downloads/app-release.json')
        $reply=Invoke-EamHttpsRequest -Uri $uri -MaximumBytes 1048576
        if ($reply.Status -ne 200 -or $reply.Bytes.LongLength -ne $bytes.LongLength) { throw '发行描述HTTPS状态或长度不一致。' }
        $actualDigest=$sha.ComputeHash($reply.Bytes)
        try {
            $actualHash=([BitConverter]::ToString($actualDigest)).Replace('-','').ToLowerInvariant()
            if ($actualHash -cne $expected) { throw '发行描述HTTPS内容与本次发布不一致。' }
        } finally { [Array]::Clear($actualDigest,0,$actualDigest.Length) }
    } finally {
        try { if ($null -ne $stream) { $stream.Dispose() } }
        finally {
            try { if ($null -ne $sha) { $sha.Dispose() } }
            finally {
                if ($null -ne $reply -and $null -ne $reply.Bytes) { [Array]::Clear($reply.Bytes,0,$reply.Bytes.Length) }
                if ($null -ne $digest) { [Array]::Clear($digest,0,$digest.Length) }
                if ($null -ne $bytes) { [Array]::Clear($bytes,0,$bytes.Length) }
            }
        }
    }
}
function Enter-EamMaintenanceMutex {
    param([Parameter(Mandatory = $true)][string]$InstallRoot)
    $root = (Assert-EamReleaseOrdinaryPath -Path $InstallRoot).FullName.TrimEnd('\').ToUpperInvariant()
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $key = ([BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($root)))).Replace('-','') }
    finally { $sha.Dispose() }
    $mutex = New-Object Threading.Mutex($false,('Global\EAM-Maintenance-' + $key))
    $acquired=$false
    try {
        if (-not $mutex.WaitOne(0)) { throw '本安装根已有升级或回滚在进行。' }
        $acquired=$true
        $lease = Enter-EamMaintenanceFileLease -InstallRoot $InstallRoot
        if ($null -eq $lease) { throw '健康检查/其他维护正在持有本安装根的共享锁。' }
        $handle = [pscustomobject]@{ Mutex=$mutex; FileLease=$lease; Released=$false }
        $handle | Add-Member -MemberType ScriptMethod -Name ReleaseMutex -Value {
            if (-not $this.Released) { $this.FileLease.Dispose(); $this.Mutex.ReleaseMutex(); $this.Released=$true }
        }
        $handle | Add-Member -MemberType ScriptMethod -Name Dispose -Value {
            if (-not $this.Released) { $this.ReleaseMutex() }; $this.Mutex.Dispose()
        }
        return $handle
    } catch [Threading.AbandonedMutexException] {
        # 遗弃时当前线程已获得锁；释放但不自动继续，先核对前次 journal/服务/目录。
        $mutex.ReleaseMutex(); $mutex.Dispose()
        throw '发现遗弃维护锁，必须先核对前次升级现场。'
    } catch { if ($acquired) { $mutex.ReleaseMutex() }; $mutex.Dispose(); throw }
}

function Assert-EamTaskReadback {
    param($Task,[string]$Name,[string]$Sid,[string]$ExpectedSid)
    if ($Sid -cne $ExpectedSid -or $Sid -cnotmatch '^S-1-5-21-\d+-\d+-\d+-\d+\z' -or
        [string]$Task.TaskName -cne $Name -or [string]$Task.TaskPath -cne '\EAM\' -or
        [string]$Task.Principal.RunLevel -cne 'Limited' -or [string]$Task.Principal.LogonType -cne 'Password' -or
        [string]$Task.State -cne 'Ready' -or @($Task.Actions).Count -ne 1 -or
        -not [string]::IsNullOrEmpty([string]$Task.Actions[0].WorkingDirectory)) {
        throw '运维任务身份、登录模式、动作或状态不符合契约。'
    }
}

function Assert-EamSameTaskInput {
    param($Expected,$Actual)
    if ($Expected.SnapshotSha256 -cnotmatch '^[a-f0-9]{64}\z' -or
        $Expected.SnapshotSha256 -cne $Actual.SnapshotSha256 -or
        -not [string]::Equals($Expected.Path,$Actual.Path,[StringComparison]::OrdinalIgnoreCase)) {
        throw '受控任务路径或配置已变更，需重新预检。'
    }
}

function Assert-EamTaskResult {
    param($Info,[datetime]$Previous,[datetime]$Observed)
    if ($Info.LastRunTime -isnot [datetime] -or $Info.LastRunTime -le $Previous -or
        $Info.LastRunTime -gt $Observed -or
        ($Info.LastTaskResult -isnot [uint32] -and $Info.LastTaskResult -isnot [int]) -or
        $Info.LastTaskResult -ne 0) {
        throw '低权运维任务失败或未取得本轮结果。'
    }
}

function Get-EamControlledTaskConfiguration {
    param([Parameter(Mandatory = $true)][string]$InstallRoot,
          [Parameter(Mandatory = $true)][ValidateSet('EAM-UpgradeBackup','EAM-PrepareRollback','EAM-WeeklyRestore')][string]$TaskName,
          [Parameter(Mandatory = $true)][string]$ExpectedIdentitySid)
    $task = Get-ScheduledTask -TaskPath '\EAM\' -TaskName $TaskName -ErrorAction Stop
    $principal = [string]$task.Principal.UserId
    $sid = if ($principal -match '^S-1-') {
        (New-Object Security.Principal.SecurityIdentifier($principal)).Value
    } else {
        (New-Object Security.Principal.NTAccount($principal)).Translate([Security.Principal.SecurityIdentifier]).Value
    }
    Assert-EamTaskReadback $task $TaskName $sid $ExpectedIdentitySid
    $action = $task.Actions[0]
    $powershell = Join-Path $env:WINDIR 'System32\WindowsPowerShell\v1.0\powershell.exe'
    if ($action.Execute -ine $powershell -or $action.Arguments -notmatch '^-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "([^"\r\n]+)" -ConfigurationPath "([^"\r\n]+)"$') {
        throw '运维任务动作不符合受控脚本契约。'
    }
    $runnerPath = $matches[1]; $configurationPath = $matches[2]
    $root = Assert-EamReleaseOrdinaryPath -Path $InstallRoot
    $runner = Assert-EamReleaseOrdinaryPath -Path $runnerPath
    if ($runner.PSIsContainer -or $runner.FullName -ine (Join-Path $root.FullName 'scripts\task-runner.ps1')) { throw '任务动作没有指向本安装根固定入口。' }
    $job = switch ($TaskName) { 'EAM-UpgradeBackup' { 'DB_INCR' }; 'EAM-PrepareRollback' { 'PREPARE_ROLLBACK' }; 'EAM-WeeklyRestore' { 'RESTORE_TEST' } }
    return Read-EamTaskConfiguration -Path $configurationPath -ExpectedJob $job -ExpectedIdentitySid $ExpectedIdentitySid
}

function Assert-EamRollbackDatabaseTarget {
    param([Parameter(Mandatory = $true)][string]$PostgresServiceName,
          [Parameter(Mandatory = $true)][string]$DataDirectory,
          [Parameter(Mandatory = $true)][string]$RestoreRoot,
          [Parameter(Mandatory = $true)][string]$RestoreTaskIdentitySid)
    if ($PostgresServiceName -notmatch '^[A-Za-z0-9_.-]+$') { throw '数据库服务名称无效。' }
    $data = Assert-EamReleaseOrdinaryPath -Path $DataDirectory
    $restore = Assert-EamReleaseOrdinaryPath -Path $RestoreRoot
    if (-not $data.PSIsContainer -or -not $restore.PSIsContainer -or $data.FullName -match '[\r\n\x22\x27]' -or
        [IO.Path]::GetPathRoot($data.FullName) -ine [IO.Path]::GetPathRoot($restore.FullName)) { throw '数据库与隔离恢复必须是同卷普通目录。' }
    $dataPrefix=$data.FullName.TrimEnd('\')+'\'; $restorePrefix=$restore.FullName.TrimEnd('\')+'\'
    if ($dataPrefix.StartsWith($restorePrefix,[StringComparison]::OrdinalIgnoreCase) -or
        $restorePrefix.StartsWith($dataPrefix,[StringComparison]::OrdinalIgnoreCase)) { throw '数据目录与恢复根不能包含彼此。' }
    Assert-EamServiceDirectoryAcl -Path $restore.FullName -IdentitySid $RestoreTaskIdentitySid -Rights Modify -IncludeChildren $false
    $pgService = Get-CimInstance Win32_Service -Filter ("Name='"+$PostgresServiceName+"'") -ErrorAction Stop
    if ($null -eq $pgService -or $pgService.PathName -notmatch '(?i)(?:^|\s)-D\s+(?:"([^"]+)"|([^\s]+))') { throw '数据库服务没有可核对的数据目录。' }
    $actual = if ($matches[1]) { $matches[1] } else { $matches[2] }
    if ([IO.Path]::GetFullPath($actual) -ine $data.FullName) { throw '实际数据库服务没有使用声明的数据目录。' }
}

function Write-EamUpgradeJournal {
    param([Parameter(Mandatory = $true)][string]$JournalPath,
          [Parameter(Mandatory = $true)][string]$Phase,
          [Parameter(Mandatory = $true)][object]$Context)
    # Q-307：保留导出接口；追加前验证整份阶段/上下文与同字节快照。
    Add-EamUpgradeJournalEntry -JournalPath $JournalPath -Phase $Phase -Context $Context
}

function Assert-EamNewerVersion {
    param([Parameter(Mandatory = $true)][string]$Current,
          [Parameter(Mandatory = $true)][string]$Target)
    # 发布脚本只接受正式三段语义版本；未知/预发布排序不猜测。
    if ($Current -notmatch '^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$' -or
        $Target -notmatch '^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$' -or
        [Version]$Target -le [Version]$Current) { throw '只允许已发布正式版本向更高版本升级。' }
}

function Invoke-EamControlledTask {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$InstallRoot,
          [Parameter(Mandatory = $true)][ValidateSet('EAM-UpgradeBackup','EAM-PrepareRollback','EAM-WeeklyRestore')][string]$TaskName,
          [Parameter(Mandatory = $true)][string]$ExpectedIdentitySid,
          [int]$TimeoutSeconds = 7200,
          [object]$ExpectedConfiguration)
    $initial = Get-EamControlledTaskConfiguration -InstallRoot $InstallRoot -TaskName $TaskName -ExpectedIdentitySid $ExpectedIdentitySid
    if ($PSBoundParameters.ContainsKey('ExpectedConfiguration')) {
        Assert-EamSameTaskInput $ExpectedConfiguration $initial
    }
    $previous = Get-ScheduledTaskInfo -TaskPath '\EAM\' -TaskName $TaskName -ErrorAction Stop
    if ($previous.LastRunTime -isnot [datetime] -or $previous.LastRunTime -gt [datetime]::Now) {
        throw '受控任务原始时间无效。'
    }
    $requested = [datetime]::Now
    Start-ScheduledTask -TaskPath '\EAM\' -TaskName $TaskName -ErrorAction Stop
    $deadline = [DateTimeOffset]::UtcNow.AddSeconds($TimeoutSeconds)
    while ([DateTimeOffset]::UtcNow -lt $deadline) {
        Start-Sleep -Seconds 2
        $info = Get-ScheduledTaskInfo -TaskPath '\EAM\' -TaskName $TaskName -ErrorAction Stop
        $state = Get-ScheduledTask -TaskPath '\EAM\' -TaskName $TaskName -ErrorAction Stop
        if ($info.LastRunTime -gt $previous.LastRunTime -and [string]$state.State -ne 'Running') {
            Assert-EamTaskResult $info $previous.LastRunTime ([datetime]::Now)
            # 任务计划程序的 LastRunTime 按秒返回。
            if ($info.LastRunTime -lt $requested.AddTicks(-($requested.Ticks % [TimeSpan]::TicksPerSecond))) {
                throw '受控任务结果不属于本次请求。'
            }
            $completed = Get-EamControlledTaskConfiguration -InstallRoot $InstallRoot -TaskName $TaskName -ExpectedIdentitySid $ExpectedIdentitySid
            Assert-EamSameTaskInput $initial $completed
            return $info.LastRunTime
        }
    }
    throw '低权运维任务超时，不能证明备份或恢复准备完成。'
}

function Get-EamFreshUpgradeBackup {
    param([Parameter(Mandatory = $true)][string]$BackupArchiveRoot,
          [Parameter(Mandatory = $true)][DateTimeOffset]$NotBefore,
          [Parameter(Mandatory = $true)][object]$CurrentManifest,
          [Parameter(Mandatory = $true)][string]$CurrentPackageSha256)
    $root = Assert-EamReleaseOrdinaryPath -Path (Join-Path $BackupArchiveRoot 'incr')
    $records = New-Object Collections.Generic.List[object]
    foreach ($directory in @(Get-ChildItem -LiteralPath $root.FullName -Directory -Force)) {
        if ($directory.Name -notmatch '^\d{8}-\d{4}-incr$') { continue }
        $record = Get-EamBackupAssociation -BackupDirectory $directory.FullName
        if ([DateTimeOffset]$record.startedAt -lt $NotBefore) { continue }
        if ($record.kind -ne 'DB_INCR' -or $record.releasePackageSha256 -cne $CurrentPackageSha256 -or
            $record.migrationManifestSha256 -cne (Get-EamManifestHash -Manifest $CurrentManifest)) {
            throw '升级前备份与旧版本受信制品不匹配。'
        }
        $records.Add($record)
    }
    if ($records.Count -ne 1) { throw '本次升级未取得唯一有效增量恢复点。' }
    return $records[0]
}

function New-EamPreparedApp {
    param([Parameter(Mandatory = $true)][string]$CurrentApp,
          [Parameter(Mandatory = $true)][string]$ReleaseRoot,
          [Parameter(Mandatory = $true)][string]$StagingDirectory,
          [Parameter(Mandatory = $true)][object[]]$VerifiedFiles)
    $old = Assert-EamReleaseOrdinaryPath -Path $CurrentApp
    $source = Assert-EamReleaseOrdinaryPath -Path (Join-Path $ReleaseRoot 'app')
    $stage = Assert-EamReleaseOrdinaryPath -Path $StagingDirectory
    foreach ($root in @($old, $source)) {
        $null = @(Get-EamOrdinaryTree -Path $root.FullName)
    }
    $destination = Join-Path $stage.FullName ('prepared-app-' + [Guid]::NewGuid().ToString('N'))
    $hashes=Get-EamVerifiedCopyHashes -ReleaseRoot $ReleaseRoot -Files $VerifiedFiles
    $budget=@{MemberCount=0; TotalBytes=[long]0}
    foreach ($name in @('eam-service.exe','eam-service.xml','caddy.exe','caddy-service.exe','caddy-service.xml','chromium')) {
        if(Test-Path -LiteralPath (Join-Path $source.FullName $name)) { throw '新包覆盖了需独立保留的运行组件。' }
    }
    Copy-EamOrdinaryPath -SourcePath $source.FullName -DestinationPath $destination -Budget $budget -ExpectedHashes $hashes
    foreach ($name in @('eam-service.exe','eam-service.xml','caddy.exe','caddy-service.exe','caddy-service.xml','chromium')) {
        $path = Join-Path $old.FullName $name
        if (Test-Path -LiteralPath $path) {
            if (Test-Path -LiteralPath (Join-Path $destination $name)) { throw '新包覆盖了需独立保留的运行组件。' }
            Copy-EamOrdinaryPath -SourcePath $path -DestinationPath (Join-Path $destination $name) -Budget $budget
        }
    }
    return $destination
}

function Invoke-EamUpgrade {
    [CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'High')]
    param([Parameter(Mandatory = $true)][Uri]$BaseUri,
          [Parameter(Mandatory = $true)][string]$InstallRoot,
          [Parameter(Mandatory = $true)][string]$PackagePath,
          [Parameter(Mandatory = $true)][string]$ExpectedSha256,
          [Parameter(Mandatory = $true)][string]$CurrentPackagePath,
          [Parameter(Mandatory = $true)][string]$CurrentPackageSha256,
          [Parameter(Mandatory = $true)][string]$StagingDirectory,
          [Parameter(Mandatory = $true)][string]$BackupArchiveRoot,
          [Parameter(Mandatory = $true)][string]$BackupTaskIdentitySid,
          [Parameter(Mandatory = $true)][string]$RollbackParametersPath,
          [Parameter(Mandatory = $true)][string]$Title,
          [Parameter(Mandatory = $true)][DateTimeOffset]$PlannedStartAt,
          [Parameter(Mandatory = $true)][DateTimeOffset]$ExpectedEndAt,
          [Parameter(Mandatory = $true)][string]$ExpectedImpact,
          [Parameter(Mandatory = $true)][string]$SecurityNote)
    if($WhatIfPreference) {
        $null=$PSCmdlet.ShouldProcess($InstallRoot,'仅预览升级参数；未校验制品、身份或实际环境，不计验收')
        return
    }
    $os = Get-CimInstance Win32_OperatingSystem -ErrorAction Stop
    Assert-EamSupportedHost -ProductType ([int]$os.ProductType) -BuildNumber ([int]$os.BuildNumber)
    $root = Assert-EamReleaseOrdinaryPath -Path $InstallRoot
    $maintenanceMutex = Enter-EamMaintenanceMutex -InstallRoot $root.FullName
    try {
    $rollbackFile = Assert-EamReleaseOrdinaryPath -Path $RollbackParametersPath
    if ($rollbackFile.PSIsContainer -or $rollbackFile.Length -gt 65536) { throw '回滚参数文件无效。' }
    $rollbackSnapshot=Read-EamOrdinaryMetadataSnapshot -Path $rollbackFile.FullName -MaximumBytes 65536
    if(-not $rollbackSnapshot.Text.TrimStart().StartsWith('{')) { throw '回滚参数JSON根必须为对象。' }
    $rollbackDocument=ConvertFrom-EamMetadataJsonObject -Text $rollbackSnapshot.Text
    if($rollbackDocument -isnot [pscustomobject]) { throw '回滚参数JSON根必须为对象。' }
    $rollbackParameters = @{}
    $rollbackKeys = @('BackupArchiveRoot','RestoreRoot','RestoreRequestPath','RestoreResultPath','RestoreTaskIdentitySid','PostgresServiceName','DataDirectory')
    foreach ($property in $rollbackDocument.PSObject.Properties) {
        if ($rollbackKeys -notcontains $property.Name -or [string]::IsNullOrWhiteSpace([string]$property.Value)) { throw '回滚参数缺失或包含未知字段。' }
        $rollbackParameters[$property.Name] = [string]$property.Value
    }
    if ($rollbackParameters.Count -ne $rollbackKeys.Count) { throw '自动回滚参数不完整，拒绝开始升级。' }
    Assert-EamRollbackDatabaseTarget -PostgresServiceName $rollbackParameters['PostgresServiceName'] -DataDirectory $rollbackParameters['DataDirectory'] -RestoreRoot $rollbackParameters['RestoreRoot'] -RestoreTaskIdentitySid $rollbackParameters['RestoreTaskIdentitySid']
    foreach ($key in @('RestoreRequestPath','RestoreResultPath')) {
        $path = [IO.Path]::GetFullPath($rollbackParameters[$key])
        $null = Assert-EamReleaseOrdinaryPath -Path ([IO.Path]::GetDirectoryName($path))
        if (Test-Path -LiteralPath $path) { throw '前次恢复请求/结果仍存在，拒绝开始新升级。' }
    }
    $app = Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'app')
    $previousPath = Join-Path $root.FullName 'app.prev'
    if (Test-Path -LiteralPath $previousPath) { throw 'app.prev 已存在，必须先人工归档，禁止覆盖。' }
    $package = Expand-EamVerifiedReleasePackage -PackagePath $PackagePath -StagingDirectory $StagingDirectory -ExpectedSha256 $ExpectedSha256
    $target = Get-EamVerifiedReleaseManifest -ReleaseRoot $package.RootPath
    $apk = Assert-EamReleaseOrdinaryPath -Path (Join-Path $package.RootPath ('apk\eam-' + $target.artifactVersion + '.apk'))
    if ($apk.PSIsContainer -or $apk.Length -le 0 -or $apk.Length -gt 268435456) { throw '真实 APK 制品缺失或超过完整HTTPS验收上限，拒绝进入升级维护。' }
    $packageHashes=Get-EamVerifiedCopyHashes -ReleaseRoot $package.RootPath -Files $package.Files
    if (-not $packageHashes.ContainsKey($apk.FullName)) { throw 'APK不在已验证发布包文件清单中。' }
    $apkHash=([string]$packageHashes[$apk.FullName]).ToLowerInvariant()
    $apkLength=[long]$apk.Length
    if ((Get-FileHash -LiteralPath $apk.FullName -Algorithm SHA256).Hash.ToLowerInvariant() -cne $apkHash) { throw 'APK与已验证发布包摘要不一致。' }
    $oldPackage = Expand-EamVerifiedReleasePackage -PackagePath $CurrentPackagePath -StagingDirectory $StagingDirectory -ExpectedSha256 $CurrentPackageSha256
    $current = Get-EamVerifiedReleaseManifest -ReleaseRoot $oldPackage.RootPath
    # Q-304：原边界只替换app；实际脚本必须同时符合旧/目标受信包，不隐式升级scripts。
    $currentCode=Get-EamDeploymentCodeSnapshot -Files $oldPackage.Files
    $targetCode=Get-EamDeploymentCodeSnapshot -Files $package.Files
    foreach($codeDirectory in @($PSScriptRoot,(Join-Path $root.FullName 'scripts'))) {
        $null=Assert-EamDeploymentCodeDirectory -Path $codeDirectory -Snapshot $currentCode
        $null=Assert-EamDeploymentCodeDirectory -Path $codeDirectory -Snapshot $targetCode
    }
    if ((Get-FileHash -LiteralPath (Join-Path $app.FullName 'eam.jar') -Algorithm SHA256).Hash.ToLowerInvariant() -cne $current.jarSha256) {
        throw '已安装 JAR 与旧版本受信制品不匹配。'
    }
    Assert-EamNewerVersion -Current $current.artifactVersion -Target $target.artifactVersion
    $backupTask = Get-EamControlledTaskConfiguration -InstallRoot $root.FullName -TaskName 'EAM-UpgradeBackup' -ExpectedIdentitySid $BackupTaskIdentitySid
    if ([IO.Path]::GetFullPath($backupTask.Configuration.backupArchiveRoot) -ine [IO.Path]::GetFullPath($BackupArchiveRoot) -or
        $backupTask.Parameters['ExpectedReleaseSha256'] -ine $oldPackage.Sha256 -or
        [IO.Path]::GetFullPath($backupTask.Parameters['InstalledJarPath']) -ine (Join-Path $app.FullName 'eam.jar')) { throw '升级备份任务没有绑定当前安装根/制品/归档根。' }
    $restoreTask = Get-EamControlledTaskConfiguration -InstallRoot $root.FullName -TaskName 'EAM-PrepareRollback' -ExpectedIdentitySid $rollbackParameters['RestoreTaskIdentitySid']
    Assert-EamCatalogArchive -CatalogRoot $restoreTask.Configuration.releaseCatalogRoot -ExpectedSha256 $oldPackage.Sha256
    foreach ($pair in @(@('requestPath','RestoreRequestPath'),@('resultPath','RestoreResultPath'))) {
        if ([IO.Path]::GetFullPath($restoreTask.Configuration.($pair[0])) -ine [IO.Path]::GetFullPath($rollbackParameters[$pair[1]])) { throw '回滚任务请求/结果路径与编排不符。' }
    }
    foreach ($key in @('BackupArchiveRoot','RestoreRoot')) {
        if ([IO.Path]::GetFullPath($restoreTask.Parameters[$key]) -ine [IO.Path]::GetFullPath($rollbackParameters[$key])) { throw '回滚任务恢复根或备份根与编排不符。' }
    }
    if ([IO.Path]::GetFullPath($BackupArchiveRoot) -ine [IO.Path]::GetFullPath($rollbackParameters['BackupArchiveRoot'])) { throw '备份和回滚必须使用同一归档根。' }
    $service = Get-CimInstance Win32_Service -Filter "Name='EAM-Server'" -ErrorAction Stop
    $wrapper = Join-Path $app.FullName 'eam-service.exe'
    if ($null -eq $service -or $service.State -ne 'Running' -or
        $service.PathName.Trim('"') -ine $wrapper -or $service.StartName -in @('LocalSystem','NT AUTHORITY\SYSTEM')) {
        throw '实际 EAM 服务路径、运行状态或身份不符合部署契约。'
    }
    $session = New-EamOpsSession -InstallRoot $root.FullName -BaseUri $BaseUri -RequireMinimumAppVersionPermission:($null -ne $target.minimumAppVersion)
    if ($null -ne $target.minimumAppVersion) {
        $minimum = Invoke-EamOpsRequest -Session $session -Path '/api/v1/ops/maintenance-notices/min-app-version'
        Assert-EamMinimumAppVersionResponse -Response $minimum
        $currentParts = $minimum.value.Split('.')
        $targetParts = $target.minimumAppVersion.Split('.')
        for ($index = 0; $index -lt 3; $index++) {
            $left = $currentParts[$index].TrimStart('0')
            $right = $targetParts[$index].TrimStart('0')
            $order = $right.Length.CompareTo($left.Length)
            if ($order -eq 0) { $order = [string]::CompareOrdinal($right, $left) }
            if ($order -lt 0) { throw '最低 App 版本不可降低，拒绝公告与停服。' }
            if ($order -gt 0) { break }
        }
    }
    Assert-EamUpgradeRuntime -Session $session -Manifest $current
    Assert-EamWebRelease -Session $session -ReleaseRoot $oldPackage.RootPath
    if (-not $PSCmdlet.ShouldProcess($root.FullName, '按已核对制品执行准备复制与维护升级，并在失败时按固定参数回滚')) { return }
    $prepared = New-EamPreparedApp -CurrentApp $app.FullName -ReleaseRoot $package.RootPath -StagingDirectory $root.FullName -VerifiedFiles $package.Files
    $eamSid = (New-Object Security.Principal.NTAccount($service.StartName)).Translate([Security.Principal.SecurityIdentifier]).Value
    $caddy = Get-CimInstance Win32_Service -Filter "Name='Caddy'" -ErrorAction Stop
    if ($null -eq $caddy) { throw '缺少实际 Caddy 服务身份。' }
    $caddySid = (New-Object Security.Principal.NTAccount($caddy.StartName)).Translate([Security.Principal.SecurityIdentifier]).Value
    if ($eamSid -eq $caddySid) { throw 'EAM 与 Caddy 不得共用服务身份。' }
    Set-EamServiceDirectoryAcl -Path $prepared -IdentitySid $eamSid -Rights ReadAndExecute
    Set-EamServiceDirectoryAcl -Path (Join-Path $prepared 'web') -IdentitySid $caddySid -Rights ReadAndExecute
    foreach ($caddyFile in @('caddy.exe','caddy-service.exe','caddy-service.xml')) {
        $caddyPath = Join-Path $prepared $caddyFile
        if (Test-Path -LiteralPath $caddyPath) { Set-EamServiceFileAcl -Path $caddyPath -IdentitySid $caddySid -Rights ReadAndExecute }
    }
    $statusRoot = Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'ops-status')
    $journal = Join-Path $statusRoot.FullName ('upgrade-' + [Guid]::NewGuid().ToString('N') + '.jsonl')
    $context = [ordered]@{ currentVersion=$current.artifactVersion; targetVersion=$target.artifactVersion; noticeId=$null; backupId=$null }
    $phase = 'PRECHECKED'
    Write-EamUpgradeJournal -JournalPath $journal -Phase $phase -Context $context
    try {
        $published = Invoke-EamOpsRequest -Session $session -Method POST -Path '/api/v1/ops/maintenance-notices' -Body @{
            title=$Title; plannedStartAt=$PlannedStartAt.ToString('o'); expectedEndAt=$ExpectedEndAt.ToString('o'); expectedImpact=$ExpectedImpact; securityNote=$SecurityNote
        }
        Assert-EamMaintenanceCreateResponse -Response $published
        $readback = Get-EamCurrentMaintenanceNotice -Session $session
        if ($null -eq $readback) { throw '维护公告回读为空。' }
        Assert-EamMaintenanceNotice -Notice $readback -ExpectedId $published.notice.id -ExpectedStatus ACTIVE
        $readbackStarted=$readback.PSObject.Properties['startedAt']
        if ($readback.version -ne $published.notice.version -or ($null -ne $readbackStarted -and $null -ne $readbackStarted.Value)) {
            throw '维护公告回读版本或开始状态不一致。'
        }
        $context.noticeId = [string]$published.notice.id
        $phase = 'NOTICE_VERIFIED'
        Write-EamUpgradeJournal -JournalPath $journal -Phase $phase -Context $context
        $waitUntil = [DateTimeOffset]::UtcNow.AddMinutes([int]$published.waitMinutes)
        if ($PlannedStartAt -gt $waitUntil) { $waitUntil = $PlannedStartAt }
        while ([DateTimeOffset]::UtcNow -lt $waitUntil) { Start-Sleep -Seconds 1 }
        $notice = Invoke-EamOpsRequest -Session $session -Method POST -Path ('/api/v1/ops/maintenance-notices/' + $context.noticeId + '/actions/start') -Body @{version=$published.notice.version}
        Assert-EamMaintenanceNotice -Notice $notice -ExpectedId $context.noticeId -ExpectedStatus ACTIVE -RequireStarted
        if ([long]$notice.version -ne ([long]$published.notice.version + 1)) { throw '维护开始回执版本不一致。' }
        $phase = 'GATE_CLOSED'
        Write-EamUpgradeJournal -JournalPath $journal -Phase $phase -Context $context
        Stop-Service -Name 'EAM-Server' -ErrorAction Stop
        (Get-Service -Name 'EAM-Server').WaitForStatus('Stopped', [TimeSpan]::FromMinutes(2))
        $phase = 'STOPPED'
        Write-EamUpgradeJournal -JournalPath $journal -Phase $phase -Context $context
        $backupStart = [DateTimeOffset]::UtcNow
        $null = Invoke-EamControlledTask -ExpectedConfiguration $backupTask -InstallRoot $root.FullName -TaskName 'EAM-UpgradeBackup' -ExpectedIdentitySid $BackupTaskIdentitySid
        $backup = Get-EamFreshUpgradeBackup -BackupArchiveRoot $BackupArchiveRoot -NotBefore $backupStart -CurrentManifest $current -CurrentPackageSha256 $oldPackage.Sha256
        $preparedRestore = Get-EamControlledTaskConfiguration -InstallRoot $root.FullName -TaskName 'EAM-PrepareRollback' -ExpectedIdentitySid $rollbackParameters['RestoreTaskIdentitySid']
        Assert-EamSameTaskInput $restoreTask $preparedRestore
        Assert-EamCatalogArchive -CatalogRoot $preparedRestore.Configuration.releaseCatalogRoot -ExpectedSha256 $oldPackage.Sha256
        $chain = @(Get-EamRestoreChain -BackupArchiveRoot $BackupArchiveRoot -TargetBackupId $backup.backupId)
        if ($chain.Count -lt 2 -or $chain[0].Record.kind -cne 'DB_FULL' -or
            $chain[-1].Record.backupId -cne $backup.backupId -or
            $chain[-1].Record.backupManifestSha256 -cne $backup.backupManifestSha256 -or
            $chain[-1].Record.releasePackageSha256 -cne $oldPackage.Sha256 -or
            $chain[-1].Record.migrationManifestSha256 -cne $backup.migrationManifestSha256) {
            throw '不能从本次升级增量回溯到同一份可用恢复链。'
        }
        $context.backupId = $backup.backupId
        $phase = 'BACKUP_VERIFIED'
        Write-EamUpgradeJournal -JournalPath $journal -Phase $phase -Context $context
        # 源和目标已限定为同一明确安装根；不覆盖、不删除原程序。
        Move-Item -LiteralPath $app.FullName -Destination $previousPath -ErrorAction Stop
        Move-Item -LiteralPath $prepared -Destination (Join-Path $root.FullName 'app') -ErrorAction Stop
        $phase = 'REPLACED'
        Write-EamUpgradeJournal -JournalPath $journal -Phase $phase -Context $context
        # 在调用 Start-Service 前持久化未知迁移阶段，启动失败也不能声称 DB 没改变。
        $phase = 'MIGRATION_POSSIBLE'
        Write-EamUpgradeJournal -JournalPath $journal -Phase $phase -Context $context
        Start-Service -Name 'EAM-Server' -ErrorAction Stop
        (Get-Service -Name 'EAM-Server').WaitForStatus('Running', [TimeSpan]::FromMinutes(2))
        $session = New-EamOpsSession -InstallRoot $root.FullName -BaseUri $BaseUri -ExpectedUserId $session.UserId -RequireMinimumAppVersionPermission:($null -ne $target.minimumAppVersion)
        Assert-EamUpgradeRuntime -Session $session -Manifest $target
        Assert-EamWebRelease -Session $session -ReleaseRoot $package.RootPath
        $active = Get-EamCurrentMaintenanceNotice -Session $session
        if ($null -eq $active) { throw '重启后维护封锁状态为空。' }
        Assert-EamMaintenanceNotice -Notice $active -ExpectedId $context.noticeId -ExpectedStatus ACTIVE -RequireStarted
        $phase = 'RUNTIME_VERIFIED'
        Write-EamUpgradeJournal -JournalPath $journal -Phase $phase -Context $context
        $downloadRoot = Join-Path $root.FullName 'app\web\downloads'
        if (-not (Test-Path -LiteralPath $downloadRoot -ErrorAction Stop)) { $null=New-EamExclusiveDirectory -Path $downloadRoot }
        $downloads=Assert-EamReleaseOrdinaryPath -Path $downloadRoot
        if (-not $downloads.PSIsContainer) { throw 'APK下载根必须为普通目录。' }
        $apkDestination = Join-Path $downloadRoot $apk.Name
        if (Test-Path -LiteralPath $apkDestination) { throw 'APK 下载目标已存在，拒绝覆盖。' }
        $apkCopyBudget=@{MemberCount=0; TotalBytes=[long]0}
        Copy-EamOrdinaryPath -SourcePath $apk.FullName -DestinationPath $apkDestination -Budget $apkCopyBudget -ExpectedHashes $packageHashes
        $apkUri = New-Object Uri($BaseUri, ('/downloads/' + $apk.Name))
        $apkReply = Invoke-EamHttpsRequest -Uri $apkUri -MaximumBytes 268435456
        try {
            $sha = [Security.Cryptography.SHA256]::Create()
            try { $actualHash = ([BitConverter]::ToString($sha.ComputeHash($apkReply.Bytes))).Replace('-', '').ToLowerInvariant() } finally { $sha.Dispose() }
            if ($apkReply.Status -ne 200 -or $apkReply.Bytes.LongLength -ne $apkLength -or $actualHash -cne $apkHash) { throw 'APK HTTPS 下载验收失败。' }
        } finally { [Array]::Clear($apkReply.Bytes, 0, $apkReply.Bytes.Length) }
        $distribution = [ordered]@{ latestAppVersion=$target.artifactVersion; apkUrl=$apkUri.AbsoluteUri; apkSha256=$apkHash }
        $descriptor = Join-Path $downloadRoot 'app-release.json'
        if (Test-Path -LiteralPath $descriptor) { throw '发行描述已存在，拒绝覆盖未确认来源。' }
        Publish-EamAppReleaseDescriptor -Path $descriptor -Distribution $distribution -BaseUri $BaseUri
        if ($null -ne $target.minimumAppVersion) {
            $parameter = Invoke-EamOpsRequest -Session $session -Method POST -Path ('/api/v1/ops/maintenance-notices/' + $active.id + '/actions/min-app-version') -Body @{
                version=$active.version; minimumAppVersion=$target.minimumAppVersion
            }
            Assert-EamMinimumAppVersionParameter -Response $parameter -ExpectedVersion $target.minimumAppVersion
            $previousNoticeVersion=$active.version
            $active = Get-EamCurrentMaintenanceNotice -Session $session
            if ($null -eq $active) { throw '最低版本动作后的维护状态为空。' }
            Assert-EamMaintenanceNotice -Notice $active -ExpectedId $context.noticeId -ExpectedStatus ACTIVE -RequireStarted
            if ([long]$active.version -ne ([long]$previousNoticeVersion + 1)) { throw '最低App版本动作后的维护版本不一致。' }
            $minimumReadback=Invoke-EamOpsRequest -Session $session -Path '/api/v1/ops/maintenance-notices/min-app-version'
            Assert-EamMinimumAppVersionResponse -Response $minimumReadback
            if ($minimumReadback.value -cne $target.minimumAppVersion) { throw '最低App版本实际参数回读不一致。' }
        }
        $phase = 'APK_VERIFIED'
        Write-EamUpgradeJournal -JournalPath $journal -Phase $phase -Context $context
        # Q-307：请求响应丢失也可能已开放业务，发送前记录不确定性，禁止自动恢复旧备份。
        $phase = 'COMPLETION_POSSIBLE'
        Write-EamUpgradeJournal -JournalPath $journal -Phase $phase -Context $context
        $completed = Invoke-EamOpsRequest -Session $session -Method POST -Path ('/api/v1/ops/maintenance-notices/' + $active.id + '/actions/complete') -Body @{version=$active.version}
        Assert-EamMaintenanceNotice -Notice $completed -ExpectedId $active.id -ExpectedStatus COMPLETED -RequireStarted
        if ([long]$completed.version -ne ([long]$active.version + 1)) { throw '维护完成回执版本不一致。' }
        if ($null -ne (Get-EamCurrentMaintenanceNotice -Session $session)) { throw '维护退出回读仍有活动公告，完成状态不可确认。' }
        $phase = 'COMPLETED'
        Write-EamUpgradeJournal -JournalPath $journal -Phase $phase -Context $context
        return [pscustomobject]@{ Completed=$true; Version=$target.artifactVersion; JournalPath=$journal }
    } catch {
        Write-EamUpgradeJournal -JournalPath $journal -Phase ('FAILED_' + $phase) -Context $context
        if ($phase -in @('STOPPED','BACKUP_VERIFIED','REPLACED','MIGRATION_POSSIBLE','RUNTIME_VERIFIED','APK_VERIFIED')) {
            $rollbackParameters['BaseUri']=$BaseUri
            $rollbackParameters['InstallRoot']=$root.FullName
            $rollbackParameters['JournalPath']=$journal
            $rollbackParameters['CurrentPackagePath']=$CurrentPackagePath
            $rollbackParameters['CurrentPackageSha256']=$CurrentPackageSha256
            $rollbackParameters['StagingDirectory']=$StagingDirectory
            # Q-362：同会话脚本文本/全局退出码不是本次回滚终态证明。
            try {
                $null = & (Join-Path $PSScriptRoot 'rollback.ps1') @rollbackParameters -Confirm:$false
                $rollbackState=Read-EamUpgradeJournal -Path $journal -StatusDirectory (Join-Path $root.FullName 'ops-status')
                if($rollbackState.LastPhase -cne 'ROLLED_BACK' -or $rollbackState.Terminal -isnot [bool] -or -not $rollbackState.Terminal){throw '本次自动回滚终态未确认。'}
                foreach($key in @('currentVersion','targetVersion','noticeId','backupId')) {
                    if($rollbackState.Context.$key -cne $context[$key]){throw '自动回滚上下文不一致。'}
                }
            } catch { Write-Warning '自动回滚结果未能确认；保留目录与日志，交人工核对维护状态。' }
        }
        throw '升级未完成；以 journal 和实际公告确认回滚结果，状态不明时保持维护封锁。'
    } finally {
        if ($null -ne $session) { $session.Csrf = $null; $session.Cookies = $null }
    }
    } finally { $maintenanceMutex.ReleaseMutex(); $maintenanceMutex.Dispose() }
}

Export-ModuleMember -Function Invoke-EamUpgrade, Invoke-EamControlledTask, Get-EamControlledTaskConfiguration, Assert-EamRollbackDatabaseTarget, Enter-EamMaintenanceMutex, Write-EamUpgradeJournal, Assert-EamNewerVersion
