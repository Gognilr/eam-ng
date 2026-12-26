# WP-1.18 / Q-343。只调用选择链的纯片段和虚构的清单读取器，不执行主机入口。
using namespace System.Management.Automation.Language
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
function Read-ScriptTree($Name) {
    $errors = $null
    $tree = [Parser]::ParseFile((Resolve-Path (Join-Path $PSScriptRoot "..\$Name")).Path, [ref]$null, [ref]$errors)
    if ($errors.Count) { throw $errors[0] }
    return $tree
}
$moduleTree = Read-ScriptTree 'restore-test.psm1'
$definition = $moduleTree.Find({param($n) $n -is [FunctionDefinitionAst] -and $n.Name -eq 'Get-EamRestoreChain'}, $true)
. ([scriptblock]::Create($definition.Extent.Text))

function Get-Selection($Tree) {
    $assignments = @($Tree.FindAll({
        param($n)
        $n -is [AssignmentStatementAst] -and $n.Left.Extent.Text -eq '$chain' -and
            $n.Right.Extent.Text -match 'Get-EamRestoreChain' -and $n.Right.Extent.Text -match 'TargetBackupId'
    }, $true))
    if ($assignments.Count -ne 1) { throw '未找到唯一的恢复链选择语句。' }
    $body = @(
        'param([string]$BackupArchiveRoot, [string]$TargetBackupId)'
        '$parameters = $PSBoundParameters'
        $assignments[0].Extent.Text
        'if ($chain -isnot [array]) { throw "结果必须保留数组。" }'
        '($chain | ForEach-Object { $_.Record.backupId }) -join "/"'
    )
    return [scriptblock]::Create(($body -join [Environment]::NewLine))
}
function Assert-EamReleaseOrdinaryPath($Path) { Get-Item -LiteralPath $Path }
function Get-EamBackupAssociation($BackupDirectory) {
    $id = [IO.Path]::GetFileName($BackupDirectory)
    if ($id -notin @('20261201-0000-full','20261202-0000-full','20261202-0100-incr')) { throw '缺少虚构关联。' }
    $increment = $id.EndsWith('-incr')
    [pscustomobject]@{
        backupId = $id
        kind = if ($increment) { 'DB_INCR' } else { 'DB_FULL' }
        parentBackupId = if ($increment) { '20261202-0000-full' } else { $null }
        systemIdentifier = 'fixture'
        timeline = '1'
        startedAt = '2026-12-02T01:00Z'
        finishedAt = '2026-12-02T01:00Z'
    }
}
$root = Join-Path ([IO.Path]::GetTempPath()) ('eam-chain-' + [guid]::NewGuid().ToString('N'))
$folders = @('base','incr','base\20261201-0000-full','base\20261202-0000-full','base\20261203-0000-full')
$count = $failures = 0
try {
    foreach ($folder in $folders) { $null = [IO.Directory]::CreateDirectory((Join-Path $root $folder)) }
    foreach ($tree in @((Read-ScriptTree 'task-runner.ps1'), $moduleTree)) {
        $selection = Get-Selection $tree
        foreach ($case in @(
            @(@{},'20261202-0000-full'),
            @(@{TargetBackupId='20261201-0000-full'},'20261201-0000-full'),
            @(@{TargetBackupId='20261202-0100-incr'},'20261202-0000-full/20261202-0100-incr'),
            @(@{TargetBackupId=''},'invalid'),
            @(@{TargetBackupId=$null},'invalid'),
            @(@{TargetBackupId='bad'},'invalid'),
            @(@{TargetBackupId='20261203-0000-full'},'missing')
        )) {
            $arguments = $case[0]
            try { $actual = & $selection -BackupArchiveRoot $root @arguments }
            catch [System.Management.Automation.ParameterBindingException] { if ($_.FullyQualifiedErrorId -notlike 'ParameterArgumentValidationError*') { throw }; $actual = 'invalid' }
            catch { if ($_.Exception.Message -ne '缺少虚构关联。') { throw }; $actual = 'missing' }
            $count++
            if ($actual -cne $case[1]) { $failures++ }
            Write-Output "$count expected=$($case[1]) actual=$actual"
        }
    }
    Write-Output "run=$count failed=$failures skipped=0"
    if ($failures) { throw '恢复链参数行为不符。' }
} finally {
    for ($i = $folders.Count - 1; $i -ge 0; $i--) {
        $path = Join-Path $root $folders[$i]
        if ([IO.Directory]::Exists($path)) { [IO.Directory]::Delete($path) }
    }
    if ([IO.Directory]::Exists($root)) { [IO.Directory]::Delete($root) }
}
