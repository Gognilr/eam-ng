Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force

# Q-639 原计划日来自受控调度上下文，不能按补跑时刻倒推。
function Assert-EamFullBackupPlan {
    param([string]$PlannedDay,[string]$PlanRunId,[DateTimeOffset]$StartedAt)
    $run=[guid]::Empty
    if(-not [guid]::TryParseExact($PlanRunId,'D',[ref]$run) -or $run -eq [guid]::Empty -or $run.ToString('D') -cne $PlanRunId){
        throw '全备任务编号无效。'
    }
    if($PlannedDay){
        $day=[datetime]::MinValue
        if(-not [datetime]::TryParseExact($PlannedDay,'yyyy-MM-dd',[Globalization.CultureInfo]::InvariantCulture,[Globalization.DateTimeStyles]::None,[ref]$day) -or
            $day.Date -gt $StartedAt.ToOffset([TimeSpan]::FromHours(8)).Date){throw '全备计划日无效。'}
    }
}

# Q-641。计划日来自登记的北京时间日历。Windows 只负责唤醒，不把进程启动日视为计划日。
function New-EamFullScheduleToken {
    param([Parameter(Mandatory=$true)][DateTimeOffset]$ObservedAt)
    $local=$ObservedAt.ToOffset([TimeSpan]::FromHours(8))
    $next=$local.Date.AddHours(1)
    if($next -le $local.DateTime){$next=$next.AddDays(1)}
    return [guid]::NewGuid().ToString('D')+'.'+$next.ToString('yyyy-MM-dd',[Globalization.CultureInfo]::InvariantCulture)
}

function Get-EamScheduleSource {
    param([string]$StatusDirectory,[string]$TargetId,[string]$ExpectedSid,[string]$FullSchedule)
    $dir=Assert-EamOrdinaryPath -Path ([IO.Path]::GetFullPath($StatusDirectory))
    if(-not $dir.PSIsContainer -or $TargetId -cnotmatch '^[a-zA-Z0-9_.-]{1,128}\z' -or
        $ExpectedSid -cnotmatch '^S-1-5-21-\d+-\d+-\d+-\d+\z' -or
        $FullSchedule -cnotmatch '^[a-f0-9-]{36}\.\d{4}-\d{2}-\d{2}\z'){throw '全备计划来源无效。'}
    $id=[guid]::ParseExact($FullSchedule.Substring(0,36),'D')
    if($id -eq [guid]::Empty){throw '全备计划编号为空。'}
    $first=[datetime]::ParseExact($FullSchedule.Substring(37),'yyyy-MM-dd',[Globalization.CultureInfo]::InvariantCulture)
    return @{
        Header="DB_FULL|$FullSchedule|$TargetId|$ExpectedSid"
        First=$first
        Directory=$dir.FullName
        Path=(Join-Path $dir.FullName ('DB_FULL-'+$TargetId+'.schedule'))
    }
}

function Add-EamPlanLine {
    param([IO.FileStream]$Stream,[string]$Line)
    # 仅追加受校验的 ASCII 字段，先持久化再允许后续动作。不接受撕裂的末行。
    $bytes=[Text.Encoding]::ASCII.GetBytes($Line+[char]10)
    if($Stream.Position -ne $Stream.Length -or $Stream.Length+$bytes.Length -gt 16777216){throw '计划日志位置异常或已满，须保留核查。'}
    $Stream.Write($bytes,0,$bytes.Length)
    $Stream.Flush($true)
}

function Initialize-EamFullSchedule {
    param([string]$StatusDirectory,[string]$TargetId,[string]$ExpectedSid,[string]$FullSchedule)
    $source=Get-EamScheduleSource @PSBoundParameters
    $null=Assert-EamOrdinaryPath -Path $source.Path -AllowMissingTail
    $stream=[IO.File]::Open($source.Path,'CreateNew','Write','None')
    try {
        Add-EamPlanLine $stream $source.Header
        Add-EamPlanLine $stream ('PLAN|'+$FullSchedule.Substring(37)+'T01:00:00+08:00')
    }finally{$stream.Dispose()}
}

