# AC-OPS-001/006 Q-641，仅在隔离目录中调用登记、领取及状态函数，不执行主机入口。
Set-StrictMode -Version Latest
$ErrorActionPreference='Stop'
$script:checks=0
function Check([bool]$Pass,[string]$Label) {
    if(-not $Pass){throw "未通过 $Label"}
    $script:checks++
    Write-Output ('PASS '+$Label)
}
function Denied([scriptblock]$Block,[string]$Label) {
    $rejected=$false
    try {$value=& $Block; if($value -and $value.PSObject.Properties['Stream']){$value.Stream.Dispose()}}
    catch {$rejected=$true}
    Check $rejected $Label
}
$src=Split-Path $PSScriptRoot
foreach($file in @('register-tasks.ps1','task-runner.ps1','database-backup.psm1','common.psm1')){
    $errors=$null;$tokens=$null
    $null=[Management.Automation.Language.Parser]::ParseFile((Join-Path $src $file),[ref]$tokens,[ref]$errors)
    Check ($errors.Count -eq 0) $file
}
$registration=[IO.File]::ReadAllText((Join-Path $src 'register-tasks.ps1'))
$runner=[IO.File]::ReadAllText((Join-Path $src 'task-runner.ps1'))
Check ($registration.Contains(' -FullSchedule ') -and $registration.Contains('Initialize-EamFullSchedule')) '周期动作传递受信计划绑定'
Check ($runner.Contains('Open-EamFullRun') -and $runner.Contains('ScheduleRun')) '先领取再传入全备校验入口'
Import-Module (Join-Path $src 'common.psm1') -Force
$root=Join-Path ([IO.Path]::GetTempPath()) ('eam-q641-'+[guid]::NewGuid().ToString('N'))
$null=[IO.Directory]::CreateDirectory($root)
$start=[DateTimeOffset]::Parse('2026-01-03T01:00:00+08:00')
function New-Plan([string]$Name){
    $token=New-EamFullScheduleToken -ObservedAt $start.AddMinutes(-1)
    $p=@{StatusDirectory=$root;TargetId=$Name;ExpectedSid='S-1-5-21-10-20-30-40';FullSchedule=$token}
    Initialize-EamFullSchedule @p
    return $p
}
function Publish($Run,[DateTimeOffset]$At,[bool]$Success=$true,[string]$Id=''){
    $finish=$At.AddMinutes(3)
    if(!$Id){$Id=$At.ToString('yyyyMMdd-HHmm')+'-full'}
    $record=@{kind='DB_FULL';backupId=$Id;backupManifestSha256=('b'*64);startedAt=$At.ToUniversalTime().ToString('o');finishedAt=$finish.ToUniversalTime().ToString('o')}
    $p=@{ScheduleRun=$Run;StatusDirectory=$root;TargetId=$Run.TargetId;Kind='DB_FULL';PlannedDay=$Run.Day;PlanRunId=$Run.RunId;StartedAt=$At;Succeeded=$Success}
    if($Success){$p.VerifiedAssociation=$record;$p.SizeBytes=998;$p.FinishedAt=$finish}
    return Write-EamBackupStatus @p
}
$plan=New-Plan 'alpha'
Check ($plan.FullSchedule.EndsWith('.2026-01-03') -and (New-EamFullScheduleToken -ObservedAt $start.ToUniversalTime()).EndsWith('.2026-01-04')) '以北京时间登记下一次计划'
Denied {Initialize-EamFullSchedule @plan} '拒绝覆盖既有调度'
Denied {Open-EamFullRun @plan -ObservedAt $start.AddSeconds(-1)} '提前触发不领未到期任务'
$run=Open-EamFullRun @plan -ObservedAt $start
try{
    Check ($run.Day -ceq '2026-01-03' -and $run.PlannedAt -ceq '2026-01-03T01:00:00+08:00') '准时执行有原时点'
    Denied {Open-EamFullRun @plan -ObservedAt $start} '前次未结束拒绝重入'
    $path=Publish $run $start
    $receipt=ConvertFrom-Json ([IO.File]::ReadAllText($path))
    Check ($receipt.runId -ceq $run.RunId -and $receipt.plannedDay -ceq $run.Day -and $receipt.status -ceq 'OK') '同一执行和原日的有效校验回执'
}finally{$run.Stream.Dispose()}
Check ($null -eq (Open-EamFullRun @plan -ObservedAt $start.AddMinutes(8))) '同一窗口重复唤醒不重复执行'
Denied {Open-EamFullRun @plan -ObservedAt $start.AddDays(1) -RetryPlannedDay '2026-01-03'} '已完成不可再补'
[IO.File]::Move($path,($path+'.lost'))
Denied {Open-EamFullRun @plan -ObservedAt $start.AddMinutes(10)} '回执遗失不能沿用成功或重新执行'
$late=New-Plan 'beta'
$time=$start.AddHours(23)
$run=Open-EamFullRun @late -ObservedAt $time
try{
    $one=$run.RunId
    $failed=ConvertFrom-Json ([IO.File]::ReadAllText((Publish $run $time $false)))
    Check ($failed.status -ceq 'FAILED' -and $failed.plannedDay -ceq '2026-01-03') '跨日延迟失败仍归原日'
}finally{$run.Stream.Dispose()}
$run=Open-EamFullRun @late -ObservedAt $time.AddMinutes(9) -RetryPlannedDay '2026-01-03'
try{
    Check ($run.RunId -cne $one -and $run.Day -ceq '2026-01-03') '重试独立执行号'
    $null=Publish $run $time.AddMinutes(9)
}finally{$run.Stream.Dispose()}
$run=Open-EamFullRun @late -ObservedAt $start.AddDays(1)
try{Check ($run.Day -ceq '2026-01-04') '补跑不抵次日任务'}finally{$run.Stream.Dispose()}
Denied {Open-EamFullRun @late -ObservedAt $start.AddDays(1) -RetryPlannedDay '2026-01-04'} '中断未决不得自动重做'
$queue=New-Plan 'gamma'
$now=$start.AddDays(2)
$run=Open-EamFullRun @queue -ObservedAt $now
try{
    Check ($run.Day -ceq '2026-01-03' -and $run.Slots['2026-01-04'].State -ceq 'PLAN' -and $run.Slots['2026-01-05'].State -ceq 'PLAN') '连续两天漏执行逐日保留'
    $null=Publish $run $now
}finally{$run.Stream.Dispose()}
Check ($null -eq (Open-EamFullRun @queue -ObservedAt $now.AddMinutes(1))) '积压时重复触发不冒领下一日'
$run=Open-EamFullRun @queue -ObservedAt $now.AddMinutes(2) -RetryPlannedDay '2026-01-04'
try{
    Denied {Publish $run $now} '制品编号冲突拒绝'
    Denied {Publish $run $now.AddMinutes(2) $true '20260105-0300-full'} '制品时点与执行矛盾拒绝'
    Denied {Write-EamBackupStatus -ScheduleRun $run -StatusDirectory $root -TargetId 'gamma' -Kind DB_FULL -StartedAt $now.AddMinutes(2) -PlannedDay '2026-01-05' -PlanRunId $run.RunId -Succeeded $false} '禁止替换调度原日'
    Check (@(Get-ChildItem -LiteralPath $root -Filter '*.json'|Where-Object {(ConvertFrom-Json ([IO.File]::ReadAllText($_.FullName))).runId -ceq $run.RunId}).Count -eq 0) '冲突未发布成功'
}finally{$run.Stream.Dispose()}
Denied {Open-EamFullRun @queue -ObservedAt $now -RetryPlannedDay '2026-01-02'} '不编造登记前历史'
Denied {Open-EamFullRun @queue -ObservedAt $now -RetryPlannedDay '2026-01-06'} '未来计划不得认领'
$queue.ExpectedSid='S-1-5-21-10-20-30-41'
Denied {Open-EamFullRun @queue -ObservedAt $now} '身份与登记不匹配拒绝'
$queue.TargetId='missing'
Denied {Open-EamFullRun @queue -ObservedAt $now} '计划状态丢失不重建'
$init='Initialize-EamFullSchedule'
Check ($registration.IndexOf($init) -eq $registration.LastIndexOf($init) -and $registration.IndexOf($init) -gt $registration.IndexOf('$actualAction.Arguments -cne') -and
    $registration.Contains('New-ScheduledTaskTrigger -Daily -At $first') -and $registration.Contains('-Disable -StartWhenAvailable -MultipleInstances IgnoreNew')) '注册只在禁用状态和原动作回读后登记一次'
