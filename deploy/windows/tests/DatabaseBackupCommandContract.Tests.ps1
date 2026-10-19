$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$modulePath = Join-Path $PSScriptRoot '..\database-backup.psm1'
$databaseBackupModule = Import-Module -Name $modulePath -Force -PassThru
$script:databaseBackupCore = $databaseBackupModule.NewBoundScriptBlock({
    param($parameters)
    New-EamDatabaseBackupCore @parameters
})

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
function Invoke-TestDatabaseBackupCore {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][ValidateSet('DB_FULL', 'DB_INCR')][string]$Kind,
        [Parameter(Mandatory = $true)][string]$BackupRoot,
        [Parameter(Mandatory = $true)][string]$StatusDirectory,
        [Parameter(Mandatory = $true)][ValidatePattern('^[A-Za-z0-9_.-]{1,128}$')][string]$TargetId,
        [Parameter(Mandatory = $true)][string]$PgBaseBackupPath,
        [Parameter(Mandatory = $true)][string]$PgVerifyBackupPath,
        [string]$ReferenceManifestPath
    )

    $arguments = @{
        Kind = $Kind
        BackupRoot = $BackupRoot
        StatusDirectory = $StatusDirectory
        TargetId = $TargetId
        PgBaseBackupPath = $PgBaseBackupPath
        PgVerifyBackupPath = $PgVerifyBackupPath
        ReferenceManifestPath = $ReferenceManifestPath
    }
    # Q-417：真实隔离工具环境不继承测试变量，控制文件仅属于本次临时夹具。
    foreach ($name in @('EAM_TEST_BASE_FAIL','EAM_TEST_VERIFY_FAIL')) {
        $control = Join-Path $script:backupFixtureRoot ($name + '.fixture')
        if ([Environment]::GetEnvironmentVariable($name,'Process') -eq '1') { [IO.File]::WriteAllText($control,'1') }
        elseif ([IO.File]::Exists($control)) { [IO.File]::Delete($control) }
    }
    & $script:databaseBackupCore $arguments
}

