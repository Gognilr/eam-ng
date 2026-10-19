Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
$ErrorActionPreference = 'Stop'

$script:retentionCommonModule = Join-Path $PSScriptRoot 'common.psm1'
Import-Module -Name $script:retentionCommonModule -Force
Import-Module (Join-Path $PSScriptRoot 'backup-association.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'restore-test.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'backup-lock.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force

function Get-EamRetentionDirectory {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string]$Path,
        [string]$ExpectedLeaf
    )

    $fullPath = [IO.Path]::GetFullPath($Path)
    $trimmedPath = $fullPath.TrimEnd([char[]]@('\', '/'))
    $rootPath = [IO.Path]::GetPathRoot($fullPath)
    $trimmedRoot = $rootPath.TrimEnd([char[]]@('\', '/'))
    if ([string]::IsNullOrWhiteSpace($trimmedPath) -or $trimmedPath -eq $trimmedRoot) {
        throw '清理目录不能是文件系统根目录。'
    }
    if (-not [string]::IsNullOrWhiteSpace($ExpectedLeaf) -and [IO.Path]::GetFileName($trimmedPath) -cne $ExpectedLeaf) {
        throw '备份清理目录不符合部署目录约定。'
    }

    $directory = Assert-EamOrdinaryPath -Path $Path
    if (-not $directory.PSIsContainer) { throw '清理目录必须是普通目录。' }
    return $directory
}

function Get-EamRetentionTreeBytes {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Root)
    return (Invoke-EamOrdinaryTreeScan -Path $Root).SizeBytes
}

function Get-EamJsonTimestamp {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$Json,
        [Parameter(Mandatory = $true)][ValidateSet('startedAt', 'finishedAt')][string]$Name
    )

    $pattern = '"' + [regex]::Escape($Name) + '"\s*:\s*"(?<value>[^"]+)"'
    $match = [regex]::Match($Json, $pattern)
    if (-not $match.Success) {
        throw '备份状态缺少有效时间戳。'
    }
    return [DateTimeOffset]::Parse(
        $match.Groups['value'].Value,
        [Globalization.CultureInfo]::InvariantCulture,
        [Globalization.DateTimeStyles]::RoundtripKind
    )
}

function Get-EamSuccessfulFullBackupStates {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$StatusDirectory,
        [Parameter(Mandatory = $true)][DateTimeOffset]$Now
    )

    $recordsByMinute = @{}
    $directory = Assert-EamOrdinaryPath -Path $StatusDirectory
    if (-not $directory.PSIsContainer) { throw '备份状态根必须是普通目录。' }
    foreach ($metadataFile in $directory.EnumerateFiles('*.json')) {
        $raw = (Read-EamOrdinaryMetadataSnapshot -Path $metadataFile.FullName -MaximumBytes 65536).Text
        $document = ConvertFrom-EamMetadataJsonObject -Text $raw
        if ($document.kind -ne 'DB_FULL') {
            continue
        }
        if (@('OK', 'FAILED') -notcontains [string]$document.status) {
            throw '数据库全量备份状态无效。'
        }

        $startedAt = Get-EamJsonTimestamp -Json $raw -Name 'startedAt'
        $minuteKey = $startedAt.ToLocalTime().ToString('yyyyMMdd-HHmm', [Globalization.CultureInfo]::InvariantCulture)
        $finishedAt = $null
        if ($document.status -eq 'OK') {
            $finishedAt = Get-EamJsonTimestamp -Json $raw -Name 'finishedAt'
            if ($finishedAt -lt $startedAt -or $finishedAt -gt $Now) {
                throw '数据库全量备份成功状态时间无效。'
            }
        }

        $record = [pscustomobject]@{
            Status = [string]$document.status
            StartedAt = $startedAt
            FinishedAt = $finishedAt
        }
        if (-not $recordsByMinute.ContainsKey($minuteKey)) {
            $recordsByMinute[$minuteKey] = New-Object 'System.Collections.Generic.List[object]'
        }
        $recordsByMinute[$minuteKey].Add($record)
    }
    return $recordsByMinute
}

