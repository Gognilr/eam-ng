[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'High')]
param([Parameter(Mandatory = $true)][string]$InstallRoot,
      [Parameter(Mandatory = $true)][string]$BackupArchiveRoot,
      [Parameter(Mandatory = $true)][string]$DataDirectory,
      [Parameter(Mandatory = $true)][string]$PostgresServiceName,
      [Parameter(Mandatory = $true)][string]$PsqlPath,
      [Parameter(Mandatory = $true)][string]$BootstrapRole,
      [Parameter(Mandatory = $true)][string]$BootstrapPgpassPath,
      [Parameter(Mandatory = $true)][switch]$Use32GbBaseline,
      [Parameter(Mandatory = $true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$PostgresTemplateSha256,
      [Parameter(Mandatory = $true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$HbaTemplateSha256)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'native-json-query.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'common.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'native-tool-version.psm1') -Force

function Assert-EamPgPreparationSnapshot {
    param([Parameter(Mandatory=$true)][object]$Snapshot,
          [Parameter(Mandatory=$true)][string]$ExpectedRole,
          [Parameter(Mandatory=$true)][string]$DataDirectory)
    $keys=@('version','superuser','dataDirectory','otherDatabases','eamRoles','databaseName','username')
    if($Snapshot -isnot [pscustomobject] -or @($Snapshot.PSObject.Properties).Count -ne $keys.Count){throw 'PG配置预检响应结构无效。'}
    foreach($property in $Snapshot.PSObject.Properties){if($keys -cnotcontains $property.Name){throw 'PG配置预检含未知字段。'}}
    if($Snapshot.version -isnot [int] -or $Snapshot.version -lt 180000 -or $Snapshot.version -ge 190000 -or
       $Snapshot.superuser -isnot [bool] -or -not $Snapshot.superuser -or
       ($Snapshot.otherDatabases -isnot [int] -and $Snapshot.otherDatabases -isnot [long]) -or $Snapshot.otherDatabases -ne 0 -or
       ($Snapshot.eamRoles -isnot [int] -and $Snapshot.eamRoles -isnot [long]) -or $Snapshot.eamRoles -ne 0 -or
       $Snapshot.databaseName -isnot [string] -or $Snapshot.databaseName -cne 'postgres' -or
       $Snapshot.username -isnot [string] -or $Snapshot.username -cne $ExpectedRole -or
       $Snapshot.dataDirectory -isnot [string] -or (-not [IO.Path]::IsPathRooted($Snapshot.dataDirectory) -or [IO.Path]::GetPathRoot($Snapshot.dataDirectory).Length -le 2)){
        throw 'PG配置目标实际身份或空实例条件无效。'
    }
    $actual=Assert-EamReleaseOrdinaryPath -Path ([IO.Path]::GetFullPath($Snapshot.dataDirectory))
    if(-not $actual.PSIsContainer -or $actual.FullName -ine $DataDirectory){throw 'PG实例实际数据目录不一致。'}
}
function Assert-EamPgPreparationService {
    param([Parameter(Mandatory=$true)][ValidatePattern('^[A-Za-z0-9_.-]+$')][string]$ServiceName,
          [Parameter(Mandatory=$true)][string]$DataDirectory,
          [Parameter(Mandatory=$true)][ValidateSet('Running','Stopped')][string]$ExpectedState)
    $services=@(Get-CimInstance Win32_Service -Filter ("Name='"+$ServiceName+"'") -ErrorAction Stop)
    if($services.Count -ne 1){throw 'PG实际服务缺失或不唯一。'}
    $service=$services[0]
    if($service.Name -ine $ServiceName -or $service.State -ne $ExpectedState -or $service.PathName -isnot [string]){throw 'PG实际服务状态或程序参数无效。'}
    $dataArguments=[regex]::Matches($service.PathName,'(?i)(?:^|\s)-D\s+(?:"([^"]+)"|([^\s]+))')
    if($dataArguments.Count -ne 1){throw 'PG服务必须恰好一个明确数据目录参数。'}
    $match=$dataArguments[0]
    $actualData=if($match.Groups[1].Success){$match.Groups[1].Value}else{$match.Groups[2].Value}
    if(-not [IO.Path]::IsPathRooted($actualData) -or [IO.Path]::GetPathRoot($actualData).Length -le 2){throw 'PG服务数据目录必须为绝对路径。'}
    $actual=Assert-EamReleaseOrdinaryPath -Path ([IO.Path]::GetFullPath($actualData))
    if(-not $actual.PSIsContainer -or $actual.FullName -ine $DataDirectory){throw 'PG实际服务数据目录不一致。'}
}
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force

function Read-EamPgAutomaticConfiguration {
    param([Parameter(Mandatory=$true)][string]$Path)
    $null=Assert-EamOrdinaryPath -Path $Path -AllowMissingTail
    if(-not(Test-Path -LiteralPath $Path -ErrorAction Stop)){return $null}
    $snapshot=Read-EamOrdinaryMetadataSnapshot -Path $Path -MaximumBytes 1048576
    foreach($line in $snapshot.Text.Split([char]10)){
        if($line.Trim() -and -not $line.Trim().StartsWith('#')){throw 'auto.conf存在有效覆盖，拒绝猜测最终配置。'}
    }
    return $snapshot
}
function Assert-EamPgConfigurationSnapshots {
    param([Parameter(Mandatory=$true)][hashtable]$Snapshots,
          [Parameter(Mandatory=$true)][string]$AutoPath,
          [AllowNull()][object]$AutoSnapshot)
    foreach($source in $Snapshots.Keys){
        $current=Read-EamOrdinaryMetadataSnapshot -Path $source -MaximumBytes 1048576
        if($current.Sha256 -cne $Snapshots[$source].Sha256 -or $current.Length -ne $Snapshots[$source].Length){throw 'PG配置或模板在准备后改变，拒绝继续。'}
    }
    $currentAuto=Read-EamPgAutomaticConfiguration -Path $AutoPath
    if(($null -eq $AutoSnapshot) -ne ($null -eq $currentAuto)){throw 'auto.conf存在状态在准备后改变。'}
    if($null -ne $currentAuto -and ($currentAuto.Sha256 -cne $AutoSnapshot.Sha256 -or $currentAuto.Length -ne $AutoSnapshot.Length)){throw 'auto.conf在准备后改变。'}
}
function Write-EamPgPreparedConfiguration {
    param([Parameter(Mandatory=$true)][string]$Path,[Parameter(Mandatory=$true)][string]$Text)
    $bytes=$null; $stream=$null; $sha=$null; $digest=$null
    try {
        $bytes=(New-Object Text.UTF8Encoding($false,$true)).GetBytes($Text)
        if($bytes.Length -eq 0 -or $bytes.Length -gt 1048576){throw '生成PG配置长度无效。'}
        $sha=[Security.Cryptography.SHA256]::Create(); $digest=$sha.ComputeHash($bytes)
        $expected=([BitConverter]::ToString($digest)).Replace('-','').ToLowerInvariant()
        $null=Assert-EamOrdinaryPath -Path $Path -AllowMissingTail
        $stream=[IO.File]::Open($Path,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        $stream.Write($bytes,0,$bytes.Length); $stream.Flush($true)
        $stream.Dispose(); $stream=$null
        $published=Read-EamOrdinaryMetadataSnapshot -Path $Path -MaximumBytes 1048576
        if($published.Length -ne $bytes.Length -or $published.Sha256 -cne $expected){throw '生成PG配置回读不一致，保留现场。'}
    } finally {
        try { if($null -ne $stream){$stream.Dispose()} }
        finally {
            try { if($null -ne $sha){$sha.Dispose()} }
            finally {
                if($null -ne $digest){[Array]::Clear($digest,0,$digest.Length)}
                if($null -ne $bytes){[Array]::Clear($bytes,0,$bytes.Length)}
            }
        }
    }
}
$priorPgpass=[Environment]::GetEnvironmentVariable('PGPASSFILE','Process')
try {
    $os=Get-CimInstance Win32_OperatingSystem -ErrorAction Stop
    Assert-EamSupportedHost -ProductType ([int]$os.ProductType) -BuildNumber ([int]$os.BuildNumber)
    if (-not $Use32GbBaseline -or $BootstrapRole -notmatch '^[A-Za-z_][A-Za-z0-9_]{0,62}$' -or
        $PostgresServiceName -notmatch '^[A-Za-z0-9_.-]+$') { throw '必须明确审核资源基线及初始化身份/服务。' }
    $identity=[Security.Principal.WindowsIdentity]::GetCurrent()
    try {
        $principal=New-Object Security.Principal.WindowsPrincipal($identity)
        if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw '数据库配置准备需要受信本机管理员。' }
        Assert-EamPgpassFileAcl -Path $BootstrapPgpassPath -ExpectedTaskIdentitySid $identity.User.Value
    } finally { $identity.Dispose() }
    $root=Assert-EamReleaseOrdinaryPath -Path $InstallRoot
    $archive=Assert-EamReleaseOrdinaryPath -Path $BackupArchiveRoot
    $data=Assert-EamReleaseOrdinaryPath -Path $DataDirectory
    foreach ($directory in @($root,$archive,$data)) {
        if (-not $directory.PSIsContainer -or $directory.FullName -match '[\r\n\x22\x27%&|<>^]') { throw '配置路径必须是明确普通目录且不含命令元字符。' }
    }
    $script=Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'scripts\archive-wal.ps1')
    $status=Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'ops-status')
    $wal=Assert-EamReleaseOrdinaryPath -Path (Join-Path $archive.FullName 'wal')
    if ($script.PSIsContainer -or -not $status.PSIsContainer -or -not $wal.PSIsContainer) { throw '实际归档脚本/目标目录尚未准备。' }
    Assert-EamPgPreparationService -ServiceName $PostgresServiceName -DataDirectory $data.FullName -ExpectedState Running
    $tool=Assert-EamReleaseOrdinaryPath -Path $PsqlPath
    if($tool.PSIsContainer -or $tool.Name -ine 'psql.exe'){throw 'PG配置需要普通psql.exe。'}
    $version=Invoke-EamNativeToolVersion -Path $tool.FullName -Mode POSTGRES
    if($version -notmatch '\(PostgreSQL\) 18\.'){throw 'PG配置仅支持锁定PostgreSQL18程序。'}
    [Environment]::SetEnvironmentVariable('PGPASSFILE',$BootstrapPgpassPath,'Process')
    $sql=@'
select json_build_object('databaseName',current_database(),'username',current_user,'version',current_setting('server_version_num')::integer,
 'superuser',(select rolsuper from pg_roles where rolname=current_user),
 'dataDirectory',current_setting('data_directory'),
 'otherDatabases',(select count(*) from pg_database where datname not in ('postgres','template0','template1')),
 'eamRoles',(select count(*) from pg_roles where rolname in ('eam_owner','eam_app','eam_report_ro','eam_backup','eam_restore_verify_ro')))
'@
    $queryArguments=@('-X','-w','-h','127.0.0.1','-p','5432','-U',$BootstrapRole,'-d','postgres','-t','-A','-v','ON_ERROR_STOP=1','-c',$sql)
    $output=Invoke-EamNativeJsonQuery -PsqlPath $tool.FullName -Arguments $queryArguments
    $actual=ConvertFrom-EamMetadataJsonObject -Text ($output -join "`n")
    Assert-EamPgPreparationSnapshot -Snapshot $actual -ExpectedRole $BootstrapRole -DataDirectory $data.FullName
    $auto=Join-Path $data.FullName 'postgresql.auto.conf'
    $autoSnapshot=Read-EamPgAutomaticConfiguration -Path $auto
    $conf=Assert-EamReleaseOrdinaryPath -Path (Join-Path $data.FullName 'postgresql.conf')
    $hba=Assert-EamReleaseOrdinaryPath -Path (Join-Path $data.FullName 'pg_hba.conf')
    $template=Assert-EamReleaseOrdinaryPath -Path (Join-Path $PSScriptRoot '..\postgres\postgresql.conf.sample')
    $hbaTemplate=Assert-EamReleaseOrdinaryPath -Path (Join-Path $PSScriptRoot '..\postgres\pg_hba.conf.sample')
    $confSnapshot=Read-EamOrdinaryMetadataSnapshot -Path $conf.FullName -MaximumBytes 1048576
    $hbaSnapshot=Read-EamOrdinaryMetadataSnapshot -Path $hba.FullName -MaximumBytes 1048576
    $templateSnapshot=Read-EamOrdinaryMetadataSnapshot -Path $template.FullName -MaximumBytes 1048576
    $hbaTemplateSnapshot=Read-EamOrdinaryMetadataSnapshot -Path $hbaTemplate.FullName -MaximumBytes 1048576
    if($templateSnapshot.Length -eq 0 -or $hbaTemplateSnapshot.Length -eq 0 -or
       $templateSnapshot.Sha256 -cne $PostgresTemplateSha256.ToLowerInvariant() -or $hbaTemplateSnapshot.Sha256 -cne $HbaTemplateSha256.ToLowerInvariant()){
        throw 'PG配置模板与外部核准摘要不一致。'
    }
    $snapshots=@{}
    $snapshots.Add($conf.FullName,$confSnapshot); $snapshots.Add($hba.FullName,$hbaSnapshot)
    $snapshots.Add($template.FullName,$templateSnapshot); $snapshots.Add($hbaTemplate.FullName,$hbaTemplateSnapshot)
    $powershell=Join-Path ([Environment]::SystemDirectory) 'WindowsPowerShell\v1.0\powershell.exe'
    $powershellFile=Assert-EamReleaseOrdinaryPath -Path $powershell
    if($powershellFile.PSIsContainer){throw '实际系统PowerShell不是普通文件。'}
    if ($powershell -match '[\s\x22\x27%&|<>^]') { throw '系统 PowerShell 路径无法套用已验证 PG 命令样例。' }
    $content=$templateSnapshot.Text.Replace('C:/Windows/System32/WindowsPowerShell/v1.0/powershell.exe',$powershell.Replace('\','/')).Replace('C:/EAM/scripts/archive-wal.ps1',$script.FullName.Replace('\','/')).Replace('E:/Backup/wal',$wal.FullName.Replace('\','/')).Replace('C:/EAM/ops-status',$status.FullName.Replace('\','/'))
    if (-not $PSCmdlet.ShouldProcess($data.FullName,'停止尚未初始化的专用 PG18，保留旧配置并写入已审核的 32GB/回环/WAL 样例')) { return }
    Assert-EamPgPreparationService -ServiceName $PostgresServiceName -DataDirectory $data.FullName -ExpectedState Running
    $confirmedText=Invoke-EamNativeJsonQuery -PsqlPath $tool.FullName -Arguments $queryArguments
    $confirmed=ConvertFrom-EamMetadataJsonObject -Text ($confirmedText -join "`n")
    Assert-EamPgPreparationSnapshot -Snapshot $confirmed -ExpectedRole $BootstrapRole -DataDirectory $data.FullName
    Assert-EamPgConfigurationSnapshots -Snapshots $snapshots -AutoPath $auto -AutoSnapshot $autoSnapshot
    Stop-Service -Name $PostgresServiceName -ErrorAction Stop
    (Get-Service -Name $PostgresServiceName).WaitForStatus('Stopped',[TimeSpan]::FromMinutes(2))
    Assert-EamPgPreparationService -ServiceName $PostgresServiceName -DataDirectory $data.FullName -ExpectedState Stopped
    foreach($path in @($data.FullName,$conf.FullName,$hba.FullName)){$null=Assert-EamReleaseOrdinaryPath -Path $path}
    Assert-EamPgConfigurationSnapshots -Snapshots $snapshots -AutoPath $auto -AutoSnapshot $autoSnapshot
    $stamp=[Guid]::NewGuid().ToString('N')
    $confBackup=$conf.FullName+'.before-eam-'+$stamp; $hbaBackup=$hba.FullName+'.before-eam-'+$stamp
    Move-Item -LiteralPath $conf.FullName -Destination $confBackup -ErrorAction Stop
    Move-Item -LiteralPath $hba.FullName -Destination $hbaBackup -ErrorAction Stop
    $retainedConf=Read-EamOrdinaryMetadataSnapshot -Path $confBackup -MaximumBytes 1048576
    $retainedHba=Read-EamOrdinaryMetadataSnapshot -Path $hbaBackup -MaximumBytes 1048576
    if($retainedConf.Sha256 -cne $confSnapshot.Sha256 -or $retainedHba.Sha256 -cne $hbaSnapshot.Sha256){throw '保留的原PG配置摘要不一致。'}
    Assert-EamPgPreparationService -ServiceName $PostgresServiceName -DataDirectory $data.FullName -ExpectedState Stopped
    Write-EamPgPreparedConfiguration -Path $conf.FullName -Text $content
    Assert-EamPgPreparationService -ServiceName $PostgresServiceName -DataDirectory $data.FullName -ExpectedState Stopped
    Write-EamPgPreparedConfiguration -Path $hba.FullName -Text $hbaTemplateSnapshot.Text
    Assert-EamPgPreparationService -ServiceName $PostgresServiceName -DataDirectory $data.FullName -ExpectedState Stopped
    Write-Output '专用 PG 配置已准备，服务保持停止；原配置保留，须实机确认后启动/检查，再执行固定数据库初始化。'
} catch { [Console]::Error.WriteLine('PG 配置准备未完成；不清空或重建数据，保留配置与当前服务状态交人工处理。'); exit 1 }
finally { [Environment]::SetEnvironmentVariable('PGPASSFILE',$priorPgpass,'Process') }
