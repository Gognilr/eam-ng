Set-StrictMode -Version Latest

$script:backupStatusModule = Join-Path $PSScriptRoot 'common.psm1'
Import-Module -Name $script:backupStatusModule -Force
Import-Module (Join-Path $PSScriptRoot 'backup-association.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'upgrade-package.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'backup-lock.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'native-tool-version.psm1') -Force

function Assert-EamPathHasNoReparseAncestors {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Path)
    $null = Assert-EamOrdinaryPath -Path $Path -AllowMissingTail
}
function Get-EamOrdinaryDirectory {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Path)
    $directory = Assert-EamOrdinaryPath -Path $Path -AllowMissingTail
    if ($null -eq $directory) { $directory = New-EamExclusiveDirectory -Path $Path }
    if (-not $directory.PSIsContainer) { throw '备份目录必须是普通目录。' }
    return $directory
}
function Assert-EamOrdinaryFile {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Path, [Parameter(Mandatory = $true)][string]$Message)
    $item = Assert-EamOrdinaryPath -Path $Path
    if ($item.PSIsContainer) { throw $Message }
    return $item
}
function Get-EamBackupByteCount {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Root)
    return (Invoke-EamOrdinaryTreeScan -Path $Root).SizeBytes
}

function Assert-EamBackupTaskIdentity {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string]$ExpectedTaskIdentitySid
    )

    try {
        $expectedSid = New-Object Security.Principal.SecurityIdentifier($ExpectedTaskIdentitySid)
    } catch {
        throw '预期备份任务 SID 无效。'
    }
    if ($expectedSid.Value -in @('S-1-5-18', 'S-1-5-19', 'S-1-5-20', 'S-1-5-32-544')) {
        throw '备份任务必须使用独立的非管理员 Windows 身份。'
    }

    $identity = $null
    try {
        $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
        if ($null -eq $identity.User -or -not [string]::Equals($identity.User.Value, $expectedSid.Value, [StringComparison]::OrdinalIgnoreCase)) {
            throw '当前 Windows 身份与预期备份任务身份不一致。'
        }
        $administratorSid = 'S-1-5-32-544'
        foreach ($group in $identity.Groups) {
            if ([string]::Equals($group.Value, $administratorSid, [StringComparison]::OrdinalIgnoreCase)) {
                throw '备份任务不能属于本机 Administrators 组。'
            }
        }
        $principal = New-Object Security.Principal.WindowsPrincipal($identity)
        if ($principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
            throw '备份任务不能以本机管理员身份运行。'
        }
    } finally {
        if ($null -ne $identity) { $identity.Dispose() }
    }
}

function Assert-EamPgpassAclRules {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [Security.AccessControl.FileSystemSecurity]$AccessControl,
        [Parameter(Mandatory = $true)]
        [string]$ExpectedTaskIdentitySid
    )

    try {
        $expectedSid = New-Object Security.Principal.SecurityIdentifier($ExpectedTaskIdentitySid)
    } catch {
        throw '预期备份任务 SID 无效。'
    }
    if (-not $AccessControl.AreAccessRulesProtected) {
        throw 'PGPASSFILE ACL 必须禁用继承。'
    }

    $readOnly = [int]([Security.AccessControl.FileSystemRights]::Read -bor [Security.AccessControl.FileSystemRights]::Synchronize)
    $fullControl = [int][Security.AccessControl.FileSystemRights]::FullControl
    $allowedRights = @{}
    $allowedRights[$expectedSid.Value] = $readOnly
    $allowedRights['S-1-5-18'] = $fullControl
    $allowedRights['S-1-5-32-544'] = $fullControl
    $seen = New-Object 'System.Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
    $rules = $AccessControl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])
    foreach ($rule in $rules) {
        if ($rule.IsInherited -or
            $rule.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow -or
            $rule.InheritanceFlags -ne [Security.AccessControl.InheritanceFlags]::None -or
            $rule.PropagationFlags -ne [Security.AccessControl.PropagationFlags]::None) {
            throw 'PGPASSFILE ACL 含拒绝、继承或继承标志规则。'
        }
        $sid = $rule.IdentityReference.Value
        if (-not $allowedRights.ContainsKey($sid) -or -not $seen.Add($sid)) {
            throw 'PGPASSFILE ACL 含额外或重复主体。'
        }
        if ([int]$rule.FileSystemRights -ne [int]$allowedRights[$sid]) {
            throw 'PGPASSFILE ACL 权限不符合最小权限契约。'
        }
    }
    if ($seen.Count -ne 3 -or
        -not $seen.Contains($expectedSid.Value) -or
        -not $seen.Contains('S-1-5-18') -or
        -not $seen.Contains('S-1-5-32-544')) {
        throw 'PGPASSFILE ACL 必须且只能包含任务账号、SYSTEM 和 Administrators。'
    }
}

