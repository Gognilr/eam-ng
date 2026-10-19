$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

Import-Module -Name (Join-Path $PSScriptRoot 'common.psm1') -Force

$operatingSystem = Get-CimInstance -ClassName Win32_OperatingSystem -ErrorAction Stop
if ($null -eq $operatingSystem) {
    throw '无法读取主机操作系统信息。'
}

$productType = 0
$buildNumber = 0
if (-not [int]::TryParse([string]$operatingSystem.ProductType, [ref]$productType) -or
    -not [int]::TryParse([string]$operatingSystem.BuildNumber, [ref]$buildNumber)) {
    throw '主机操作系统信息格式无效。'
}

Assert-EamSupportedHost -ProductType $productType -BuildNumber $buildNumber
Write-Output 'PASS: 主机版本符合 EAM 部署范围。'