function Read-EamFullLedger {
    param($Source,[IO.FileStream]$Stream)
    if($Stream.Length -le 0 -or $Stream.Length -gt 16777216){throw '调度记录长度异常。'}
    $reader=[IO.StreamReader]::new($Stream,[Text.Encoding]::ASCII,$false,4096,$true)
    try{$text=$reader.ReadToEnd()}finally{$reader.Dispose()}
    if(-not $text.EndsWith([string][char]10) -or $text -cmatch '[^\x20-\x7e\n]'){throw '调度末行不完整。'}
    $lines=$text.Substring(0,$text.Length-1).Split([char]10)
    if($lines.Count -lt 2 -or $lines[0] -cne $Source.Header){throw '计划身份、目标或起点不一致。'}
    $slots=[ordered]@{};$windows=@{};$artifacts=@{};$ids=@{}
    $next=$Source.First
    for($i=1;$i -lt $lines.Count;$i++){
        $parts=$lines[$i].Split('|')
        if($parts.Count -lt 2){throw '计划行不完整。'}
        $op=$parts[0];$day=$parts[1]
        if($op -ceq 'PLAN'){
            $key=$next.ToString('yyyy-MM-dd',[Globalization.CultureInfo]::InvariantCulture)
            if($parts.Count -ne 2 -or $day -cne ($key+'T01:00:00+08:00')){throw '原计划序列不连续。'}
            $slots[$key]=@{State='PLAN';At=$day}
            $next=$next.AddDays(1)
            continue
        }
        if($parts.Count -lt 3 -or -not $slots.Contains($day)){throw '缺失原定计划。'}
        $slot=$slots[$day];$rid=$parts[2]
        if($op -ceq 'RUN'){
            if($parts.Count -ne 4 -or $slot.State -cnotin @('PLAN','FAILED') -or
               $ids.ContainsKey($rid) -or [guid]::ParseExact($rid,'D') -eq [guid]::Empty){throw '执行编号或原计划状态矛盾。'}
            $window=$parts[3]
            if($window -cne 'MANUAL'){
                if(-not $slots.Contains($window) -or $windows.ContainsKey($window) -or $day -gt $window -or $slot.State -cne 'PLAN'){throw '唤醒窗口无效。'}
                $windows[$window]=$day
            }
            $ids[$rid]=$true
            $slot.State='RUN';$slot.RunId=$rid
            continue
        }
        if($slot.RunId -cne $rid -or $slot.State -cne 'RUN'){throw '结果与任务不匹配。'}
        if($op -ceq 'FAILED' -and $parts.Count -eq 3){$slot.State='FAILED';continue}
        if($op -cne 'VERIFIED' -or $parts.Count -ne 7 -or $parts[3] -cnotmatch '^\d{8}-\d{4}-full\z' -or
           $artifacts.ContainsKey($parts[3]) -or $parts[4] -cnotmatch '^[0-9a-f]{64}\z' -or
           $parts[5] -cnotmatch '^DB_FULL-\d{8}T\d{9}Z-[0-9a-f]{32}\.json\z' -or $parts[6] -cnotmatch '^[0-9a-f]{64}\z'){
            throw '调度制品与核验记录冲突。'
        }
        $artifacts[$parts[3]]=$true
        $slot.State='VERIFIED';$slot.File=$parts[5];$slot.Hash=$parts[6]
    }
    return @{Slots=$slots;Windows=$windows;Artifacts=$artifacts;NextDay=$next}
}

function Assert-EamPlanReceipt {
    param($Source,$Slot)
    # VERIFIED 只表示核验通过。状态文件还须存在，且与发布前冻结的字节相同。
    if($Slot.State -cne 'VERIFIED'){throw '原执行中断或失败，须核对后处理。'}
    $snapshot=Read-EamOrdinaryMetadataSnapshot -Path (Join-Path $Source.Directory $Slot.File) -MaximumBytes 65536
    if($snapshot.Sha256 -ine $Slot.Hash){throw '执行回执不一致，须保留待核。'}
}

