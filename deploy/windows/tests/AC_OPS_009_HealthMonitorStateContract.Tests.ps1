param([switch]$ControlledChild)
$ErrorActionPreference = 'Stop'
if (-not $ControlledChild) {
    # 整套runner共享进程；计数类型必须仅存在于本测试的独立PS5.1子进程。
    & 'C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe' -NoProfile -NonInteractive -ExecutionPolicy Bypass -File $PSCommandPath -ControlledChild
    if ($LASTEXITCODE -ne 0) { throw 'Isolated health state contract process failed.' }
    return
}
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
# 本脚本必须独立PS5.1进程执行。受控计数类型不连接SCM，不提供真实身份。
Add-Type -TypeDefinition @"
namespace Eam.Deployment {
    public static class HealthServiceControl {
        public static int Calls;
        public static void Restart(int seconds) { Calls++; }
    }
    public sealed class ControlledHealthLease : System.IDisposable {
        public static int Disposed;
        public void Dispose() { Disposed++; }
    }
}
"@
Import-Module (Join-Path $PSScriptRoot '..\health-monitor.psm1') -Force
$module = Get-Module -Name 'health-monitor'
if ($null -eq $module) { throw 'Health monitor module did not load.' }
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..'))
$tempRoot = Join-Path $repoRoot ('.tools\dev\wp118-health-state-contract-' + [Guid]::NewGuid().ToString('N'))
foreach ($directory in @($tempRoot, (Join-Path $tempRoot 'health-status'), (Join-Path $tempRoot 'maintenance-control'), (Join-Path $tempRoot 'ops-status'))) {
    New-Item -ItemType Directory -Path $directory | Out-Null
}
$history = Join-Path $tempRoot 'health-status\health-controlled.json'
$script:assertions = 0
function Assert-True([bool]$Condition, [string]$Message) {
    $script:assertions++
    if (-not $Condition) { throw $Message }
}
& $module {
    $script:historyPath = $null
    $script:leaseAvailable = $true
    $script:probeResult = $false
    $script:probeCalls = 0
    $script:publicationCalls = 0
    $script:failAfterRestart = $false
    $script:failBeforeRestart = $false
    $script:serviceCalls = 0
    $script:lastPublished = $null
    function script:Assert-EamBackupTaskIdentity { param($ExpectedTaskIdentitySid) }
    function script:Assert-EamReleaseOrdinaryPath { param($Path) Get-Item -LiteralPath $Path }
    function script:Get-EamHealthReaderSid { param($InstallRoot, $MonitorSid) 'S-1-5-21-11-22-33-1002' }
    function script:Assert-EamHealthStatusAcl { param($Path, $MonitorSid, $ReaderSid) }
    function script:Assert-EamServiceDirectoryAcl { param($Path, $IdentitySid, $Rights) }
    function script:Enter-EamMaintenanceFileLease {
        param($InstallRoot)
        if ($script:leaseAvailable) { return [Eam.Deployment.ControlledHealthLease]::new() }
        return $null
    }
    function script:Get-EamLatestHealthHistory {
        param($Directory)
        if ($null -ne $script:historyPath) { return Get-Item -LiteralPath $script:historyPath }
        return $null
    }
    function script:Test-EamLocalHealthProbe { param($TimeoutSeconds) $script:probeCalls++; return $script:probeResult }
    function script:Get-CimInstance {
        param($ClassName, $Filter)
        if ($ClassName -ne 'Win32_Service' -or $Filter -ne "Name='EAM-Server'") { throw 'Unexpected controlled service query.' }
        $script:serviceCalls++
        return [pscustomobject]@{ PathName = (Join-Path $script:controlledRoot 'app\eam-service.exe'); StartName = 'controlled-service-account' }
    }
    function script:Initialize-EamHealthServiceControlType { }
    function script:Invoke-EamLocalDiskSample { param($ExpectedTaskIdentitySid, $DiskWarnPercent) [pscustomobject]@{warning=$false} }
    function script:Invoke-EamHealthReminder { param($ConfigurationPath, $ExpectedTaskIdentitySid, $AlarmRequired) 'NOT_CONFIGURED' }
    function script:Write-EamHealthMonitorStatus {
        param($Directory, $Result, $MonitorSid, $ReaderSid)
        $script:publicationCalls++
        if ($script:failAfterRestart -and $Result.restartAttempted) { throw '虚构重启结果发布失败' }
        if ($script:failBeforeRestart -and $Result.restartBlocked -and $Result.status -eq 'DOWN') {
            throw '虚构保护记录未落盘'
        }
        $script:lastPublished = [pscustomobject]$Result
        return 'controlled-publication-only'
    }
} 
& $module { param($root) $script:controlledRoot = $root } $tempRoot
$arguments = @{ InstallRoot=$tempRoot; ExpectedTaskIdentitySid='S-1-5-21-11-22-33-1001'; FailureThreshold=3; DiskWarnPercent=77; MaxObservationGapMinutes=17; CheckTimeoutSeconds=2; ServiceWaitSeconds=20 }
function Save-ControlledHistory($State) {
    [IO.File]::WriteAllText($history, (ConvertTo-Json $State -Compress), [Text.UTF8Encoding]::new($false))
    & $module { param($path) $script:historyPath=$path } $history
}
function Read-ControlledPublished { & $module { $script:lastPublished } }