$tempBase = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\') + '\'
$tempRoot = Join-Path $tempBase ('eam wp118 database backup-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
$environmentNames = @(
    'PGPASSFILE',
    'EAM_TEST_BASE_ARGS',
    'EAM_TEST_VERIFY_ARGS',
    'EAM_TEST_BASE_FAIL',
    'EAM_TEST_VERIFY_FAIL'
)
$previousEnvironment = @{}
foreach ($name in $environmentNames) { $previousEnvironment[$name] = [Environment]::GetEnvironmentVariable($name, 'Process') }

try {
    $status = Join-Path $tempRoot 'status'
    $baseRoot = Join-Path $tempRoot 'base'
    $incrementalRoot = Join-Path $tempRoot 'incr'
    New-Item -ItemType Directory -Path $status,$baseRoot,$incrementalRoot | Out-Null

    $baseArgumentsLog = Join-Path $tempRoot 'base-arguments.txt'
    $verifyArgumentsLog = Join-Path $tempRoot 'verify-arguments.txt'
    $credentialFile = Join-Path $tempRoot 'external-pgpass-placeholder'
    [IO.File]::WriteAllText($credentialFile, 'synthetic test placeholder')
    [Environment]::SetEnvironmentVariable('EAM_TEST_BASE_ARGS', $baseArgumentsLog, 'Process')
    [Environment]::SetEnvironmentVariable('EAM_TEST_VERIFY_ARGS', $verifyArgumentsLog, 'Process')

    $script:backupFixtureRoot = $tempRoot
    $rejectedCmd = Join-Path $tempRoot 'pg_basebackup.cmd'
    [IO.File]::WriteAllText($rejectedCmd,'synthetic rejected command fixture')
    Assert-Throws { Invoke-EamPostgresBackupCommand -Path $rejectedCmd -Arguments @('--no-password') } 'A CMD substitute must be rejected by the real fixed executable contract'
    $baseBackupTool = Join-Path $tempRoot 'pg_basebackup.exe'
    $verifyTool = Join-Path $tempRoot 'pg_verifybackup.exe'
    # 合成工具仅验证调用协议，无PG连接、身份提供方或实际备份能力。
    $fixtureSource = @"
using System;
using System.IO;
using System.Diagnostics;
public static class EamWp118SyntheticBackupTool {
    public static int Main(string[] args) {
        try {
            string program = Process.GetCurrentProcess().MainModule.FileName;
            string root = Path.GetDirectoryName(program);
            bool isBase = Path.GetFileName(program) == "pg_basebackup.exe";
            string log = Path.Combine(root, isBase ? "base-arguments.txt" : "verify-arguments.txt");
            File.AppendAllText(log, String.Join(" ", args) + "\r\n");
            if (File.Exists(Path.Combine(root, isBase ? "EAM_TEST_BASE_FAIL.fixture" : "EAM_TEST_VERIFY_FAIL.fixture"))) return 9;
            if (isBase) {
                string destination = null;
                for (int i = 0; i + 1 < args.Length; i++) if (args[i] == "-D") destination = args[i + 1];
                if (destination == null || !Directory.Exists(destination)) return 8;
                File.WriteAllText(Path.Combine(destination,"backup_manifest"),"synthetic manifest");
                File.WriteAllText(Path.Combine(destination,"PG_VERSION"),"18");
                return 0;
            }
            return args.Length == 1 && File.Exists(Path.Combine(args[0],"backup_manifest")) ? 0 : 7;
        } catch { return 8; }
    }
}
"@
    Add-Type -TypeDefinition $fixtureSource -OutputAssembly $baseBackupTool -OutputType ConsoleApplication -ReferencedAssemblies 'System.dll','System.Core.dll' -ErrorAction Stop
    [IO.File]::Copy($baseBackupTool,$verifyTool)

    [Environment]::SetEnvironmentVariable('PGPASSFILE', $null, 'Process')
    Assert-Throws {
        Invoke-TestDatabaseBackupCore -Kind 'DB_FULL' -BackupRoot $baseRoot -StatusDirectory $status -TargetId 'local-backup' -PgBaseBackupPath $baseBackupTool -PgVerifyBackupPath $verifyTool
    } 'Database backup must fail closed when PGPASSFILE is not supplied'
    Assert-True (-not [IO.File]::Exists($baseArgumentsLog)) 'Missing PGPASSFILE must be rejected before invoking pg_basebackup'
    $missingCredentialStatus = Get-ChildItem -LiteralPath $status -File -Filter '*.json' | ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8 | ConvertFrom-Json } | Where-Object { $_.status -eq 'FAILED' } | Select-Object -First 1
    Assert-True ($null -ne $missingCredentialStatus -and $missingCredentialStatus.kind -eq 'DB_FULL') 'Missing PGPASSFILE must append a failed backup status'

    $credentialTarget = Join-Path $tempRoot 'credential target'
    $credentialJunction = Join-Path $tempRoot 'credential junction'
    New-Item -ItemType Directory -Path $credentialTarget | Out-Null
    [IO.File]::WriteAllText((Join-Path $credentialTarget 'external-placeholder'), 'synthetic junction target')
    New-Item -ItemType Junction -Path $credentialJunction -Target $credentialTarget | Out-Null
    $baseArgumentsBeforeJunction = if ([IO.File]::Exists($baseArgumentsLog)) { [IO.File]::ReadAllText($baseArgumentsLog) } else { '' }
    [Environment]::SetEnvironmentVariable('PGPASSFILE', (Join-Path $credentialJunction 'external-placeholder'), 'Process')
    Assert-Throws {
        Invoke-TestDatabaseBackupCore -Kind 'DB_FULL' -BackupRoot $baseRoot -StatusDirectory $status -TargetId 'local-backup' -PgBaseBackupPath $baseBackupTool -PgVerifyBackupPath $verifyTool
    } 'A PGPASSFILE path through a reparse point must be rejected'
    $baseArgumentsAfterJunction = if ([IO.File]::Exists($baseArgumentsLog)) { [IO.File]::ReadAllText($baseArgumentsLog) } else { '' }
    Assert-True ($baseArgumentsAfterJunction -eq $baseArgumentsBeforeJunction) 'A credential path through a reparse point must be rejected before starting PostgreSQL tools'
    [Environment]::SetEnvironmentVariable('PGPASSFILE', $credentialFile, 'Process')
    $fullResult = Invoke-TestDatabaseBackupCore -Kind 'DB_FULL' -BackupRoot $baseRoot -StatusDirectory $status -TargetId 'local-backup' -PgBaseBackupPath $baseBackupTool -PgVerifyBackupPath $verifyTool
    Assert-True $fullResult 'A verified full backup must return success'
    $fullDirectory = Get-ChildItem -LiteralPath $baseRoot -Directory | Select-Object -First 1
    Assert-True ($fullDirectory.Name -match '^\d{8}-\d{4}-full$') 'Full backup directory must follow the 14 naming contract'
    Assert-True ([IO.File]::Exists((Join-Path $fullDirectory.FullName 'backup_manifest'))) 'A successful full backup must retain its manifest'
    $fullStatus = Get-ChildItem -LiteralPath $status -File -Filter '*.json' | ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8 | ConvertFrom-Json } | Where-Object { $_.kind -eq 'DB_FULL' -and $_.status -eq 'OK' } | Select-Object -First 1
    Assert-True ($null -ne $fullStatus -and $fullStatus.sizeBytes -gt 0 -and $fullStatus.target -eq 'local-backup') 'A verified full backup must append a safe success status'
    Assert-True (-not $fullStatus.message.Contains($fullDirectory.FullName)) 'Backup status message must not expose its path'

    $baseArgs = Get-Content -LiteralPath $baseArgumentsLog -Raw -Encoding UTF8
    Assert-True ($baseArgs.Contains('--manifest-checksums=SHA256') -and $baseArgs.Contains('--wal-method=stream')) 'Full backup must request a SHA-256 manifest and streamed WAL'
    Assert-True ($baseArgs.Contains('eam_backup') -and $baseArgs.Contains('--no-password')) 'Full backup must use the configured backup role without interactive prompting'
    Assert-True (-not $baseArgs.Contains('synthetic test placeholder')) 'Credential file contents must never be sent as command arguments'
    $verifiedArgumentsAfterFull = Get-Content -LiteralPath $verifyArgumentsLog -Raw -Encoding UTF8
    Assert-True ($verifiedArgumentsAfterFull.Contains($fullDirectory.FullName)) 'A full backup must be verified after pg_basebackup succeeds'

    $referenceManifest = Join-Path $fullDirectory.FullName 'backup_manifest'
    $incrementalResult = Invoke-TestDatabaseBackupCore -Kind 'DB_INCR' -BackupRoot $incrementalRoot -StatusDirectory $status -TargetId 'local-backup' -PgBaseBackupPath $baseBackupTool -PgVerifyBackupPath $verifyTool -ReferenceManifestPath $referenceManifest
    Assert-True $incrementalResult 'An incremental backup from a known manifest must return success'
    $incrementalDirectory = Get-ChildItem -LiteralPath $incrementalRoot -Directory | Select-Object -First 1
    Assert-True ($incrementalDirectory.Name -match '^\d{8}-\d{4}-incr$') 'Incremental backup directory must follow the 14 naming contract'
    $allBaseArgs = Get-Content -LiteralPath $baseArgumentsLog -Raw -Encoding UTF8
    Assert-True ($allBaseArgs.Contains('--incremental=' + $referenceManifest)) 'Incremental backup must name the previous backup manifest explicitly'
    Assert-True ([IO.File]::Exists((Join-Path $incrementalDirectory.FullName 'backup_manifest'))) 'An incremental backup must retain its generated manifest'
    $verifyArgumentsAfterIncremental = Get-Content -LiteralPath $verifyArgumentsLog -Raw -Encoding UTF8
    Assert-True ($verifyArgumentsAfterIncremental -eq $verifiedArgumentsAfterFull) 'An incremental backup cannot be passed directly to pg_verifybackup; chain verification belongs to pg_combinebackup recovery'

    [Environment]::SetEnvironmentVariable('EAM_TEST_BASE_FAIL', '1', 'Process')
    Assert-Throws {
        Invoke-TestDatabaseBackupCore -Kind 'DB_FULL' -BackupRoot (Join-Path $tempRoot 'base-fail') -StatusDirectory $status -TargetId 'local-backup' -PgBaseBackupPath $baseBackupTool -PgVerifyBackupPath $verifyTool
    } 'A nonzero pg_basebackup result must fail the backup operation'
    [Environment]::SetEnvironmentVariable('EAM_TEST_BASE_FAIL', $null, 'Process')

    [Environment]::SetEnvironmentVariable('EAM_TEST_VERIFY_FAIL', '1', 'Process')
    Assert-Throws {
        Invoke-TestDatabaseBackupCore -Kind 'DB_FULL' -BackupRoot (Join-Path $tempRoot 'verify-fail') -StatusDirectory $status -TargetId 'local-backup' -PgBaseBackupPath $baseBackupTool -PgVerifyBackupPath $verifyTool
    } 'A nonzero pg_verifybackup result must fail the backup operation'
    [Environment]::SetEnvironmentVariable('EAM_TEST_VERIFY_FAIL', $null, 'Process')

    $finalStatuses = @(Get-ChildItem -LiteralPath $status -File -Filter '*.json' | ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8 | ConvertFrom-Json })
    Assert-True (@($finalStatuses | Where-Object { $_.kind -eq 'DB_FULL' -and $_.status -eq 'FAILED' }).Count -ge 3) 'Missing credentials, backup errors and verification errors must remain visible as failed statuses'
    $entrypoint = Join-Path $PSScriptRoot '..\backup-database.ps1'
    $entryBackupRoot = Join-Path $tempRoot 'entry point backup'
    $entryArguments = @(
        '-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', $entrypoint,
        '-Kind', 'DB_INCR', '-BackupRoot', $entryBackupRoot, '-StatusDirectory', $status,
        '-TargetId', 'local-backup', '-PgBaseBackupPath', $baseBackupTool,
        '-PgVerifyBackupPath', $verifyTool, '-ExpectedTaskIdentitySid', 'S-1-5-21-111111111-222222222-333333333-4444', '-ReferenceManifestPath', $referenceManifest,
        '-ReleasePackagePath', (Join-Path $tempRoot 'identity-rejected-release.zip'),
        '-ExpectedReleaseSha256', ('0' * 64),
        '-StagingDirectory', (Join-Path $tempRoot 'identity-rejected-staging'),
        '-InstalledJarPath', (Join-Path $tempRoot 'identity-rejected-eam.jar')
    )
    $argumentsBeforeEntry = Get-Content -LiteralPath $baseArgumentsLog -Raw -Encoding UTF8
    $entryStdout = Join-Path $tempRoot 'entry-stdout.txt'
    $entryStderr = Join-Path $tempRoot 'entry-stderr.txt'
    $quotedArguments = @($entryArguments | ForEach-Object { '"' + ([string]$_).Replace('"','\"') + '"' }) -join ' '
    $child = Start-Process -FilePath (Join-Path $PSHOME 'powershell.exe') -ArgumentList $quotedArguments `
        -PassThru -Wait -WindowStyle Hidden -RedirectStandardOutput $entryStdout -RedirectStandardError $entryStderr
    $entryExit = $child.ExitCode
    $entryErrorText = Get-Content -LiteralPath $entryStderr -Raw -Encoding Default
    Assert-True ($entryExit -ne 0) 'The database backup entry point must reject a caller that is not the registered task identity'
    Assert-True ($entryErrorText.Contains('数据库备份失败；请检查受控状态文件。')) 'The script body must catch identity rejection instead of failing parameter binding'
    Assert-True (-not (Test-Path -LiteralPath (Join-Path $tempRoot 'identity-rejected-staging'))) 'Identity rejection must occur before touching package staging'
    $argumentsAfterEntry = Get-Content -LiteralPath $baseArgumentsLog -Raw -Encoding UTF8
    Assert-True ($argumentsAfterEntry -eq $argumentsBeforeEntry) 'The database backup entry point must reject identity before invoking PostgreSQL tools'
    Write-Output ('PASS: database backup command contract (' + $script:assertions + ' assertions)')
} finally {
    foreach ($name in $environmentNames) { [Environment]::SetEnvironmentVariable($name, $previousEnvironment[$name], 'Process') }
    $tempFull = [IO.Path]::GetFullPath($tempRoot)
    if ($tempFull.StartsWith($tempBase, [StringComparison]::OrdinalIgnoreCase) -and $tempFull -ne $tempBase.TrimEnd('\')) {
        Remove-Item -LiteralPath $tempFull -Recurse -Force
    } else {
        throw 'Test directory is outside the system temp directory; refusing cleanup.'
    }
}
