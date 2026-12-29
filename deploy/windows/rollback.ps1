[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'High')]
param(
    [Parameter(Mandatory = $true)][Uri]$BaseUri,
    [Parameter(Mandatory = $true)][string]$InstallRoot,
    [Parameter(Mandatory = $true)][string]$JournalPath,
    [Parameter(Mandatory = $true)][string]$CurrentPackagePath,
    [Parameter(Mandatory = $true)][string]$CurrentPackageSha256,
    [Parameter(Mandatory = $true)][string]$StagingDirectory,
    [Parameter(Mandatory = $true)][string]$BackupArchiveRoot,
    [Parameter(Mandatory = $true)][string]$RestoreRoot,
    [Parameter(Mandatory = $true)][string]$RestoreRequestPath,
    [Parameter(Mandatory = $true)][string]$RestoreResultPath,
    [Parameter(Mandatory = $true)][string]$RestoreTaskIdentitySid,
    [Parameter(Mandatory = $true)][string]$PostgresServiceName,
    [Parameter(Mandatory = $true)][string]$DataDirectory
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'upgrade-journal.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
if($WhatIfPreference) {
    $null=$PSCmdlet.ShouldProcess($InstallRoot,'仅预览回滚参数；未校验制品、身份或实际环境，不计验收')
    return
}
Import-Module (Join-Path $PSScriptRoot 'upgrade.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'deployment-code.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ops-session.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'upgrade-package.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'backup-association.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'restore-test.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'service-acl.psm1') -Force

function Write-EamRollbackPreparationRequest {
    param([Parameter(Mandatory=$true)][string]$Path,
          [Parameter(Mandatory=$true)]$Request,
          [Parameter(Mandatory=$true)][string]$IdentitySid)
    # 规格：08 / Q-375；只发布原四字段请求，不证明真实恢复成功。
    Assert-EamRestorePreparationRequest -Request $Request -ObservedAt ([DateTimeOffset]::UtcNow)
    $bytes=$null
    $digest=$null
    $sha=$null
    $stream=$null
    try {
        $text=ConvertTo-Json $Request
        if ($text.Length -eq 0 -or $text.Length -gt 65536) { throw '恢复请求为空或超过消费上限。' }
        $bytes=(New-Object Text.UTF8Encoding($false,$true)).GetBytes($text)
        if ($bytes.Length -eq 0 -or $bytes.Length -gt 65536) { throw '恢复请求字节超过消费上限。' }
        $sha=[Security.Cryptography.SHA256]::Create()
        $digest=$sha.ComputeHash($bytes)
        $expected=([BitConverter]::ToString($digest)).Replace('-','').ToLowerInvariant()
        $parent=Assert-EamOrdinaryPath -Path ([IO.Path]::GetDirectoryName($Path))
        if (-not $parent.PSIsContainer) { throw '恢复请求父路径必须为普通目录。' }
        $null=Assert-EamOrdinaryPath -Path $Path -AllowMissingTail
        $stream=New-Object IO.FileStream($Path,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        $stream.Write($bytes,0,$bytes.Length)
        $stream.Flush($true)
        $stream.Dispose()
        $stream=$null
        Set-EamServiceFileAcl -Path $Path -IdentitySid $IdentitySid -Rights Read
        Assert-EamServiceDirectoryAcl -Path $Path -IdentitySid $IdentitySid -Rights Read -IncludeChildren $false
        $actual=Read-EamOrdinaryMetadataSnapshot -Path $Path -MaximumBytes 65536
        if ($actual.Length -ne $bytes.Length -or $actual.Sha256 -cne $expected) { throw '恢复请求实际内容与本次发布不一致。' }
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
$maintenanceMutex = $null
try {
    $root = Assert-EamReleaseOrdinaryPath -Path $InstallRoot
    $maintenanceMutex = Enter-EamMaintenanceMutex -InstallRoot $root.FullName
    $journal = Assert-EamReleaseOrdinaryPath -Path $JournalPath
    $expectedJournalRoot = (Join-Path $root.FullName 'ops-status').TrimEnd('\') + '\'
    if ($journal.PSIsContainer -or -not $journal.FullName.StartsWith($expectedJournalRoot, [StringComparison]::OrdinalIgnoreCase) -or
        $journal.Name -notmatch '^upgrade-[a-f0-9]{32}\.jsonl$' -or $journal.Length -gt 1048576) { throw '回滚 journal 来源无效。' }
    $journalState=Read-EamUpgradeJournal -Path $journal.FullName -StatusDirectory (Join-Path $root.FullName 'ops-status')
    if($journalState.BusinessMayBeOpen -or $journalState.LastPhase -ceq 'ROLLED_BACK') {
        throw '已开放或可能已开放业务、已回滚的升级不能恢复旧备份。'
    }
    $context=$journalState.Context
    $oldPackage = Expand-EamVerifiedReleasePackage -PackagePath $CurrentPackagePath -ExpectedSha256 $CurrentPackageSha256 -StagingDirectory $StagingDirectory
    $manifest = Get-EamVerifiedReleaseManifest -ReleaseRoot $oldPackage.RootPath
    $rollbackCode=Get-EamDeploymentCodeSnapshot -Files $oldPackage.Files
    foreach($codeDirectory in @($PSScriptRoot,(Join-Path $root.FullName 'scripts'))) {
        $null=Assert-EamDeploymentCodeDirectory -Path $codeDirectory -Snapshot $rollbackCode
    }
    if ($context.currentVersion -cne $manifest.artifactVersion -or -not $context.noticeId) { throw '旧制品或维护公告身份不可确认。' }
    $migrationPossible=$journalState.MigrationPossible
    if (-not $PSCmdlet.ShouldProcess($root.FullName,'根据未完成升级 journal 恢复已核对的旧程序/恢复点并保留原目录')) { return }
    $appPath = Join-Path $root.FullName 'app'
    $previousApp = Join-Path $root.FullName 'app.prev'
    if (-not $migrationPossible -and (Test-Path -LiteralPath $previousApp)) {
        $null = Assert-EamReleaseOrdinaryPath -Path $previousApp
        if ((Get-FileHash -LiteralPath (Join-Path $previousApp 'eam.jar') -Algorithm SHA256).Hash.ToLowerInvariant() -cne $manifest.jarSha256) { throw '待恢复旧程序与受信制品不符。' }
        if (Test-Path -LiteralPath $appPath) {
            $null = Assert-EamReleaseOrdinaryPath -Path $appPath
            Move-Item -LiteralPath $appPath -Destination (Join-Path $root.FullName ('app.failed-' + [Guid]::NewGuid().ToString('N'))) -ErrorAction Stop
        }
        Move-Item -LiteralPath $previousApp -Destination $appPath -ErrorAction Stop
    }
    if (-not $migrationPossible -and (Get-Service 'EAM-Server').Status -eq 'Stopped') {
        # 启动目标制品从未被尝试，数据库仍旧版；先重启旧程序并恢复持久维护闸门。
        Start-Service 'EAM-Server' -ErrorAction Stop
        (Get-Service 'EAM-Server').WaitForStatus('Running',[TimeSpan]::FromMinutes(2))
    }
    # 无法认证/确认维护状态时拒绝自动替换，保留封锁交人工恢复。
    $session = New-EamOpsSession -InstallRoot $root.FullName -BaseUri $BaseUri
    $active = Get-EamCurrentMaintenanceNotice -Session $session
    if ($null -eq $active) { throw '不能证明业务写入仍被维护封锁。' }
    Assert-EamMaintenanceNotice -Notice $active -ExpectedId $context.noticeId -ExpectedStatus ACTIVE -RequireStarted
    if ($migrationPossible) {
        Assert-EamRollbackDatabaseTarget -PostgresServiceName $PostgresServiceName -DataDirectory $DataDirectory -RestoreRoot $RestoreRoot -RestoreTaskIdentitySid $RestoreTaskIdentitySid
        $task = Get-EamControlledTaskConfiguration -InstallRoot $root.FullName -TaskName 'EAM-PrepareRollback' -ExpectedIdentitySid $RestoreTaskIdentitySid
        if ([IO.Path]::GetFullPath($task.Configuration.requestPath) -ine [IO.Path]::GetFullPath($RestoreRequestPath) -or
            [IO.Path]::GetFullPath($task.Configuration.resultPath) -ine [IO.Path]::GetFullPath($RestoreResultPath) -or
            [IO.Path]::GetFullPath($task.Parameters['BackupArchiveRoot']) -ine [IO.Path]::GetFullPath($BackupArchiveRoot) -or
            [IO.Path]::GetFullPath($task.Parameters['RestoreRoot']) -ine [IO.Path]::GetFullPath($RestoreRoot)) { throw '实际回滚任务配置没有指向本次请求和恢复目标。' }
        Assert-EamCatalogArchive -CatalogRoot $task.Configuration.releaseCatalogRoot -ExpectedSha256 $oldPackage.Sha256
        if (-not $context.backupId) { throw '缺少升级前数据库恢复点。' }
        $backupKindRoot = if ([string]$context.backupId -match '-full$') { 'base' } else { 'incr' }
        $backupPath = Join-Path (Join-Path $BackupArchiveRoot $backupKindRoot) $context.backupId
        $record = Get-EamBackupAssociation -BackupDirectory $backupPath
        if ($record.releasePackageSha256 -cne $oldPackage.Sha256) { throw '回滚恢复点与旧制品不一致。' }
        $preparedAt = [DateTimeOffset]::UtcNow
        $requestPath = [IO.Path]::GetFullPath($RestoreRequestPath)
        $null = Assert-EamReleaseOrdinaryPath -Path ([IO.Path]::GetDirectoryName($requestPath))
        if (Test-Path -LiteralPath $requestPath) { throw '旧恢复请求仍存在，拒绝覆盖。' }
        $request = [pscustomobject][ordered]@{ schemaVersion=1; targetBackupId=$context.backupId; expectedPackageSha256=$oldPackage.Sha256; createdAt=$preparedAt.ToString('o') }
        Write-EamRollbackPreparationRequest -Path $requestPath -Request $request -IdentitySid $RestoreTaskIdentitySid
        $null = Invoke-EamControlledTask -ExpectedConfiguration $task -InstallRoot $root.FullName -TaskName 'EAM-PrepareRollback' -ExpectedIdentitySid $RestoreTaskIdentitySid
        $resultFile = Assert-EamReleaseOrdinaryPath -Path $RestoreResultPath
        Assert-EamServiceDirectoryAcl -Path $resultFile.FullName -IdentitySid $RestoreTaskIdentitySid -Rights Modify
        if ($resultFile.PSIsContainer -or $resultFile.LastWriteTimeUtc -lt $preparedAt.UtcDateTime -or $resultFile.Length -gt 1048576) { throw '未取得本次低权隔离恢复结果。' }
        $resultSnapshot=Read-EamOrdinaryMetadataSnapshot -Path $resultFile.FullName -MaximumBytes 1048576
        if(-not $resultSnapshot.Text.TrimStart().StartsWith('{')) { throw '隔离恢复结果JSON根必须为对象。' }
        $result=ConvertFrom-EamMetadataJsonObject -Text $resultSnapshot.Text
        Assert-EamRestorePreparationResult -Result $result -ExpectedBackupId $context.backupId -ExpectedManifest $manifest
        $prepared = Assert-EamReleaseOrdinaryPath -Path $result.DataPath
        $restoreBase = (Assert-EamReleaseOrdinaryPath -Path $RestoreRoot).FullName.TrimEnd('\') + '\'
        if (-not $prepared.PSIsContainer -or -not $prepared.FullName.StartsWith($restoreBase,[StringComparison]::OrdinalIgnoreCase) -or
            $prepared.Name -cne 'data' -or $prepared.Parent.Name -notmatch '^restore-[a-f0-9]{32}$' -or
            (Test-Path -LiteralPath (Join-Path $prepared.FullName 'postmaster.pid'))) { throw '隔离目标未确认停止或不在指定恢复根。' }
        $data = Assert-EamReleaseOrdinaryPath -Path $DataDirectory
        if (-not $data.PSIsContainer -or $data.FullName -match '[\r\n\x22\x27]' -or $PostgresServiceName -notmatch '^[A-Za-z0-9_.-]+$') { throw '数据库目标路径或服务名无效。' }
        $pgService = Get-CimInstance Win32_Service -Filter ("Name='" + $PostgresServiceName + "'") -ErrorAction Stop
        if ($null -eq $pgService -or $pgService.PathName -notmatch '(?i)(?:^|\s)-D\s+(?:"([^"]+)"|([^\s]+))') { throw 'PostgreSQL 服务 ImagePath 缺少可核对的数据目录。' }
        $actualData = if ($matches[1]) { $matches[1] } else { $matches[2] }
        if ([IO.Path]::GetFullPath($actualData) -ine $data.FullName) { throw '实际 PostgreSQL 服务没有指向指定目标。' }
        $pgIdentity = New-Object Security.Principal.NTAccount($pgService.StartName)
        $pgSid = $pgIdentity.Translate([Security.Principal.SecurityIdentifier]).Value
        if (-not $PSCmdlet.ShouldProcess($data.FullName,'在维护封锁中保留原数据库目录并替换为已验证恢复点')) { return }
        Stop-Service 'EAM-Server' -ErrorAction Stop
        (Get-Service 'EAM-Server').WaitForStatus('Stopped',[TimeSpan]::FromMinutes(2))
        Stop-Service $PostgresServiceName -ErrorAction Stop
        (Get-Service $PostgresServiceName).WaitForStatus('Stopped',[TimeSpan]::FromMinutes(2))
        $originalAuto = Join-Path $backupPath 'postgresql.auto.conf'
        if (Test-Path -LiteralPath $originalAuto) {
            $null = Assert-EamReleaseOrdinaryPath -Path $originalAuto
            Copy-Item -LiteralPath $originalAuto -Destination (Join-Path $prepared.FullName 'postgresql.auto.conf') -Force -ErrorAction Stop
        }
        Set-EamServiceDirectoryAcl -Path $prepared.FullName -IdentitySid $pgSid -Rights Modify
        Assert-EamServiceDirectoryAcl -Path $prepared.FullName -IdentitySid $pgSid -Rights Modify
        $failedData = Join-Path $data.Parent.FullName ('data.failed-' + [Guid]::NewGuid().ToString('N'))
        # 两个最终目标均已核对为明确 PG 数据目录及其同根保留目录；不递归删除。
        Move-Item -LiteralPath $data.FullName -Destination $failedData -ErrorAction Stop
        Move-Item -LiteralPath $prepared.FullName -Destination $data.FullName -ErrorAction Stop
        Start-Service $PostgresServiceName -ErrorAction Stop
        (Get-Service $PostgresServiceName).WaitForStatus('Running',[TimeSpan]::FromMinutes(2))
    } else {
        Stop-Service 'EAM-Server' -ErrorAction Stop
        (Get-Service 'EAM-Server').WaitForStatus('Stopped',[TimeSpan]::FromMinutes(2))
    }
    if (Test-Path -LiteralPath $previousApp) {
        $null = Assert-EamReleaseOrdinaryPath -Path $previousApp
        if ((Get-FileHash -LiteralPath (Join-Path $previousApp 'eam.jar') -Algorithm SHA256).Hash.ToLowerInvariant() -cne $manifest.jarSha256) { throw 'app.prev 与旧版本 JAR 不一致。' }
        if (Test-Path -LiteralPath $appPath) {
            $null = Assert-EamReleaseOrdinaryPath -Path $appPath
            Move-Item -LiteralPath $appPath -Destination (Join-Path $root.FullName ('app.failed-' + [Guid]::NewGuid().ToString('N'))) -ErrorAction Stop
        }
        Move-Item -LiteralPath $previousApp -Destination $appPath -ErrorAction Stop
    }
    Start-Service 'EAM-Server' -ErrorAction Stop
    (Get-Service 'EAM-Server').WaitForStatus('Running',[TimeSpan]::FromMinutes(2))
    $session = New-EamOpsSession -InstallRoot $root.FullName -BaseUri $BaseUri -ExpectedUserId $session.UserId
    Assert-EamUpgradeRuntime -Session $session -Manifest $manifest
    Assert-EamWebRelease -Session $session -ReleaseRoot $oldPackage.RootPath
    $restoredNotice = Get-EamCurrentMaintenanceNotice -Session $session
    if ($null -eq $restoredNotice) { throw '恢复数据库未保留维护封锁。' }
    Assert-EamMaintenanceNotice -Notice $restoredNotice -ExpectedId $context.noticeId -ExpectedStatus ACTIVE -RequireStarted
    # Q-307：complete响应丢失时也禁止再次恢复旧备份。
    Write-EamUpgradeJournal -JournalPath $journal.FullName -Phase ROLLBACK_COMPLETION_POSSIBLE -Context $context
    $completedNotice = Invoke-EamOpsRequest -Session $session -Method POST -Path ('/api/v1/ops/maintenance-notices/' + $restoredNotice.id + '/actions/complete') -Body @{version=$restoredNotice.version}
    Assert-EamMaintenanceNotice -Notice $completedNotice -ExpectedId $restoredNotice.id -ExpectedStatus COMPLETED -RequireStarted
    if ([long]$completedNotice.version -ne ([long]$restoredNotice.version + 1)) { throw '回滚维护完成回执版本不一致，禁止重复恢复。' }
    if ($null -ne (Get-EamCurrentMaintenanceNotice -Session $session)) { throw '回滚维护退出仍有活动公告，禁止重复恢复。' }
    Write-EamUpgradeJournal -JournalPath $journal.FullName -Phase ROLLED_BACK -Context $context
    Write-Output '旧版本与恢复点验收完成，维护封锁已解除。'
} catch {
    [Console]::Error.WriteLine('回滚未完成；保持维护封锁和原目录，交人工处置。')
    exit 1
} finally {
    if (Get-Variable session -ErrorAction SilentlyContinue) { $session.Csrf=$null; $session.Cookies=$null }
    if ($null -ne $maintenanceMutex) { $maintenanceMutex.ReleaseMutex(); $maintenanceMutex.Dispose() }
}
