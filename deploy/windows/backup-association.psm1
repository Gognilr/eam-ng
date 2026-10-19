Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force

function Get-EamManifestHash {
    param([Parameter(Mandatory = $true)][object]$Manifest)
    $bytes = [Text.Encoding]::UTF8.GetBytes((ConvertTo-Json -InputObject $Manifest -Depth 12 -Compress))
    $sha = [Security.Cryptography.SHA256]::Create()
    try { return ([BitConverter]::ToString($sha.ComputeHash($bytes))).Replace('-', '').ToLowerInvariant() }
    finally { $sha.Dispose() }
}

function Get-EamPgBackupIdentity {
    param([Parameter(Mandatory = $true)][string]$BackupDirectory)
    $root = Assert-EamReleaseOrdinaryPath -Path $BackupDirectory
    if (-not $root.PSIsContainer -or $root.Name -notmatch '^\d{8}-\d{4}-(full|incr)$') { throw '备份目录标识无效。' }
    $file = Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'backup_manifest')
    if ($file.PSIsContainer -or $file.Length -le 0) { throw 'PostgreSQL 备份清单无效。' }
    $pg = Read-EamPgBackupManifestSnapshot -Path $file.FullName
    return [pscustomobject]@{
        Directory = $root.FullName
        Id = $root.Name
        SystemIdentifier = $pg.SystemIdentifier
        Timeline = $pg.Timeline
        ManifestSha256 = $pg.Sha256
    }
}

function Assert-EamBackupAssociationRecord {
    param([Parameter(Mandatory=$true)][object]$Record,
          [Parameter(Mandatory=$true)][object]$Identity)
    # Q-344：只规范既有十二字段，嵌入对象不替代真实发布制品验证。
    $keys=@('schemaVersion','backupId','kind','startedAt','finishedAt','parentBackupId',
        'systemIdentifier','timeline','releasePackageSha256','migrationManifestSha256','backupManifestSha256','releaseManifest')
    if($Record -isnot [pscustomobject] -or @($Record.PSObject.Properties).Count -ne $keys.Count) { throw '备份关联字段不完整或包含未知字段。' }
    foreach($property in $Record.PSObject.Properties) {
        if($keys -cnotcontains $property.Name) { throw '备份关联包含未知字段。' }
    }
    if($Record.schemaVersion -isnot [int] -or $Record.schemaVersion -ne 1) { throw '备份关联版本类型无效。' }
    foreach($key in @('backupId','kind','startedAt','finishedAt','systemIdentifier','timeline',
        'releasePackageSha256','migrationManifestSha256','backupManifestSha256')) {
        if($Record.$key -isnot [string]) { throw '备份关联字段必须为明确字符串。' }
    }
    if($Record.backupId -cnotmatch '^\d{8}-\d{4}-(full|incr)$' -or $Record.backupId -cne $Identity.Id -or
        $Record.kind -cnotin @('DB_FULL','DB_INCR') -or $Record.releaseManifest -isnot [pscustomobject]) { throw '备份关联类型或目录身份无效。' }
    foreach($key in @('releasePackageSha256','migrationManifestSha256','backupManifestSha256')) {
        if($Record.$key -cnotmatch '^[a-f0-9]{64}$') { throw '备份关联摘要格式无效。' }
    }
    [uint64]$pgSystemNumber=0
    [uint32]$pgTimelineNumber=0
    if($Record.systemIdentifier -cnotmatch '^[1-9][0-9]{0,19}$' -or
        -not [uint64]::TryParse($Record.systemIdentifier,[Globalization.NumberStyles]::None,[Globalization.CultureInfo]::InvariantCulture,[ref]$pgSystemNumber) -or
        $Record.timeline -cnotmatch '^[1-9][0-9]{0,9}$' -or
        -not [uint32]::TryParse($Record.timeline,[Globalization.NumberStyles]::None,[Globalization.CultureInfo]::InvariantCulture,[ref]$pgTimelineNumber)) { throw '备份关联PG身份数值无效。' }
    try {
        $started=[DateTimeOffset]::ParseExact($Record.startedAt,'o',[Globalization.CultureInfo]::InvariantCulture,[Globalization.DateTimeStyles]::None)
        $finished=[DateTimeOffset]::ParseExact($Record.finishedAt,'o',[Globalization.CultureInfo]::InvariantCulture,[Globalization.DateTimeStyles]::None)
    } catch { throw '备份关联观察时间格式无效。' }
    if($finished -lt $started -or $finished -gt [DateTimeOffset]::UtcNow -or
        $Record.systemIdentifier -cne $Identity.SystemIdentifier -or $Record.timeline -cne $Identity.Timeline -or
        $Record.backupManifestSha256 -cne $Identity.ManifestSha256 -or
        $Record.migrationManifestSha256 -cne (Get-EamManifestHash -Manifest $Record.releaseManifest)) { throw '备份关联与实际清单或时间顺序不一致。' }
    if(($Record.kind -ceq 'DB_FULL' -and ($null -ne $Record.parentBackupId -or -not $Identity.Id.EndsWith('-full'))) -or
        ($Record.kind -ceq 'DB_INCR' -and ($Record.parentBackupId -isnot [string] -or
            $Record.parentBackupId -cnotmatch '^\d{8}-\d{4}-(full|incr)$' -or -not $Identity.Id.EndsWith('-incr')))) { throw '备份类型或父链无效。' }
}
function Get-EamBackupAssociationSnapshot {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$BackupDirectory)
    $identity = Get-EamPgBackupIdentity -BackupDirectory $BackupDirectory
    $file = Assert-EamReleaseOrdinaryPath -Path ($identity.Directory + '.eam.json')
    if ($file.PSIsContainer -or $file.Length -gt 1048576) { throw '备份关联文件无效。' }
    $snapshot = Read-EamOrdinaryMetadataSnapshot -Path $file.FullName -MaximumBytes 1048576
    $record = ConvertFrom-EamMetadataJsonObject -Text $snapshot.Text
    Assert-EamBackupAssociationRecord -Record $record -Identity $identity
    return [pscustomobject]@{ Record=$record; Sha256=$snapshot.Sha256; Length=$snapshot.Length }
}

