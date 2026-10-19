$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$modulePath = Join-Path $PSScriptRoot '..\backup-retention.psm1'
Import-Module -Name $modulePath -Force
$commonPath = Join-Path $PSScriptRoot '..\common.psm1'
Import-Module -Name $commonPath -Force

Import-Module (Join-Path $PSScriptRoot '..\backup-association.psm1') -Force

$script:assertions = 0
function Assert-True([bool]$Condition, [string]$Message) {
    $script:assertions++
    if (-not $Condition) { throw $Message }
}
function Assert-Throws([scriptblock]$Action, [string]$Message) {
    $script:assertions++
    $threw = $false
    try { & $Action } catch { $threw = $true }
    if (-not $threw) { throw $Message }
}
function New-TestFullBackup([string]$Root, [string]$StatusDirectory, [DateTimeOffset]$StartedAt) {
    $stamp = $StartedAt.LocalDateTime.ToString('yyyyMMdd-HHmm', [Globalization.CultureInfo]::InvariantCulture)
    $directory = Join-Path $Root ($stamp + '-full')
    New-Item -ItemType Directory -Path $directory | Out-Null
    # Q-417：合成控制元数据，不代表真实PG备份或发布制品。
    $manifest = '{"PostgreSQL-Backup-Manifest-Version":2,"System-Identifier":123456,"Files":[],"WAL-Ranges":[{"Timeline":1,"Start-LSN":"0/100","End-LSN":"0/200"}],"Manifest-Checksum":"' + ('a' * 64) + '"}'
    $manifestPath = Join-Path $directory 'backup_manifest'
    [IO.File]::WriteAllText($manifestPath, $manifest, [Text.UTF8Encoding]::new($false))
    $incrementalRoot = Join-Path ([IO.DirectoryInfo]$Root).Parent.FullName 'incr'
    if (-not [IO.Directory]::Exists($incrementalRoot)) { New-Item -ItemType Directory -Path $incrementalRoot | Out-Null }
    Import-Module (Join-Path $PSScriptRoot '..\pg-backup-manifest.psm1') -Force
    $snapshot = Read-EamPgBackupManifestSnapshot -Path $manifestPath
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $expectedHash = ([BitConverter]::ToString($sha.ComputeHash([IO.File]::ReadAllBytes($manifestPath)))).Replace('-', '').ToLowerInvariant() }
    finally { $sha.Dispose() }
    Assert-True ($snapshot.Sha256 -ceq $expectedHash -and $snapshot.Length -eq ([IO.FileInfo]$manifestPath).Length) 'Valid compact manifest must retain exact hash and length'
    [IO.File]::AppendAllText($manifestPath, '{}', [Text.UTF8Encoding]::new($false))
    Assert-Throws { Read-EamPgBackupManifestSnapshot -Path $manifestPath } 'Trailing JSON must remain rejected'
    [IO.File]::WriteAllText($manifestPath, $manifest, [Text.UTF8Encoding]::new($false))
    $null = New-EamBackupAssociation -BackupDirectory $directory -Kind 'DB_FULL' -ReleaseManifest ([pscustomobject]@{ fixture = 'retention-control-only' }) -ReleasePackageSha256 ('b' * 64) -StartedAt $StartedAt -FinishedAt $StartedAt.AddMinutes(1)
    $null = Write-EamBackupStatus -StatusDirectory $StatusDirectory -Kind 'DB_FULL' -StartedAt $StartedAt -FinishedAt $StartedAt.AddMinutes(1) -Succeeded $true -SizeBytes ([IO.FileInfo]$manifestPath).Length -TargetId ('backup-' + $stamp)
    return $directory
}
function Convert-ToLocalOffset([DateTime]$Value) {
    $localValue = [DateTime]::SpecifyKind($Value, [DateTimeKind]::Unspecified)
    return [DateTimeOffset]::new($localValue, [TimeZoneInfo]::Local.GetUtcOffset($localValue))
}

