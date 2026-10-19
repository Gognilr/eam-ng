$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$modulePath = Join-Path $PSScriptRoot '..\database-backup.psm1'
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
function New-TestPgpassAcl([string]$TaskSid, [string]$Mode = 'Valid') {
    $acl = New-Object System.Security.AccessControl.FileSecurity
    $acl.SetAccessRuleProtection($true, $false)
    $task = New-Object Security.Principal.SecurityIdentifier($TaskSid)
    $system = New-Object Security.Principal.SecurityIdentifier('S-1-5-18')
    $administrators = New-Object Security.Principal.SecurityIdentifier('S-1-5-32-544')
    $taskRights = if ($Mode -eq 'TaskWrite') { [Security.AccessControl.FileSystemRights]::Modify } else { [Security.AccessControl.FileSystemRights]::Read }
    if ($Mode -ne 'MissingTask') {
        $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule($task, $taskRights, [Security.AccessControl.AccessControlType]::Allow)))
    }
    $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule($system, [Security.AccessControl.FileSystemRights]::FullControl, [Security.AccessControl.AccessControlType]::Allow)))
    $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule($administrators, [Security.AccessControl.FileSystemRights]::FullControl, [Security.AccessControl.AccessControlType]::Allow)))
    if ($Mode -eq 'ExtraPrincipal') {
        $users = New-Object Security.Principal.SecurityIdentifier('S-1-5-32-545')
        $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule($users, [Security.AccessControl.FileSystemRights]::Read, [Security.AccessControl.AccessControlType]::Allow)))
    }
    if ($Mode -eq 'DenyTask') {
        $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule($task, [Security.AccessControl.FileSystemRights]::Read, [Security.AccessControl.AccessControlType]::Deny)))
    }
    return $acl
}

$tempBase = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\') + '\'
$tempRoot = Join-Path $tempBase ('eam wp118 q244 credentials-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
$environmentNames = @('PGPASSFILE', 'EAM_TEST_BASE_ARGS')
$previousEnvironment = @{}
foreach ($name in $environmentNames) { $previousEnvironment[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }

try {
    $credentialPath = Join-Path $tempRoot 'external pgpass placeholder'
    [IO.File]::WriteAllText($credentialPath, 'synthetic credential placeholder')
    $expectedTaskSid = 'S-1-5-21-111111111-222222222-333333333-4444'

    $validAcl = New-TestPgpassAcl -TaskSid $expectedTaskSid
    Assert-EamPgpassAclRules -AccessControl $validAcl -ExpectedTaskIdentitySid $expectedTaskSid
    Assert-True $true 'A protected pgpass DACL with only the task account, SYSTEM and Administrators must pass'

    foreach ($mode in @('MissingTask', 'TaskWrite', 'ExtraPrincipal', 'DenyTask')) {
        $invalidAcl = New-TestPgpassAcl -TaskSid $expectedTaskSid -Mode $mode
        Assert-Throws {
            Assert-EamPgpassAclRules -AccessControl $invalidAcl -ExpectedTaskIdentitySid $expectedTaskSid
        } ('Unsafe pgpass ACL must be rejected: ' + $mode)
    }

    $inheritedAcl = New-TestPgpassAcl -TaskSid $expectedTaskSid
    $inheritedAcl.SetAccessRuleProtection($false, $true)
    Assert-Throws {
        Assert-EamPgpassAclRules -AccessControl $inheritedAcl -ExpectedTaskIdentitySid $expectedTaskSid
    } 'A pgpass DACL that inherits permissions must be rejected'
    Assert-Throws {
        Assert-EamPgpassFileAcl -Path $credentialPath -ExpectedTaskIdentitySid $expectedTaskSid
    } 'A filesystem pgpass file with inherited or extra access must be rejected'

    $argumentsLog = Join-Path $tempRoot 'base-arguments.txt'
    [Environment]::SetEnvironmentVariable('EAM_TEST_BASE_ARGS', $argumentsLog, 'Process')
    $baseBackupTool = Join-Path $tempRoot 'pg_basebackup.cmd'
    $baseBackupStub = '@echo off`r`necho %*>>"%EAM_TEST_BASE_ARGS%"`r`nexit /b 0`r`n'.Replace('`r`n', "`r`n")
    [IO.File]::WriteAllText($baseBackupTool, $baseBackupStub, [Text.Encoding]::ASCII)
    $status = Join-Path $tempRoot 'status'
    $backupRoot = Join-Path $tempRoot 'backup'
    New-Item -ItemType Directory -Path $status,$backupRoot | Out-Null
    [Environment]::SetEnvironmentVariable('PGPASSFILE', $credentialPath, 'Process')
    Assert-Throws {
        New-EamDatabaseBackup -Kind 'DB_FULL' -BackupRoot $backupRoot -StatusDirectory $status -TargetId 'safe-target' -PgBaseBackupPath $baseBackupTool -PgVerifyBackupPath $baseBackupTool -ExpectedTaskIdentitySid $expectedTaskSid
    } 'The backup command must reject a caller whose Windows token does not match the registered task identity'
    Assert-True (-not [IO.File]::Exists($argumentsLog)) 'A mismatched caller identity must be rejected before PostgreSQL tools start'
    $failureStatuses = @(Get-ChildItem -LiteralPath $status -File -Filter '*.json' | ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8 | ConvertFrom-Json } | Where-Object { $_.kind -eq 'DB_FULL' -and $_.status -eq 'FAILED' })
    Assert-True ($failureStatuses.Count -eq 1) 'A caller identity failure must append one safe failed backup status'
    Assert-True (-not $failureStatuses[0].message.Contains('synthetic credential placeholder')) 'Credential contents must not enter backup status'

    Write-Output ('PASS: Q-244 backup credential access contract (' + $script:assertions + ' assertions)')
} finally {
    foreach ($name in $environmentNames) { [Environment]::SetEnvironmentVariable($name, $previousEnvironment[$name], 'Process') }
    $tempFull = [IO.Path]::GetFullPath($tempRoot)
    if ($tempFull.StartsWith($tempBase, [StringComparison]::OrdinalIgnoreCase) -and $tempFull -ne $tempBase.TrimEnd('\')) {
        Remove-Item -LiteralPath $tempFull -Recurse -Force
    } else {
        throw 'Test directory is outside the system temp directory; refusing cleanup.'
    }
}