function Assert-EamPgpassFileAcl {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string]$Path,
        [Parameter(Mandatory = $true)]
        [string]$ExpectedTaskIdentitySid
    )

    $file = Assert-EamOrdinaryFile -Path $Path -Message 'PGPASSFILE 必须指向普通文件。'
    $acl = Get-Acl -LiteralPath $file.FullName -ErrorAction Stop
    Assert-EamPgpassAclRules -AccessControl $acl -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
}

function New-EamDatabaseBackupCore {
    # 规格：08 第 5.1 节及非功能需求规格第 3 节；由公开入口先验证 Q-244 身份与 ACL。
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [ValidateSet('DB_FULL', 'DB_INCR')]
        [string]$Kind,
        [Parameter(Mandatory = $true)]
        [string]$BackupRoot,
        [Parameter(Mandatory = $true)]
        [string]$StatusDirectory,
        [Parameter(Mandatory = $true)]
        [ValidatePattern('^[A-Za-z0-9_.-]{1,128}$')]
        [string]$TargetId,
        [Parameter(Mandatory = $true)]
        [string]$PgBaseBackupPath,
        [Parameter(Mandatory = $true)]
        [string]$PgVerifyBackupPath,
        [string]$ReferenceManifestPath,
        [object]$ReleaseManifest,
        [string]$ReleasePackageSha256,
        [hashtable]$RunContext=@{}
    )

    $startedAt = [DateTimeOffset]::Now
    try {
        $credentialPath = [Environment]::GetEnvironmentVariable('PGPASSFILE', 'Process')
        if ([string]::IsNullOrWhiteSpace($credentialPath) -or -not [IO.Path]::IsPathRooted($credentialPath)) {
            throw 'PGPASSFILE 未配置为绝对路径。'
        }
        $null = Assert-EamOrdinaryFile -Path $credentialPath -Message 'PGPASSFILE 必须指向普通文件。'

        $baseBackupTool = Assert-EamOrdinaryFile -Path $PgBaseBackupPath -Message 'pg_basebackup 工具路径无效。'
        $verifyBackupTool = $null
        if ($Kind -eq 'DB_FULL') {
            $verifyBackupTool = Assert-EamOrdinaryFile -Path $PgVerifyBackupPath -Message 'pg_verifybackup 工具路径无效。'
        }

        $referenceManifest = $null
        if ($Kind -eq 'DB_INCR') {
            if ([string]::IsNullOrWhiteSpace($ReferenceManifestPath)) {
                throw '增量备份必须指定已知备份清单。'
            }
            $referenceManifest = Assert-EamOrdinaryFile -Path $ReferenceManifestPath -Message '增量备份清单必须是普通文件。'
        } elseif (-not [string]::IsNullOrWhiteSpace($ReferenceManifestPath)) {
            throw '全量备份不能指定增量参考清单。'
        }

        $root = Get-EamOrdinaryDirectory -Path $BackupRoot
        $stamp = $startedAt.LocalDateTime.ToString('yyyyMMdd-HHmm', [Globalization.CultureInfo]::InvariantCulture)
        $suffix = if ($Kind -eq 'DB_FULL') { 'full' } else { 'incr' }
        $destinationPath = Join-Path $root.FullName ($stamp + '-' + $suffix)
        if ([IO.Directory]::Exists($destinationPath) -or [IO.File]::Exists($destinationPath)) {
            throw '同名备份目录已存在，拒绝覆盖。'
        }
        $null = New-EamExclusiveDirectory -Path $destinationPath

        $arguments = @(
            '-h', '127.0.0.1',
            '-p', '5432',
            '-U', 'eam_backup',
            '-D', $destinationPath,
            '--format=plain',
            '--wal-method=stream',
            '--manifest-checksums=SHA256',
            '--no-password'
        )
        if ($Kind -eq 'DB_INCR') {
            $arguments += ('--incremental=' + $referenceManifest.FullName)
        }

        
        $baseExitCode = Invoke-EamPostgresBackupCommand -Path $baseBackupTool.FullName -Arguments $arguments
        if ($baseExitCode -isnot [int] -or $baseExitCode -ne 0) {
            throw 'pg_basebackup 返回失败状态。'
        }

        if ($Kind -eq 'DB_FULL') {
            $verifyExitCode = Invoke-EamPostgresBackupCommand -Path $verifyBackupTool.FullName -Arguments @($destinationPath)
            if ($verifyExitCode -isnot [int] -or $verifyExitCode -ne 0) {
                throw 'pg_verifybackup 返回失败状态。'
            }
        } else {
            $manifestPath = Join-Path $destinationPath 'backup_manifest'
            $manifest = Assert-EamOrdinaryFile -Path $manifestPath -Message '增量备份未生成普通备份清单。'
            if ($manifest.Length -le 0) {
                throw '增量备份清单为空。'
            }
        }

        $backupBytes = Get-EamBackupByteCount -Root $destinationPath
        $finishedAt = [DateTimeOffset]::Now
        $evidence=@{}
        if ($null -ne $ReleaseManifest) {
            $association = New-EamBackupAssociation -BackupDirectory $destinationPath -Kind $Kind `
                -ReleaseManifest $ReleaseManifest -ReleasePackageSha256 $ReleasePackageSha256 `
                -StartedAt $startedAt -FinishedAt $finishedAt -ParentManifestPath $ReferenceManifestPath
        }
        if($Kind -eq 'DB_FULL' -and $RunContext.Count -gt 0){
            if($null -eq $ReleaseManifest){throw '缺少全备关联。'}
            $evidence['VerifiedAssociation']=$association
        }
        $null = Write-EamBackupStatus @RunContext @evidence -StatusDirectory $StatusDirectory -Kind $Kind -StartedAt $startedAt -FinishedAt $finishedAt -Succeeded $true -SizeBytes $backupBytes -TargetId $TargetId
        return $true
    } catch {
        try {
            $null = Write-EamBackupStatus @RunContext -StatusDirectory $StatusDirectory -Kind $Kind -StartedAt $startedAt -Succeeded $false -SizeBytes $null -TargetId $TargetId
        } catch {
            # 状态目录不可用时不泄露异常正文，调用方仍通过非零结果识别失败。
        }
        throw [InvalidOperationException]::new('数据库备份失败；请检查受控状态文件。')
    }
}

