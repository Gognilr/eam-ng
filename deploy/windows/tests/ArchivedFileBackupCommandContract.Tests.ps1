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
$tempRoot = Join-Path $tempBase ('eam archived file backup ' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
try {
    $year = [DateTime]::Now.Year - 1
    $archiveRoot = Join-Path $tempRoot ('ARCHIVE_' + $year)
    $backupRoot = Join-Path $tempRoot 'nas archive backups'
    $statusRoot = Join-Path $tempRoot 'ops status'
    New-Item -ItemType Directory -Path $archiveRoot,$backupRoot,$statusRoot | Out-Null
    $sourceFile = Join-Path $archiveRoot ('photos\' + $year + '\10\archived.jpg')
    New-Item -ItemType Directory -Path (Split-Path -Parent $sourceFile) -Force | Out-Null
    [IO.File]::WriteAllText($sourceFile, 'archived image bytes')
    $robocopyPath = Join-Path $env:SystemRoot 'System32\robocopy.exe'
    $checksumSourceRoot = Join-Path $tempRoot 'checksum source'
    $checksumDestinationRoot = Join-Path $tempRoot 'checksum destination'
    $checksumSourceFile = Join-Path $checksumSourceRoot 'photos\proof.bin'
    $checksumDestinationFile = Join-Path $checksumDestinationRoot 'photos\proof.bin'
    $null = New-Item -ItemType Directory -Path (Split-Path -Parent $checksumSourceFile),(Split-Path -Parent $checksumDestinationFile) -Force
    [IO.File]::WriteAllText($checksumSourceFile, 'source bytes')
    [IO.File]::Copy($checksumSourceFile, $checksumDestinationFile)
    $checksumSourceTime = [IO.File]::GetLastWriteTimeUtc($checksumSourceFile)
    [IO.File]::SetLastWriteTimeUtc($checksumDestinationFile, $checksumSourceTime)
    $fileBackupModule = Get-Module file-backup
    $identicalChecksumThrew = $false
    try {
        $null = $fileBackupModule.Invoke({
            param($Source, $Destination)
            Assert-EamFileBackupMatchesSource -Source $Source -Destination $Destination -VerifySha256
        }, @($checksumSourceRoot, $checksumDestinationRoot))
    } catch {
        $identicalChecksumThrew = $true
    }
    Assert-True (-not $identicalChecksumThrew) 'Identical source and destination files must pass SHA-256 verification'

    [IO.File]::WriteAllText($checksumDestinationFile, 'tampered data')
    [IO.File]::SetLastWriteTimeUtc($checksumDestinationFile, $checksumSourceTime)
    Assert-Throws {
        $null = $fileBackupModule.Invoke({
            param($Source, $Destination)
            Assert-EamFileBackupMatchesSource -Source $Source -Destination $Destination -VerifySha256
        }, @($checksumSourceRoot, $checksumDestinationRoot))
    } 'Different contents with matching size and timestamp must fail SHA-256 verification'
    # Q-417：只保护本次临时status根，真实低权token沿生产契约检查。
    Assert-Throws {
        $fileBackupModule.Invoke({param($Root,$Status) Get-EamArchivedFileTreeManifest -Root $Root -StatusDirectory $Status}, @($archiveRoot,$statusRoot))
    } 'An inherited, unprotected scratch directory must be rejected'
    $resolvedStatus = [IO.Path]::GetFullPath($statusRoot)
    $resolvedTemp = [IO.Path]::GetFullPath($tempRoot).TrimEnd('\') + '\'
    if (-not $resolvedStatus.StartsWith($resolvedTemp,[StringComparison]::OrdinalIgnoreCase)) { throw 'Fixture ACL target escaped the owned temporary root.' }
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    try {
        $principal = New-Object Security.Principal.WindowsPrincipal($identity)
        Assert-True (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) 'Archive acceptance requires the actual low-privilege token'
        $acl = New-Object Security.AccessControl.DirectorySecurity
        $acl.SetAccessRuleProtection($true,$false)
        foreach ($sid in @('S-1-5-18','S-1-5-32-544',$identity.User.Value)) {
            $rights = if ($sid -eq $identity.User.Value) { [Security.AccessControl.FileSystemRights]::Modify } else { [Security.AccessControl.FileSystemRights]::FullControl }
            $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule(
                (New-Object Security.Principal.SecurityIdentifier($sid)),$rights,
                ([Security.AccessControl.InheritanceFlags]::ContainerInherit -bor [Security.AccessControl.InheritanceFlags]::ObjectInherit),
                [Security.AccessControl.PropagationFlags]::None,[Security.AccessControl.AccessControlType]::Allow)))
        }
        Set-Acl -LiteralPath $resolvedStatus -AclObject $acl -ErrorAction Stop
    } finally { $identity.Dispose() }
    Assert-True ([IO.File]::Exists($robocopyPath)) 'The Windows Robocopy executable must be present at the explicit system path'

    $entryPoint = Join-Path $PSScriptRoot '..\backup-archived-files.ps1'
    $entryArguments = @('-NoProfile','-ExecutionPolicy','Bypass','-File',$entryPoint,'-ArchiveDirectory',$archiveRoot,'-BackupRoot',$backupRoot,'-StatusDirectory',$statusRoot,'-RobocopyPath',$robocopyPath,'-Year',$year.ToString())
    & powershell.exe @entryArguments *> $null
    $entryExitCode = $LASTEXITCODE
    $finalBackup = Join-Path $backupRoot ('ARCHIVE_' + $year)
    $backupFile = Join-Path $finalBackup ('photos\' + $year + '\10\archived.jpg')
    Assert-True ($entryExitCode -eq 0) 'The one-time archive command entry point must support paths containing spaces'
    Assert-True ([IO.File]::Exists($backupFile)) 'The archived year must be copied into its explicit destination'
    Assert-True ([IO.File]::Exists($sourceFile)) 'The archive source must remain unchanged'
    Assert-True (@(Get-ChildItem -LiteralPath $backupRoot -Force).Count -eq 2) 'Successful publication must leave only the archived directory and its completion marker, with no staging directory'
    $completionMarker = $finalBackup + '.eam-complete.json'
    Assert-True ([IO.File]::Exists($completionMarker)) 'A completed archive backup must publish its completion marker'
    $marker = [IO.File]::ReadAllText($completionMarker) | ConvertFrom-Json
    Assert-True ($marker.schemaVersion -eq 1 -and $marker.kind -ceq 'ARCHIVED_FILES' -and $marker.year -eq $year -and $marker.fileCount -eq 1 -and $marker.treeSha256 -cmatch '^[a-f0-9]{64}$') 'The marker must identify the copied year, file count and verified tree digest'

    [IO.File]::WriteAllText($backupFile, 'preserve existing target')
    Assert-Throws {
        Invoke-EamArchivedFileBackup -ArchiveDirectory $archiveRoot -BackupRoot $backupRoot -StatusDirectory $statusRoot -RobocopyPath $robocopyPath -Year $year.ToString()
    } 'An existing archived-year target must fail closed instead of overwriting it'
    Assert-True ([IO.File]::ReadAllText($backupFile) -eq 'preserve existing target') 'A repeated one-time backup must preserve existing target contents'
    $statuses = @(Get-ChildItem -LiteralPath $statusRoot -File -Filter '*.json' | ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8 | ConvertFrom-Json })
    Assert-True (@($statuses | Where-Object { $_.kind -eq 'FILES' -and $_.status -eq 'OK' }).Count -eq 1) 'A completed archive copy must write one FILES success status'
    Assert-True (@($statuses | Where-Object { $_.kind -eq 'FILES' -and $_.status -eq 'FAILED' }).Count -eq 1) 'Refusing an existing target must write a FILES failure status'
    Write-Output ('PASS: archived file backup command contract (' + $script:assertions + ' assertions)')
} finally {
    $fullTempPath = [IO.Path]::GetFullPath($tempRoot)
    if ($fullTempPath.StartsWith($tempBase, [StringComparison]::OrdinalIgnoreCase) -and $fullTempPath -ne $tempBase.TrimEnd('\')) {
        Remove-Item -LiteralPath $fullTempPath -Recurse -Force
    } else {
        throw 'Test directory is outside the system temp directory; refusing cleanup.'
    }
}
