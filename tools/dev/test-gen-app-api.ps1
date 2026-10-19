[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$AppProject)
$ErrorActionPreference='Stop'
$repoRoot=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$script=Join-Path $PSScriptRoot 'gen-app-api.ps1'
$source=Join-Path $repoRoot 'server\target\openapi\current-source.json'
$target=Join-Path $AppProject 'app\src\main\java\com\plant\eam\app\generated'
function Get-GeneratedHashes {
    return @(Get-ChildItem -LiteralPath $target -File -Recurse | Sort-Object FullName | ForEach-Object { $_.FullName+' '+(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash }) -join "`n"
}
if(-not (Test-Path -LiteralPath $script)) { throw 'Android生成工具尚未实现。' }
$before=Get-GeneratedHashes
& $script -Source $source -AppProject $AppProject -ValidateOnly
if(-not $?) { throw '有效契约预检失败。' }
$cases=@(
    @{Source=$source; AppProject=(Join-Path $repoRoot '..\outside-app')},
    @{Source=(Join-Path $repoRoot '..\outside-openapi.json'); AppProject=$AppProject},
    @{Source=$source; AppProject=(Join-Path $repoRoot '.tools\dev\missing-app-project')},
    @{Source=(Join-Path $repoRoot '.tools\dev\missing-openapi.json'); AppProject=$AppProject}
)
$fixtureRoot=Join-Path $repoRoot ('.tools\dev\app-generator-boundaries\'+[Guid]::NewGuid().ToString('N'))
$null=[IO.Directory]::CreateDirectory($fixtureRoot)
$missingPath=[IO.File]::ReadAllText($source,[Text.Encoding]::UTF8) | ConvertFrom-Json
$missingPath.paths.PSObject.Properties.Remove('/mapi/v1/sync/pull')
$missingPathFile=Join-Path $fixtureRoot 'missing-path.json'
[IO.File]::WriteAllText($missingPathFile,($missingPath | ConvertTo-Json -Depth 100),(New-Object Text.UTF8Encoding($false)))
$missingField=[IO.File]::ReadAllText($source,[Text.Encoding]::UTF8) | ConvertFrom-Json
$missingField.components.schemas.PullResult.properties.PSObject.Properties.Remove('credentialsValidUntil')
$missingFieldFile=Join-Path $fixtureRoot 'missing-field.json'
[IO.File]::WriteAllText($missingFieldFile,($missingField | ConvertTo-Json -Depth 100),(New-Object Text.UTF8Encoding($false)))
$cases += @{Source=$missingPathFile; AppProject=$AppProject}
$cases += @{Source=$missingFieldFile; AppProject=$AppProject}
foreach($case in $cases) {
    $rejected=$false
    try { & $script @case -ValidateOnly } catch { $rejected=$true }
    if(-not $rejected) { throw '无效生成输入未拒绝。' }
}
$global:eamGenAppApiMockCommandLine=''
function global:Get-CimInstance {
    param([string]$Class,[string]$Filter)
    return @([pscustomobject]@{CommandLine=$global:eamGenAppApiMockCommandLine})
}
try {
    foreach($launcher in @(
        'C:\jdk\bin\java.exe org.apache.maven.wrapper.MavenWrapperMain -o -B verify',
        'C:\jdk\bin\java.exe org.codehaus.plexus.classworlds.launcher.Launcher -o -B verify'
    )) {
        $global:eamGenAppApiMockCommandLine=$launcher
        $guarded=$false
        try { & $script -Source $source -AppProject $AppProject }
        catch {
            if($_.Exception.Message -eq '已有Maven进程，拒绝并行生成。') { $guarded=$true }
            else { throw }
        }
        if(-not $guarded) { throw 'Maven并行生成保护未拦截启动器。' }
    }
} finally {
    Remove-Item -LiteralPath 'Function:\Get-CimInstance' -ErrorAction SilentlyContinue
    Remove-Variable -Name eamGenAppApiMockCommandLine -Scope Global -ErrorAction SilentlyContinue
}
if((Get-GeneratedHashes) -cne $before) { throw 'ValidateOnly改变了生成文件。' }
Write-Output 'PASS: Android生成输入边界7项、Maven并行启动器边界2项，校验或拒绝生成均未改变生成文件。'
