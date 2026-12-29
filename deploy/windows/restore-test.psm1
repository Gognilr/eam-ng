Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'native-tool-version.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'native-json-query.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'common.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'backup-association.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'upgrade-package.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ops-session.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'service-acl.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'backup-lock.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force

function Write-EamIsolatedConfiguration {
    param([Parameter(Mandatory=$true)][string]$Path,
          [Parameter(Mandatory=$true)][AllowEmptyString()][string]$Text,
          [switch]$AllowEmpty)
    # 规格：08 / Q-377；仅本次独立恢复目录，不覆盖复制来的配置材料。
    $bytes=$null
    $digest=$null
    $sha=$null
    $stream=$null
    try {
        if ((-not $AllowEmpty -and $Text.Length -eq 0) -or $Text.Length -gt 1048576) { throw '隔离配置为空或超过上限。' }
        $bytes=(New-Object Text.UTF8Encoding($false,$true)).GetBytes($Text)
        if ($bytes.Length -gt 1048576) { throw '隔离配置字节超过上限。' }
        $sha=[Security.Cryptography.SHA256]::Create()
        $digest=$sha.ComputeHash($bytes)
        $expected=([BitConverter]::ToString($digest)).Replace('-','').ToLowerInvariant()
        $null=Assert-EamOrdinaryPath -Path $Path -AllowMissingTail
        $stream=New-Object IO.FileStream($Path,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        $stream.Write($bytes,0,$bytes.Length)
        $stream.Flush($true)
        $stream.Dispose()
        $stream=$null
        $actual=Read-EamOrdinaryMetadataSnapshot -Path $Path -MaximumBytes 1048576
        if ($actual.Length -ne $bytes.Length -or $actual.Sha256 -cne $expected) { throw '隔离配置实际内容与生成字节不一致。' }
    } finally {
        try { if ($null -ne $stream) { $stream.Dispose() } }
        finally {
            try { if ($null -ne $sha) { $sha.Dispose() } }
            finally {
                if ($null -ne $digest) { [Array]::Clear($digest,0,$digest.Length) }
                if ($null -ne $bytes) { [Array]::Clear($bytes,0,$bytes.Length) }
            }
        }
    }
}

function Assert-EamStoppedIsolatedDirectory {
    param([Parameter(Mandatory=$true)][string]$RunRoot,
          [Parameter(Mandatory=$true)][string]$DataPath)
    $run=Assert-EamOrdinaryPath -Path $RunRoot
    $data=Assert-EamOrdinaryPath -Path $DataPath
    if (-not $run.PSIsContainer -or -not $data.PSIsContainer -or
        $data.FullName -ine (Join-Path $run.FullName 'data') -or
        (Test-Path -LiteralPath (Join-Path $data.FullName 'postmaster.pid') -ErrorAction Stop)) { throw '本次恢复目录不是明确未启动的普通data目录。' }
}
function Move-EamOriginalRecoverySettings {
    param([Parameter(Mandatory=$true)][string]$RunRoot,
          [Parameter(Mandatory=$true)][string]$DataPath)
    # 规格：08 / Q-377；只保留本次经过合并和校验的副本设置，不触碰归档源。
    Assert-EamStoppedIsolatedDirectory -RunRoot $RunRoot -DataPath $DataPath
    $run=Assert-EamOrdinaryPath -Path $RunRoot
    $data=Assert-EamOrdinaryPath -Path $DataPath
    $retainedRoot=Join-Path $run.FullName 'original-recovery-settings'
    $null=New-EamExclusiveDirectory -Path $retainedRoot
    $names=@('postgresql.auto.conf','standby.signal','recovery.signal')
    $pending=New-Object 'Collections.Generic.List[object]'
    foreach($name in $names) {
        $sourcePath=Join-Path $data.FullName $name
        if(-not (Test-Path -LiteralPath $sourcePath -ErrorAction Stop)) { continue }
        $source=Assert-EamOrdinaryPath -Path $sourcePath
        if($source.PSIsContainer) { throw '副本恢复设置必须为普通文件。' }
        $targetPath=Join-Path $retainedRoot $name
        $target=Assert-EamOrdinaryPath -Path $targetPath -AllowMissingTail
        if($null -ne $target) { throw '副本恢复设置保留目标已存在。' }
        $pending.Add([pscustomobject]@{ Name=$name; SourcePath=$source.FullName; TargetPath=$targetPath; Length=[long]$source.Length })
    }
    foreach($entry in $pending) {
        Assert-EamStoppedIsolatedDirectory -RunRoot $run.FullName -DataPath $data.FullName
        $source=Assert-EamOrdinaryPath -Path $entry.SourcePath
        if($source.PSIsContainer -or $source.Length -ne $entry.Length) { throw '副本恢复设置在保留前发生变化。' }
        $target=Assert-EamOrdinaryPath -Path $entry.TargetPath -AllowMissingTail
        if($null -ne $target) { throw '副本恢复设置保留目标已存在。' }
        [IO.File]::Move($source.FullName,$entry.TargetPath)
        $retained=Assert-EamOrdinaryPath -Path $entry.TargetPath
        if($retained.PSIsContainer -or $retained.Length -ne $entry.Length) { throw '副本恢复设置保留结果不一致。' }
    }
}
function Get-EamRestoreChain {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$BackupArchiveRoot,
          [ValidatePattern('^\d{8}-\d{4}-(full|incr)$')][string]$TargetBackupId)
    $root = Assert-EamReleaseOrdinaryPath -Path $BackupArchiveRoot
    if (-not $root.PSIsContainer) { throw '备份归档根目录无效。' }
    if (-not $TargetBackupId) {
        # Q-343：完整盘点后才校验候选，不把任意截断列表当全部来源。
        $base=Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'base')
        if(-not $base.PSIsContainer) { throw '全量归档根必须是普通目录。' }
        $names=New-Object 'Collections.Generic.List[string]'
        $enumerator=$null
        try {
            $enumerator=[IO.Directory]::EnumerateFileSystemEntries($base.FullName).GetEnumerator()
            $count=0
            while($enumerator.MoveNext()) {
                $count++
                if($count -gt 100000) { throw '全量目录一级盘点超过技术预算，拒绝选择。' }
                $candidatePath=[string]$enumerator.Current
                $name=[IO.Path]::GetFileName($candidatePath)
                if($name -cnotmatch '^\d{8}-\d{4}-full$') { continue }
                $attributes=[IO.File]::GetAttributes($candidatePath)
                if(($attributes -band [IO.FileAttributes]::Directory) -eq 0 -or
                    ($attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { continue }
                $names.Add($name)
            }
        } finally { if($null -ne $enumerator) { $enumerator.Dispose() } }
        $baseAfter=Assert-EamReleaseOrdinaryPath -Path $base.FullName
        if(-not $baseAfter.PSIsContainer -or $baseAfter.FullName -ine $base.FullName) { throw '盘点期间全量归档路径变化。' }
        $names.Sort([StringComparer]::Ordinal)
        $names.Reverse()
        foreach ($name in $names) {
            try {
                $null = Get-EamBackupAssociation -BackupDirectory (Join-Path $baseAfter.FullName $name)
                $TargetBackupId = $name
                break
            } catch { continue }
        }
        if (-not $TargetBackupId) { throw '没有具备有效关联清单的全量备份。' }
    }
    $seen = New-Object 'Collections.Generic.HashSet[string]'
    $reverse = New-Object Collections.Generic.List[object]
    $id = $TargetBackupId
    while ($id) {
        if (-not $seen.Add($id) -or $seen.Count -gt 128) { throw '备份父链循环或超过技术上限。' }
        $kindDirectory = if ($id.EndsWith('-full')) { 'base' } else { 'incr' }
        $rootNow=Assert-EamReleaseOrdinaryPath -Path $root.FullName
        if(-not $rootNow.PSIsContainer -or $rootNow.FullName -ine $root.FullName) { throw '恢复链归档根变化。' }
        $kindRoot=Assert-EamReleaseOrdinaryPath -Path (Join-Path $rootNow.FullName $kindDirectory)
        if(-not $kindRoot.PSIsContainer) { throw '恢复链归档类型根不是普通目录。' }
        $path = Join-Path $kindRoot.FullName $id
        $record = Get-EamBackupAssociation -BackupDirectory $path
        if (($kindDirectory -eq 'base') -ne ($record.kind -eq 'DB_FULL')) { throw '备份目录与类型不一致。' }
        if ($reverse.Count -gt 0) {
            $child = $reverse[$reverse.Count - 1].Record
            if ($record.systemIdentifier -cne $child.systemIdentifier -or $record.timeline -cne $child.timeline -or
                ([DateTimeOffset]$record.finishedAt) -gt ([DateTimeOffset]$child.startedAt)) {
                throw '备份链的集群、时间线或顺序不一致。'
            }
        }
        $reverse.Add([pscustomobject]@{ Path = $path; Record = $record })
        $id = [string]$record.parentBackupId
    }
    if ($reverse[$reverse.Count - 1].Record.kind -ne 'DB_FULL') { throw '恢复链缺少最早全量备份。' }
    $reverse.Reverse()
    return $reverse.ToArray()
}

function Assert-EamRestorePreparationRequest {
    param([Parameter(Mandatory=$true)][object]$Request,
          [Parameter(Mandatory=$true)][DateTimeOffset]$ObservedAt)
    $keys=@('schemaVersion','targetBackupId','expectedPackageSha256','createdAt')
    if($Request -isnot [pscustomobject] -or @($Request.PSObject.Properties).Count -ne 4) { throw '恢复请求必须为原四字段对象。' }
    foreach($property in $Request.PSObject.Properties){if($keys -cnotcontains $property.Name){throw '恢复请求含未知字段。'}}
    if($Request.schemaVersion -isnot [int] -or $Request.schemaVersion -ne 1 -or
        $Request.targetBackupId -isnot [string] -or $Request.targetBackupId -cnotmatch '^[0-9]{8}-[0-9]{4}-(full|incr)$' -or
        $Request.expectedPackageSha256 -isnot [string] -or $Request.expectedPackageSha256 -cnotmatch '^[a-f0-9]{64}$' -or
        $Request.createdAt -isnot [string]) { throw '恢复请求字段实际类型或格式无效。' }
    try { $created=[DateTimeOffset]::ParseExact($Request.createdAt,'o',[Globalization.CultureInfo]::InvariantCulture,[Globalization.DateTimeStyles]::None) }
    catch { throw '恢复请求时间格式无效。' }
    if($created -gt $ObservedAt -or $created -lt $ObservedAt.AddHours(-2)){throw '恢复请求超过有效时间窗口。'}
}

function Assert-EamRestorePreparationResult {
    param([Parameter(Mandatory=$true)][object]$Result,
          [Parameter(Mandatory=$true)][object]$ExpectedBackupId,
          [Parameter(Mandatory=$true)][object]$ExpectedManifest)
    $keys=@('DataPath','BackupId','StructureVerified','ReleaseManifest')
    if($Result -isnot [pscustomobject] -or @($Result.PSObject.Properties).Count -ne 4){throw '恢复结果必须为原四字段对象。'}
    foreach($property in $Result.PSObject.Properties){if($keys -cnotcontains $property.Name){throw '恢复结果含未知字段。'}}
    if($Result.DataPath -isnot [string] -or [string]::IsNullOrWhiteSpace($Result.DataPath) -or
        $Result.BackupId -isnot [string] -or $Result.BackupId -cnotmatch '^[0-9]{8}-[0-9]{4}-(full|incr)$' -or
        $ExpectedBackupId -isnot [string] -or $Result.BackupId -cne $ExpectedBackupId -or
        $Result.StructureVerified -isnot [bool] -or -not $Result.StructureVerified -or
        $Result.ReleaseManifest -isnot [pscustomobject] -or $ExpectedManifest -isnot [pscustomobject]) { throw '恢复结果类型、成功标志或恢复点不一致。' }
    $manifestKeys=@('schemaVersion','artifactVersion','buildId','databaseName','jarSha256','migrations','minimumAppVersion')
    if(@($Result.ReleaseManifest.PSObject.Properties).Count -ne 7 -or @($ExpectedManifest.PSObject.Properties).Count -ne 7){throw '恢复结果制品清单字段无效。'}
    foreach($property in $Result.ReleaseManifest.PSObject.Properties){if($manifestKeys -cnotcontains $property.Name){throw '恢复结果制品清单含未知字段。'}}
    if($Result.ReleaseManifest.schemaVersion -isnot [int] -or $Result.ReleaseManifest.schemaVersion -ne 1 -or
        $Result.ReleaseManifest.migrations -isnot [Array]){throw '恢复结果制品清单实际类型无效。'}
    Assert-EamMigrationRows -ExpectedRows @($ExpectedManifest.migrations) -ActualRows @($Result.ReleaseManifest.migrations)
    if((Get-EamManifestHash -Manifest $Result.ReleaseManifest) -cne (Get-EamManifestHash -Manifest $ExpectedManifest)){
        throw '恢复结果与真实已核制品清单不一致。'
    }
}
function Assert-EamRestoreReadonlyIdentity {
    param([Parameter(Mandatory=$true)][object]$Identity)
    # Q-345：只核对原实际SQL八字段，不拿隐式真值证明最小权限。
    $keys=@('databaseName','username','unsafeRole','memberships','temporaryDdl','schemaDdl','businessAccess','historyWrites')
    if($Identity -isnot [pscustomobject] -or @($Identity.PSObject.Properties).Count -ne $keys.Count) { throw '恢复角色响应字段无效。' }
    foreach($property in $Identity.PSObject.Properties) {
        if($keys -cnotcontains $property.Name) { throw '恢复角色响应包含未知字段。' }
    }
    if($Identity.databaseName -isnot [string] -or $Identity.username -isnot [string] -or
        $Identity.databaseName -cne 'eam' -or $Identity.username -cne 'eam_restore_verify_ro' -or
        $Identity.memberships -isnot [int] -or $Identity.memberships -ne 0) { throw '隔离恢复角色身份或成员类型无效。' }
    foreach($key in @('unsafeRole','temporaryDdl','schemaDdl','businessAccess','historyWrites')) {
        if($Identity.$key -isnot [bool] -or $Identity.$key) { throw '隔离恢复角色超过最小只读权限或类型无效。' }
    }
}
function Invoke-EamRestoreSql {
    param([Parameter(Mandatory = $true)][string]$PsqlPath,
          [Parameter(Mandatory = $true)][int]$Port,
          [Parameter(Mandatory = $true)][string]$Sql,
          [switch]$ObjectArray)
    $arguments = @('-X', '--no-password', '-h', '127.0.0.1', '-p', [string]$Port,
        '-U', 'eam_restore_verify_ro', '-d', 'eam', '-t', '-A', '-v', 'ON_ERROR_STOP=1', '-c', $Sql)
    $output = Invoke-EamNativeJsonQuery -PsqlPath $PsqlPath -Arguments $arguments
    try {
        $raw=$output -join "`n"
        if ($ObjectArray) { return ConvertFrom-EamMetadataJsonObjectArray -Text $raw }
        return ConvertFrom-EamMetadataJsonObject -Text $raw
    }
    catch { throw '隔离库只读查询响应无效。' }
}

function Assert-EamRecoverySeparation {
    param([Parameter(Mandatory=$true)][string[]]$Directories)
    $roots = New-Object 'Collections.Generic.List[string]'
    foreach ($path in $Directories) {
        $full = [IO.Path]::GetFullPath($path).TrimEnd('\') + '\'
        foreach ($existing in $roots) {
            if ($existing.StartsWith($full,[StringComparison]::OrdinalIgnoreCase) -or
                $full.StartsWith($existing,[StringComparison]::OrdinalIgnoreCase)) {
                throw '隔离恢复、暂存、状态与源归档必须使用互不包含的目录。'
            }
        }
        $roots.Add($full)
    }
}

function Assert-EamRestoreBase {
    param([Parameter(Mandatory=$true)][object[]]$Chain,
          [Parameter(Mandatory=$true)][string]$Verifier)
    if ($Chain[0].Record.kind -cne 'DB_FULL') { throw '恢复链必须从全量开始。' }
    for ($i = 1; $i -lt $Chain.Count; $i++) {
        if ($Chain[$i].Record.kind -cne 'DB_INCR') { throw '全备后仅可连接增量。' }
    }
    $result = Invoke-EamPostgresBackupCommand -Path $Verifier -Arguments @('--exit-on-error',$Chain[0].Path)
    if ($result -isnot [int] -or $result -ne 0) { throw '恢复链起点全备校验失败。' }
}

function Invoke-EamIsolatedRestoreTest {
    # 规格：08 5.1 / Q-263；真实合并→校验→启动，源备份始终只读。
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$BackupArchiveRoot,
          [string]$TargetBackupId,
          [Parameter(Mandatory = $true)][string]$RestoreRoot,
          [Parameter(Mandatory = $true)][ValidateRange(1024, 65535)][int]$Port,
          [Parameter(Mandatory = $true)][string]$ReleasePackagePath,
          [Parameter(Mandatory = $true)][string]$ExpectedReleaseSha256,
          [Parameter(Mandatory = $true)][string]$StagingDirectory,
          [Parameter(Mandatory = $true)][string]$PgCombineBackupPath,
          [Parameter(Mandatory = $true)][string]$PgVerifyBackupPath,
          [Parameter(Mandatory = $true)][string]$PgCtlPath,
          [Parameter(Mandatory = $true)][string]$PsqlPath,
          [Parameter(Mandatory = $true)][string]$RestorePgpassPath,
          [Parameter(Mandatory = $true)][string]$ExpectedTaskIdentitySid,
          [Parameter(Mandatory = $true)][string]$StatusDirectory,
          [Parameter(Mandatory = $true)][ValidatePattern('^[A-Za-z0-9_.-]{1,128}$')][string]$TargetId)
    $startedAt = [DateTimeOffset]::UtcNow
    $started = $false
    $dataPath = $null
    $archiveMutex = $null
    $statusSafe = $false
    $priorPgpass = [Environment]::GetEnvironmentVariable('PGPASSFILE', 'Process')
    try {
        Assert-EamBackupTaskIdentity -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
        $directories = foreach ($location in @($BackupArchiveRoot,$RestoreRoot,$StagingDirectory,$StatusDirectory)) {
            $directory = Assert-EamReleaseOrdinaryPath -Path $location
            if (-not $directory.PSIsContainer) { throw '恢复使用的目录不存在。' }
            $directory.FullName
        }
        Assert-EamRecoverySeparation -Directories $directories
        $statusSafe = $true
        Assert-EamPgpassFileAcl -Path $RestorePgpassPath -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
        foreach ($tool in @($PgCombineBackupPath, $PgVerifyBackupPath, $PgCtlPath, $PsqlPath)) {
            $file = Assert-EamReleaseOrdinaryPath -Path $tool
            if ($file.PSIsContainer) { throw 'PostgreSQL 工具不是普通文件。' }
            $version = Invoke-EamNativeToolVersion -Path $file.FullName -Mode POSTGRES
            if ($version -notmatch '\(PostgreSQL\) 18\.') { throw '恢复仅支持锁定 PostgreSQL 18 工具。' }
        }
        $archiveMutex = Enter-EamBackupArchiveMutex -BackupArchiveRoot $BackupArchiveRoot
        $chain = @(
            if ($PSBoundParameters.ContainsKey('TargetBackupId')) {
                Get-EamRestoreChain -BackupArchiveRoot $BackupArchiveRoot -TargetBackupId $TargetBackupId
            } else {
                Get-EamRestoreChain -BackupArchiveRoot $BackupArchiveRoot
            }
        )
        $package = Expand-EamVerifiedReleasePackage -PackagePath $ReleasePackagePath -ExpectedSha256 $ExpectedReleaseSha256 -StagingDirectory $StagingDirectory
        $release = Get-EamVerifiedReleaseManifest -ReleaseRoot $package.RootPath
        $targetRecord = $chain[$chain.Count - 1].Record
        if ($targetRecord.releasePackageSha256 -cne $package.Sha256 -or
            $targetRecord.migrationManifestSha256 -cne (Get-EamManifestHash -Manifest $release)) {
            throw '目标备份关联的受信制品与恢复清单不匹配。'
        }
        foreach ($backup in $chain) {
            $null = Invoke-EamOrdinaryTreeScan -Path $backup.Path
            $tablespace = Join-Path $backup.Path 'tablespace_map'
            if ((Test-Path -LiteralPath $tablespace) -and (Get-Item -LiteralPath $tablespace).Length -gt 0) {
                throw '未配置外部表空间的隔离映射，拒绝恢复。'
            }
        }
        # 08 第 5 节。已逐份核关联与清单，增量不得当作完整目录单独验证。
        Assert-EamRestoreBase -Chain $chain -Verifier $PgVerifyBackupPath
        $root = Assert-EamReleaseOrdinaryPath -Path $RestoreRoot
        if (-not $root.PSIsContainer -or $root.FullName -match '[\r\n\x27\x22]') { throw '隔离恢复根目录无效。' }
        # Q-276：在复制数据前检查，不由任务扩大自己或其他主体的权限。
        Assert-EamServiceDirectoryAcl -Path $root.FullName -IdentitySid $ExpectedTaskIdentitySid -Rights Modify -IncludeChildren $false
        $archiveRoot = (Assert-EamReleaseOrdinaryPath -Path $BackupArchiveRoot).FullName.TrimEnd('\') + '\'
        if (($root.FullName.TrimEnd('\') + '\').StartsWith($archiveRoot, [StringComparison]::OrdinalIgnoreCase)) {
            throw '隔离恢复根目录不能位于备份归档之内。'
        }
        $listener = New-Object Net.Sockets.TcpListener([Net.IPAddress]::Loopback, $Port)
        try { $listener.Start() } finally { $listener.Stop() }
        $runRoot = Join-Path $root.FullName ('restore-' + [Guid]::NewGuid().ToString('N'))
        $null=New-EamExclusiveDirectory -Path $runRoot
        $dataPath = Join-Path $runRoot 'data'
        $combineArgs = @('--copy', '--manifest-checksums=SHA256', '-o', $dataPath) + @($chain | ForEach-Object { $_.Path })
        $combineExitCode=Invoke-EamPostgresBackupCommand -Path $PgCombineBackupPath -Arguments $combineArgs
        if ($combineExitCode -isnot [int] -or $combineExitCode -ne 0) { throw 'pg_combinebackup 失败。' }
        $verifyExitCode=Invoke-EamPostgresBackupCommand -Path $PgVerifyBackupPath -Arguments @('--exit-on-error',$dataPath)
        if ($verifyExitCode -isnot [int] -or $verifyExitCode -ne 0) { throw '合成备份未通过 pg_verifybackup。' }
        $archiveMutex.ReleaseMutex(); $archiveMutex.Dispose(); $archiveMutex=$null
        Assert-EamStoppedIsolatedDirectory -RunRoot $runRoot -DataPath $dataPath
        Move-EamOriginalRecoverySettings -RunRoot $runRoot -DataPath $dataPath
        # 隔离配置不使用备份里的归档、复制、外部库和监听设置。
        $configPath = Join-Path $runRoot 'isolated.conf'
        $hbaPath = Join-Path $runRoot 'isolated-hba.conf'
        $config = @(
            ("data_directory = '" + $dataPath.Replace('\', '/') + "'"),
            ("hba_file = '" + $hbaPath.Replace('\', '/') + "'"),
            "listen_addresses = '127.0.0.1'", "port = $Port", "ssl = off",
            "archive_mode = off", "archive_command = ''", "restore_command = ''",
            "primary_conninfo = ''", "primary_slot_name = ''", "shared_preload_libraries = ''",
            "logging_collector = off", "external_pid_file = ''"
        ) -join "`n"
        Write-EamIsolatedConfiguration -Path $configPath -Text $config
        Write-EamIsolatedConfiguration -Path $hbaPath -Text 'host eam eam_restore_verify_ro 127.0.0.1/32 scram-sha-256'
        Write-EamIsolatedConfiguration -Path (Join-Path $dataPath 'postgresql.auto.conf') -Text '' -AllowEmpty
        Assert-EamStoppedIsolatedDirectory -RunRoot $runRoot -DataPath $dataPath
        $serverOptions = '-c config_file="' + $configPath + '"'
        # Q-359：启动尝试可能已派生服务器，即使控制工具未成功返回也必须尝试停止本次唯一目录。
        $started = $true
        $startExitCode=Invoke-EamPostgresControl -Path $PgCtlPath -Arguments @('-D',$dataPath,'-l',(Join-Path $runRoot 'postgres.log'),'-o',$serverOptions,'-w','-t','120','start')
        if ($startExitCode -isnot [int] -or $startExitCode -ne 0) { throw '隔离 PostgreSQL 启动失败。' }
        [Environment]::SetEnvironmentVariable('PGPASSFILE', $RestorePgpassPath, 'Process')
        $identitySql = @'
select json_build_object('databaseName', current_database(), 'username', current_user,
 'unsafeRole', r.rolsuper or r.rolcreaterole or r.rolcreatedb or r.rolreplication or r.rolbypassrls,
 'memberships', (select count(*) from pg_auth_members where member=r.oid),
 'temporaryDdl', has_database_privilege(current_user,current_database(),'TEMP'),
 'schemaDdl', exists(select 1 from pg_namespace where has_schema_privilege(current_user,oid,'CREATE')),
 'businessAccess', exists(select 1 from pg_class c join pg_namespace n on n.oid=c.relnamespace
   where n.nspname not in ('pg_catalog','information_schema') and n.nspname not like 'pg_toast%'
   and c.relkind in ('r','p','v','m') and not (n.nspname='public' and c.relname='flyway_schema_history')
   and (has_table_privilege(current_user,c.oid,'SELECT,INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER')
     or has_any_column_privilege(current_user,c.oid,'SELECT,INSERT,UPDATE,REFERENCES'))),
 'historyWrites', has_table_privilege(current_user,'public.flyway_schema_history','INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER')
   or has_any_column_privilege(current_user,'public.flyway_schema_history','INSERT,UPDATE,REFERENCES'))
from pg_roles r where r.rolname=current_user
'@
        $identity = Invoke-EamRestoreSql -PsqlPath $PsqlPath -Port $Port -Sql $identitySql
        Assert-EamRestoreReadonlyIdentity -Identity $identity
        $rows = @(Invoke-EamRestoreSql -PsqlPath $PsqlPath -Port $Port -ObjectArray -Sql "select coalesce(json_agg(json_build_object('version',version,'script',script,'checksum',checksum,'success',success) order by installed_rank),'[]'::json) from public.flyway_schema_history where type <> 'SCHEMA'")
        Assert-EamMigrationRows -ExpectedRows @($release.migrations) -ActualRows $rows
        $stopExitCode=Invoke-EamPostgresControl -Path $PgCtlPath -Arguments @('-D',$dataPath,'-m','fast','-w','-t','120','stop')
        if ($stopExitCode -isnot [int] -or $stopExitCode -ne 0) { throw '隔离 PostgreSQL 未能确认停止。' }
        $started = $false
        $size = (Invoke-EamOrdinaryTreeScan -Path $dataPath).SizeBytes
        $proof = [pscustomobject][ordered]@{
            backupId = $targetRecord.backupId
            chainLength = $chain.Count
            releasePackageSha256 = $targetRecord.releasePackageSha256
            backupManifestSha256 = $targetRecord.backupManifestSha256
        }
        $null = Write-EamBackupStatus -RestoreProof $proof -StatusDirectory $StatusDirectory -Kind RESTORE_TEST -StartedAt $startedAt `
            -FinishedAt ([DateTimeOffset]::UtcNow) -Succeeded $true -SizeBytes $size -TargetId $TargetId
        return [pscustomobject]@{ DataPath = $dataPath; BackupId = $targetRecord.backupId; StructureVerified = $true; ReleaseManifest = $release }
    } catch {
        if ($statusSafe) {
            try { $null = Write-EamBackupStatus -StatusDirectory $StatusDirectory -Kind RESTORE_TEST -StartedAt $startedAt -Succeeded $false -SizeBytes $null -TargetId $TargetId } catch { }
        }
        throw '隔离恢复演练失败，源备份保持原状；不得计为验收通过。'
    } finally {
        [Environment]::SetEnvironmentVariable('PGPASSFILE', $priorPgpass, 'Process')
        if ($null -ne $archiveMutex) { $archiveMutex.ReleaseMutex(); $archiveMutex.Dispose() }
        if ($started -and $dataPath) {
            try {
                $cleanupExitCode=Invoke-EamPostgresControl -Path $PgCtlPath -Arguments @('-D',$dataPath,'-m','fast','-w','-t','120','stop')
                if ($cleanupExitCode -isnot [int] -or $cleanupExitCode -ne 0) { throw '隔离实例停止未确认。' }
            } catch { Write-Warning '隔离实例未能确认停止，保留现场并交人工处理。' }
        }
    }
}

Export-ModuleMember -Function Assert-EamRestorePreparationRequest, Assert-EamRestorePreparationResult, Get-EamRestoreChain, Invoke-EamIsolatedRestoreTest
