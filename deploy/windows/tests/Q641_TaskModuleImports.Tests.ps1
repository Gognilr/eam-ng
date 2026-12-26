# AC-OPS-001 / Q-641。每个入口在独立进程核对，只执行受限导入块，不注册、不执行任何任务。
param([Parameter(Mandatory=$true)][ValidateSet('register-tasks.ps1','task-runner.ps1')][string]$Entry)
Set-StrictMode -Version Latest
$ErrorActionPreference='Stop'
$root=(Resolve-Path (Split-Path $PSScriptRoot)).Path
$path=Join-Path $root $Entry
$tree=[Management.Automation.Language.Parser]::ParseFile($path,[ref]$null,[ref]$null)
$locals=$tree.FindAll({param($n) $n -is [Management.Automation.Language.FunctionDefinitionAst]},$true)|ForEach-Object {$_.Name}
$used=@($tree.FindAll({param($n) $n -is [Management.Automation.Language.CommandAst]},$true)|
    ForEach-Object {$_.GetCommandName()}|Where-Object {$_ -match '-Eam' -and $_ -notin $locals}|Sort-Object -Unique)
if($used.Count -eq 0){throw '未定位到受控任务依赖。'}
$names=@()
$collect=$false
$rebind=$false
foreach($line in [IO.File]::ReadAllLines($path)){
    if($line -ceq '$taskModules = @('){$collect=$true;continue}
    if($line -ceq 'foreach($taskModule in $taskModules){Import-Module -ModuleInfo $taskModule -Scope Local -ErrorAction Stop}'){$rebind=$true;continue}
    if($line -notmatch '^\s*Import-Module '){continue}
    if($line -cnotmatch '^\s*Import-Module \(Join-Path \$PSScriptRoot ''([a-z-]+\.psm1)''\) -Force( -PassThru)?$'){throw '导入源或语法发生改变。'}
    if($collect -ne $line.EndsWith(' -PassThru')){throw '模块句柄未保留。'}
    $names+=$Matches[1]
}
$taskModules=@(foreach($name in $names){Import-Module (Join-Path $root $name) -Force -PassThru})
if($collect -and $rebind){
    foreach($taskModule in $taskModules){Import-Module -ModuleInfo $taskModule -Scope Local -ErrorAction Stop}
}
$functions=@(Get-Command -ListImported -Name '*-Eam*' -CommandType Function)
$missing=@()
foreach($name in $used){
    $found=@($functions|Where-Object {$_.Name -ceq $name -and $_.Module -and [IO.Path]::GetDirectoryName($_.Module.Path) -ieq $root})
    if($found.Count -ne 1){$missing+=$name}else{Write-Output "PASS $Entry $name"}
}
Write-Output "run=$($used.Count) failed=$($missing.Count) skipped=0"
if($missing.Count){throw "入口缺依赖 $missing"}
