Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force

function Assert-EamUpgradeJournalEntries {
    param([Parameter(Mandatory=$true)][object[]]$Entries)
    if($Entries.Count -eq 0 -or $Entries.Count -gt 2048) { throw '维护记录数量无效。' }
    $phases=@('PRECHECKED','NOTICE_VERIFIED','GATE_CLOSED','STOPPED','BACKUP_VERIFIED','REPLACED',
        'MIGRATION_POSSIBLE','RUNTIME_VERIFIED','APK_VERIFIED','COMPLETION_POSSIBLE','COMPLETED')
    $topKeys=@('phase','recordedAt','context')
    $contextKeys=@('currentVersion','targetVersion','noticeId','backupId')
    $versionPattern='\A\d+\.\d+\.\d+(?:-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?(?:\+[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?\z'
    $previous=$null; $lastTime=$null; $progress=-1; $effective=-1
    $failed=$false; $terminal=$false; $migration=$false; $businessMayBeOpen=$false; $rollbackCompleting=$false
    $now=[DateTimeOffset]::UtcNow
    foreach($entry in $Entries) {
        if($terminal -or $entry -isnot [pscustomobject] -or @($entry.PSObject.Properties).Count -ne 3) { throw '维护记录终态或结构无效。' }
        foreach($property in $entry.PSObject.Properties) { if($topKeys -cnotcontains $property.Name) { throw '维护记录含未知字段。' } }
        if($entry.phase -isnot [string] -or $entry.recordedAt -isnot [string] -or $entry.context -isnot [pscustomobject] -or
            @($entry.context.PSObject.Properties).Count -ne 4) { throw '维护记录字段类型无效。' }
        foreach($property in $entry.context.PSObject.Properties) { if($contextKeys -cnotcontains $property.Name) { throw '维护上下文含未知字段。' } }
        $context=$entry.context
        foreach($key in @('currentVersion','targetVersion')) {
            if($context.$key -isnot [string] -or $context.$key.Length -gt 64 -or $context.$key -cnotmatch $versionPattern) { throw '维护版本标识无效。' }
        }
        if($context.currentVersion -ceq $context.targetVersion) { throw '维护目标版本与原版本相同。' }
        $time=[DateTimeOffset]::ParseExact($entry.recordedAt,'o',[Globalization.CultureInfo]::InvariantCulture,[Globalization.DateTimeStyles]::None)
        if($time.Offset -ne [TimeSpan]::Zero -or $time -gt $now -or ($null -ne $lastTime -and $time -lt $lastTime)) { throw '维护记录时间顺序无效。' }
        $phase=$entry.phase
        $rollback=$phase -ceq 'ROLLED_BACK'
        $rollbackStart=$phase -ceq 'ROLLBACK_COMPLETION_POSSIBLE'
        if($rollbackCompleting -and -not $rollback) { throw '回滚完成请求后不能继续升级或再次恢复。' }
        $failure=$phase.StartsWith('FAILED_',[StringComparison]::Ordinal)
        if($rollback -or $rollbackStart) {
            if($effective -lt 2 -or $effective -gt 8) { throw '当前维护阶段不允许记回滚完成。' }
            $index=$effective; $terminal=$rollback
            if($rollbackStart) { $rollbackCompleting=$true; $businessMayBeOpen=$true }
        } else {
            $declared=if($failure) { $phase.Substring(7) } else { $phase }
            $index=[Array]::IndexOf($phases,$declared)
            if($index -lt 0 -or $failed -or ($progress -lt 0 -and ($failure -or $index -ne 0))) { throw '维护阶段未知或起点无效。' }
            if($failure) {
                if($index -ne $progress -and $index -ne $progress+1) { throw '失败阶段与已记录阶段不一致。' }
                $failed=$true
            } else {
                if($index -ne $progress+1) { throw '维护阶段跳跃、重复或倒退。' }
                $progress=$index
            }
            $effective=$index
            if($index -ge 6) { $migration=$true }
            if($index -ge 9) { $businessMayBeOpen=$true }
            if($index -eq 10) { $terminal=$true }
        }
        if($index -ge 1) {
            if($context.noticeId -isnot [string] -or $context.noticeId -notmatch '\A[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\z') { throw '维护阶段缺少有效公告。' }
        } elseif($null -ne $context.noticeId) { throw '预检阶段不能预置公告。' }
        if($index -ge 4) {
            if($context.backupId -isnot [string] -or $context.backupId -cnotmatch '\A[0-9]{8}-[0-9]{4}-incr\z') { throw '维护阶段缺少有效增量备份点。' }
        } elseif($null -ne $context.backupId) { throw '备份确认前不能预置备份点。' }
        if($null -ne $previous) {
            if($context.currentVersion -cne $previous.currentVersion -or $context.targetVersion -cne $previous.targetVersion -or
                ($null -ne $previous.noticeId -and $context.noticeId -cne $previous.noticeId) -or
                ($null -ne $previous.backupId -and $context.backupId -cne $previous.backupId)) { throw '维护上下文版本、公告或备份点改变。' }
            if(($rollback -or $rollbackStart) -and ($context.noticeId -cne $previous.noticeId -or $context.backupId -cne $previous.backupId)) { throw '回滚完成不能改变恢复上下文。' }
        }
        $previous=$context; $lastTime=$time
    }
    return [pscustomobject]@{ Entries=$Entries; Context=$previous; LastEntry=$Entries[$Entries.Count-1];
        LastPhase=$Entries[$Entries.Count-1].phase; MigrationPossible=$migration; BusinessMayBeOpen=$businessMayBeOpen;
        Terminal=$terminal; Failed=$failed }
}

