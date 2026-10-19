Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force

function Assert-EamReminderFile {
    param([string]$Path,[string]$ExpectedTaskIdentitySid)
    $file=Assert-EamOrdinaryPath -Path $Path
    if($file.PSIsContainer -or (New-Object IO.DriveInfo([IO.Path]::GetPathRoot($file.FullName))).DriveType -ne [IO.DriveType]::Fixed) {
        throw '健康提醒材料必须为本机普通文件。'
    }
    Assert-EamPgpassFileAcl -Path $file.FullName -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
    return $file
}
function Read-EamHealthReminderConfiguration {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Path,[Parameter(Mandatory=$true)][string]$ExpectedTaskIdentitySid)
    $file=Assert-EamReminderFile -Path $Path -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
    $snapshot=Read-EamOrdinaryMetadataSnapshot -Path $file.FullName -MaximumBytes 65536
    if(-not $snapshot.Text.TrimStart().StartsWith('{')) { throw '健康提醒配置必须为对象。' }
    $config=ConvertFrom-EamMetadataJsonObject -Text $snapshot.Text
    if($config -isnot [pscustomobject] -or $config.schemaVersion -isnot [int] -or $config.schemaVersion -ne 1 -or $config.enabled -isnot [bool]) {
        throw '健康提醒配置版本或开关无效。'
    }
    $keys=if($config.enabled){@('schemaVersion','enabled','proxyUri','timeoutSeconds','secretFile')}else{@('schemaVersion','enabled')}
    if(@($config.PSObject.Properties).Count -ne $keys.Count) { throw '健康提醒配置字段集合无效。' }
    foreach($name in $keys) { if($null -eq $config.PSObject.Properties[$name]) { throw '健康提醒必需字段缺失。' } }
    if($config.enabled) {
        if($config.proxyUri -isnot [string] -or $config.proxyUri -cnotmatch '^http://([0-9]{1,3}(?:\.[0-9]{1,3}){3}):([0-9]{1,5})/?$' -or
            $config.timeoutSeconds -isnot [int] -or $config.timeoutSeconds -lt 1 -or $config.timeoutSeconds -gt 30 -or
            $config.secretFile -isnot [string] -or [string]::IsNullOrWhiteSpace($config.secretFile)) { throw '健康提醒代理或参数无效。' }
        $proxy=[Uri]$config.proxyUri
        $address=[Net.IPAddress]::Parse($proxy.Host)
        $octets=$address.GetAddressBytes()
        if($address.AddressFamily -ne [Net.Sockets.AddressFamily]::InterNetwork -or $proxy.Port -lt 1 -or $proxy.Port -gt 65535 -or
            -not ($octets[0] -eq 10 -or $octets[0] -eq 127 -or ($octets[0] -eq 192 -and $octets[1] -eq 168) -or
                ($octets[0] -eq 172 -and $octets[1] -ge 16 -and $octets[1] -le 31))) { throw '健康提醒须指定明确内网IPv4代理。' }
        $null=Assert-EamReminderFile -Path $config.secretFile -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
    }
    return $config
}
function Invoke-EamHealthReminder {
    [CmdletBinding()]
    param([string]$ConfigurationPath,[Parameter(Mandatory=$true)][string]$ExpectedTaskIdentitySid,
          [Parameter(Mandatory=$true)][bool]$AlarmRequired)
    if([string]::IsNullOrEmpty($ConfigurationPath)) { return 'NOT_CONFIGURED' }
    $encrypted=$null; $plain=$null; $key=$null; $signatureInput=$null; $signatureBytes=$null; $payload=$null; $responseBytes=$null
    $hmac=$null; $client=$null; $handler=$null; $cancel=$null; $response=$null; $content=$null; $stream=$null; $secrets=$null
    try {
        Assert-EamBackupTaskIdentity -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
        $config=Read-EamHealthReminderConfiguration -Path $ConfigurationPath -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
        if(-not $config.enabled) { return 'DISABLED' }
        if(-not $AlarmRequired) { return 'NOT_REQUIRED' }
        $file=Assert-EamReminderFile -Path $config.secretFile -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
        $materialStream=[IO.File]::Open($file.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
        try {
            $length=$materialStream.Length
            if($length -le 0 -or $length -gt 16384) { throw '健康提醒保护材料超限。' }
            $encrypted=New-Object byte[] ([int]$length)
            $used=0
            while($used -lt $encrypted.Length -and ($read=$materialStream.Read($encrypted,$used,$encrypted.Length-$used)) -gt 0) { $used+=$read }
            if($used -ne $length -or $materialStream.ReadByte() -ne -1 -or $materialStream.Length -ne $length) { throw '健康提醒保护材料读取不一致。' }
        } finally { $materialStream.Dispose() }
        Add-Type -AssemblyName System.Security
        $plain=[Security.Cryptography.ProtectedData]::Unprotect($encrypted,$null,[Security.Cryptography.DataProtectionScope]::CurrentUser)
        if($plain.Length -le 0 -or $plain.Length -gt 8192) { throw '健康提醒解密材料超限。' }
        $text=(New-Object Text.UTF8Encoding($false,$true)).GetString($plain)
        if(-not $text.TrimStart().StartsWith('{')) { throw '健康提醒秘密必须为对象。' }
        $secrets=ConvertFrom-EamMetadataJsonObject -Text $text
        if($secrets -isnot [pscustomobject] -or @($secrets.PSObject.Properties).Count -ne 2 -or
            $secrets.accessToken -isnot [string] -or $secrets.accessToken -cnotmatch '^[A-Za-z0-9_-]{1,512}$' -or
            $secrets.signingSecret -isnot [string] -or $secrets.signingSecret -cnotmatch '^SEC[A-Za-z0-9_-]{1,509}$') { throw '健康提醒秘密字段无效。' }
        $timestamp=[DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds().ToString([Globalization.CultureInfo]::InvariantCulture)
        $key=[Text.Encoding]::UTF8.GetBytes($secrets.signingSecret)
        $signatureInput=[Text.Encoding]::UTF8.GetBytes($timestamp+"`n"+$secrets.signingSecret)
        $hmac=New-Object Security.Cryptography.HMACSHA256
        $hmac.Key=$key
        $signatureBytes=$hmac.ComputeHash($signatureInput)
        $uri='https://oapi.dingtalk.com/robot/send?access_token='+[Uri]::EscapeDataString($secrets.accessToken)+
            '&timestamp='+$timestamp+'&sign='+[Uri]::EscapeDataString([Convert]::ToBase64String($signatureBytes))
        # 规格08第7节：固定无业务信息提醒；不接受业务变量、人员、路径或异常正文。
        $payload=[Text.Encoding]::UTF8.GetBytes('{"msgtype":"text","text":{"content":"EAM 服务异常，请检查"}}')
        if($payload.Length -gt 4096) { throw '健康提醒请求超限。' }
        Add-Type -AssemblyName System.Net.Http
        $handler=New-Object Net.Http.HttpClientHandler
        $handler.AllowAutoRedirect=$false; $handler.UseProxy=$true
        $handler.Proxy=New-Object Net.WebProxy(([Uri]$config.proxyUri),$false)
        $handler.Proxy.Credentials=$null; $handler.UseDefaultCredentials=$false; $handler.UseCookies=$false
        $client=New-Object Net.Http.HttpClient($handler)
        $client.Timeout=[Threading.Timeout]::InfiniteTimeSpan
        $cancel=New-Object Threading.CancellationTokenSource
        $cancel.CancelAfter([int]$config.timeoutSeconds*1000)
        $watch=[Diagnostics.Stopwatch]::StartNew()
        $content=New-Object Net.Http.ByteArrayContent(,$payload)
        $content.Headers.ContentType=New-Object Net.Http.Headers.MediaTypeHeaderValue('application/json')
        $content.Headers.ContentType.CharSet='utf-8'
        $request=New-Object Net.Http.HttpRequestMessage([Net.Http.HttpMethod]::Post,$uri)
        try {
            $request.Content=$content
            $pending=$client.SendAsync($request,[Net.Http.HttpCompletionOption]::ResponseHeadersRead,$cancel.Token)
            $remaining=[int]($config.timeoutSeconds*1000-$watch.ElapsedMilliseconds)
            if($remaining -le 0 -or -not $pending.Wait($remaining)) { throw '健康提醒请求超时。' }
            $response=$pending.GetAwaiter().GetResult()
            if([int]$response.StatusCode -ne 200) { throw '健康提醒未获确认。' }
            $pendingStream=$response.Content.ReadAsStreamAsync()
            $remaining=[int]($config.timeoutSeconds*1000-$watch.ElapsedMilliseconds)
            if($remaining -le 0 -or -not $pendingStream.Wait($remaining)) { throw '健康提醒响应超时。' }
            $stream=$pendingStream.GetAwaiter().GetResult()
            $responseBytes=New-Object byte[] 4097
            $used=0
            while($used -lt $responseBytes.Length) {
                $pendingRead=$stream.ReadAsync($responseBytes,$used,$responseBytes.Length-$used,$cancel.Token)
                $remaining=[int]($config.timeoutSeconds*1000-$watch.ElapsedMilliseconds)
                if($remaining -le 0 -or -not $pendingRead.Wait($remaining)) { throw '健康提醒响应超时。' }
                $read=$pendingRead.GetAwaiter().GetResult()
                if($read -eq 0) { break }; $used+=$read
            }
            if($used -le 0 -or $used -gt 4096 -or $watch.ElapsedMilliseconds -ge $config.timeoutSeconds*1000) { throw '健康提醒响应无效。' }
            $bodyText=(New-Object Text.UTF8Encoding($false,$true)).GetString($responseBytes,0,$used)
            if(-not $bodyText.TrimStart().StartsWith('{')) { throw '健康提醒响应必须为对象。' }
            $body=ConvertFrom-EamMetadataJsonObject -Text $bodyText
            if($body -isnot [pscustomobject] -or @($body.PSObject.Properties).Count -ne 2 -or
                $body.errcode -isnot [int] -or $body.errcode -ne 0 -or $body.errmsg -isnot [string]) { throw '健康提醒未获确认。' }
            return 'ACKNOWLEDGED'
        } finally { $request.Dispose() }
    } catch { return 'FAILED' }
    finally {
        if($null -ne $cancel) { try { $cancel.Cancel() } catch { } }
        foreach($resource in @($stream,$response,$content,$client,$handler,$cancel,$hmac)) { if($null -ne $resource) { try { $resource.Dispose() } catch { } } }
        foreach($buffer in @($encrypted,$plain,$key,$signatureInput,$signatureBytes,$payload,$responseBytes)) {
            if($null -ne $buffer) { [Array]::Clear($buffer,0,$buffer.Length) }
        }
        $secrets=$null; $text=$null; $uri=$null
    }
}
Export-ModuleMember -Function Read-EamHealthReminderConfiguration, Invoke-EamHealthReminder