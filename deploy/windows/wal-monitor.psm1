Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'native-tool-version.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'native-json-query.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'common.psm1') -Force

function Get-EamVerifiedWalArchiveTime {
    param([Parameter(Mandatory=$true)][object]$Snapshot)
    $keys=@('databaseName','username','unsafeRole','memberships','archivedCount','failedCount','lastArchivedTime')
    if($Snapshot -isnot [pscustomobject] -or @($Snapshot.PSObject.Properties).Count -ne $keys.Count){throw 'WAL统计响应结构无效。'}
    foreach($property in $Snapshot.PSObject.Properties){if($keys -cnotcontains $property.Name){throw 'WAL统计响应含未知字段。'}}
    if($Snapshot.databaseName -isnot [string] -or $Snapshot.databaseName -cne 'eam' -or
       $Snapshot.username -isnot [string] -or $Snapshot.username -cne 'eam_report_ro' -or
       $Snapshot.unsafeRole -isnot [bool] -or $Snapshot.unsafeRole){throw 'WAL实际读取身份或权限无效。'}
    foreach($key in @('memberships','archivedCount','failedCount')){
        if(($Snapshot.$key -isnot [int] -and $Snapshot.$key -isnot [long]) -or $Snapshot.$key -lt 0){throw 'WAL统计计数类型或范围无效。'}
    }
    if($Snapshot.memberships -ne 0 -or $Snapshot.failedCount -ne 0 -or $Snapshot.archivedCount -lt 1){throw 'WAL归档身份或统计未满足健康条件。'}
    if($Snapshot.lastArchivedTime -isnot [string] -or
       $Snapshot.lastArchivedTime -cnotmatch '\A[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(?:\.[0-9]{1,6})?(?:Z|[+-][0-9]{2}:[0-9]{2})\z'){
        throw 'WAL归档时间必须是实际ISO时间字符串。'
    }
    $last=[DateTimeOffset]::MinValue
    if(-not [DateTimeOffset]::TryParse($Snapshot.lastArchivedTime,[Globalization.CultureInfo]::InvariantCulture,[Globalization.DateTimeStyles]::None,[ref]$last)){
        throw 'WAL归档时间无效。'
    }
    return $last
}
function Invoke-EamWalArchiveMonitor {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$PsqlPath,
          [Parameter(Mandatory = $true)][string]$PgpassPath,
          [Parameter(Mandatory = $true)][string]$ExpectedTaskIdentitySid,
          [Parameter(Mandatory = $true)][ValidateRange(1,1440)][int]$MaxArchiveAgeMinutes,
          [Parameter(Mandatory = $true)][string]$StatusDirectory,
          [Parameter(Mandatory = $true)][ValidatePattern('^[A-Za-z0-9_.-]{1,128}$')][string]$TargetId)
    $started = [DateTimeOffset]::UtcNow
    $prior = @{}
    foreach ($key in @('PGPASSFILE','PGOPTIONS','PGCONNECT_TIMEOUT')) { $prior[$key]=[Environment]::GetEnvironmentVariable($key,'Process') }
    try {
        Assert-EamBackupTaskIdentity -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
        Assert-EamPgpassFileAcl -Path $PgpassPath -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
        $tool = Assert-EamReleaseOrdinaryPath -Path $PsqlPath
        if ($tool.PSIsContainer) { throw 'WAL 监控工具无效。' }
        $version = Invoke-EamNativeToolVersion -Path $tool.FullName -Mode POSTGRES
        if ($version -notmatch '\(PostgreSQL\) 18\.') { throw 'WAL 监控要求 PostgreSQL 18。' }
        [Environment]::SetEnvironmentVariable('PGPASSFILE',$PgpassPath,'Process')
        # Q-368：只读/超时保护由固定查询执行器显式设置子进程，不改变父环境。
        $sql = @'
select json_build_object('databaseName',current_database(),'username',current_user,
 'unsafeRole',r.rolsuper or r.rolcreaterole or r.rolcreatedb or r.rolreplication or r.rolbypassrls,
 'memberships',(select count(*) from pg_auth_members where member=r.oid),
 'archivedCount',a.archived_count,'failedCount',a.failed_count,'lastArchivedTime',a.last_archived_time)
from pg_stat_archiver a cross join pg_roles r where r.rolname=current_user
'@
        $queryArguments=@('-X','--no-password','-h','127.0.0.1','-p','5432','-U','eam_report_ro','-d','eam','-t','-A','-v','ON_ERROR_STOP=1','-c',$sql)
        $output = Invoke-EamNativeJsonQuery -PsqlPath $tool.FullName -Arguments $queryArguments -MaximumBytes 65536 -WalReadOnly
        $raw = $output -join "`n"
        if ($raw.Length -gt 65536) { throw 'WAL 监控返回过大。' }
        $result = ConvertFrom-EamMetadataJsonObject -Text $raw
        $last=Get-EamVerifiedWalArchiveTime -Snapshot $result
        $finished = [DateTimeOffset]::UtcNow
        if ($last -gt $finished -or $last -lt $finished.AddMinutes(-$MaxArchiveAgeMinutes)) { throw 'WAL 最近归档时间无效或超时。' }
        $null = Write-EamBackupStatus -StatusDirectory $StatusDirectory -Kind WAL_ARCHIVE -StartedAt $started -FinishedAt $finished -Succeeded $true -SizeBytes ([long]0) -TargetId $TargetId
    } catch {
        try { $null=Write-EamBackupStatus -StatusDirectory $StatusDirectory -Kind WAL_ARCHIVE -StartedAt $started -Succeeded $false -SizeBytes $null -TargetId $TargetId } catch { }
        throw 'WAL 监控失败；不重置统计或删除 WAL，请检查受控状态。'
    } finally {
        foreach ($key in $prior.Keys) { [Environment]::SetEnvironmentVariable($key,$prior[$key],'Process') }
    }
}

Export-ModuleMember -Function Invoke-EamWalArchiveMonitor
