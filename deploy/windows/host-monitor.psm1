Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'time-monitor.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'disk-monitor.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'health-reminder.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'health-status-acl.psm1') -Force

function Get-EamHostStatusContext {
    param([Parameter(Mandatory=$true)][string]$InstallRoot,
          [Parameter(Mandatory=$true)][string]$MonitorSid,
          [Parameter(Mandatory=$true)][string]$ReaderSid,
          [ValidateSet('host-status','nas-status')][string]$StatusLeaf='host-status')
    if($InstallRoot -cnotmatch '^[A-Za-z]:\\' -or $InstallRoot -match '[\r\n\x22]' -or
        $MonitorSid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$' -or
        $ReaderSid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$' -or $ReaderSid -ceq $MonitorSid) {
        throw '独立主机监测必须使用本机普通根和分离的标准身份。'
    }
    $root=Assert-EamOrdinaryPath -Path $InstallRoot
    $status=Assert-EamOrdinaryPath -Path (Join-Path $root.FullName $StatusLeaf)
    if(-not $root.PSIsContainer -or -not $status.PSIsContainer) { throw '独立主机状态目录须由受控部署流程预建。' }
    # SID能映射到实际账号仅是配置预检，不是跨机读取令牌或远程来源认证。
    $reader=New-Object Security.Principal.SecurityIdentifier($ReaderSid)
    $account=$reader.Translate([Security.Principal.NTAccount])
    if([string]::IsNullOrWhiteSpace($account.Value)) { throw '独立主机状态读者账号不可解析。' }
    return [pscustomobject]@{Root=$root.FullName;StatusDirectory=$status.FullName;ReaderSid=$reader.Value}
}

function ConvertTo-EamHostTimeDecimal {
    param([Parameter(Mandatory=$true)][double]$Value)
    $text=$Value.ToString('R',[Globalization.CultureInfo]::InvariantCulture)
    $match=[regex]::Match($text,'^(-?)([0-9]+)(?:\.([0-9]+))?(?:[Ee]([+-]?[0-9]+))?$')
    if(-not $match.Success) { throw '时间数值文本无效。' }
    $fraction=$match.Groups[3].Value
    $exponent=if($match.Groups[4].Success){[int]::Parse($match.Groups[4].Value,[Globalization.CultureInfo]::InvariantCulture)}else{0}
    $digits=($match.Groups[2].Value+$fraction).TrimStart([char]'0')
    $places=$fraction.Length-$exponent
    while($digits.Length -gt 0 -and $digits.EndsWith('0')) { $digits=$digits.Substring(0,$digits.Length-1); $places-- }
    if($digits.Length -gt 28 -or $places -gt 28 -or ($digits.Length -gt 0 -and $digits.Length-$places -gt 28)) {
        throw '时间数值超出精确十进制预算，拒绝舍入判健康。'
    }
    return [decimal]::Parse($text,[Globalization.NumberStyles]::Float,[Globalization.CultureInfo]::InvariantCulture)
}
function Get-EamHostTimeAssessment {
    param([Parameter(Mandatory=$true)]$Sample,[Parameter(Mandatory=$true)][decimal]$Threshold,
          [Parameter(Mandatory=$true)][int]$MaximumAgeSeconds)
    $result=[ordered]@{schemaVersion=1;state='UNAVAILABLE';observedAt=[DateTimeOffset]::UtcNow.ToString('o');offsetSeconds=$null;roundTripSeconds=$null;errorEstimateSeconds=$null;classification='UNAVAILABLE';thresholdSeconds=$Threshold}
    try {
        if($Sample -isnot [pscustomobject] -or @($Sample.PSObject.Properties).Count -ne 6 -or
            $Sample.schemaVersion -isnot [int] -or $Sample.schemaVersion -ne 1 -or
            $Sample.state -isnot [string] -or $Sample.state -cnotin @('AVAILABLE','UNAVAILABLE') -or $Sample.observedAt -isnot [string]) {
            throw '时间来源形状无效。'
        }
        $observed=[DateTimeOffset]::ParseExact($Sample.observedAt,'o',[Globalization.CultureInfo]::InvariantCulture,[Globalization.DateTimeStyles]::None)
        $now=[DateTimeOffset]::UtcNow
        if($observed -gt $now) { throw '时间来源时刻在未来。' }
        $result.observedAt=$Sample.observedAt
        if($Sample.state -ceq 'UNAVAILABLE') {
            if($null -ne $Sample.offsetSeconds -or $null -ne $Sample.roundTripSeconds -or $null -ne $Sample.errorEstimateSeconds) { throw '不可用时间来源含数值。' }
            return [pscustomobject]$result
        }
        foreach($value in @($Sample.offsetSeconds,$Sample.roundTripSeconds,$Sample.errorEstimateSeconds)) {
            if($value -isnot [double] -or [double]::IsNaN($value) -or [double]::IsInfinity($value)) { throw '时间来源数值无效。' }
        }
        if($Sample.roundTripSeconds -lt 0 -or $Sample.errorEstimateSeconds -lt 0) { throw '时间来源往返或误差为负。' }
        if(($now-$observed).TotalSeconds -gt $MaximumAgeSeconds) { $result.classification='STALE'; return [pscustomobject]$result }
        # 规格：Q-331/Q-334；R文本保留double往返值，不使用显示舍入值判阈值。
        $offset=ConvertTo-EamHostTimeDecimal -Value $Sample.offsetSeconds
        $errorEstimate=ConvertTo-EamHostTimeDecimal -Value $Sample.errorEstimateSeconds
        if(($Sample.offsetSeconds -ne 0 -and $offset -eq 0) -or ($Sample.errorEstimateSeconds -gt 0 -and $errorEstimate -eq 0)) {
            throw '时间数值小于decimal可表示精度，拒绝判健康。'
        }
        $absolute=[Math]::Abs([decimal]$offset)
        $lower=[decimal]::Subtract($absolute,$errorEstimate)
        $upper=[decimal]::Add($absolute,$errorEstimate)
        $result.classification=if($lower -ge $Threshold){'SKEW'}elseif($upper -lt $Threshold){'WITHIN_LIMIT'}else{'INDETERMINATE'}
        $result.state='AVAILABLE'
        $result.offsetSeconds=$Sample.offsetSeconds
        $result.roundTripSeconds=$Sample.roundTripSeconds
        $result.errorEstimateSeconds=$Sample.errorEstimateSeconds
        return [pscustomobject]$result
    } catch {
        # 不回显路径、报文、账号或原异常；溢出/损失精度不能转成正常。
        $result.state='UNAVAILABLE'; $result.classification='UNAVAILABLE'
        $result.offsetSeconds=$null; $result.roundTripSeconds=$null; $result.errorEstimateSeconds=$null
        return [pscustomobject]$result
    }
}