$tempBase = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\') + '\'
$tempRoot = Join-Path $tempBase ('eam backup retention ' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
try {
    $statusRoot = Join-Path $tempRoot 'status'
    $baseRoot = Join-Path $tempRoot 'base'
    $walRoot = Join-Path $tempRoot 'wal'
    New-Item -ItemType Directory -Path $statusRoot,$baseRoot,$walRoot | Out-Null
    $walMarker = Join-Path $walRoot '000000010000000000000001'
    [IO.File]::WriteAllText($walMarker, 'keep wal')

    $now = Convert-ToLocalOffset ([datetime]::new(2026,10,20,12,0,0))
    $recent = Convert-ToLocalOffset ([datetime]::new(2026,10,1,1,0,0))
    $dailyBoundary = Convert-ToLocalOffset ([datetime]::new(2026,9,20,12,0,0))
    $outsideDaily = Convert-ToLocalOffset ([datetime]::new(2026,9,20,11,59,0))
    $monthlyOld = Convert-ToLocalOffset ([datetime]::new(2026,8,2,1,0,0))
    $monthlyLatest = Convert-ToLocalOffset ([datetime]::new(2026,8,18,1,0,0))
    $olderRetainedMonth = Convert-ToLocalOffset ([datetime]::new(2025,10,5,1,0,0))
    $outsideMonthlyWindow = Convert-ToLocalOffset ([datetime]::new(2025,9,15,1,0,0))

    $recentPath = New-TestFullBackup $baseRoot $statusRoot $recent
    $dailyBoundaryPath = New-TestFullBackup $baseRoot $statusRoot $dailyBoundary
    $outsideDailyPath = New-TestFullBackup $baseRoot $statusRoot $outsideDaily
    $monthlyOldPath = New-TestFullBackup $baseRoot $statusRoot $monthlyOld
    $monthlyLatestPath = New-TestFullBackup $baseRoot $statusRoot $monthlyLatest
    $olderRetainedMonthPath = New-TestFullBackup $baseRoot $statusRoot $olderRetainedMonth
    $outsideMonthlyWindowPath = New-TestFullBackup $baseRoot $statusRoot $outsideMonthlyWindow

    $result = Invoke-EamBackupRetention -BackupDirectory $baseRoot -StatusDirectory $statusRoot -TargetId 'backup-retention' -Now $now
    Assert-True ([IO.Directory]::Exists($recentPath)) 'Every backup in the latest 30 days must be retained'
    Assert-True ([IO.Directory]::Exists($dailyBoundaryPath)) 'A backup exactly 30 days old must be retained'
    Assert-True (-not [IO.Directory]::Exists($outsideDailyPath)) 'A non-monthly backup older than 30 days must be removed'
    Assert-True (-not [IO.Directory]::Exists($monthlyOldPath)) 'Only the latest full backup in a retained month may remain'
    Assert-True ([IO.Directory]::Exists($monthlyLatestPath)) 'The latest full backup in a previous month must be retained'
    Assert-True ([IO.Directory]::Exists($olderRetainedMonthPath)) 'The latest full backup for each of the previous 12 calendar months must be retained'
    Assert-True (-not [IO.Directory]::Exists($outsideMonthlyWindowPath)) 'A backup older than the 12 previous calendar months must be removed'
    Assert-True ($result.DeletedCount -eq 3) 'The cleanup result must count only confirmed old full backups'
    Assert-True ([IO.File]::ReadAllText($walMarker) -eq 'keep wal') 'Backup retention must not remove WAL files'
    $statuses = @(Get-ChildItem -LiteralPath $statusRoot -File -Filter '*.json' | ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8 | ConvertFrom-Json })
    Assert-True (@($statuses | Where-Object { $_.kind -eq 'FILES' -and $_.status -eq 'OK' -and $_.target -eq 'backup-retention' }).Count -eq 1) 'A successful cleanup must write one FILES status'

    $unsafeRoot = Join-Path $tempRoot 'unsafe\base'
    New-Item -ItemType Directory -Path $unsafeRoot | Out-Null
    $unsafeStatus = Join-Path $tempRoot 'unsafe-status'
    New-Item -ItemType Directory -Path $unsafeStatus | Out-Null
    $safeButOld = New-TestFullBackup $unsafeRoot $unsafeStatus $outsideMonthlyWindow
    $unrecognized = Join-Path $unsafeRoot 'partial-backup'
    New-Item -ItemType Directory -Path $unrecognized | Out-Null
    Assert-Throws {
        Invoke-EamBackupRetention -BackupDirectory $unsafeRoot -StatusDirectory $unsafeStatus -TargetId 'backup-retention' -Now $now
    } 'An unrecognized directory must fail closed before deleting recognized backups'
    Assert-True ([IO.Directory]::Exists($safeButOld)) 'A failed preflight must not partially delete recognized backups'
    Assert-True ([IO.Directory]::Exists($unrecognized)) 'Unknown backup entries must be preserved'
    $unsafeStatuses = @(Get-ChildItem -LiteralPath $unsafeStatus -File -Filter '*.json' | ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8 | ConvertFrom-Json })
    Assert-True (@($unsafeStatuses | Where-Object { $_.kind -eq 'FILES' -and $_.status -eq 'FAILED' }).Count -eq 1) 'A failed cleanup preflight must write a FAILED FILES status'

    $missingStatusRoot = Join-Path $tempRoot 'unmatched\base'
    $missingStatusDirectory = Join-Path $tempRoot 'unmatched-status'
    New-Item -ItemType Directory -Path $missingStatusRoot,$missingStatusDirectory | Out-Null
    $unmatched = Join-Path $missingStatusRoot '20250915-0100-full'
    New-Item -ItemType Directory -Path $unmatched | Out-Null
    [IO.File]::WriteAllText((Join-Path $unmatched 'backup_manifest'), '{"Files":[]}')
    Assert-Throws {
        Invoke-EamBackupRetention -BackupDirectory $missingStatusRoot -StatusDirectory $missingStatusDirectory -TargetId 'backup-retention' -Now $now
    } 'A backup without a unique successful DB_FULL status must fail closed'
    Assert-True ([IO.Directory]::Exists($unmatched)) 'A backup with no successful status must be preserved'
    $failedRoot = Join-Path $tempRoot 'failed\base'
    $failedStatus = Join-Path $tempRoot 'failed-status'
    New-Item -ItemType Directory -Path $failedRoot,$failedStatus | Out-Null
    $failedAt = Convert-ToLocalOffset ([datetime]::new(2025,9,15,1,0,0))
    $failedBackup = Join-Path $failedRoot ($failedAt.LocalDateTime.ToString('yyyyMMdd-HHmm') + '-full')
    New-Item -ItemType Directory -Path $failedBackup | Out-Null
    [IO.File]::WriteAllText((Join-Path $failedBackup 'backup_manifest'), '{"Files":[]}')
    $null = Write-EamBackupStatus -StatusDirectory $failedStatus -Kind 'DB_FULL' -StartedAt $failedAt -Succeeded $false -SizeBytes $null -TargetId 'failed-full'
    Assert-Throws {
        Invoke-EamBackupRetention -BackupDirectory $failedRoot -StatusDirectory $failedStatus -TargetId 'backup-retention' -Now $now
    } 'A backup with a failed DB_FULL status must fail closed'
    Assert-True ([IO.Directory]::Exists($failedBackup)) 'A failed full backup directory must be preserved'

    $duplicateRoot = Join-Path $tempRoot 'duplicate\base'
    $duplicateStatus = Join-Path $tempRoot 'duplicate-status'
    New-Item -ItemType Directory -Path $duplicateRoot,$duplicateStatus | Out-Null
    $duplicateAt = Convert-ToLocalOffset ([datetime]::new(2025,8,18,1,0,0))
    $duplicateBackup = New-TestFullBackup $duplicateRoot $duplicateStatus $duplicateAt
    $null = Write-EamBackupStatus -StatusDirectory $duplicateStatus -Kind 'DB_FULL' -StartedAt $duplicateAt -Succeeded $false -SizeBytes $null -TargetId 'duplicate-full'
    Assert-Throws {
        Invoke-EamBackupRetention -BackupDirectory $duplicateRoot -StatusDirectory $duplicateStatus -TargetId 'backup-retention' -Now $now
    } 'Duplicate DB_FULL statuses for the same backup minute must fail closed'
    Assert-True ([IO.Directory]::Exists($duplicateBackup)) 'Ambiguous backup status evidence must preserve the backup'
    $associationRoot = Join-Path $tempRoot 'missing-association\base'
    $associationStatus = Join-Path $tempRoot 'missing-association-status'
    New-Item -ItemType Directory -Path $associationRoot,$associationStatus | Out-Null
    $associationBackup = New-TestFullBackup $associationRoot $associationStatus $outsideMonthlyWindow
    # 精确删除本次独占夹具元数据，用于失败关闭负向；不触及开发库。
    Remove-Item -LiteralPath ($associationBackup + '.eam.json') -Force
    Assert-Throws {
        Invoke-EamBackupRetention -BackupDirectory $associationRoot -StatusDirectory $associationStatus -TargetId 'backup-retention' -Now $now
    } 'Missing backup association must fail closed'
    Assert-True ([IO.Directory]::Exists($associationBackup)) 'Missing association must preserve the backup directory'

    $entryBase = Join-Path $tempRoot 'entry\base'
    $entryStatus = Join-Path $tempRoot 'entry-status'
    New-Item -ItemType Directory -Path $entryBase,$entryStatus | Out-Null
    $entryBackup = New-TestFullBackup $entryBase $entryStatus ([DateTimeOffset]::Now.AddDays(-2))
    $entryPoint = Join-Path $PSScriptRoot '..\cleanup-backups.ps1'
    $entryArguments = @('-NoProfile','-ExecutionPolicy','Bypass','-File',$entryPoint,'-BackupDirectory',$entryBase,'-StatusDirectory',$entryStatus,'-TargetId','backup-retention')
    & powershell.exe @entryArguments *> $null
    $entryExitCode = $LASTEXITCODE
    Assert-True ($entryExitCode -eq 0) 'The cleanup command entry point must succeed with paths containing spaces'
    Assert-True ([IO.Directory]::Exists($entryBackup)) 'The command entry point must preserve recent full backups'
    Write-Output ('PASS: backup retention command contract (' + $script:assertions + ' assertions)')
} finally {
    $fullTempPath = [IO.Path]::GetFullPath($tempRoot)
    if ($fullTempPath.StartsWith($tempBase, [StringComparison]::OrdinalIgnoreCase) -and $fullTempPath -ne $tempBase.TrimEnd('\')) {
        Remove-Item -LiteralPath $fullTempPath -Recurse -Force
    } else {
        throw 'Test directory is outside the system temp directory; refusing cleanup.'
    }
}
