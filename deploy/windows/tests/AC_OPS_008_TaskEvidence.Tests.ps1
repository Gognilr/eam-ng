# AC-OPS-008 仅加载纯判据，输入为虚构标识，不查询系统身份、共享或任务计划程序。
using namespace System.Management.Automation.Language
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
foreach ($entry in @('upgrade.psm1','task-configuration.psm1')) {
    $errors = $null
    $path = Join-Path (Split-Path $PSScriptRoot) $entry
    $tree = [Parser]::ParseFile($path, [ref]$null, [ref]$errors)
    if ($errors.Count) { throw $errors[0] }
    foreach ($definition in $tree.FindAll({ param($node)
        $node -is [FunctionDefinitionAst] -and $node.Name -in @(
            'Assert-EamTaskReadback','Assert-EamSameTaskInput','Assert-EamTaskResult','Assert-EamNasTarget')
    }, $true)) {
        . ([scriptblock]::Create($definition.Extent.Text))
    }
}
function Assert-Rejected([scriptblock]$Action) {
    $rejected = $false
    try { & $Action } catch { $rejected = $true }
    if (-not $rejected) { throw '不能接受证据不足的任务。' }
}
$name = 'EAM-UpgradeBackup'
$sid = 'S-1-5-21-111-222-333-444'
$task = [pscustomobject]@{
    State='Ready'; TaskPath='\EAM\'; TaskName=$name; Actions=@([pscustomobject]@{ WorkingDirectory='' })
    Principal=[pscustomobject]@{ RunLevel='Limited'; LogonType='Password' }
}
Assert-EamTaskReadback $task $name $sid $sid
foreach ($login in @('S4U','Interactive','ServiceAccount')) {
    $task.Principal.LogonType = $login
    Assert-Rejected { Assert-EamTaskReadback $task $name $sid $sid }
}
$task.Principal.LogonType = 'Password'
Assert-Rejected { Assert-EamTaskReadback $task $name $sid 'S-1-5-18' }
$task.Principal.RunLevel = 'Highest'
Assert-Rejected { Assert-EamTaskReadback $task $name $sid $sid }
$task.Principal.RunLevel = 'Limited'
$task.State = 'Disabled'
Assert-Rejected { Assert-EamTaskReadback $task $name $sid $sid }
$before = [pscustomobject]@{ Path='X:\fixture.json'; SnapshotSha256=('a'*64) }
$after = [pscustomobject]@{ Path='X:\fixture.json'; SnapshotSha256=('a'*64) }
Assert-EamSameTaskInput $before $after
$after.SnapshotSha256 = 'b'*64
Assert-Rejected { Assert-EamSameTaskInput $before $after }
$after.SnapshotSha256 = 'a'*64
$after.Path = 'X:\another.json'
Assert-Rejected { Assert-EamSameTaskInput $before $after }
$start = [datetime]'2026-01-01T02:00:00'
$result = [pscustomobject]@{ LastRunTime=$start.AddSeconds(5); LastTaskResult=[uint32]0 }
Assert-EamTaskResult $result $start $start.AddSeconds(10)
foreach ($bad in @('0', $false, -1, 1)) {
    $result.LastTaskResult = $bad
    Assert-Rejected { Assert-EamTaskResult $result $start $start.AddSeconds(10) }
}
$result.LastTaskResult = 0
Assert-Rejected { Assert-EamTaskResult $result $start $start.AddSeconds(1) }
Assert-Rejected { Assert-EamTaskResult $result $start.AddSeconds(5) $start.AddSeconds(6) }
Assert-EamNasTarget '\\fixture\share\files'
foreach ($invalid in @('Z:\files','\\fixture','\\?\X:\files','\\.\share','\\fixture\share\..\other','\\fixture\share\file:stream')) {
    Assert-Rejected { Assert-EamNasTarget $invalid }
}
Write-Output 'AC-OPS-008 虚构配置、身份及任务回读判据通过，实际身份和 NAS 权限另验。'
