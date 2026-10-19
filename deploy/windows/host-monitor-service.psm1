Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force

function ConvertTo-EamHostMonitorPath {
    param([Parameter(Mandatory=$true)][string]$Path)
    # Q-384：仅形状与注入检查，不证明普通文件、固定盘、材料或ACL。
    if($Path.Length -gt 1024 -or $Path -cnotmatch '^[A-Za-z]:\\' -or
        $Path.Substring(2) -match '[\x00-\x1f\x7f"''`$@{}:<>|?*]' -or $Path.Contains('/')) {
        throw '独立主机配置路径形状无效。'
    }
    foreach($part in $Path.Substring(3).Split('\')) {
        if([string]::IsNullOrEmpty($part) -or $part -in @('.','..') -or $part.EndsWith('.') -or $part.EndsWith(' ')) {
            throw '独立主机配置路径段无效。'
        }
    }
    return [IO.Path]::GetFullPath($Path)
}
function ConvertTo-EamHostMonitorAddress {
    param([Parameter(Mandatory=$true)][string]$Address)
    if($Address -cmatch '^(?:0|[1-9][0-9]{0,2})(?:\.(?:0|[1-9][0-9]{0,2})){3}$') {
        $parts=@($Address.Split('.') | ForEach-Object {[int]$_})
        foreach($part in $parts) { if($part -gt 255) { throw '独立主机地址无效。' } }
        if($parts[0] -ne 10 -and -not ($parts[0] -eq 172 -and $parts[1] -ge 16 -and $parts[1] -le 31) -and
            -not ($parts[0] -eq 192 -and $parts[1] -eq 168)) { throw '独立主机地址须为厂内私网字面量。' }
        return [pscustomobject]@{Bind=$Address;Authority=$Address}
    }
    if($Address.Length -gt 45 -or $Address -cnotmatch '^[0-9A-Fa-f:]+$' -or -not $Address.Contains(':')) {
        throw '独立主机地址须为厂内私网字面量。'
    }
    $parsed=$null
    if(-not [Net.IPAddress]::TryParse($Address,[ref]$parsed)) { throw '独立主机地址无效。' }
    $bytes=$parsed.GetAddressBytes()
    if($bytes.Length -ne 16 -or ($bytes[0] -band 254) -ne 252) { throw '独立主机IPv6须为ULA字面量。' }
    $canonical=$parsed.ToString().ToLowerInvariant()
    return [pscustomobject]@{Bind=$canonical;Authority=('['+$canonical+']')}
}
function New-EamHostMonitorServiceConfiguration {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$TemplatePath,
          [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ExpectedTemplateSha256,
          [Parameter(Mandatory=$true)][string]$InstallRoot,
          [Parameter(Mandatory=$true)][ValidateSet('BACKUP','DMZ')][string]$HostRole,
          [Parameter(Mandatory=$true)][string]$ListenAddress,
          [Parameter(Mandatory=$true)][ValidateRange(1,65535)][int]$ListenPort,
          [Parameter(Mandatory=$true)][string]$ServerCertificatePath,
          [Parameter(Mandatory=$true)][string]$ServerPrivateKeyPath,
          [Parameter(Mandatory=$true)][string]$ClientCaCertificatePath,
          [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$AllowedClientCertificateSha256,
          [Parameter(Mandatory=$true)][ValidatePattern('^S-1-5-21-\d+-\d+-\d+-\d+$')][string]$ReaderSid)
    # 规格：08 / Q-384；仅从本次受信模板生成，不读取或制造真实证书私钥、账号或服务。
    if($HostRole -cnotin @('BACKUP','DMZ')) { throw '独立主机角色须为精确协议值。' }
    $root=ConvertTo-EamHostMonitorPath -Path $InstallRoot
    $certificate=ConvertTo-EamHostMonitorPath -Path $ServerCertificatePath
    $privateKey=ConvertTo-EamHostMonitorPath -Path $ServerPrivateKeyPath
    $clientCa=ConvertTo-EamHostMonitorPath -Path $ClientCaCertificatePath
    $status=Join-Path $root 'host-status'
    $serviceRoot=Join-Path $root 'host-monitor-service'
    $paths=@($certificate,$privateKey,$clientCa)
    for($i=0;$i -lt $paths.Count;$i++) {
        for($j=$i+1;$j -lt $paths.Count;$j++) {
            if($paths[$i] -ieq $paths[$j] -or ($paths[$i]+'\').StartsWith($paths[$j]+'\',[StringComparison]::OrdinalIgnoreCase) -or
                ($paths[$j]+'\').StartsWith($paths[$i]+'\',[StringComparison]::OrdinalIgnoreCase)) { throw '独立主机材料路径重叠。' }
        }
        if($paths[$i] -ieq $serviceRoot -or $paths[$i].StartsWith($serviceRoot+'\',[StringComparison]::OrdinalIgnoreCase) -or
            $paths[$i] -ieq $root -or $paths[$i] -ieq $status -or
            $paths[$i].StartsWith($status+'\',[StringComparison]::OrdinalIgnoreCase) -or
            ($root+'\').StartsWith($paths[$i]+'\',[StringComparison]::OrdinalIgnoreCase)) { throw '独立主机材料不能位于状态目录或成为安装根。' }
    }
    $address=ConvertTo-EamHostMonitorAddress -Address $ListenAddress
    $snapshot=Read-EamOrdinaryMetadataSnapshot -Path $TemplatePath -MaximumBytes 65536
    if($snapshot.Length -eq 0 -or $snapshot.Sha256 -ine $ExpectedTemplateSha256) { throw '独立主机模板与受信发布包不一致。' }
    $configDirectory=Join-Path $root 'host-monitor-service'
    $values=[ordered]@{
        '@@ERROR_LOG@@'=('"'+(Join-Path $configDirectory 'logs\http-error.log').Replace('\','/')+'"')
        '@@LISTEN_AUTHORITY@@'=($address.Authority+':'+$ListenPort.ToString([Globalization.CultureInfo]::InvariantCulture))
        '@@BIND_ADDRESS@@'=('"'+$address.Bind+'"')
        '@@CERTIFICATE@@'=('"'+$certificate.Replace('\','/')+'"')
        '@@PRIVATE_KEY@@'=('"'+$privateKey.Replace('\','/')+'"')
        '@@CLIENT_CA@@'=('"'+$clientCa.Replace('\','/')+'"')
        '@@CLIENT_PIN@@'=$AllowedClientCertificateSha256.ToLowerInvariant()
        '@@STATUS_DIRECTORY@@'=('"'+$status.Replace('\','/')+'"')
    }
    $text=$snapshot.Text
    foreach($token in $values.Keys) {
        if([regex]::Matches($text,[regex]::Escape($token)).Count -ne 1) { throw '独立主机模板token数量无效。' }
        $text=$text.Replace($token,[string]$values[$token])
    }
    if($text.Contains('@@') -or [Text.Encoding]::UTF8.GetByteCount($text) -gt 65536) { throw '独立主机生成配置含遗留token或超过预算。' }
    $xmlRoot=[Security.SecurityElement]::Escape($configDirectory)
    $xml=@"
<service><id>EAM-HostMonitor</id><name>EAM-HostMonitor</name><startmode>Manual</startmode>
<executable>$xmlRoot\caddy.exe</executable><arguments>run --config &quot;$xmlRoot\host-monitor.Caddyfile&quot; --adapter caddyfile</arguments>
<workingdirectory>$xmlRoot\runtime</workingdirectory><env name="APPDATA" value="$xmlRoot\runtime"/>
<logpath>$xmlRoot\logs</logpath><log mode="roll-by-size-time"><sizeThreshold>10240</sizeThreshold><pattern>yyyyMMdd</pattern><autoRollAtTime>00:00:00</autoRollAtTime><keepFiles>180</keepFiles></log>
</service>
"@
    if([Text.Encoding]::UTF8.GetByteCount($xml) -gt 65536) { throw '独立主机服务配置超过预算。' }
    return [pscustomobject]@{HostRole=$HostRole;ReaderSid=$ReaderSid;ServiceName='EAM-HostMonitor';
        WrapperName='host-monitor-service.exe';ConfigDirectory=$configDirectory;
        CaddyConfiguration=$text;ServiceConfiguration=$xml}
}
Export-ModuleMember -Function New-EamHostMonitorServiceConfiguration
