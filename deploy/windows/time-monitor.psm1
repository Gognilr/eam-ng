Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force

function Invoke-EamLocalTimeSample {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$ExpectedTaskIdentitySid,
          [Parameter(Mandatory=$true)][AllowEmptyString()][string]$PeerAddress)
    # 规格：08第10节 / Q-333；无应用/服务依赖，真实非管理员身份先验证。
    Assert-EamBackupTaskIdentity -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
    Initialize-EamDeploymentJsonReader
    if (-not ('Eam.Deployment.WindowsNtpProbe' -as [type])) { throw '当前进程缺少时间采样类型，拒绝旧宿主或替身来源。' }
    try {
        $sample=[Eam.Deployment.WindowsNtpProbe]::Sample($PeerAddress)
        return [pscustomobject][ordered]@{schemaVersion=1;state=$sample.State;observedAt=$sample.ObservedAt.ToUniversalTime().ToString('o');offsetSeconds=$sample.OffsetSeconds;roundTripSeconds=$sample.RoundTripSeconds;errorEstimateSeconds=$sample.ErrorEstimateSeconds}
    } catch { throw '本机时间采样运行条件未满足，未产生可信状态。' }
}
Export-ModuleMember -Function Invoke-EamLocalTimeSample
