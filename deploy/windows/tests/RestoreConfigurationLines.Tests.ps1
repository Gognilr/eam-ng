# WP-1.18 / Q-263。仅求值配置文本，绝不运行恢复入口。
using namespace System.Management.Automation.Language
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$file = (Resolve-Path (Join-Path $PSScriptRoot '..\restore-test.psm1')).Path
$errors = $null
$ast = [Parser]::ParseFile($file, [ref]$null, [ref]$errors)
if ($errors.Count) { throw $errors[0] }
$assignment = @($ast.FindAll({
    param($n)
    $n -is [AssignmentStatementAst] -and $n.Left.Extent.Text -eq '$config' -and
        $n.Right.Extent.Text -match 'data_directory'
}, $true))
if ($assignment.Count -ne 1) { throw '未找到唯一的隔离配置。' }
$build = [scriptblock]::Create($assignment[0].Extent.Text)
$count = $failures = 0
foreach ($root in @('D:\fixture', 'E:\本机样本\run one')) {
    $dataPath = "$root\data"
    $hbaPath = "$root\isolated-hba.conf"
    $Port = 53421
    . $build
    $prefix = $root.Replace('\','/')
    $expected = @(
        "data_directory = '$prefix/data'"
        "hba_file = '$prefix/isolated-hba.conf'"
        "listen_addresses = '127.0.0.1'"
        'port = 53421'
        'ssl = off'
        'archive_mode = off'
        "archive_command = ''"
        "restore_command = ''"
        "primary_conninfo = ''"
        "primary_slot_name = ''"
        "shared_preload_libraries = ''"
        'logging_collector = off'
        "external_pid_file = ''"
    )
    $actual = @($config -split '\r?\n')
    $count++
    if ($actual.Count -ne 13 -or ($actual -join '|') -cne ($expected -join '|')) { $failures++ }
    Write-Output "case=$count expected=13 actual=$($actual.Count)"
}
Write-Output "run=$count failed=$failures skipped=0"
if ($failures) { throw '隔离配置必须逐行匹配。' }
