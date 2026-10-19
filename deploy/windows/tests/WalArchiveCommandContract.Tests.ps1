$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$modulePath = Join-Path $PSScriptRoot '..\backup.psm1'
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

$tempBase = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\') + '\'
$tempRoot = Join-Path $tempBase ('eam wp118 wal-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
try {
    $archive = Join-Path $tempRoot 'archive'
    $status = Join-Path $tempRoot 'status'
    New-Item -ItemType Directory -Path $archive,$status | Out-Null

    $walName = '000000010000000000000001'
    $source = Join-Path $tempRoot 'source'
    New-Item -ItemType Directory -Path $source | Out-Null
    $sourcePath = Join-Path $source $walName
    [IO.File]::WriteAllBytes($sourcePath, [byte[]](0,1,2,3,5,8,13,21))
    $sourceHash = (Get-FileHash -LiteralPath $sourcePath -Algorithm SHA256).Hash

    $first = Copy-EamWalSegment -SourcePath $sourcePath -FileName $walName -ArchiveDirectory $archive -StatusDirectory $status -TargetId 'local-wal'
    $targetPath = Join-Path $archive $walName
    Assert-True ($first -and [IO.File]::Exists($targetPath)) 'A valid WAL segment must be copied'
    Assert-True ((Get-FileHash -LiteralPath $targetPath -Algorithm SHA256).Hash -eq $sourceHash) 'The copied WAL segment must preserve exact bytes'
    Assert-True ([IO.File]::Exists($sourcePath)) 'Archiving must preserve the PostgreSQL source WAL file'

    $duplicate = Copy-EamWalSegment -SourcePath $sourcePath -FileName $walName -ArchiveDirectory $archive -StatusDirectory $status -TargetId 'local-wal'
    Assert-True $duplicate 'An identical already-archived WAL segment must be idempotent'
    Assert-True ((Get-ChildItem -LiteralPath $archive -File | Measure-Object).Count -eq 1) 'An identical retry must not replace or duplicate the archived segment'

    $statusFiles = @(Get-ChildItem -LiteralPath $status -File -Filter '*.json')
    Assert-True ($statusFiles.Count -eq 2) 'Each successful archive attempt must append one status file'
    $firstStatus = Get-Content -LiteralPath $statusFiles[0].FullName -Raw -Encoding UTF8 | ConvertFrom-Json
    Assert-True ($firstStatus.kind -eq 'WAL_ARCHIVE' -and $firstStatus.status -eq 'OK') 'Successful archive status must use the WAL_ARCHIVE contract'
    Assert-True ($firstStatus.target -eq 'local-wal') 'Archive status must expose only the target identifier'
    Assert-True (-not $firstStatus.message.Contains($sourcePath)) 'Archive status must not expose the source path'

    $conflictSource = Join-Path $tempRoot 'conflict'
    New-Item -ItemType Directory -Path $conflictSource | Out-Null
    $conflictPath = Join-Path $conflictSource $walName
    [IO.File]::WriteAllBytes($conflictPath, [byte[]](34,55,89))
    Assert-Throws {
        Copy-EamWalSegment -SourcePath $conflictPath -FileName $walName -ArchiveDirectory $archive -StatusDirectory $status -TargetId 'local-wal'
    } 'A different WAL payload at an existing archive name must be rejected'
    Assert-True ((Get-FileHash -LiteralPath $targetPath -Algorithm SHA256).Hash -eq $sourceHash) 'A conflicting retry must leave the original archived segment unchanged'
    $failedStatus = Get-ChildItem -LiteralPath $status -File -Filter '*.json' | ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8 | ConvertFrom-Json } | Where-Object { $_.status -eq 'FAILED' } | Select-Object -First 1
    Assert-True ($null -ne $failedStatus -and $failedStatus.kind -eq 'WAL_ARCHIVE') 'A rejected archive must append a failed status'
    Assert-True (-not $failedStatus.message.Contains($conflictPath)) 'A failed archive status must not expose source paths'

    $escapedName = '..\outside.wal'
    Assert-Throws {
        Copy-EamWalSegment -SourcePath $sourcePath -FileName $escapedName -ArchiveDirectory $archive -StatusDirectory $status -TargetId 'local-wal'
    } 'A traversal or non-segment name must be rejected'
    Assert-True (-not [IO.File]::Exists((Join-Path $tempRoot 'outside.wal'))) 'A rejected name must not escape the archive directory'

    $raceArchive = Join-Path $tempRoot 'race-archive'
    $raceStatus = Join-Path $tempRoot 'race-status'
    New-Item -ItemType Directory -Path $raceArchive,$raceStatus | Out-Null
    $jobs = @(
        1..4 | ForEach-Object {
            Start-Job -ArgumentList $modulePath,$sourcePath,$walName,$raceArchive,$raceStatus -ScriptBlock {
                param($Path,$InputPath,$Name,$ArchivePath,$StatusPath)
                $ErrorActionPreference = 'Stop'
                Import-Module -Name $Path -Force
                Copy-EamWalSegment -SourcePath $InputPath -FileName $Name -ArchiveDirectory $ArchivePath -StatusDirectory $StatusPath -TargetId 'race-wal'
            }
        }
    )
    $jobs | Wait-Job | Out-Null
    $jobResults = @($jobs | Receive-Job -ErrorAction Stop)
    $jobs | Remove-Job -Force
    Assert-True ($jobResults.Count -eq 4 -and @($jobResults | Where-Object { $_ -ne $true }).Count -eq 0) 'Concurrent identical WAL archive attempts must all succeed idempotently'
    Assert-True ((Get-ChildItem -LiteralPath $raceArchive -File | Measure-Object).Count -eq 1) 'Concurrent attempts must publish exactly one final WAL file'
    Assert-True ((Get-ChildItem -LiteralPath $raceStatus -File -Filter '*.json' | Measure-Object).Count -eq 4) 'Concurrent attempts must append four distinct status files'

    $missingStatus = Join-Path $tempRoot 'missing-status'
    $statusFailArchive = Join-Path $tempRoot 'status-fail-archive'
    New-Item -ItemType Directory -Path $statusFailArchive | Out-Null
    Assert-Throws {
        Copy-EamWalSegment -SourcePath $sourcePath -FileName $walName -ArchiveDirectory $statusFailArchive -StatusDirectory $missingStatus -TargetId 'status-fail'
    } 'The archiver must not report success when its required status write fails'
    Assert-True ([IO.File]::Exists((Join-Path $statusFailArchive $walName))) 'A status write failure must retain the already archived WAL for idempotent retry'

    $commandArchive = Join-Path $tempRoot 'command archive'
    $commandStatus = Join-Path $tempRoot 'command status'
    New-Item -ItemType Directory -Path $commandArchive,$commandStatus | Out-Null
    $archiveScript = (Resolve-Path (Join-Path $PSScriptRoot '..\archive-wal.ps1')).Path
    $powershellExe = Join-Path $PSHOME 'powershell.exe'
    & $powershellExe -NoProfile -ExecutionPolicy Bypass -File $archiveScript -SourcePath $sourcePath -FileName $walName -ArchiveDirectory $commandArchive -StatusDirectory $commandStatus -TargetId 'command-wal'
    $commandExitCode = $LASTEXITCODE
    Assert-True ($commandExitCode -eq 0) 'The PostgreSQL archive command wrapper must return zero after durable archive and status writes'
    Assert-True ([IO.File]::Exists((Join-Path $commandArchive $walName))) 'The command wrapper must publish the WAL segment'

    $commandStatusMissing = Join-Path $tempRoot 'missing command status'
    $previousErrorActionPreference = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $commandFailureOutput = & $powershellExe -NoProfile -ExecutionPolicy Bypass -File $archiveScript -SourcePath $sourcePath -FileName $walName -ArchiveDirectory $commandArchive -StatusDirectory $commandStatusMissing -TargetId 'command-wal' 2>&1 | Out-String
    $commandFailureExitCode = $LASTEXITCODE
    $ErrorActionPreference = $previousErrorActionPreference
    Assert-True ($commandFailureExitCode -ne 0) 'The PostgreSQL archive command wrapper must return nonzero when its status contract cannot be written'
    Assert-True (-not $commandFailureOutput.Contains($sourcePath)) 'The command wrapper must not print a source path on failure'

    Write-Output ('PASS: WAL archive command contract (' + $script:assertions + ' assertions)')
} finally {
    $tempFull = [IO.Path]::GetFullPath($tempRoot)
    if ($tempFull.StartsWith($tempBase, [StringComparison]::OrdinalIgnoreCase) -and $tempFull -ne $tempBase.TrimEnd('\')) {
        Remove-Item -LiteralPath $tempFull -Recurse -Force
    } else {
        throw 'Test directory is outside the system temp directory; refusing cleanup.'
    }
}