function Get-EamBackupAssociation {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$BackupDirectory)
    return (Get-EamBackupAssociationSnapshot -BackupDirectory $BackupDirectory).Record
}

function New-EamBackupAssociation {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$BackupDirectory,
          [Parameter(Mandatory = $true)][ValidateSet('DB_FULL', 'DB_INCR')][string]$Kind,
          [Parameter(Mandatory = $true)][object]$ReleaseManifest,
          [Parameter(Mandatory = $true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ReleasePackageSha256,
          [Parameter(Mandatory = $true)][DateTimeOffset]$StartedAt,
          [Parameter(Mandatory = $true)][DateTimeOffset]$FinishedAt,
          [string]$ParentManifestPath)
    $identity = Get-EamPgBackupIdentity -BackupDirectory $BackupDirectory
    $parentId = $null
    if ($Kind -eq 'DB_INCR') {
        $parentManifest = Assert-EamReleaseOrdinaryPath -Path $ParentManifestPath
        if ($parentManifest.Name -cne 'backup_manifest') { throw '父备份清单文件名无效。' }
        $parent = Get-EamBackupAssociation -BackupDirectory $parentManifest.Directory.FullName
        if ($parent.systemIdentifier -cne $identity.SystemIdentifier -or $parent.timeline -cne $identity.Timeline -or
            ([DateTimeOffset]$parent.finishedAt) -gt $StartedAt -or
            $parentManifest.Directory.Parent.Parent.FullName -ine ([IO.DirectoryInfo]$identity.Directory).Parent.Parent.FullName -or
            $parentManifest.Directory.Parent.Name -notin @('base', 'incr') -or
            ([IO.DirectoryInfo]$identity.Directory).Parent.Name -notin @('base', 'incr')) {
            throw '父备份与目标备份的集群、时间线、时间或根目录不匹配。'
        }
        $parentId = $parent.backupId
    } elseif ($ParentManifestPath) { throw '全量备份不能关联父备份。' }
    $record = [ordered]@{
        schemaVersion = 1
        backupId = $identity.Id
        kind = $Kind.ToUpperInvariant()
        startedAt = $StartedAt.ToUniversalTime().ToString('o')
        finishedAt = $FinishedAt.ToUniversalTime().ToString('o')
        parentBackupId = $parentId
        systemIdentifier = $identity.SystemIdentifier
        timeline = $identity.Timeline
        releasePackageSha256 = $ReleasePackageSha256.ToLowerInvariant()
        migrationManifestSha256 = Get-EamManifestHash -Manifest $ReleaseManifest
        backupManifestSha256 = $identity.ManifestSha256
        releaseManifest = $ReleaseManifest
    }
    Assert-EamBackupAssociationRecord -Record ([pscustomobject]$record) -Identity $identity
    $bytes = [Text.Encoding]::UTF8.GetBytes((ConvertTo-Json -InputObject $record -Depth 12))
    if($bytes.Length -eq 0 -or $bytes.Length -gt 1048576) { throw '备份关联输出超过技术预算，拒绝创建记录。' }
    $destination = $identity.Directory + '.eam.json'
    $stream = New-Object IO.FileStream($destination, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
    try {
        $stream.Write($bytes, 0, $bytes.Length)
        $stream.Flush($true)
    } finally { $stream.Dispose() }
    return $record
}

Export-ModuleMember -Function Get-EamManifestHash, Get-EamPgBackupIdentity, Get-EamBackupAssociation, Get-EamBackupAssociationSnapshot, New-EamBackupAssociation
