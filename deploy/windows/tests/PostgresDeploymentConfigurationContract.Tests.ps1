$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$script:assertions = 0
function Assert-True([bool]$Condition, [string]$Message) {
    $script:assertions++
    if (-not $Condition) { throw $Message }
}
function Assert-Contains([string]$Text, [string]$Pattern, [string]$Message) {
    $script:assertions++
    if ($Text -notmatch $Pattern) { throw $Message }
}
function Assert-NotContains([string]$Text, [string]$Pattern, [string]$Message) {
    $script:assertions++
    if ($Text -match $Pattern) { throw $Message }
}

$postgresqlPath = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..\deploy\postgres\postgresql.conf.sample'))
$hbaPath = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..\deploy\postgres\pg_hba.conf.sample'))
if (-not [IO.File]::Exists($postgresqlPath) -or -not [IO.File]::Exists($hbaPath)) {
    throw 'PostgreSQL deployment configuration samples are missing.'
}
$postgresql = [IO.File]::ReadAllText($postgresqlPath)
$hba = [IO.File]::ReadAllText($hbaPath)

Assert-Contains $postgresql '(?m)^\s*listen_addresses\s*=\s*''127\.0\.0\.1''\s*$' 'PostgreSQL must bind only to the IPv4 loopback address'
Assert-Contains $postgresql '(?m)^\s*wal_level\s*=\s*replica\s*$' 'The database must use the documented WAL level'
Assert-Contains $postgresql '(?m)^\s*archive_mode\s*=\s*on\s*$' 'Continuous WAL archiving must be enabled'
Assert-Contains $postgresql '(?m)^\s*summarize_wal\s*=\s*on\s*$' 'Incremental backup WAL summaries must be enabled'
Assert-Contains $postgresql 'archive-wal\.ps1' 'WAL archiving must use the controlled PowerShell entry point'
Assert-Contains $postgresql 'archive_timeout\s*=\s*300' 'WAL must be forced out within the documented interval'
Assert-Contains $postgresql '(?m)^\s*shared_buffers\s*=\s*8GB\s*$' 'The sample must match the documented shared buffer baseline'
Assert-Contains $postgresql '(?m)^\s*effective_cache_size\s*=\s*20GB\s*$' 'The sample must match the documented cache estimate'
Assert-Contains $postgresql '(?m)^\s*work_mem\s*=\s*32MB\s*$' 'The sample must match the documented work memory baseline'
Assert-Contains $postgresql '(?m)^\s*maintenance_work_mem\s*=\s*1GB\s*$' 'The sample must match the documented maintenance memory baseline'
Assert-Contains $postgresql '(?m)^\s*checkpoint_timeout\s*=\s*15min\s*$' 'The sample must match the documented checkpoint interval'
Assert-Contains $postgresql '(?m)^\s*random_page_cost\s*=\s*1\.1\s*$' 'The sample must match the documented SSD cost estimate'
Assert-Contains $postgresql '(?m)^\s*timezone\s*=\s*''Asia/Shanghai''\s*$' 'The sample must match the documented database timezone'
Assert-Contains $postgresql '(?m)^\s*log_min_duration_statement\s*=\s*1000\s*$' 'The sample must match the documented slow-query threshold'
Assert-Contains $postgresql 'C:/EAM/scripts/archive-wal\.ps1' 'Windows archive paths must survive PostgreSQL configuration parsing'
Assert-Contains $postgresql '-SourcePath "%p" -FileName "%f"' 'The archive command must pass PostgreSQL source path and segment name'
Assert-NotContains $postgresql '(?m)^\s*listen_addresses\s*=\s*[''"]?\*' 'PostgreSQL must not bind to all interfaces'
Assert-NotContains $postgresql '(?m)^\s*listen_addresses\s*=\s*[''"]?0\.0\.0\.0' 'PostgreSQL must not bind to non-loopback IPv4 interfaces'

# Q-417/Q-263：拒绝规则不是远程放行；必须先拒绝恢复验证身份，再仅放行本机SCRAM。
$hbaRules = @($hba -split '\r?\n' | ForEach-Object { ($_ -replace '#.*$','').Trim() } | Where-Object { $_ -ne '' })
$expectedRules = @(
    'host all eam_restore_verify_ro 0.0.0.0/0 reject',
    'host all eam_restore_verify_ro ::/0 reject',
    'host replication eam_restore_verify_ro 0.0.0.0/0 reject',
    'host replication eam_restore_verify_ro ::/0 reject',
    'host all all 127.0.0.1/32 scram-sha-256',
    'host replication eam_backup 127.0.0.1/32 scram-sha-256'
)
Assert-True ($hbaRules.Count -eq $expectedRules.Count) 'The HBA sample must contain exactly the four protected denials and two local SCRAM rules'
for ($index = 0; $index -lt $expectedRules.Count; $index++) {
    Assert-True (($hbaRules[$index] -replace '\s+', ' ') -ceq $expectedRules[$index]) 'HBA rule content and first-match order must preserve the protected deny and loopback-only SCRAM contract'
}
$allowRules = @($hbaRules | Where-Object { $_ -notmatch '\sreject$' })
foreach ($rule in $allowRules) {
    Assert-Contains $rule '^host\s+\S+\s+\S+\s+127\.0\.0\.1/32\s+scram-sha-256$' 'Every access-granting host rule must be IPv4 loopback and SCRAM only'
}
Assert-NotContains ($allowRules -join "`n") '(?m)^\s*host\s+\S+\s+\S+\s+0\.0\.0\.0/0' 'The HBA sample must not grant non-local IPv4 access'
Assert-NotContains ($allowRules -join "`n") '(?m)^\s*host\s+\S+\s+\S+\s+::/0' 'The HBA sample must not grant non-local IPv6 access'
Write-Output ('PASS: PostgreSQL deployment config contract (' + $script:assertions + ' assertions)')
