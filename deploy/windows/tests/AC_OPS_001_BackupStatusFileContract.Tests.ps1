$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$modulePath = Join-Path $PSScriptRoot '..\common.psm1'
Import-Module -Name $modulePath -Force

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

$tempRoot = Join-Path ([IO.Path]::GetTempPath()) ('eam-wp118-status-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
try {
    $started = [DateTimeOffset]::Parse('2026-10-01T00:00:00+00:00')
    $finished = $started.AddMinutes(3)
    $first = Write-EamBackupStatus -StatusDirectory $tempRoot -Kind 'DB_FULL' -StartedAt $started -FinishedAt $finished -Succeeded $true -SizeBytes 1024 -TargetId 'local-backup'
    $second = Write-EamBackupStatus -StatusDirectory $tempRoot -Kind 'DB_FULL' -StartedAt $started -FinishedAt $finished -Succeeded $true -SizeBytes 1024 -TargetId 'local-backup'
    Assert-True ($first -ne $second) 'Each execution must create a unique status file'

    $json = Get-Content -LiteralPath $first -Raw -Encoding UTF8 | ConvertFrom-Json
    $jsonBytes = [IO.File]::ReadAllBytes($first)
    Assert-True (-not ($jsonBytes.Length -ge 3 -and $jsonBytes[0] -eq 239 -and $jsonBytes[1] -eq 187 -and $jsonBytes[2] -eq 191)) 'Status JSON must be UTF-8 without a BOM'
    $expected = @('kind','startedAt','finishedAt','status','sizeBytes','target','message')
    $actual = @($json.PSObject.Properties.Name | Sort-Object)
    $expectedSorted = @($expected | Sort-Object)
    Assert-True (($actual -join ',') -eq ($expectedSorted -join ',')) 'Status fields must exactly match Q-192'
    Assert-True ($json.kind -eq 'DB_FULL' -and $json.status -eq 'OK') 'Success must map to DB_FULL/OK'
    Assert-True ($json.sizeBytes -eq 1024) 'Status must retain nonnegative size'
    Assert-True ($json.target -eq 'local-backup') 'Target must be a safe id without a path'
    $expectedMessage = -join @([char]0x5907,[char]0x4efd,[char]0x4efb,[char]0x52a1,[char]0x6210,[char]0x529f)
    Assert-True ($json.message -eq $expectedMessage) 'Message must be the fixed safe summary'
    Assert-True ((Get-ChildItem -LiteralPath $tempRoot -File | Measure-Object).Count -eq 2) 'Runs must not overwrite status files'

    $failed = Write-EamBackupStatus -StatusDirectory $tempRoot -Kind 'WAL_ARCHIVE' -StartedAt $started -Succeeded $false -SizeBytes $null -TargetId 'local-backup'
    $failedJson = Get-Content -LiteralPath $failed -Raw -Encoding UTF8 | ConvertFrom-Json
    $failedProperties = @($failedJson.PSObject.Properties.Name | Sort-Object)
    Assert-True (($failedProperties -join ',') -eq ($expectedSorted -join ',')) 'Failure status must retain the same exact field set'
    Assert-True ($failedJson.kind -eq 'WAL_ARCHIVE' -and $failedJson.status -eq 'FAILED') 'Failure must retain its task kind and status'
    Assert-True ($null -eq $failedJson.finishedAt -and $null -eq $failedJson.sizeBytes) 'Incomplete failure may omit finish time and size'
    $failureMessage = -join @([char]0x5907,[char]0x4efd,[char]0x4efb,[char]0x52a1,[char]0x5931,[char]0x8d25)
    Assert-True ($failedJson.message -eq $failureMessage) 'Failure must use the fixed safe summary'
    Assert-Throws { Write-EamBackupStatus -StatusDirectory $tempRoot -Kind 'DB_FULL' -StartedAt $started -Succeeded $true -SizeBytes 10 -TargetId 'local-backup' } 'Success without finish time must be rejected'
    Assert-Throws { Write-EamBackupStatus -StatusDirectory $tempRoot -Kind 'DB_FULL' -StartedAt $started -FinishedAt $finished -Succeeded $true -SizeBytes $null -TargetId 'local-backup' } 'Success without size must be rejected'

    $regularFile = Join-Path $tempRoot 'not-a-directory'
    [IO.File]::WriteAllText($regularFile, 'test')
    Assert-Throws { Write-EamBackupStatus -StatusDirectory $regularFile -Kind 'DB_FULL' -StartedAt $started -FinishedAt $finished -Succeeded $true -SizeBytes 1 -TargetId 'local-backup' } 'A regular file cannot be used as the status directory'

    Assert-Throws { Write-EamBackupStatus -StatusDirectory $tempRoot -Kind 'UNKNOWN' -StartedAt $started -FinishedAt $finished -Succeeded $true -SizeBytes 1 -TargetId 'local-backup' } 'Unknown kind must be rejected'
    Assert-Throws { Write-EamBackupStatus -StatusDirectory $tempRoot -Kind 'DB_FULL' -StartedAt $started -FinishedAt $finished -Succeeded $true -SizeBytes -1 -TargetId 'local-backup' } 'Negative size must be rejected'
    Assert-Throws { Write-EamBackupStatus -StatusDirectory $tempRoot -Kind 'DB_FULL' -StartedAt $started -FinishedAt $finished -Succeeded $true -SizeBytes 1 -TargetId 'E:\Backup\base' } 'Target path must be rejected'
    Assert-Throws { Write-EamBackupStatus -StatusDirectory $tempRoot -Kind 'DB_FULL' -StartedAt $finished -FinishedAt $started -Succeeded $true -SizeBytes 1 -TargetId 'local-backup' } 'Finish before start must be rejected'

    Write-Output ('PASS: AC-OPS-001 status file contract fragment (' + $script:assertions + ' assertions)')
} finally {
    $tempFull = [IO.Path]::GetFullPath($tempRoot)
    $tempBase = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
    if ($tempFull.StartsWith($tempBase, [StringComparison]::OrdinalIgnoreCase) -and $tempFull -ne $tempBase) {
        Remove-Item -LiteralPath $tempFull -Recurse -Force
    } else {
        throw 'Test directory is outside the system temp directory; refusing cleanup.'
    }
}