function Get-EamBackupRetentionPlan {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$BackupDirectory,
        [Parameter(Mandatory = $true)][string]$StatusDirectory,
        [Parameter(Mandatory = $true)][DateTimeOffset]$Now
    )

    $backupRoot = Get-EamRetentionDirectory -Path $BackupDirectory -ExpectedLeaf 'base'
    $statusRoot = Get-EamRetentionDirectory -Path $StatusDirectory
    $states = Get-EamSuccessfulFullBackupStates -StatusDirectory $statusRoot.FullName -Now $Now
    $backups = New-Object 'System.Collections.Generic.List[object]'

    foreach ($entry in [IO.Directory]::GetFileSystemEntries($backupRoot.FullName)) {
        $attributes = [IO.File]::GetAttributes($entry)
        if (($attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) {
            throw '备份目录包含重解析点，拒绝清理。'
        }
        if (($attributes -band [IO.FileAttributes]::Directory) -eq 0) {
            $leaf = [IO.Path]::GetFileName($entry)
            if ($leaf -cmatch '^\d{8}-\d{4}-full\.eam\.json$') {
                $associatedDirectory = $entry.Substring(0, $entry.Length - '.eam.json'.Length)
                $null = Get-EamBackupAssociation -BackupDirectory $associatedDirectory
                continue
            }
            throw '备份目录包含无法识别的文件，拒绝清理。'
        }

        $name = [IO.Path]::GetFileName($entry)
        if ($name -cnotmatch '^(?<stamp>\d{8}-\d{4})-full$') {
            throw '备份目录包含无法识别的项目，拒绝清理。'
        }
        $stamp = $Matches['stamp']
        $backupAt = [DateTime]::ParseExact(
            $stamp,
            'yyyyMMdd-HHmm',
            [Globalization.CultureInfo]::InvariantCulture,
            [Globalization.DateTimeStyles]::None
        )
        if ($backupAt -gt $Now.LocalDateTime) {
            throw '备份目录时间位于未来，拒绝清理。'
        }

        $minuteKey = $backupAt.ToString('yyyyMMdd-HHmm', [Globalization.CultureInfo]::InvariantCulture)
        if (-not $states.ContainsKey($minuteKey) -or $states[$minuteKey].Count -ne 1 -or $states[$minuteKey][0].Status -ne 'OK') {
            throw '备份目录没有唯一对应的成功全量状态，拒绝清理。'
        }

        $manifestPath = Join-Path $entry 'backup_manifest'
        if (-not [IO.File]::Exists($manifestPath)) {
            throw '备份目录缺少 backup_manifest，拒绝清理。'
        }
        $manifest = Get-Item -LiteralPath $manifestPath -Force -ErrorAction Stop
        if ($manifest.PSIsContainer -or (($manifest.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) -or $manifest.Length -le 0) {
            throw '备份清单无效，拒绝清理。'
        }

        $bytes = Get-EamRetentionTreeBytes -Root $entry
        $backups.Add([pscustomobject]@{
            Name = $name
            FullName = $entry
            BackupAt = $backupAt
            SizeBytes = [long]$bytes
            Retain = $false
            Reason = 'EXPIRED'
        })
    }

    $nowLocal = $Now.LocalDateTime
    $today = $nowLocal.Date
    $recentStart = $Now.LocalDateTime.AddDays(-30)
    $currentMonthStart = [DateTime]::new($today.Year, $today.Month, 1)
    $monthWindowStart = $currentMonthStart.AddMonths(-12)
    $monthlyLatest = @{}

    foreach ($backup in $backups) {
        if ($backup.BackupAt -ge $monthWindowStart -and $backup.BackupAt -lt $currentMonthStart) {
            $monthKey = $backup.BackupAt.ToString('yyyy-MM', [Globalization.CultureInfo]::InvariantCulture)
            if (-not $monthlyLatest.ContainsKey($monthKey) -or $backup.BackupAt -gt $monthlyLatest[$monthKey].BackupAt) {
                $monthlyLatest[$monthKey] = $backup
            }
        }
    }

    foreach ($backup in $backups) {
        if ($backup.BackupAt.Date -ge $recentStart) {
            $backup.Retain = $true
            $backup.Reason = 'LAST_30_CALENDAR_DAYS'
            continue
        }

        if ($backup.BackupAt -ge $monthWindowStart -and $backup.BackupAt -lt $currentMonthStart) {
            $monthKey = $backup.BackupAt.ToString('yyyy-MM', [Globalization.CultureInfo]::InvariantCulture)
            if ([object]::ReferenceEquals($monthlyLatest[$monthKey], $backup)) {
                $backup.Retain = $true
                $backup.Reason = 'LATEST_FULL_IN_MONTH'
            }
        }
    }

    return @($backups | Sort-Object BackupAt)
}

function Remove-EamVerifiedBackupTree {
    # Q-301：只处理base直属已校验过期全量；只用非递归删除。
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Path,
          [Parameter(Mandatory=$true)][string]$BaseRoot,
          [Parameter(Mandatory=$true)][object]$ExpectedStats)
    $base = Assert-EamOrdinaryPath -Path $BaseRoot
    $root = Assert-EamOrdinaryPath -Path $Path
    if (-not $base.PSIsContainer -or $base.Name -cne 'base' -or -not $root.PSIsContainer -or
        $root.Parent.FullName -ine $base.FullName -or $root.Name -cnotmatch '^\d{8}-\d{4}-full$') {
        throw '备份删除目标不是明确base直属全量目录。'
    }
    $stats = Invoke-EamOrdinaryTreeScan -Path $root.FullName
    if ($stats.SizeBytes -ne $ExpectedStats.SizeBytes -or $stats.FileCount -ne $ExpectedStats.FileCount -or
        $stats.DirectoryCount -ne $ExpectedStats.DirectoryCount) { throw '备份删除前统计改变。' }
    $manifest = Assert-EamOrdinaryPath -Path (Join-Path $root.FullName 'backup_manifest')
    if ($manifest.PSIsContainer -or $manifest.Length -le 0) { throw '待删备份清单无效。' }
    $manifestLength = [long]$manifest.Length
    $rootPrefix = $root.FullName.TrimEnd('\') + '\'
    $pending = New-Object 'Collections.Generic.Stack[object]'
    $removedFiles = [long]0
    $removedDirectories = [long]0
    $removedBytes = [long]0
    try {
        $pending.Push([pscustomobject]@{ Path=$root.FullName; Enumerator=$root.EnumerateFileSystemInfos().GetEnumerator() })
        while ($pending.Count -gt 0) {
            $frame = $pending.Peek()
            $directory = Assert-EamOrdinaryPath -Path $frame.Path
            if (-not $directory.PSIsContainer) { throw '删除期间目录类型改变。' }
            if (-not $frame.Enumerator.MoveNext()) {
                $completed = $pending.Pop()
                if ($completed.Enumerator -is [IDisposable]) { $completed.Enumerator.Dispose() }
                if ($completed.Path -ine $root.FullName) {
                    $current = Assert-EamOrdinaryPath -Path $completed.Path
                    if (-not $current.PSIsContainer -or -not $current.FullName.StartsWith($rootPrefix,[StringComparison]::OrdinalIgnoreCase)) {
                        throw '删除期间目录范围改变。'
                    }
                    [IO.Directory]::Delete($current.FullName,$false)
                    $removedDirectories++
                }
                continue
            }
            $entry = $frame.Enumerator.Current
            if (($entry.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw '删除期间发现重解析点。' }
            $item = Assert-EamOrdinaryPath -Path $entry.FullName
            if (-not $item.FullName.StartsWith($rootPrefix,[StringComparison]::OrdinalIgnoreCase)) { throw '删除项超出全量目录。' }
            if ($item.PSIsContainer) {
                if ($removedDirectories -ge ($stats.DirectoryCount - 1)) { throw '待删目录计数改变。' }
                $pending.Push([pscustomobject]@{ Path=$item.FullName; Enumerator=$item.EnumerateFileSystemInfos().GetEnumerator() })
            } else {
                if ($item.FullName -ieq $manifest.FullName) { continue }
                $length = [long]$item.Length
                if ($length -lt 0 -or $removedFiles -ge ($stats.FileCount - 1) -or
                    $length -gt ($stats.SizeBytes - $manifestLength - $removedBytes)) { throw '待删文件统计改变。' }
                [IO.File]::Delete($item.FullName)
                $removedBytes += $length
                $removedFiles++
            }
        }
        $remaining = Invoke-EamOrdinaryTreeScan -Path $root.FullName
        if ($remaining.FileCount -ne 1 -or $remaining.DirectoryCount -ne 1 -or $remaining.SizeBytes -ne $manifestLength -or
            $removedFiles -ne ($stats.FileCount - 1) -or $removedDirectories -ne ($stats.DirectoryCount - 1) -or
            $removedBytes -ne ($stats.SizeBytes - $manifestLength)) { throw '备份删除后仍有未知或改变项。' }
        $lastManifest = Assert-EamOrdinaryPath -Path $manifest.FullName
        if ($lastManifest.PSIsContainer -or $lastManifest.Length -ne $manifestLength) { throw '删除前备份清单改变。' }
        [IO.File]::Delete($lastManifest.FullName)
        $lastRoot = Assert-EamOrdinaryPath -Path $root.FullName
        if (-not $lastRoot.PSIsContainer -or $lastRoot.Parent.FullName -ine $base.FullName) { throw '删除前备份根改变。' }
        [IO.Directory]::Delete($lastRoot.FullName,$false)
    } finally {
        $disposeFailed = $false
        while ($pending.Count -gt 0) {
            $remainingFrame = $pending.Pop()
            try { if ($remainingFrame.Enumerator -is [IDisposable]) { $remainingFrame.Enumerator.Dispose() } }
            catch { $disposeFailed = $true }
        }
        if ($disposeFailed) { throw '备份删除枚举器未能全部确认释放。' }
    }
}

function Invoke-EamBackupRetention {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$BackupDirectory,
        [Parameter(Mandatory = $true)][string]$StatusDirectory,
        [Parameter(Mandatory = $true)][ValidatePattern('^[A-Za-z0-9_.-]{1,128}$')][string]$TargetId,
        [DateTimeOffset]$Now = [DateTimeOffset]::Now
    )

    $startedAt = [DateTimeOffset]::Now
    $archiveMutex = $null
    try {
        $archiveRoot = (Get-EamRetentionDirectory -Path $BackupDirectory -ExpectedLeaf 'base').Parent.FullName
        $archiveMutex = Enter-EamBackupArchiveMutex -BackupArchiveRoot $archiveRoot
        $plan = @(Get-EamBackupRetentionPlan -BackupDirectory $BackupDirectory -StatusDirectory $StatusDirectory -Now $Now)
        $incrementalRoot = Get-EamRetentionDirectory -Path (Join-Path $archiveRoot 'incr') -ExpectedLeaf 'incr'
        $requiredFull = New-Object 'Collections.Generic.HashSet[string]'
        foreach ($entry in @(Get-ChildItem -LiteralPath $incrementalRoot.FullName -Force -ErrorAction Stop)) {
            if ($entry.PSIsContainer -and $entry.Name -cmatch '^\d{8}-\d{4}-incr$') {
                $chain = @(Get-EamRestoreChain -BackupArchiveRoot $archiveRoot -TargetBackupId $entry.Name)
                $null = $requiredFull.Add([string]$chain[0].Record.backupId)
            } elseif (-not $entry.PSIsContainer -and $entry.Name -cmatch '^\d{8}-\d{4}-incr\.eam\.json$') {
                $null = Get-EamBackupAssociation -BackupDirectory $entry.FullName.Substring(0,$entry.FullName.Length - '.eam.json'.Length)
            } else { throw '增量根包含未知项，拒绝删除任何全量。' }
        }
        foreach ($backup in $plan) {
            $null = Get-EamBackupAssociation -BackupDirectory $backup.FullName
            if ($requiredFull.Contains($backup.Name)) { $backup.Retain=$true; $backup.Reason='INCREMENTAL_DEPENDENCY' }
        }
        $baseRoot = Get-EamRetentionDirectory -Path $BackupDirectory -ExpectedLeaf 'base'
        $deletionChecks = @{}
        $plannedDeleteBytes = [long]0
        foreach ($backup in $plan) {
            if ($backup.Retain) { continue }
            $candidate = Assert-EamOrdinaryPath -Path $backup.FullName
            if (-not $candidate.PSIsContainer -or $candidate.Parent.FullName -ine $baseRoot.FullName) {
                throw '过期备份超出明确base范围。'
            }
            $associationSnapshot = Get-EamBackupAssociationSnapshot -BackupDirectory $candidate.FullName
            $record = $associationSnapshot.Record
            if ($record.kind -cne 'DB_FULL') { throw '过期目录关联不是全量备份。' }
            $candidateStats = Invoke-EamOrdinaryTreeScan -Path $candidate.FullName
            if ($candidateStats.SizeBytes -ne $backup.SizeBytes) { throw '候选备份统计改变，整轮拒绝删除。' }
            if ($candidateStats.SizeBytes -gt ([long]::MaxValue - $plannedDeleteBytes)) { throw '候选清理总字节数溢出，整轮拒绝删除。' }
            $plannedDeleteBytes += $candidateStats.SizeBytes
            $association = Assert-EamOrdinaryPath -Path ($candidate.FullName + '.eam.json')
            if ($association.PSIsContainer) { throw '全量关联文件类型无效。' }
            $deletionChecks[$candidate.FullName] = [pscustomobject]@{
                Stats = $candidateStats; AssociationLength = $associationSnapshot.Length
                AssociationHash = $associationSnapshot.Sha256
            }
        }
        [long]$deletedBytes = 0
        $deletedCount = 0
        foreach ($backup in $plan) {
            if ($backup.Retain) {
                continue
            }
            if ($backup.SizeBytes -gt ([long]::MaxValue - $deletedBytes)) {
                throw '清理字节数超出支持范围。'
            }
            $checked = $deletionChecks[$backup.FullName]
            $currentAssociation = Get-EamBackupAssociationSnapshot -BackupDirectory $backup.FullName
            if ($currentAssociation.Length -ne $checked.AssociationLength -or $currentAssociation.Sha256 -cne $checked.AssociationHash) {
                throw '删除前全量关联快照改变。'
            }
            Remove-EamVerifiedBackupTree -Path $backup.FullName -BaseRoot $baseRoot.FullName -ExpectedStats $checked.Stats
            # 只在全量空根移除后处理同一已校验关联；状态/WAL不删除。
            $association = Assert-EamOrdinaryPath -Path ($backup.FullName + '.eam.json')
            $remainingAssociation = Read-EamOrdinaryMetadataSnapshot -Path $association.FullName -MaximumBytes 1048576
            if ($remainingAssociation.Length -ne $checked.AssociationLength -or $remainingAssociation.Sha256 -cne $checked.AssociationHash) {
                throw '删除前全量关联文件改变，保留该文件。'
            }
            [IO.File]::Delete($association.FullName)
            $deletedBytes += $backup.SizeBytes
            $deletedCount++
        }

        $finishedAt = [DateTimeOffset]::Now
        $statusPath = Write-EamBackupStatus -StatusDirectory $StatusDirectory -Kind 'FILES' -StartedAt $startedAt -FinishedAt $finishedAt -Succeeded $true -SizeBytes $deletedBytes -TargetId $TargetId
        return [pscustomobject]@{
            DeletedCount = $deletedCount
            DeletedBytes = $deletedBytes
            RetainedCount = @($plan | Where-Object { $_.Retain }).Count
            StatusPath = $statusPath
        }
    } catch {
        try {
            $null = Write-EamBackupStatus -StatusDirectory $StatusDirectory -Kind 'FILES' -StartedAt $startedAt -Succeeded $false -SizeBytes $null -TargetId $TargetId
        } catch {
            # 状态目录不可用时不泄露异常正文，调用方仍通过非零结果识别失败。
        }
        throw [InvalidOperationException]::new('备份保留清理失败；请检查受控状态文件。')
    } finally {
        if ($null -ne $archiveMutex) { $archiveMutex.ReleaseMutex(); $archiveMutex.Dispose() }
    }
}

Export-ModuleMember -Function Get-EamBackupRetentionPlan, Invoke-EamBackupRetention