function Open-EamFullRun {
    param([string]$StatusDirectory,[string]$TargetId,[string]$ExpectedSid,[string]$FullSchedule,
          [DateTimeOffset]$ObservedAt,[string]$RetryPlannedDay)
    $source=Get-EamScheduleSource $StatusDirectory $TargetId $ExpectedSid $FullSchedule
    $local=$ObservedAt.ToOffset([TimeSpan]::FromHours(8))
    $due=$local.Date
    if($local.Hour -lt 1){$due=$due.AddDays(-1)}
    if($due -lt $source.First){throw '首个全备计划尚未到期。'}
    $file=Assert-EamOrdinaryPath -Path $source.Path
    if($file.PSIsContainer){throw '缺少调度记录。'}
    $stream=[IO.File]::Open($file.FullName,'Open','ReadWrite','None')
    $issued=$false
    try{
        $ledger=Read-EamFullLedger $source $stream
        $slots=$ledger.Slots
        $window=$due.ToString('yyyy-MM-dd',[Globalization.CultureInfo]::InvariantCulture)
        if($ledger.NextDay.AddDays(-1) -gt $due){throw '计划时钟倒退，须核查。'}
        for($date=$ledger.NextDay;$date -le $due;$date=$date.AddDays(1)){
            $key=$date.ToString('yyyy-MM-dd',[Globalization.CultureInfo]::InvariantCulture)
            $at=$key+'T01:00:00+08:00'
            Add-EamPlanLine $stream ('PLAN|'+$at)
            $slots[$key]=@{State='PLAN';At=$at}
        }
        if($PSBoundParameters.ContainsKey('RetryPlannedDay')){
            if(-not $slots.Contains($RetryPlannedDay) -or $slots[$RetryPlannedDay].State -cnotin @('PLAN','FAILED')){
                throw '补跑须引用已到期且未领取或明确失败的原日。'
            }
            $day=$RetryPlannedDay;$window='MANUAL'
        }else{
            if($ledger.Windows.ContainsKey($window)){
                Assert-EamPlanReceipt $source $slots[$ledger.Windows[$window]]
                return
            }
            $day=$null
            foreach($key in $slots.Keys){if($slots[$key].State -ceq 'PLAN'){$day=$key;break}}
            if(-not $day){Assert-EamPlanReceipt $source $slots[$window];return}
        }
        $rid=[guid]::NewGuid().ToString('D')
        Add-EamPlanLine $stream "RUN|$day|$rid|$window"
        $slots[$day].State='RUN';$slots[$day].RunId=$rid
        $issued=$true
        return @{Stream=$stream;Slots=$slots;Artifacts=$ledger.Artifacts;Directory=$source.Directory;
            Day=$day;PlannedAt=$slots[$day].At;RunId=$rid;TargetId=$TargetId;IssuedAt=$ObservedAt;
            ExpectedSid=$ExpectedSid;FullSchedule=$FullSchedule}
    }finally{if(-not $issued){$stream.Dispose()}}
}

function Save-EamFullOutcome {
    param($Run,$Document,[string]$Directory,[string]$Name,[string]$Temporary,[DateTimeOffset]$StartedAt)
    # 与领取时保持同一独占句柄，发布前从持久化记录重新核对，不信任可变上下文。
    $source=Get-EamScheduleSource $Directory $Run.TargetId $Run.ExpectedSid $Run.FullSchedule
    if($Run.Stream.Name -ine $source.Path){throw '计划日志与本次执行不匹配。'}
    $Run.Stream.Position=0
    $current=Read-EamFullLedger $source $Run.Stream
    $slot=$current.Slots[$Run.Day]
    if($slot.At -cne $Run.PlannedAt -or $StartedAt -lt [DateTimeOffset]::Parse($slot.At,[Globalization.CultureInfo]::InvariantCulture)){
        throw '计划时点与实际开始时间不符。'
    }
    if($Document.kind -cne 'DB_FULL' -or $Document.runId -cne $Run.RunId -or $Document.plannedDay -cne $Run.Day -or
       $Document.target -cne $Run.TargetId -or $Directory -ine $Run.Directory -or $slot.State -cne 'RUN' -or
       $slot.RunId -cne $Run.RunId -or $StartedAt -lt $Run.IssuedAt){throw '全备状态与已领取任务不符。'}
    $key=$Run.Day+'|'+$Run.RunId
    if($Document.status -ceq 'FAILED'){
        Add-EamPlanLine $Run.Stream ('FAILED|'+$key)
        $Run.Slots[$Run.Day].State='FAILED'
        return
    }
    $expected=$StartedAt.ToOffset([TimeSpan]::FromHours(8)).ToString('yyyyMMdd-HHmm',[Globalization.CultureInfo]::InvariantCulture)+'-full'
    if($current.Artifacts.ContainsKey($Document.backupId) -or $Document.backupId -cne $expected -or $Document.verification -cne 'PG_VERIFYBACKUP'){
        throw '已登记制品重复或与本次校验不符。'
    }
    $snapshot=Read-EamOrdinaryMetadataSnapshot -Path $Temporary -MaximumBytes 65536
    if($snapshot.Text -cne (ConvertTo-Json -InputObject $Document -Depth 3 -Compress)){throw '待发布文件与校验回执不符。'}
    $hash=$snapshot.Sha256.ToLowerInvariant()
    Add-EamPlanLine $Run.Stream ('VERIFIED|'+$key+'|'+$Document.backupId+'|'+$Document.backupManifestSha256+'|'+$Name+'|'+$hash)
    $Run.Slots[$Run.Day].State='VERIFIED';$Run.Slots[$Run.Day].File=$Name;$Run.Slots[$Run.Day].Hash=$hash
}