function Invoke-EamHostMonitor {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$InstallRoot,
          [Parameter(Mandatory=$true)][string]$ExpectedTaskIdentitySid,
          [Parameter(Mandatory=$true)][string]$ExpectedReaderIdentitySid,
          [Parameter(Mandatory=$true)][ValidateSet('BACKUP','DMZ')][string]$HostRole,
          [Parameter(Mandatory=$true)][AllowEmptyString()][string]$PeerAddress,
          [Parameter(Mandatory=$true)][ValidatePattern('^(?:0|[1-9][0-9]{0,27})(?:\.[0-9]{1,28})?$')][string]$TimeWarnSeconds,
          [Parameter(Mandatory=$true)][ValidateRange(1,300)][int]$TimeMaxAgeSeconds,
          [Parameter(Mandatory=$true)][ValidateRange(1,100)][int]$DiskWarnPercent,
          [string]$ReminderConfigurationPath)
    Assert-EamBackupTaskIdentity -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
    if($HostRole -cnotin @('BACKUP','DMZ')) { throw '主机角色须为精确受控协议值。' }
    if($TimeWarnSeconds.Replace('.','').Length -gt 28) { throw '时间阈值超出精确数字预算。' }
    $threshold=[decimal]::Parse($TimeWarnSeconds,[Globalization.NumberStyles]::AllowDecimalPoint,[Globalization.CultureInfo]::InvariantCulture)
    if($threshold -le 0) { throw '时间偏差阈值须为可表示的正十进制数。' }
    $context=Get-EamHostStatusContext -InstallRoot $InstallRoot -MonitorSid $ExpectedTaskIdentitySid -ReaderSid $ExpectedReaderIdentitySid
    Assert-EamHealthStatusAcl -Path $context.StatusDirectory -MonitorSid $ExpectedTaskIdentitySid -ReaderSid $context.ReaderSid
    try { $time=Invoke-EamLocalTimeSample -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid -PeerAddress $PeerAddress }
    catch { $time=[pscustomobject][ordered]@{schemaVersion=1;state='UNAVAILABLE';observedAt=[DateTimeOffset]::UtcNow.ToString('o');offsetSeconds=$null;roundTripSeconds=$null;errorEstimateSeconds=$null} }
    $disk=Invoke-EamLocalDiskSample -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid -DiskWarnPercent $DiskWarnPercent
    # 磁盘请求结束后判断年龄；不让耗时采样保留已经过期的正常时间判断。
    $assessment=Get-EamHostTimeAssessment -Sample $time -Threshold $threshold -MaximumAgeSeconds $TimeMaxAgeSeconds
    $alarm=[bool]($assessment.classification -cne 'WITHIN_LIMIT' -or $disk.warning)
    $notification=Invoke-EamHealthReminder -ConfigurationPath $ReminderConfigurationPath -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid -AlarmRequired $alarm
    $result=[pscustomobject][ordered]@{schemaVersion=1;observedAt=[DateTimeOffset]::UtcNow.ToString('o');hostRole=$HostRole;time=$assessment;disk=$disk;alarmRequired=$alarm;notification=$notification}
    $bytes=[Text.Encoding]::UTF8.GetBytes((ConvertTo-Json $result -Depth 8 -Compress))
    try {
        if($bytes.Length -eq 0 -or $bytes.Length -gt 65536) { throw '独立主机状态超过技术字节预算，拒绝发布。' }
        $context=Get-EamHostStatusContext -InstallRoot $InstallRoot -MonitorSid $ExpectedTaskIdentitySid -ReaderSid $ExpectedReaderIdentitySid
        Assert-EamHealthStatusAcl -Path $context.StatusDirectory -MonitorSid $ExpectedTaskIdentitySid -ReaderSid $context.ReaderSid
        Write-EamProtectedMonitorStatus -Directory $context.StatusDirectory -Prefix host -Bytes $bytes -MonitorSid $ExpectedTaskIdentitySid -ReaderSid $context.ReaderSid -PublishCurrent
    } finally { [Array]::Clear($bytes,0,$bytes.Length) }
    return $result
}
Export-ModuleMember -Function Get-EamHostStatusContext,Invoke-EamHostMonitor