Check ($runner.IndexOf('Assert-EamBackupTaskIdentity') -lt $runner.IndexOf('Open-EamFullRun') -and $runner.IndexOf('Enter-EamBackupArchiveMutex') -lt $runner.IndexOf('Open-EamFullRun') -and
       $runner.IndexOf('Open-EamFullRun') -lt $runner.IndexOf('New-EamDatabaseBackup @parameters') -and $runner.Contains('$scheduleRun.Stream.Dispose()')) '保留身份和归档锁顺序，结束释放占用'
$database=[IO.File]::ReadAllText((Join-Path $src 'database-backup.psm1'))
Check ($database.Contains('$RunContext[''ScheduleRun'']=$ScheduleRun') -and $database.Contains('Write-EamBackupStatus @RunContext @evidence') -and
   $database.IndexOf('$verifyExitCode -ne 0') -lt $database.IndexOf('$association = New-EamBackupAssociation') -and
   $database.IndexOf('$association = New-EamBackupAssociation') -lt $database.IndexOf('Write-EamBackupStatus @RunContext @evidence')) '保留原制品校验和关联顺序'
$broken=New-Plan 'broken'
[IO.File]::AppendAllText((Join-Path $root 'DB_FULL-broken.schedule'),'RUN|2026-01')
Denied {Open-EamFullRun @broken -ObservedAt $start} '拒绝截断的日志末行'
$edited=New-Plan 'edited'
$run=Open-EamFullRun @edited -ObservedAt $start
try{
    $alt=[guid]::NewGuid().ToString('D')
    Denied {Write-EamBackupStatus -ScheduleRun $run -StatusDirectory $root -TargetId 'edited' -Kind DB_FULL -StartedAt $start -PlannedDay $run.Day -PlanRunId $alt -Succeeded $false} '执行号不一致不得落状态'
    $published=Publish $run $start
}finally{$run.Stream.Dispose()}
[IO.File]::AppendAllText($published,' ')
Denied {Open-EamFullRun @edited -ObservedAt $start.AddMinutes(5)} '回执虽可读但摘要不一致仍待核'
$dup=New-Plan 'conflict'
$run=Open-EamFullRun @dup -ObservedAt $now
try{$null=Publish $run $now}finally{$run.Stream.Dispose()}
$run=Open-EamFullRun @dup -ObservedAt $now.AddSeconds(15) -RetryPlannedDay '2026-01-04'
try{
    Denied {Publish $run $now.AddSeconds(15)} '不同时刻同分钟产生的同制品编号不可重计'
}finally{$run.Stream.Dispose()}
$corrupt=New-Plan 'changed'
$run=Open-EamFullRun @corrupt -ObservedAt $start
try{
    $run.RunId=[guid]::NewGuid().ToString('D')
    $run.Slots[$run.Day].RunId=$run.RunId
    Denied {Publish $run $start} '不能以修改过的内存上下文替换受信日志内执行号'
}finally{$run.Stream.Dispose()}
Write-Output ("checks="+$script:checks)