function Assert-EamUpgradeJournalLocation {
    param([string]$Path,[string]$StatusDirectory)
    $status=Assert-EamOrdinaryPath -Path $StatusDirectory
    $full=[IO.Path]::GetFullPath($Path)
    if(-not $status.PSIsContainer -or $status.Name -cne 'ops-status' -or
        [IO.Path]::GetDirectoryName($full) -ine $status.FullName.TrimEnd('\') -or
        [IO.Path]::GetFileName($full) -cnotmatch '\Aupgrade-[a-f0-9]{32}\.jsonl\z') { throw '维护记录必须是指定ops-status的直属记录。' }
    return $full
}

function Read-EamUpgradeJournal {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Path,
          [Parameter(Mandatory=$true)][string]$StatusDirectory,
          [switch]$IgnoreWhitespace)
    $full=Assert-EamUpgradeJournalLocation -Path $Path -StatusDirectory $StatusDirectory
    $snapshot=Read-EamOrdinaryMetadataSnapshot -Path $full -MaximumBytes 1048576
    if(-not $snapshot.Text.EndsWith("`n",[StringComparison]::Ordinal)) { throw '维护记录末帧不完整。' }
    $entries=New-Object 'Collections.Generic.List[object]'
    $reader=New-Object IO.StringReader($snapshot.Text)
    try {
        while($null -ne ($line=$reader.ReadLine())) {
            if($line.Length -eq 0 -or ($IgnoreWhitespace -and [string]::IsNullOrWhiteSpace($line))) { continue }
            if($entries.Count -ge 2048) { throw '维护记录超过2048条。' }
            $entries.Add((ConvertFrom-EamMetadataJsonObject -Text $line))
        }
        $result=Assert-EamUpgradeJournalEntries -Entries $entries.ToArray()
        $result | Add-Member -NotePropertyName Sha256 -NotePropertyValue $snapshot.Sha256
        $result | Add-Member -NotePropertyName Length -NotePropertyValue $snapshot.Length
        return $result
    } finally { $reader.Dispose() }
}

function Add-EamUpgradeJournalEntry {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$JournalPath,
          [Parameter(Mandatory=$true)][string]$Phase,
          [Parameter(Mandatory=$true)][object]$Context)
    $full=Assert-EamUpgradeJournalLocation -Path $JournalPath -StatusDirectory ([IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($JournalPath)))
    $known=Assert-EamOrdinaryPath -Path $full -AllowMissingTail
    $entry=[ordered]@{phase=$Phase; recordedAt=[DateTimeOffset]::UtcNow.ToString('o'); context=$Context}
    $line=ConvertTo-Json -InputObject $entry -Depth 10 -Compress
    $normalized=ConvertFrom-EamMetadataJsonObject -Text $line
    $previous=$null
    $proposed=@($normalized)
    if($null -ne $known) {
        $previous=Read-EamUpgradeJournal -Path $full -StatusDirectory $known.Directory.FullName
        $proposed=@($previous.Entries)+@($normalized)
    }
    $null=Assert-EamUpgradeJournalEntries -Entries $proposed
    $bytes=[Text.Encoding]::UTF8.GetBytes($line+"`n")
    $oldLength=if($null -ne $previous) { [long]$previous.Length } else { [long]0 }
    if($bytes.Length+$oldLength -gt 1048576) { throw '维护记录追加超过1MiB。' }
    $stream=$null; $sha=$null
    try {
        $mode=if($null -eq $known) { [IO.FileMode]::CreateNew } else { [IO.FileMode]::Open }
        $stream=New-Object IO.FileStream($full,$mode,[IO.FileAccess]::ReadWrite,[IO.FileShare]::Read)
        if($null -ne $previous) {
            if($stream.Length -ne $oldLength) { throw '维护记录追加前长度改变。' }
            $sha=[Security.Cryptography.SHA256]::Create()
            $actual=([BitConverter]::ToString($sha.ComputeHash($stream))).Replace('-','').ToLowerInvariant()
            if($stream.Length -ne $oldLength -or $stream.Position -ne $oldLength -or $actual -cne $previous.Sha256) { throw '维护记录追加前快照改变。' }
        }
        $stream.Position=$oldLength
        $stream.Write($bytes,0,$bytes.Length)
        $stream.Flush($true)
    } finally {
        try { if($null -ne $sha) { $sha.Dispose() } }
        finally {
            try { if($null -ne $stream) { $stream.Dispose() } }
            finally { [Array]::Clear($bytes,0,$bytes.Length) }
        }
    }
}

Export-ModuleMember -Function Read-EamUpgradeJournal, Add-EamUpgradeJournalEntry