function New-EamDatabaseBackup {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [ValidateSet('DB_FULL', 'DB_INCR')]
        [string]$Kind,
        [Parameter(Mandatory = $true)]
        [string]$BackupRoot,
        [Parameter(Mandatory = $true)]
        [string]$StatusDirectory,
        [Parameter(Mandatory = $true)]
        [ValidatePattern('^[A-Za-z0-9_.-]{1,128}$')]
        [string]$TargetId,
        [Parameter(Mandatory = $true)]
        [string]$PgBaseBackupPath,
        [Parameter(Mandatory = $true)]
        [string]$PgVerifyBackupPath,
        [Parameter(Mandatory = $true)]
        [string]$ExpectedTaskIdentitySid,
        [string]$ReferenceManifestPath,
        [string]$ReleasePackagePath,
        [string]$ExpectedReleaseSha256,
        [string]$StagingDirectory,
        [string]$InstalledJarPath,
        [string]$PlannedDay,
        [object]$ScheduleRun,
        [string]$PlanRunId
    )

    $startedAt = [DateTimeOffset]::Now
    $RunContext=@{}
    if($null -ne $ScheduleRun){
        if($Kind -cne 'DB_FULL' -or $PlannedDay -or $PlanRunId -or $ScheduleRun.TargetId -cne $TargetId){throw '调度上下文与任务不符。'}
        $PlannedDay=$ScheduleRun.Day
        $PlanRunId=$ScheduleRun.RunId
    }
    if($Kind -eq 'DB_FULL'){
        if(-not $PlanRunId -and -not $PlannedDay){$PlanRunId=[guid]::NewGuid().ToString('D')}
        Assert-EamFullBackupPlan -PlannedDay $PlannedDay -PlanRunId $PlanRunId -StartedAt $startedAt
        $RunContext=@{PlannedDay=$PlannedDay;PlanRunId=$PlanRunId}
        if($null -ne $ScheduleRun){$RunContext['ScheduleRun']=$ScheduleRun}
    }elseif($PlannedDay -or $PlanRunId){throw '增量不得声明全备计划。'}
    $coreStarted = $false
    $archiveMutex = $null
    try {
        Assert-EamBackupTaskIdentity -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
        $credentialPath = [Environment]::GetEnvironmentVariable('PGPASSFILE', 'Process')
        if ([string]::IsNullOrWhiteSpace($credentialPath) -or -not [IO.Path]::IsPathRooted($credentialPath)) {
            throw 'PGPASSFILE 未配置为绝对路径。'
        }
        Assert-EamPgpassFileAcl -Path $credentialPath -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
        $kindRoot = Get-EamOrdinaryDirectory -Path $BackupRoot
        $expectedLeaf = if ($Kind -eq 'DB_FULL') { 'base' } else { 'incr' }
        if ($kindRoot.Name -cne $expectedLeaf) { throw '公开备份目标不符合 base/incr 约定。' }
        $archiveMutex = Enter-EamBackupArchiveMutex -BackupArchiveRoot $kindRoot.Parent.FullName

        if (-not $ReleasePackagePath -or -not $ExpectedReleaseSha256 -or -not $StagingDirectory -or -not $InstalledJarPath) {
            throw '公开备份入口缺少受信发布制品关联，拒绝创建无关联恢复点。'
        }
        $package = Expand-EamVerifiedReleasePackage -PackagePath $ReleasePackagePath `
            -ExpectedSha256 $ExpectedReleaseSha256 -StagingDirectory $StagingDirectory
        $release = Get-EamVerifiedReleaseManifest -ReleaseRoot $package.RootPath
        $installed = Assert-EamReleaseOrdinaryPath -Path $InstalledJarPath
        if ($installed.PSIsContainer -or (Get-FileHash -LiteralPath $installed.FullName -Algorithm SHA256).Hash.ToLowerInvariant() -cne $release.jarSha256) {
            throw '受信发布包与已安装 JAR 不一致。'
        }

        $coreStarted = $true
        $coreArguments = @{
            Kind = $Kind
            BackupRoot = $BackupRoot
            StatusDirectory = $StatusDirectory
            TargetId = $TargetId
            PgBaseBackupPath = $PgBaseBackupPath
            PgVerifyBackupPath = $PgVerifyBackupPath
            ReferenceManifestPath = $ReferenceManifestPath
            ReleaseManifest = $release
            ReleasePackageSha256 = $package.Sha256
            RunContext = $RunContext
        }
        return New-EamDatabaseBackupCore @coreArguments
    } catch {
        if ($coreStarted) { throw }
        try {
            $null = Write-EamBackupStatus @RunContext -StatusDirectory $StatusDirectory -Kind $Kind -StartedAt $startedAt -Succeeded $false -SizeBytes $null -TargetId $TargetId
        } catch {
            # 状态目录不可用时不泄露异常正文；调用方仍通过非零结果识别失败。
        }
        throw [InvalidOperationException]::new('备份任务身份或凭据访问校验失败；请检查受控状态文件。')
    } finally {
        if ($null -ne $archiveMutex) { $archiveMutex.ReleaseMutex(); $archiveMutex.Dispose() }
    }
}

Export-ModuleMember -Function New-EamDatabaseBackup, Assert-EamPgpassFileAcl, Assert-EamPgpassAclRules, Assert-EamBackupTaskIdentity