# 三次连续故障触发一次重启，后续同序列不再次重启。
for ($index=1; $index -le 4; $index++) {
    $result = Invoke-EamHealthMonitor @arguments
    Assert-True ($result.status -ceq 'DOWN') 'Controlled failed probes must remain DOWN.'
    Assert-True ($result.consecutiveFailures -eq [Math]::Min(3,$index)) 'Failure counter must saturate at configured threshold.'
    Assert-True ($result.restartAttempted -eq ($index -ge 3)) 'Restart marker must persist in the same failure sequence.'
    Assert-True ([Eam.Deployment.HealthServiceControl]::Calls -eq $(if($index -ge 3){1}else{0})) 'Only one controlled restart is permitted in a failure sequence.'
    Save-ControlledHistory $result
}
Assert-True ((& $module { $script:serviceCalls }) -eq 1) 'Service discovery must occur only for the single restart decision.'
Assert-True ([Eam.Deployment.ControlledHealthLease]::Disposed -eq 4) 'Every acquired controlled lease must be released.'

# 维护/回滚持锁时不探测、不发布、不触及服务。
$beforeProbe=& $module { $script:probeCalls }
$beforePublish=& $module { $script:publicationCalls }
& $module { $script:leaseAvailable=$false }
$result=Invoke-EamHealthMonitor @arguments
Assert-True ($result.status -ceq 'SKIPPED_MAINTENANCE') 'Busy maintenance lease must skip the monitor.'
Assert-True ((& $module { $script:probeCalls }) -eq $beforeProbe) 'Maintenance skip must not probe.'
Assert-True ((& $module { $script:publicationCalls }) -eq $beforePublish) 'Maintenance skip must preserve previous history.'
Assert-True ([Eam.Deployment.HealthServiceControl]::Calls -eq 1) 'Maintenance skip must not restart.'
& $module { $script:leaseAvailable=$true }

# 非法历史使实际函数失败关闭并发布封锁，不能访问原生服务控制。
[IO.File]::WriteAllText($history, '{"schemaVersion":1}', [Text.UTF8Encoding]::new($false))
$caught=$null
try { Invoke-EamHealthMonitor @arguments | Out-Null } catch { $caught=$_.Exception.Message }
Assert-True ($caught -like '*健康监控运行条件未满足*') 'Invalid history must fail through the actual monitor guard.'
$blocked=Read-ControlledPublished
Assert-True ($blocked.status -ceq 'MONITOR_FAILED' -and $blocked.restartBlocked -and $blocked.alarmRequired) 'Failure publication must preserve restart blocking and alarm.'
Assert-True ([Eam.Deployment.HealthServiceControl]::Calls -eq 1) 'Invalid history must not restart.'

# 跨窗口后仍封锁；只有受控UP探测清除封锁，再进入新故障周期。
$blocked.observedAt=[DateTimeOffset]::UtcNow.AddMinutes(-60).ToString('o')
Save-ControlledHistory $blocked
$result=Invoke-EamHealthMonitor @arguments
Assert-True ($result.restartBlocked -and $result.consecutiveFailures -eq 1) 'Old observation resets the counter but must retain blocking.'
Save-ControlledHistory $result
$result=Invoke-EamHealthMonitor @arguments
Save-ControlledHistory $result
$result=Invoke-EamHealthMonitor @arguments
Assert-True ($result.restartBlocked -and $result.alarmRequired -and -not $result.restartAttempted) 'Threshold reached while blocked must not attempt restart.'
Assert-True ([Eam.Deployment.HealthServiceControl]::Calls -eq 1) 'Blocking must persist across the observation window.'
Save-ControlledHistory $result
& $module { $script:probeResult=$true }
$result=Invoke-EamHealthMonitor @arguments
Assert-True ($result.status -ceq 'UP' -and -not $result.restartBlocked -and $result.consecutiveFailures -eq 0) 'UP probe must clear blocking and failure count.'
Save-ControlledHistory $result
& $module { $script:probeResult=$false }
$result=Invoke-EamHealthMonitor @arguments
Assert-True ($result.status -ceq 'DOWN' -and $result.consecutiveFailures -eq 1 -and -not $result.restartAttempted) 'After UP, failure must start a new sequence.'
Assert-True ([Eam.Deployment.HealthServiceControl]::Calls -eq 1) 'New sequence must still wait for threshold.'
# 两次受控故障后，先验证保护写失败不重启，再验证重启后无法发布结果时的下一轮。
Save-ControlledHistory $result
$prior = Invoke-EamHealthMonitor @arguments
Save-ControlledHistory $prior
& $module { $script:failBeforeRestart=$true }
$denied=$false
try { Invoke-EamHealthMonitor @arguments | Out-Null } catch { $denied=$true }
Assert-True ($denied -and [Eam.Deployment.HealthServiceControl]::Calls -eq 1) '保护记录失败不能请求重启。'
& $module { $script:failBeforeRestart=$false; $script:failAfterRestart=$true }
$denied=$false
try { Invoke-EamHealthMonitor @arguments | Out-Null } catch { $denied=$true }
Assert-True ($denied -and [Eam.Deployment.HealthServiceControl]::Calls -eq 2) '受控重启后返回写入错误。'
$guard=Read-ControlledPublished
Assert-True ($guard.status -ceq 'DOWN' -and $guard.restartBlocked -and -not $guard.restartAttempted) '预记不能冒充已执行。'
Save-ControlledHistory $guard
& $module { $script:failAfterRestart=$false }
$result=Invoke-EamHealthMonitor @arguments
Assert-True ($result.restartBlocked -and [Eam.Deployment.HealthServiceControl]::Calls -eq 2) '结果不明不得再次重启。'
Write-Output ('PASS: AC-OPS-009 health monitor state contract ('+$script:assertions+' assertions); identity, ACL, probe and service restart are controlled, actual deployment remains unverified')