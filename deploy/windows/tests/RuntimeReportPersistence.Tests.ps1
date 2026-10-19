$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$modulePath = Join-Path $PSScriptRoot '..\runtime-report.psm1'
Import-Module $modulePath -Force
$script:assertions = 0
function Assert-True([bool]$Condition,[string]$Message) { $script:assertions++; if(-not $Condition){throw $Message} }
function Assert-Throws([scriptblock]$Action,[string]$Message) { $script:assertions++; $threw=$false; try { & $Action } catch { $threw=$true }; if(-not $threw){throw $Message} }
$tempBase=[IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')+'\'
$tempRoot=Join-Path $tempBase ('eam report contract '+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
try {
    # 此为合成控制报告，不代表真实服务/凭据/厂内安装已通过。
    $report=[ordered]@{ schemaVersion=1; state='RUNTIME_VERIFIED_NOT_INSTALLED'; unaccepted=@('测试未验项'); tasksChanged=$false }
    $path=Join-Path $tempRoot 'report.json'
    $output=@(Write-EamRuntimeVerificationReport -ReportPath $path -Report $report)
    Assert-True ($output.Count -eq 0) 'Writer must not produce an installation success receipt'
    $bytes=[IO.File]::ReadAllBytes($path)
    Assert-True ($bytes.Length -gt 0) 'Report must contain bytes'
    Assert-True (-not ($bytes[0] -eq 239 -and $bytes[1] -eq 187 -and $bytes[2] -eq 191)) 'Report must have no UTF8 BOM'
    $parsed=([Text.UTF8Encoding]::new($false,$true)).GetString($bytes) | ConvertFrom-Json
    Assert-True ($parsed.state -ceq 'RUNTIME_VERIFIED_NOT_INSTALLED') 'Writer must preserve partial evidence state'
    Assert-True ($parsed.tasksChanged -eq $false -and $parsed.unaccepted.Count -eq 1) 'Writer must preserve evidence boundaries'
    Assert-Throws { Write-EamRuntimeVerificationReport -ReportPath $path -Report $report } 'Existing report must never be overwritten'
    Assert-True ([Convert]::ToBase64String([IO.File]::ReadAllBytes($path)) -ceq [Convert]::ToBase64String($bytes)) 'Failed overwrite must preserve original bytes'
    $large=Join-Path $tempRoot 'large.json'
    Assert-Throws { Write-EamRuntimeVerificationReport -ReportPath $large -Report @{text=('中' * 400000)} } 'UTF8 byte budget must be enforced before creating file'
    Assert-True (-not [IO.File]::Exists($large)) 'Over-budget report must not create an artifact'
    $invalid=Join-Path $tempRoot 'invalid.json'
    Assert-Throws { Write-EamRuntimeVerificationReport -ReportPath $invalid -Report @{text=[string][char]0xD800} } 'Unpaired Unicode must fail strict UTF8 encoding'
    Assert-True (-not [IO.File]::Exists($invalid)) 'Invalid encoding must not create an artifact'
    Assert-Throws { Write-EamRuntimeVerificationReport -ReportPath $tempRoot -Report $report } 'Directory target must be rejected'
    # 控制回读故障只注入本测试模块作用域，不伪造完整安装提供方。
    $module=Get-Module 'runtime-report'
    & $module { function script:Read-EamOrdinaryMetadataSnapshot { param($Path,$MaximumBytes) throw '测试回读失败' } }
    $unconfirmed=Join-Path $tempRoot 'unconfirmed.json'
    Assert-Throws { Write-EamRuntimeVerificationReport -ReportPath $unconfirmed -Report $report } 'Readback failure must fail writing command'
    Assert-True ([IO.File]::Exists($unconfirmed)) 'Unconfirmed residue must remain for diagnosis'
    Assert-True ([IO.File]::ReadAllText($unconfirmed).Contains('RUNTIME_VERIFIED_NOT_INSTALLED')) 'Residue must retain partial state without invented success'
    Write-Output ('PASS: runtime report persistence contract ('+$script:assertions+' assertions)')
} finally {
    $full=[IO.Path]::GetFullPath($tempRoot)
    if($full.StartsWith($tempBase,[StringComparison]::OrdinalIgnoreCase) -and $full -ne $tempBase.TrimEnd('\')) { Remove-Item -LiteralPath $full -Recurse -Force } else { throw 'Refusing cleanup outside owned temporary root' }
}