$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot '..\deployment-code.psm1') -Force
$script:assertions=0
function Assert-True([bool]$Condition,[string]$Message){$script:assertions++;if(-not $Condition){throw $Message}}
function Assert-Throws([scriptblock]$Action,[string]$Message){$script:assertions++;$threw=$false;try{& $Action}catch{$threw=$true};if(-not $threw){throw $Message}}
$tempBase=[IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')+'\'
$tempRoot=Join-Path $tempBase ('eam code snapshot '+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
try{
    # 受控摘要输入只测helper，不冒充受信发布ZIP或完整安装认证。
    $sourceRoot=[IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
    $files=@(Get-ChildItem -LiteralPath $sourceRoot -File | Where-Object {$_.Name -cmatch '^[A-Za-z0-9-]+\.(ps1|psm1)$' -or $_.Name -ceq 'PgBackupManifestReader.cs'})
    $members=@($files | ForEach-Object { [pscustomobject]@{Path=('deploy/windows/'+$_.Name);Sha256=(Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant()} })
    foreach($file in $files){Copy-Item -LiteralPath $file.FullName -Destination (Join-Path $tempRoot $file.Name)}
    $snapshot=Get-EamDeploymentCodeSnapshot -Files $members
    Assert-True ($snapshot.ContainsKey('runtime-report.psm1')) 'Report writer must be included in deployment snapshot'
    $null=Assert-EamDeploymentCodeDirectory -Path $tempRoot -Snapshot $snapshot
    Assert-True ($snapshot.Count -eq $files.Count) 'Current code directory must match complete snapshot'
    Assert-Throws { Get-EamDeploymentCodeSnapshot -Files @($members | Where-Object Path -cne 'deploy/windows/runtime-report.psm1') } 'Missing required report module must fail'
    $target=Join-Path $tempRoot 'runtime-report.psm1'
    [IO.File]::AppendAllText($target,"`r`n# test drift",[Text.UTF8Encoding]::new($true))
    Assert-Throws { Assert-EamDeploymentCodeDirectory -Path $tempRoot -Snapshot $snapshot } 'Changed module must fail original snapshot recheck'
    Copy-Item -LiteralPath (Join-Path $sourceRoot 'runtime-report.psm1') -Destination $target -Force
    $null=Assert-EamDeploymentCodeDirectory -Path $tempRoot -Snapshot $snapshot
    Remove-Item -LiteralPath $target -Force
    Assert-Throws { Assert-EamDeploymentCodeDirectory -Path $tempRoot -Snapshot $snapshot } 'Missing code must fail'
    Copy-Item -LiteralPath (Join-Path $sourceRoot 'runtime-report.psm1') -Destination $target
    $extra=Join-Path $tempRoot 'unknown.psm1'
    [IO.File]::WriteAllText($extra,'# controlled unknown module')
    Assert-Throws { Assert-EamDeploymentCodeDirectory -Path $tempRoot -Snapshot $snapshot } 'Additional executable code must fail'
    Write-Output ('PASS: deployment code snapshot contract ('+$script:assertions+' assertions)')
}finally{
    $full=[IO.Path]::GetFullPath($tempRoot)
    if($full.StartsWith($tempBase,[StringComparison]::OrdinalIgnoreCase) -and $full -ne $tempBase.TrimEnd('\')){Remove-Item -LiteralPath $full -Recurse -Force}else{throw 'Refusing cleanup outside owned temporary root'}
}