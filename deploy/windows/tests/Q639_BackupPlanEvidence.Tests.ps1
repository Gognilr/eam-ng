# AC-OPS-001 / Q-639。只测试虚构状态收据与脚本语法，不执行备份、计划任务或主机命令。
Set-StrictMode -Version Latest
$ErrorActionPreference='Stop'
$root=Join-Path ([IO.Path]::GetTempPath()) ('eam-plan-status-'+[guid]::NewGuid().ToString('N'))
$null=[IO.Directory]::CreateDirectory($root)
Import-Module (Join-Path $PSScriptRoot '..\common.psm1') -Force
$script:checks=0
function Assert-Report([bool]$ok,[string]$title){
    $script:checks++
    if(-not $ok){throw $title}
    Write-Output ('PASS '+$title)
}
foreach($name in @('task-runner.ps1','database-backup.psm1','common.psm1')){
    $e=$null;$tokens=$null
    $null=[Management.Automation.Language.Parser]::ParseFile((Join-Path $PSScriptRoot ('..\'+$name)),[ref]$tokens,[ref]$e)
    Assert-Report ($e.Count -eq 0) $name
}
$start=[DateTimeOffset]::Parse('2026-01-04T02:00:00+08:00')
$finish=$start.AddMinutes(3)
$run=[guid]::NewGuid().ToString('D')
$record=@{kind='DB_FULL';backupId='20260104-0200-full';backupManifestSha256=('a'*64);startedAt=$start.ToUniversalTime().ToString('o');finishedAt=$finish.ToUniversalTime().ToString('o')}
$params=@{StatusDirectory=$root;Kind='DB_FULL';StartedAt=$start;FinishedAt=$finish;Succeeded=$true;SizeBytes=100;TargetId='fiction'}
$inputParams=$params.Clone()
if((Get-Command Write-EamBackupStatus).Parameters.ContainsKey('PlanRunId')){
    $inputParams['PlanRunId']=$run
    $inputParams['PlannedDay']='2026-01-03'
    $inputParams['VerifiedAssociation']=$record
}
$file=Write-EamBackupStatus @inputParams
$report=ConvertFrom-Json ([IO.File]::ReadAllText($file))
Assert-Report ($report.PSObject.Properties.Name -contains 'plannedDay' -and $report.plannedDay -ceq '2026-01-03') '补跑沿用原计划日'
Assert-Report ($report.runId -ceq $run -and $report.backupId -ceq $record.backupId) '任务及制品绑定'
Assert-Report ($report.verification -ceq 'PG_VERIFYBACKUP' -and $report.backupManifestSha256 -ceq $record.backupManifestSha256) '同次校验摘要'
foreach($case in @('future','calendar','empty','wrong-run','missing','digest','foreign','time','kind','size')){
    $p=$inputParams.Clone()
    $p.VerifiedAssociation=$record.Clone()
    switch($case){
      'future' {$p.PlannedDay='2026-01-05'}
      'calendar' {$p.PlannedDay='2025-02-29'}
      'empty' {$p.PlanRunId=''}
      'wrong-run' {$p.PlanRunId='not-a-run'}
      'missing' {$p.VerifiedAssociation=$null}
      'digest' {$p.VerifiedAssociation.backupManifestSha256='bad'}
      'foreign' {$p.VerifiedAssociation.kind='DB_INCR'}
      'time' {$p.VerifiedAssociation.finishedAt=$start.ToString('o')}
      'kind' {$p.Kind='DB_INCR'}
      'size' {$p.SizeBytes=0}
    }
    $failed=$false
    try{$null=Write-EamBackupStatus @p}catch{$failed=$true}
    Assert-Report $failed ('拒绝异常证据 '+$case)
}
Assert-Report (@(Get-ChildItem -LiteralPath $root -File).Count -eq 1) '拒绝不留半份报告'
$p=$inputParams.Clone()
$p.PlannedDay=$null
$p.PlanRunId=[guid]::NewGuid().ToString('D')
$unplanned=ConvertFrom-Json ([IO.File]::ReadAllText((Write-EamBackupStatus @p)))
Assert-Report ($null -eq $unplanned.plannedDay) '无原计划不得按开始日补填'
$p.Succeeded=$false
$p.VerifiedAssociation=$null
$p.PlannedDay='2026-01-03'
$failure=ConvertFrom-Json ([IO.File]::ReadAllText((Write-EamBackupStatus @p)))
Assert-Report ($failure.status -ceq 'FAILED' -and $failure.plannedDay -ceq '2026-01-03' -and $failure.PSObject.Properties.Name -notcontains 'verification') '失败保留任务且无成功证据'
Write-Output ("checks="+$script:checks)
