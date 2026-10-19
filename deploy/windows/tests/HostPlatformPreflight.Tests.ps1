$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$modulePath = Join-Path $PSScriptRoot '..\common.psm1'
Import-Module -Name $modulePath -Force

$script:assertions = 0
function Assert-Allowed([int]$ProductType, [int]$BuildNumber) {
    $script:assertions++
    try {
        Assert-EamSupportedHost -ProductType $ProductType -BuildNumber $BuildNumber
    } catch {
        throw ('Expected supported host ProductType={0}, BuildNumber={1}: {2}' -f $ProductType, $BuildNumber, $_.Exception.Message)
    }
}
function Assert-Rejected([int]$ProductType, [int]$BuildNumber) {
    $script:assertions++
    $rejected = $false
    try {
        Assert-EamSupportedHost -ProductType $ProductType -BuildNumber $BuildNumber
    } catch {
        $rejected = $true
    }
    if (-not $rejected) {
        throw ('Expected unsupported host ProductType={0}, BuildNumber={1} to be rejected' -f $ProductType, $BuildNumber)
    }
}

Assert-Allowed -ProductType 3 -BuildNumber 17763
Assert-Allowed -ProductType 3 -BuildNumber 20348
Assert-Allowed -ProductType 3 -BuildNumber 26100
Assert-Rejected -ProductType 1 -BuildNumber 26200
Assert-Rejected -ProductType 3 -BuildNumber 14393
Assert-Rejected -ProductType 3 -BuildNumber 20349

Write-Output ('PASS: Windows Server host preflight contract (' + $script:assertions + ' assertions)')