function Write-EamBackupStatus {
    # 契约：P4 第 7.2 节/Q-192；08 第 5.1 节。
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string]$StatusDirectory,
        [Parameter(Mandatory = $true)]
        [ValidateSet('DB_FULL', 'DB_INCR', 'WAL_ARCHIVE', 'FILES', 'RESTORE_TEST')]
        [string]$Kind,
        [Parameter(Mandatory = $true)]
        [DateTimeOffset]$StartedAt,
        [object]$FinishedAt,
        [Parameter(Mandatory = $true)]
        [bool]$Succeeded,
        [object]$SizeBytes,
        [string]$TargetId,
        [string]$PlannedDay,
        [string]$PlanRunId,
        [object]$ScheduleRun,
        [object]$VerifiedAssociation,
        [AllowEmptyCollection()][object[]]$FileScope,
        [object]$RestoreProof
    )

    $Kind=$Kind.ToUpperInvariant()
    $observedAt=[DateTimeOffset]::UtcNow
    if ($null -eq $FinishedAt -and $Succeeded) {
        throw '成功状态必须包含完成时间。'
    }
    if ($null -ne $FinishedAt -and $FinishedAt -isnot [DateTimeOffset]) {
        throw '状态完成时间格式无效。'
    }
    if ($null -ne $FinishedAt -and $FinishedAt -lt $StartedAt) {
        throw '状态完成时间早于开始时间。'
    }
    if($StartedAt -gt $observedAt -or ($null -ne $FinishedAt -and $FinishedAt -gt $observedAt)){throw '状态时间不能晚于本次观察时间。'}
    $integerTypes = @([byte], [sbyte], [int16], [uint16], [int32], [uint32], [int64])
    if ($null -ne $SizeBytes -and $integerTypes -notcontains $SizeBytes.GetType()) {
        throw '状态字节数格式无效。'
    }
    if ($null -eq $SizeBytes -and $Succeeded) {
        throw '成功状态必须包含备份字节数。'
    }
    if ($null -ne $SizeBytes -and $SizeBytes -lt 0) {
        throw '状态字节数不能为负数。'
    }
    if (-not [string]::IsNullOrWhiteSpace($TargetId) -and $TargetId -notmatch '^[A-Za-z0-9_.-]{1,128}$') {
        throw '状态目标标识无效。'
    }

    $directory = Assert-EamOrdinaryPath -Path ([IO.Path]::GetFullPath($StatusDirectory))
    if (-not $directory.PSIsContainer -or (($directory.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0)) {
        throw '状态目录必须是普通目录。'
    }

    $status = if ($Succeeded) { 'OK' } else { 'FAILED' }
    $message = if ($Succeeded) { '备份任务成功' } else { '备份任务失败' }
    $finishedTimestamp = if ($null -eq $FinishedAt) {
        $null
    } else {
        $FinishedAt.ToUniversalTime().ToString('o', [Globalization.CultureInfo]::InvariantCulture)
    }
    $document = [ordered]@{
        kind = $Kind
        startedAt = $StartedAt.ToUniversalTime().ToString('o', [Globalization.CultureInfo]::InvariantCulture)
        finishedAt = $finishedTimestamp
        status = $status
        sizeBytes = $SizeBytes
        target = if ([string]::IsNullOrWhiteSpace($TargetId)) { $null } else { $TargetId }
        message = $message
    }
    if($PSBoundParameters.ContainsKey('PlanRunId') -or $PSBoundParameters.ContainsKey('PlannedDay') -or $PSBoundParameters.ContainsKey('VerifiedAssociation')){
        if($Kind -cne 'DB_FULL' -or -not $TargetId){throw '仅全备可携带制品依据。'}
        Assert-EamFullBackupPlan -PlannedDay $PlannedDay -PlanRunId $PlanRunId -StartedAt $StartedAt
        $document.runId=$PlanRunId
        $document.plannedDay=if($PlannedDay){$PlannedDay}else{$null}
        if($Succeeded){
            if($null -eq $VerifiedAssociation -or $SizeBytes -le 0 -or
                $VerifiedAssociation.kind -cne 'DB_FULL' -or
                $VerifiedAssociation.startedAt -cne $document.startedAt -or $VerifiedAssociation.finishedAt -cne $document.finishedAt -or
                $VerifiedAssociation.backupId -cnotmatch '^[0-9]{8}-[0-9]{4}-full\z' -or
                $VerifiedAssociation.backupManifestSha256 -cnotmatch '^[0-9a-f]{64}\z'){
                throw '备份关联记录与校验结果不一致。'
            }
            $document.backupId=$VerifiedAssociation.backupId
            $document.backupManifestSha256=$VerifiedAssociation.backupManifestSha256
            $document.verification='PG_VERIFYBACKUP'
        }elseif($null -ne $VerifiedAssociation){throw '失败记录不能包含校验成功证据。'}
    }
    if ($PSBoundParameters.ContainsKey('FileScope')) {
        if (-not $Succeeded -or $Kind -cne 'FILES' -or $TargetId -cnotmatch '^online-files-[0-9]{4}\z' -or $null -eq $FileScope) {
            throw '仅在线文件备份成功时可登记范围。'
        }
        $seen = New-Object 'Collections.Generic.HashSet[string]'
        [long]$total = 0
        foreach ($item in $FileScope) {
            if ($item -isnot [pscustomobject] -or @($item.PSObject.Properties).Count -ne 4 -or
                $item.categorySha256 -isnot [string] -or $item.categorySha256 -cnotmatch '^[0-9a-f]{64}\z' -or
                -not $seen.Add($item.categorySha256) -or
                $item.treeSha256 -isnot [string] -or $item.treeSha256 -cnotmatch '^[0-9a-f]{64}\z' -or
                $item.fileCount -isnot [long] -or $item.fileCount -lt 0 -or
                $item.sizeBytes -isnot [long] -or $item.sizeBytes -lt 0 -or
                ($item.fileCount -eq 0 -and $item.sizeBytes -gt 0) -or $item.sizeBytes -gt ([long]::MaxValue - $total)) {
                throw '在线文件备份范围无效。'
            }
            $total += $item.sizeBytes
        }
        if ($total -ne $SizeBytes) { throw '在线文件备份合计与实际不符。' }
        $document.fileScope = $FileScope
    }
    if ($PSBoundParameters.ContainsKey('RestoreProof')) {
        if (-not $Succeeded -or $Kind -cne 'RESTORE_TEST' -or $RestoreProof -isnot [pscustomobject] -or
            @($RestoreProof.PSObject.Properties).Count -ne 4 -or
            $RestoreProof.backupId -isnot [string] -or $RestoreProof.backupId -cnotmatch '^[0-9]{8}-[0-9]{4}-(full|incr)\z' -or
            $RestoreProof.chainLength -isnot [int] -or $RestoreProof.chainLength -lt 1 -or $RestoreProof.chainLength -gt 128 -or
            ($RestoreProof.chainLength -eq 1) -ne $RestoreProof.backupId.EndsWith('-full') -or
            $RestoreProof.releasePackageSha256 -isnot [string] -or $RestoreProof.releasePackageSha256 -cnotmatch '^[0-9a-f]{64}\z' -or
            $RestoreProof.backupManifestSha256 -isnot [string] -or $RestoreProof.backupManifestSha256 -cnotmatch '^[0-9a-f]{64}\z') {
            throw '恢复结构核验依据无效。'
        }
        $document.restoreProof = $RestoreProof
    }
    $json = ConvertTo-Json -InputObject $document -Depth 3 -Compress
    $encoding = New-Object System.Text.UTF8Encoding($false)
    $bytes = $encoding.GetBytes($json)
    if ($bytes.Length -gt 65536) {
        throw '状态文件超过 64 KiB 上限。'
    }

    $fileStampSource = if ($null -eq $FinishedAt) { $StartedAt } else { $FinishedAt }
    $stamp = $fileStampSource.UtcDateTime.ToString('yyyyMMddTHHmmssfffZ', [Globalization.CultureInfo]::InvariantCulture)
    $name = '{0}-{1}-{2}.json' -f $Kind, $stamp, [Guid]::NewGuid().ToString('N')
    $destination = Join-Path $directory.FullName $name
    $temporary = Join-Path $directory.FullName ('.{0}.{1}.tmp' -f $name, [Guid]::NewGuid().ToString('N'))
    $stream = $null
    try {
        $directoryBeforeCreate=Assert-EamOrdinaryPath -Path $directory.FullName
        if(-not $directoryBeforeCreate.PSIsContainer){throw '状态创建前目录已改变。'}
        $stream = New-Object System.IO.FileStream(
            $temporary,
            [IO.FileMode]::CreateNew,
            [IO.FileAccess]::Write,
            [IO.FileShare]::None
        )
        $stream.Write($bytes, 0, $bytes.Length)
        $stream.Flush($true)
        $stream.Dispose()
        $stream = $null
        $directoryBeforePublish=Assert-EamOrdinaryPath -Path $directory.FullName
        $temporaryBeforePublish=Assert-EamOrdinaryPath -Path $temporary
        if(-not $directoryBeforePublish.PSIsContainer -or $temporaryBeforePublish.PSIsContainer -or $temporaryBeforePublish.Length -ne $bytes.Length){throw '状态发布前路径或长度改变。'}
        if($null -ne $ScheduleRun){
            Save-EamFullOutcome $ScheduleRun $document $directory.FullName $name $temporary $StartedAt
        }
        [IO.File]::Move($temporary, $destination)
        $published=Assert-EamOrdinaryPath -Path $destination
        if($published.PSIsContainer -or $published.Length -ne $bytes.Length){throw '状态发布后路径或长度改变。'}
        if($null -ne $ScheduleRun -and $Succeeded){
            Assert-EamPlanReceipt $ScheduleRun $ScheduleRun.Slots[$ScheduleRun.Day]
        }
        return $destination
    } finally {
        try { if($null -ne $stream){$stream.Dispose()} }
        finally {
            try {
                if([IO.File]::Exists($temporary)){
                    try {
                        $cleanup=Assert-EamOrdinaryPath -Path $temporary
                        if(-not $cleanup.PSIsContainer){[IO.File]::Delete($cleanup.FullName)}
                    } catch { # 普通路径无法确认则保留本次技术临时材料。
                    }
                }
            } finally { [Array]::Clear($bytes,0,$bytes.Length) }
        }
    }
}

function Assert-EamSupportedHost {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [int]$ProductType,
        [Parameter(Mandatory = $true)]
        [int]$BuildNumber
    )

    $supportedBuildNumbers = @(17763, 20348, 26100)
    if ($ProductType -ne 3 -or $supportedBuildNumbers -notcontains $BuildNumber) {
        throw '主机必须为 Windows Server 2019、2022 或 2025。'
    }
}

Export-ModuleMember -Function New-EamFullScheduleToken, Initialize-EamFullSchedule, Open-EamFullRun, Write-EamBackupStatus, Assert-EamSupportedHost, Assert-EamFullBackupPlan
