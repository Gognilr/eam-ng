$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$modulePath = Join-Path $PSScriptRoot '..\file-backup.psm1'
Import-Module -Name $modulePath -Force
$commonPath = Join-Path $PSScriptRoot '..\common.psm1'
Import-Module -Name $commonPath -Force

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
$tempRoot = Join-Path $tempBase ('eam file backup ' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
try {
    $onlineRoot = Join-Path $tempRoot 'EAM-Files'
    $backupRoot = Join-Path $tempRoot 'nas backup'
    $statusRoot = Join-Path $tempRoot 'ops status'
    $null = New-Item -ItemType Directory -Path $onlineRoot,$backupRoot,$statusRoot
    $year = [DateTime]::Now.Year
    $currentPhoto = Join-Path $onlineRoot ('photos\' + $year + '\10\photo.bin')
    $currentDocument = Join-Path $onlineRoot ('docs\' + $year + '\10\manual.txt')
    $oldYearPhoto = Join-Path $onlineRoot ('photos\' + ($year - 1) + '\12\archived.bin')
    $temporaryPart = Join-Path $onlineRoot ('temp\' + [DateTime]::Now.ToString('yyyyMMdd') + '\upload\part-00001')
    foreach ($path in @($currentPhoto,$currentDocument,$oldYearPhoto,$temporaryPart)) {
        $null = New-Item -ItemType Directory -Path (Split-Path -Parent $path) -Force
    }
    [IO.File]::WriteAllText($currentPhoto, 'photo')
    [IO.File]::WriteAllText($currentDocument, 'manual')
    [IO.File]::WriteAllText($oldYearPhoto, 'old year')
    [IO.File]::WriteAllText($temporaryPart, 'transient')
    $robocopyPath = Join-Path $env:SystemRoot 'System32\robocopy.exe'
    Assert-True ([IO.File]::Exists($robocopyPath)) 'The Windows Robocopy executable must be present at the explicit system path'

    $result = Invoke-EamOnlineFileBackup -OnlineDirectory $onlineRoot -BackupDirectory $backupRoot -StatusDirectory $statusRoot -RobocopyPath $robocopyPath
    $backupPhoto = Join-Path $backupRoot ('photos\' + $year + '\10\photo.bin')
    $backupDocument = Join-Path $backupRoot ('docs\' + $year + '\10\manual.txt')
    $backupOldYear = Join-Path $backupRoot ('photos\' + ($year - 1) + '\12\archived.bin')
    $backupTemporary = Join-Path $backupRoot ('temp\' + [DateTime]::Now.ToString('yyyyMMdd') + '\upload\part-00001')
    Assert-True ([IO.File]::Exists($backupPhoto)) 'The current-year photo must be copied'
    Assert-True ([IO.File]::Exists($backupDocument)) 'The current-year document must be copied'
    Assert-True (-not [IO.File]::Exists($backupOldYear)) 'The daily task must not copy an archived year'
    Assert-True (-not [IO.File]::Exists($backupTemporary)) 'Temporary upload parts outside the category/year layout must not be copied'
    Assert-True ($result.Year -eq $year -and $result.CategoryCount -eq 2) 'The result must describe the current-year categories copied'
    Assert-True ([IO.File]::ReadAllText($backupPhoto) -eq 'photo') 'Copied bytes must match the source'
    Assert-True (-not ($result.PSObject.Properties.Name -contains 'DeletedCount')) 'The backup must not report or perform target deletions'

    [IO.File]::WriteAllText($currentPhoto, 'photo updated')
    [IO.File]::SetLastWriteTime($currentPhoto, [DateTime]::Now.AddMinutes(2))
    $null = Invoke-EamOnlineFileBackup -OnlineDirectory $onlineRoot -BackupDirectory $backupRoot -StatusDirectory $statusRoot -RobocopyPath $robocopyPath
    Assert-True ([IO.File]::ReadAllText($backupPhoto) -eq 'photo updated') 'A later incremental run must update changed source files'

    $beforeFailure = [IO.File]::ReadAllText($backupPhoto)
    Assert-Throws {
        Invoke-EamOnlineFileBackup -OnlineDirectory $onlineRoot -BackupDirectory $backupRoot -StatusDirectory $statusRoot -RobocopyPath (Join-Path $tempRoot 'missing robocopy.exe')
    } 'A missing explicit Robocopy path must fail instead of falling back to PATH'
    Assert-True ([IO.File]::ReadAllText($backupPhoto) -eq $beforeFailure) 'A failed preflight must leave existing NAS backup data unchanged'

    $entryPoint = Join-Path $PSScriptRoot '..\backup-files.ps1'
    $entryArguments = @('-NoProfile','-ExecutionPolicy','Bypass','-File',$entryPoint,'-OnlineDirectory',$onlineRoot,'-BackupDirectory',$backupRoot,'-StatusDirectory',$statusRoot,'-RobocopyPath',$robocopyPath)
    & powershell.exe @entryArguments *> $null
    $entryExitCode = $LASTEXITCODE
    Assert-True ($entryExitCode -eq 0) 'The backup command entry point must support paths containing spaces'
    $statuses = @(Get-ChildItem -LiteralPath $statusRoot -File -Filter '*.json' | ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8 | ConvertFrom-Json })
    Assert-True (@($statuses | Where-Object { $_.kind -eq 'FILES' -and $_.status -eq 'FAILED' }).Count -eq 1) 'A failed file backup preflight must write a FAILED FILES status'
    Assert-True (@($statuses | Where-Object { $_.kind -eq 'FILES' -and $_.status -eq 'OK' }).Count -eq 3) 'Each successful file backup run must write a FILES status'
    Write-Output ('PASS: online file backup command contract (' + $script:assertions + ' assertions)')
} finally {
    $fullTempPath = [IO.Path]::GetFullPath($tempRoot)
    if ($fullTempPath.StartsWith($tempBase, [StringComparison]::OrdinalIgnoreCase) -and $fullTempPath -ne $tempBase.TrimEnd('\')) {
        Remove-Item -LiteralPath $fullTempPath -Recurse -Force
    } else {
        throw 'Test directory is outside the system temp directory; refusing cleanup.'
    }
}
