[CmdletBinding(SupportsShouldProcess = $true, ConfirmImpact = 'High')]
param([Parameter(Mandatory = $true)][string]$PsqlPath,
      [Parameter(Mandatory = $true)][string]$BootstrapPgpassPath,
      [Parameter(Mandatory = $true)][string]$BootstrapRole,
      [Parameter(Mandatory = $true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$InitializationSqlSha256)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'native-json-query.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'native-tool-version.psm1') -Force

function Assert-EamDatabaseBootstrapSnapshot {
    param([Parameter(Mandatory=$true)][object]$Snapshot,
          [Parameter(Mandatory=$true)][string]$ExpectedRole)
    $keys=@('version','superuser','otherDatabases','eamRoles','databaseName','username')
    if($Snapshot -isnot [pscustomobject] -or @($Snapshot.PSObject.Properties).Count -ne $keys.Count){throw '数据库初始化预检响应结构无效。'}
    foreach($property in $Snapshot.PSObject.Properties){if($keys -cnotcontains $property.Name){throw '数据库初始化预检含未知字段。'}}
    if($Snapshot.version -isnot [int] -or $Snapshot.version -lt 180000 -or $Snapshot.version -ge 190000 -or
       $Snapshot.superuser -isnot [bool] -or -not $Snapshot.superuser -or
       ($Snapshot.otherDatabases -isnot [int] -and $Snapshot.otherDatabases -isnot [long]) -or $Snapshot.otherDatabases -ne 0 -or
       ($Snapshot.eamRoles -isnot [int] -and $Snapshot.eamRoles -isnot [long]) -or $Snapshot.eamRoles -ne 0 -or
       $Snapshot.databaseName -isnot [string] -or $Snapshot.databaseName -cne 'postgres' -or
       $Snapshot.username -isnot [string] -or $Snapshot.username -cne $ExpectedRole){
        throw '目标身份或空实例条件不符合全新专用PostgreSQL18，拒绝改动。'
    }
}
$previous = [Environment]::GetEnvironmentVariable('PGPASSFILE','Process')
$sqlStream=$null
try {
    # Q-366：外部核准摘要不可由此文件自身自证；固定DDL同句柄核验并持有到执行结束。
    $sqlPath=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\postgres\initialize-eam.sql'))
    $sqlFile=Assert-EamReleaseOrdinaryPath -Path $sqlPath
    if($sqlFile.PSIsContainer -or $sqlFile.Length -le 0 -or $sqlFile.Length -gt 1048576){throw '固定初始化DDL类型或长度无效。'}
    $sqlStream=[IO.File]::Open($sqlFile.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
    $sqlLength=$sqlStream.Length
    if($sqlLength -ne $sqlFile.Length -or $sqlLength -le 0 -or $sqlLength -gt 1048576){throw '固定初始化DDL打开长度改变。'}
    $sha=[Security.Cryptography.SHA256]::Create(); $digest=$null
    try {
        $digest=$sha.ComputeHash($sqlStream)
        $actualSha256=[BitConverter]::ToString($digest).Replace('-','').ToLowerInvariant()
        if($sqlStream.Length -ne $sqlLength -or $sqlStream.Position -ne $sqlLength -or $actualSha256 -cne $InitializationSqlSha256.ToLowerInvariant()){
            throw '固定初始化DDL与外部核准摘要不一致。'
        }
    } finally {
        try { $sha.Dispose() }
        finally { if($null -ne $digest){[Array]::Clear($digest,0,$digest.Length)} }
    }
    if ($BootstrapRole -notmatch '^[A-Za-z_][A-Za-z0-9_]{0,62}$') { throw '数据库初始化身份格式无效。' }
    $tool = Assert-EamReleaseOrdinaryPath -Path $PsqlPath
    if($tool.PSIsContainer -or $tool.Name -ine 'psql.exe'){throw '数据库初始化需要普通psql.exe。'}
    $version=Invoke-EamNativeToolVersion -Path $tool.FullName -Mode POSTGRES
    if($version -notmatch '\(PostgreSQL\) 18\.'){throw '数据库初始化仅支持锁定PostgreSQL18程序。'}
    $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    Assert-EamPgpassFileAcl -Path $BootstrapPgpassPath -ExpectedTaskIdentitySid $sid
    [Environment]::SetEnvironmentVariable('PGPASSFILE',$BootstrapPgpassPath,'Process')
    $arguments = @('-X','-w','-h','127.0.0.1','-p','5432','-U',$BootstrapRole,'-d','postgres','-t','-A','-v','ON_ERROR_STOP=1')
    $preflightSql = "select json_build_object('databaseName',current_database(),'username',current_user,'version',current_setting('server_version_num')::integer,'superuser',(select rolsuper from pg_roles where rolname=current_user),'otherDatabases',(select count(*) from pg_database where datname not in ('postgres','template0','template1')),'eamRoles',(select count(*) from pg_roles where rolname in ('eam_owner','eam_app','eam_report_ro','eam_backup','eam_restore_verify_ro')))"
    $resultText = Invoke-EamNativeJsonQuery -PsqlPath $tool.FullName -Arguments ($arguments + @('-c',$preflightSql))
    $result = ConvertFrom-EamMetadataJsonObject -Text ($resultText -join "`n")
    Assert-EamDatabaseBootstrapSnapshot -Snapshot $result -ExpectedRole $BootstrapRole
    if (-not $PSCmdlet.ShouldProcess('127.0.0.1:5432 的全新专用 PostgreSQL 实例','创建 eam 与固定最小权限数据库账号')) { return }
    # 仅实际执行需要保护口令控制台；拒绝执行/WhatIf仍沿原只读预检返回。
    Initialize-EamDeploymentJsonReader
    [Eam.Deployment.PgBackupManifestReader]::AssertInitializationConsole()
    # Q-365：用户确认期间实例可能改变，写DDL之前重新读取实际身份/空实例条件。
    $confirmedText=Invoke-EamNativeJsonQuery -PsqlPath $tool.FullName -Arguments ($arguments + @('-c',$preflightSql))
    $confirmed=ConvertFrom-EamMetadataJsonObject -Text ($confirmedText -join "`n")
    Assert-EamDatabaseBootstrapSnapshot -Snapshot $confirmed -ExpectedRole $BootstrapRole
    $sqlBeforeExecute=Assert-EamReleaseOrdinaryPath -Path $sqlPath
    if($sqlBeforeExecute.PSIsContainer -or $sqlBeforeExecute.Length -ne $sqlLength -or $sqlStream.Length -ne $sqlLength){throw '固定初始化DDL执行前路径或长度改变。'}
    $ddlExitCode=[Eam.Deployment.PgBackupManifestReader]::RunPsqlInitialization($tool.FullName,$BootstrapRole,$BootstrapPgpassPath,$sqlPath)
    if($ddlExitCode -isnot [int] -or $ddlExitCode -ne 0){throw '数据库固定DDL初始化失败，保留已执行状态交人工处理。'}
    $sqlStream.Dispose(); $sqlStream=$null
    foreach ($role in @('eam_owner','eam_app','eam_report_ro','eam_backup','eam_restore_verify_ro')) {
        # psql 的内置 \password 使用保护提示/服务器加密，不在本脚本拼接密码 SQL。
        $passwordExitCode=[Eam.Deployment.PgBackupManifestReader]::RunPsqlPassword($tool.FullName,$BootstrapRole,$BootstrapPgpassPath,$role)
        if($passwordExitCode -isnot [int] -or $passwordExitCode -ne 0){throw '数据库角色口令设置未完成。'}
    }
    Write-Output '专用数据库账号已初始化；IAM 首次可信初始化仍须按 Q-273 处理。'
} catch { [Console]::Error.WriteLine('数据库初始化未完成；不重建、不清空现有数据，请保留现场。'); exit 1 }
finally {
    try { if($null -ne $sqlStream){$sqlStream.Dispose()} }
    finally { [Environment]::SetEnvironmentVariable('PGPASSFILE',$previous,'Process') }
}
