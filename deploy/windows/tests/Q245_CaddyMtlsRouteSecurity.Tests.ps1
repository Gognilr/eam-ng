$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$script:assertions = 0
$script:opensslInvocationCount = 0
function Assert-True([bool]$Condition, [string]$Message) {
    $script:assertions++
    if (-not $Condition) { throw $Message }
}
function Assert-Equal([object]$Actual, [object]$Expected, [string]$Message) {
    $script:assertions++
    if ($Actual -cne $Expected) { throw "$Message (actual=[$Actual], expected=[$Expected])" }
}

$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..'))
$caddyPath = [IO.Path]::GetFullPath((Join-Path $repoRoot '.tools\dev\wp-1.18-downloads\caddy_2.11.6\caddy.exe'))
$opensslCommand = Get-Command openssl.exe -ErrorAction Stop
$opensslPath = $opensslCommand.Source
$internalTemplate = Join-Path $repoRoot 'deploy\windows\caddy\internal.Caddyfile'
$dmzTemplate = Join-Path $repoRoot 'deploy\windows\caddy\dmz.Caddyfile'

if (-not [IO.File]::Exists($caddyPath)) { throw 'Pinned Caddy 2.11.6 executable is missing from the authorized local cache.' }
$versionText = (& $caddyPath version 2>&1 | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $versionText -notmatch '^v2\.11\.6\b') { throw "Expected pinned Caddy v2.11.6; got [$versionText]." }
Assert-True ([IO.File]::Exists($internalTemplate)) 'Internal Caddy template is missing.'
Assert-True ([IO.File]::Exists($dmzTemplate)) 'DMZ Caddy template is missing.'

Add-Type -TypeDefinition @'
using System;
using System.Collections.Concurrent;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading;

public sealed class EamQ245MockUpstream : IDisposable
{
    private readonly TcpListener listener;
    private readonly Thread worker;
    private volatile bool stopping;
    private volatile string lastFingerprint = "<missing>";
    private volatile string lastError = "";
    private int requestCount;

    public EamQ245MockUpstream()
    {
        listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        Port = ((IPEndPoint)listener.LocalEndpoint).Port;
        worker = new Thread(Serve) { IsBackground = true, Name = "EAM Q-245 mock upstream" };
        worker.Start();
    }

    public int Port { get; private set; }
    public int RequestCount { get { return Interlocked.CompareExchange(ref requestCount, 0, 0); } }
    public string LastFingerprint { get { return lastFingerprint; } }
    public string LastError { get { return lastError; } }

    private void Serve()
    {
        while (!stopping)
        {
            TcpClient client = null;
            try { client = listener.AcceptTcpClient(); }
            catch (SocketException) { if (stopping) return; continue; }
            catch (ObjectDisposedException) { return; }

            using (client)
            {
                try
                {
                    client.ReceiveTimeout = 5000;
                    Stream stream = client.GetStream();
                    using (stream)
                    using (MemoryStream request = new MemoryStream())
                    {
                        byte[] buffer = new byte[2048];
                        int read;
                        while ((read = stream.Read(buffer, 0, buffer.Length)) > 0)
                        {
                            request.Write(buffer, 0, read);
                            string current = Encoding.ASCII.GetString(request.ToArray());
                            if (current.IndexOf("\r\n\r\n", StringComparison.Ordinal) >= 0) break;
                        }

                        string raw = Encoding.ASCII.GetString(request.ToArray());
                        string fingerprint = "<missing>";
                        foreach (string line in raw.Split(new[] { "\r\n" }, StringSplitOptions.None))
                        {
                            int separator = line.IndexOf(':');
                            if (separator > 0 && line.Substring(0, separator).Equals("X-Client-Cert-Fingerprint", StringComparison.OrdinalIgnoreCase))
                            {
                                fingerprint = line.Substring(separator + 1).Trim();
                                break;
                            }
                        }

                        lastFingerprint = fingerprint;
                        Interlocked.Increment(ref requestCount);
                        byte[] body = Encoding.UTF8.GetBytes("UPSTREAM");
                        string response = "HTTP/1.1 200 OK\r\nContent-Length: " + body.Length + "\r\nConnection: close\r\nX-Upstream-Fingerprint: " + fingerprint + "\r\n\r\n";
                        byte[] header = Encoding.ASCII.GetBytes(response);
                        stream.Write(header, 0, header.Length);
                        stream.Write(body, 0, body.Length);
                        stream.Flush();
                    }
                }
                catch (IOException) { }
                catch (Exception exception) { lastError = exception.GetType().Name + ": " + exception.Message; }
            }
        }
    }

    public void Dispose()
    {
        stopping = true;
        listener.Stop();
        worker.Join(3000);
    }
}
'@

function Invoke-OpenSsl([string[]]$Arguments) {
    $script:opensslInvocationCount++
    $stdoutPath = Join-Path $script:tempRoot "openssl-$script:opensslInvocationCount.stdout.log"
    $stderrPath = Join-Path $script:tempRoot "openssl-$script:opensslInvocationCount.stderr.log"
    $process = Start-Process -FilePath $opensslPath -ArgumentList $Arguments -PassThru -Wait -WindowStyle Hidden -RedirectStandardOutput $stdoutPath -RedirectStandardError $stderrPath
    if ($process.ExitCode -ne 0) {
        $detail = if ([IO.File]::Exists($stderrPath)) { [IO.File]::ReadAllText($stderrPath) } else { '' }
        throw "OpenSSL test fixture generation failed (exit $($process.ExitCode)): $($Arguments -join ' ') $detail"
    }
}

function Get-FreeLoopbackPort {
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
    try { $listener.Start(); return $listener.LocalEndpoint.Port }
    finally { $listener.Stop() }
}

function New-TestCaddyConfig([string]$TemplatePath, [string]$DestinationPath, [int]$ListenPort, [int]$HttpUpstreamPort, [string]$CertificateDirectory) {
    $config = [IO.File]::ReadAllText($TemplatePath)
    $certDirectory = $CertificateDirectory.Replace('\', '/')
    $config = $config.Replace(':443 {', "https://localhost:$ListenPort {")
    $config = $config.Replace('C:/EAM/certs/server.crt', "$certDirectory/server.crt")
    $config = $config.Replace('C:/EAM/certs/server.key', "$certDirectory/server.key")
    $config = $config.Replace('C:/EAM/certs/device-client-ca.pem', "$certDirectory/device-client-ca.pem")
    $config = $config.Replace('C:/EAM/certs/server-ca.pem', "$certDirectory/server-ca.pem")
    $config = $config.Replace('127.0.0.1:8080', "127.0.0.1:$HttpUpstreamPort")
    if ($config -match ':443\s*\{' -or $config -match 'C:/EAM/certs/' -or $config -match '127\.0\.0\.1:8080') {
        throw "Test substitutions did not cover all production endpoints in [$TemplatePath]."
    }
    $config = $config.Replace("https://localhost:$ListenPort {", "https://localhost:$ListenPort {`n`tbind 127.0.0.1")
    # Q-417：沿模板首个global块保留日志脱敏，不能再次生成独立global块。
    $global = [regex]::Match($config, '(?m)^\s*\{\s*$')
    if (-not $global.Success) { throw 'The template must contain its protected global logging block.' }
    $config = $config.Insert($global.Index + $global.Value.IndexOf('{') + 1, "`n`tadmin off`n`tpersist_config off`n`tauto_https disable_redirects`n`tservers {`n`t`tprotocols h1 h2`n`t}")
    $config = $config.Replace('C:/EAM/logs/caddy/', "$certDirectory/logs/")
    [IO.File]::WriteAllText($DestinationPath, $config, [Text.UTF8Encoding]::new($false))
}

function New-TestHttpsBackendConfig([string]$DestinationPath, [int]$ListenPort, [int]$HttpUpstreamPort, [string]$CertificateDirectory) {
    $certDirectory = $CertificateDirectory.Replace('\', '/')
    $config = @"
{
    admin off
    persist_config off
    auto_https disable_redirects
    servers {
        protocols h1 h2
    }
}

https://localhost:$ListenPort {
    bind 127.0.0.1
    tls "$certDirectory/server.crt" "$certDirectory/server.key"
    reverse_proxy 127.0.0.1:$HttpUpstreamPort
}
"@
    [IO.File]::WriteAllText($DestinationPath, $config, [Text.UTF8Encoding]::new($false))
}

function Assert-CaddyValid([string]$ConfigPath) {
    $script:caddyValidationCount++
    $stdoutPath = Join-Path $script:tempRoot "caddy-validate-$script:caddyValidationCount.stdout.log"
    $stderrPath = Join-Path $script:tempRoot "caddy-validate-$script:caddyValidationCount.stderr.log"
    $process = Start-Process -FilePath $caddyPath -ArgumentList @('validate', '--config', $ConfigPath, '--adapter', 'caddyfile') -PassThru -Wait -WindowStyle Hidden -RedirectStandardOutput $stdoutPath -RedirectStandardError $stderrPath
    if ($process.ExitCode -ne 0) {
        $detail = if ([IO.File]::Exists($stderrPath)) { [IO.File]::ReadAllText($stderrPath) } else { '' }
        throw "Caddy rejected [$ConfigPath] (exit $($process.ExitCode)): $detail"
    }
}

function Invoke-WithProductionServerEnvironment([string]$Value, [scriptblock]$Action) {
    $previous = [Environment]::GetEnvironmentVariable('EAM_PRODUCTION_SERVER', 'Process')
    [Environment]::SetEnvironmentVariable('EAM_PRODUCTION_SERVER', $Value, 'Process')
    try { & $Action }
    finally { [Environment]::SetEnvironmentVariable('EAM_PRODUCTION_SERVER', $previous, 'Process') }
}

function Start-Caddy([string]$ConfigPath, [string]$Name, [string]$LogDirectory) {
    $stdoutPath = Join-Path $LogDirectory "$Name.stdout.log"
    $stderrPath = Join-Path $LogDirectory "$Name.stderr.log"
    $previousConfigHome = [Environment]::GetEnvironmentVariable('XDG_CONFIG_HOME', 'Process')
    $previousDataHome = [Environment]::GetEnvironmentVariable('XDG_DATA_HOME', 'Process')
    [Environment]::SetEnvironmentVariable('XDG_CONFIG_HOME', (Join-Path $LogDirectory "$Name-caddy-config"), 'Process')
    [Environment]::SetEnvironmentVariable('XDG_DATA_HOME', (Join-Path $LogDirectory "$Name-caddy-data"), 'Process')
    try { return Start-Process -FilePath $caddyPath -ArgumentList @('run', '--config', $ConfigPath, '--adapter', 'caddyfile') -PassThru -WindowStyle Hidden -RedirectStandardOutput $stdoutPath -RedirectStandardError $stderrPath }
    finally {
        [Environment]::SetEnvironmentVariable('XDG_CONFIG_HOME', $previousConfigHome, 'Process')
        [Environment]::SetEnvironmentVariable('XDG_DATA_HOME', $previousDataHome, 'Process')
    }
}

function Wait-CaddyListening([System.Diagnostics.Process]$Process, [int]$Port, [string]$Name, [string]$LogDirectory) {
    for ($attempt = 0; $attempt -lt 60; $attempt++) {
        if ($Process.HasExited) {
            $Process.WaitForExit()
            $stderrPath = Join-Path $LogDirectory "$Name.stderr.log"
            $detail = if ([IO.File]::Exists($stderrPath)) { [IO.File]::ReadAllText($stderrPath) } else { '' }
            throw "Caddy exited before listening on port $Port (exit $($Process.ExitCode)): $detail"
        }
        $client = [Net.Sockets.TcpClient]::new()
        try { $client.Connect('localhost', $Port); return }
        catch { Start-Sleep -Milliseconds 100 }
        finally { $client.Dispose() }
    }
    throw "Caddy did not listen on port $Port within 6 seconds."
}

function Stop-Caddy([System.Diagnostics.Process]$Process) {
    if ($null -ne $Process -and -not $Process.HasExited) {
        Stop-Process -Id $Process.Id -Force
        $Process.WaitForExit(5000) | Out-Null
    }
}

function Invoke-HttpsRequest([int]$Port, [string]$Path, [string]$ClientPfx, [string]$FingerprintHeader) {
    $clientCertificate = $null
    $request = [Net.HttpWebRequest]::Create("https://localhost:$Port$Path")
    $request.Method = 'GET'
    $request.KeepAlive = $false
    $request.Timeout = 5000
    $request.ReadWriteTimeout = 5000
    $request.ServerCertificateValidationCallback = [Net.Security.RemoteCertificateValidationCallback] { param($sender, $certificate, $chain, $errors) return $true }
    if ($ClientPfx) {
        $clientCertificate = [Security.Cryptography.X509Certificates.X509Certificate2]::new($ClientPfx, '', [Security.Cryptography.X509Certificates.X509KeyStorageFlags]::EphemeralKeySet)
        $request.ClientCertificates.Add($clientCertificate) | Out-Null
    }
    if ($FingerprintHeader) { $request.Headers['X-Client-Cert-Fingerprint'] = $FingerprintHeader }
    try {
        $response = [Net.HttpWebResponse]$request.GetResponse()
        try {
            $reader = [IO.StreamReader]::new($response.GetResponseStream())
            try { $body = $reader.ReadToEnd() } finally { $reader.Dispose() }
            return [pscustomobject]@{ Status = [int]$response.StatusCode; Fingerprint = $response.Headers['X-Upstream-Fingerprint']; Hsts = $response.Headers['Strict-Transport-Security']; Csp = $response.Headers['Content-Security-Policy']; Body = $body; TransportFailed = $false }
        }
        finally { $response.Dispose() }
    }
    catch [Net.WebException] {
        if ($null -ne $_.Exception.Response) {
            $response = [Net.HttpWebResponse]$_.Exception.Response
            try { return [pscustomobject]@{ Status = [int]$response.StatusCode; Fingerprint = $response.Headers['X-Upstream-Fingerprint']; Hsts = $response.Headers['Strict-Transport-Security']; Csp = $response.Headers['Content-Security-Policy']; Body = ''; TransportFailed = $false } }
            finally { $response.Dispose() }
        }
        return [pscustomobject]@{ Status = 0; Fingerprint = ''; Hsts = ''; Csp = ''; Body = $_.Exception.Message; TransportFailed = $true }
    }
    finally {
        if ($null -ne $clientCertificate) { $clientCertificate.Dispose() }
        $request.Abort()
    }
}

function ConvertTo-NativeArgument([string]$Value) {
    if ($Value -notmatch '[\s"]') { return $Value }
    return '"' + $Value.Replace('"', '\"') + '"'
}

function Invoke-OpenSslHttpsRequest([int]$Port, [string]$Path, [string]$ClientCertificate, [string]$ClientKey, [string]$FingerprintHeader, [string]$ServerCaPath) {
    $arguments = @('s_client', '-connect', "127.0.0.1:$Port", '-servername', 'localhost', '-CAfile', $ServerCaPath, '-verify_return_error', '-verify_hostname', 'localhost', '-quiet')
    if ($ClientCertificate) { $arguments += @('-cert', $ClientCertificate, '-key', $ClientKey) }
    $argumentText = (@($arguments | ForEach-Object { ConvertTo-NativeArgument $_ }) -join ' ')
    $startInfo = [Diagnostics.ProcessStartInfo]::new()
    $startInfo.FileName = $opensslPath
    $startInfo.Arguments = $argumentText
    $startInfo.UseShellExecute = $false
    $startInfo.CreateNoWindow = $true
    $startInfo.RedirectStandardInput = $true
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $startInfo
    if (-not $process.Start()) { throw 'Failed to start OpenSSL local TLS probe.' }
    $stdoutTask = $process.StandardOutput.ReadToEndAsync()
    $stderrTask = $process.StandardError.ReadToEndAsync()
    $requestText = "GET $Path HTTP/1.1`r`nHost: localhost`r`nConnection: close`r`n"
    if ($FingerprintHeader) { $requestText += "X-Client-Cert-Fingerprint: $FingerprintHeader`r`n" }
    $requestText += "`r`n"
    $process.StandardInput.Write($requestText)
    $process.StandardInput.Close()
    if (-not $process.WaitForExit(10000)) {
        $process.Kill()
        throw 'OpenSSL local TLS probe timed out.'
    }
    $output = $stdoutTask.GetAwaiter().GetResult()
    $diagnostics = $stderrTask.GetAwaiter().GetResult()
    $process.Dispose()
    $statusMatch = [regex]::Match($output, '(?m)^HTTP/1\.[01]\s+(\d{3})')
    $fingerprintMatch = [regex]::Match($output, '(?im)^X-Upstream-Fingerprint:\s*([^\r\n]+)')
    $hstsMatch = [regex]::Match($output, '(?im)^Strict-Transport-Security:\s*([^\r\n]+)')
    $cspMatch = [regex]::Match($output, '(?im)^Content-Security-Policy:\s*([^\r\n]+)')
    $fingerprint = if ($fingerprintMatch.Success) { $fingerprintMatch.Groups[1].Value.Trim() } else { '' }
    $hsts = if ($hstsMatch.Success) { $hstsMatch.Groups[1].Value.Trim() } else { '' }
    $csp = if ($cspMatch.Success) { $cspMatch.Groups[1].Value.Trim() } else { '' }
    $status = if ($statusMatch.Success) { [int]$statusMatch.Groups[1].Value } else { 0 }
    return [pscustomobject]@{ Status = $status; Fingerprint = $fingerprint; Hsts = $hsts; Csp = $csp; Body = $output; TransportFailed = (-not $statusMatch.Success); Diagnostics = $diagnostics }
}

function Assert-Status($Response, [int]$ExpectedStatus, [string]$Message) {
    $script:assertions++
    $statusProperty = $Response.PSObject.Properties['Status']
    $bodyProperty = $Response.PSObject.Properties['Body']
    $fingerprintProperty = $Response.PSObject.Properties['Fingerprint']
    $actualStatus = if ($null -ne $statusProperty) { $statusProperty.Value } else { '<missing>' }
    $body = if ($null -ne $bodyProperty) { $bodyProperty.Value } else { '' }
    $fingerprint = if ($null -ne $fingerprintProperty) { $fingerprintProperty.Value } else { '<missing>' }
    $detail = if ($body) { "; response body=[$body]" } else { '' }
    if ($actualStatus -ne $ExpectedStatus) { throw "$Message (actual=[$actualStatus]$detail; upstream fingerprint=[$fingerprint]; type=$($Response.GetType().FullName), expected=[$ExpectedStatus])" }
}

$tempBase = [IO.Path]::GetFullPath([IO.Path]::GetTempPath())
$tempRoot = Join-Path $tempBase ('eam-wp18-caddy-q245-' + [Guid]::NewGuid().ToString('N'))
$script:tempRoot = $tempRoot
$script:caddyValidationCount = 0
[IO.Directory]::CreateDirectory($tempRoot) | Out-Null
$internalProcess = $null
$backendProcess = $null
$dmzProcess = $null
$mock = $null

try {
    $opensslPath = [IO.Path]::GetFullPath($opensslPath)
    $caPath = Join-Path $tempRoot 'device-ca.crt'
    $caKeyPath = Join-Path $tempRoot 'device-ca.key'
    $serverCsr = Join-Path $tempRoot 'server.csr'
    $serverKey = Join-Path $tempRoot 'server.key'
    $serverCertificate = Join-Path $tempRoot 'server.crt'
    $clientCsr = Join-Path $tempRoot 'device.csr'
    $clientKey = Join-Path $tempRoot 'device.key'
    $clientCertificate = Join-Path $tempRoot 'device.crt'
    $clientPfx = Join-Path $tempRoot 'device.pfx'
    $clientDer = Join-Path $tempRoot 'device.der'
    $deviceCaBundle = Join-Path $tempRoot 'device-client-ca.pem'
    $serverCaBundle = Join-Path $tempRoot 'server-ca.pem'
    $rogueCa = Join-Path $tempRoot 'rogue-ca.crt'
    $rogueCaKey = Join-Path $tempRoot 'rogue-ca.key'
    $rogueCsr = Join-Path $tempRoot 'rogue-device.csr'
    $rogueKey = Join-Path $tempRoot 'rogue-device.key'
    $rogueCertificate = Join-Path $tempRoot 'rogue-device.crt'
    $serverExtensions = Join-Path $tempRoot 'server.ext'
    $clientExtensions = Join-Path $tempRoot 'client.ext'

    Invoke-OpenSsl @('req', '-x509', '-newkey', 'rsa:2048', '-sha256', '-days', '1', '-nodes', '-keyout', $caKeyPath, '-out', $caPath, '-subj', '/CN=EAM-Q245-Device-CA')
    Invoke-OpenSsl @('req', '-new', '-newkey', 'rsa:2048', '-nodes', '-keyout', $serverKey, '-out', $serverCsr, '-subj', '/CN=localhost')
    [IO.File]::WriteAllText($serverExtensions, "basicConstraints=CA:FALSE`nkeyUsage=digitalSignature,keyEncipherment`nextendedKeyUsage=serverAuth`nsubjectAltName=DNS:localhost,IP:127.0.0.1`n", [Text.UTF8Encoding]::new($false))
    Invoke-OpenSsl @('x509', '-req', '-in', $serverCsr, '-CA', $caPath, '-CAkey', $caKeyPath, '-CAcreateserial', '-days', '1', '-sha256', '-extfile', $serverExtensions, '-out', $serverCertificate)
    Invoke-OpenSsl @('req', '-new', '-newkey', 'rsa:2048', '-nodes', '-keyout', $clientKey, '-out', $clientCsr, '-subj', '/CN=DEVICE-Q245-SYNTHETIC')
    [IO.File]::WriteAllText($clientExtensions, "basicConstraints=CA:FALSE`nkeyUsage=digitalSignature,keyEncipherment`nextendedKeyUsage=clientAuth`n", [Text.UTF8Encoding]::new($false))
    Invoke-OpenSsl @('x509', '-req', '-in', $clientCsr, '-CA', $caPath, '-CAkey', $caKeyPath, '-CAcreateserial', '-days', '1', '-sha256', '-extfile', $clientExtensions, '-out', $clientCertificate)
    Invoke-OpenSsl @('pkcs12', '-export', '-out', $clientPfx, '-inkey', $clientKey, '-in', $clientCertificate, '-certfile', $caPath, '-passout', 'pass:')
    Invoke-OpenSsl @('x509', '-in', $clientCertificate, '-outform', 'DER', '-out', $clientDer)
    Invoke-OpenSsl @('req', '-x509', '-newkey', 'rsa:2048', '-sha256', '-days', '1', '-nodes', '-keyout', $rogueCaKey, '-out', $rogueCa, '-subj', '/CN=EAM-Q245-Device-CA')
    Invoke-OpenSsl @('req', '-new', '-newkey', 'rsa:2048', '-nodes', '-keyout', $rogueKey, '-out', $rogueCsr, '-subj', '/CN=DEVICE-Q245-UNTRUSTED')
    Invoke-OpenSsl @('x509', '-req', '-in', $rogueCsr, '-CA', $rogueCa, '-CAkey', $rogueCaKey, '-CAcreateserial', '-days', '1', '-sha256', '-extfile', $clientExtensions, '-out', $rogueCertificate)
    Copy-Item -LiteralPath $caPath -Destination $deviceCaBundle
    Copy-Item -LiteralPath $caPath -Destination $serverCaBundle

    $expectedFingerprint = (Get-FileHash -LiteralPath $clientDer -Algorithm SHA256).Hash.ToLowerInvariant()
    $mock = [EamQ245MockUpstream]::new()

    $internalPort = Get-FreeLoopbackPort
    $internalConfig = Join-Path $tempRoot 'internal.Caddyfile'
    New-TestCaddyConfig $internalTemplate $internalConfig $internalPort $mock.Port $tempRoot
    Assert-CaddyValid $internalConfig
    $internalProcess = Start-Caddy $internalConfig 'internal' $tempRoot
    Wait-CaddyListening $internalProcess $internalPort 'internal' $tempRoot

    $enroll = Invoke-HttpsRequest $internalPort '/mapi/v1/iam/devices/enroll' $null 'client-spoofed-fingerprint'
    Assert-Status $enroll 200 'Internal enrollment must remain reachable without a client certificate.'
    Assert-Equal $enroll.Fingerprint '<missing>' 'Internal enrollment must not forward a client-supplied fingerprint.'
    Assert-True ($enroll.Hsts -match 'max-age=') 'Internal responses must include HSTS.'
    Assert-True ($enroll.Csp -match "default-src 'self'") 'Internal responses must restrict content to the same origin.'

    $uncredentialed = Invoke-HttpsRequest $internalPort '/mapi/v1/iam/devices/sync' $null $null
    Assert-Status $uncredentialed 403 'Internal non-enrollment mobile API must reject a request without a verified certificate.'
    Assert-Equal $mock.RequestCount 1 'An uncredentialed internal mobile request must not reach the application.'

    $nearEnrollment = Invoke-HttpsRequest $internalPort '/mapi/v1/iam/devices/enroll/' $null $null
    Assert-Status $nearEnrollment 403 'Only the exact internal enrollment path may omit a device certificate.'
    Assert-Equal $mock.RequestCount 1 'A look-alike enrollment path must not reach the application.'

    $credentialed = Invoke-OpenSslHttpsRequest $internalPort '/mapi/v1/iam/devices/sync' $clientCertificate $clientKey 'client-spoofed-fingerprint' $caPath
    Assert-Status $credentialed 200 'A certificate signed by the trusted synthetic CA must reach the mobile API.'
    Assert-Equal $credentialed.Fingerprint $expectedFingerprint 'The internal proxy must replace the spoofed fingerprint with the verified TLS fingerprint.'
    Assert-Equal $mock.RequestCount 2 'Only enrollment and the credentialed mobile request should reach the application.'

    $beforeInvalidInternalCertificate = $mock.RequestCount
    $internalProbe = Invoke-OpenSslHttpsRequest $internalPort '/mapi/v1/iam/devices/sync' $rogueCertificate $rogueKey $null $caPath
    Assert-True $internalProbe.TransportFailed 'Internal TLS must reject a presented certificate not signed by the trusted synthetic CA.'
    Assert-Equal $mock.RequestCount $beforeInvalidInternalCertificate 'An untrusted internal client certificate must not reach the application.'
    Stop-Caddy $internalProcess
    $internalProcess = $null

    $backendPort = Get-FreeLoopbackPort
    $backendConfig = Join-Path $tempRoot 'https-backend.Caddyfile'
    New-TestHttpsBackendConfig $backendConfig $backendPort $mock.Port $tempRoot
    Assert-CaddyValid $backendConfig
    $backendProcess = Start-Caddy $backendConfig 'https-backend' $tempRoot
    Wait-CaddyListening $backendProcess $backendPort 'https-backend' $tempRoot

    $dmzPort = Get-FreeLoopbackPort
    $dmzConfig = Join-Path $tempRoot 'dmz.Caddyfile'
    New-TestCaddyConfig $dmzTemplate $dmzConfig $dmzPort $mock.Port $tempRoot
    Invoke-WithProductionServerEnvironment "localhost:$backendPort" { Assert-CaddyValid $dmzConfig }
    $dmzProcess = Invoke-WithProductionServerEnvironment "localhost:$backendPort" { Start-Caddy $dmzConfig 'dmz' $tempRoot }
    Wait-CaddyListening $dmzProcess $dmzPort 'dmz' $tempRoot

    $missingCertificate = Invoke-HttpsRequest $dmzPort '/mapi/v1/iam/devices/sync' $null $null
    Assert-True $missingCertificate.TransportFailed 'DMZ TLS must reject a connection without a client certificate.'
    Assert-Equal $mock.RequestCount 2 'A DMZ connection without a client certificate must not reach the application.'

    $dmzEnrollment = Invoke-OpenSslHttpsRequest $dmzPort '/mapi/v1/iam/devices/enroll' $clientCertificate $clientKey $null $caPath
    Assert-Status $dmzEnrollment 404 'DMZ must not forward the enrollment endpoint.'
    Assert-Equal $mock.RequestCount 2 'DMZ enrollment must not reach the application.'

    $dmzWeb = Invoke-OpenSslHttpsRequest $dmzPort '/api/v1/iam/users' $clientCertificate $clientKey $null $caPath
    Assert-Status $dmzWeb 404 'DMZ must reject non-mobile paths.'
    Assert-Equal $mock.RequestCount 2 'DMZ non-mobile paths must not reach the application.'

    $dmzMobile = Invoke-OpenSslHttpsRequest $dmzPort '/mapi/v1/iam/devices/sync' $clientCertificate $clientKey 'client-spoofed-fingerprint' $caPath
    Assert-Status $dmzMobile 200 'A trusted device certificate may reach the DMZ mobile proxy route.'
    Assert-Equal $dmzMobile.Fingerprint $expectedFingerprint 'The DMZ proxy must replace the spoofed fingerprint with the verified TLS fingerprint.'
    Assert-Equal $mock.RequestCount 3 'Only the trusted DMZ mobile route may reach the HTTPS application upstream.'

    $beforeInvalidCertificate = $mock.RequestCount
    $probe = Invoke-OpenSslHttpsRequest $dmzPort '/mapi/v1/iam/devices/sync' $rogueCertificate $rogueKey $null $caPath
    Assert-True $probe.TransportFailed 'DMZ must reject an untrusted synthetic client certificate during TLS before HTTP routing.'
    Assert-Equal $mock.RequestCount $beforeInvalidCertificate 'An untrusted client certificate must not reach the application.'

    Write-Output ("PASS: Q-245 Caddy mTLS routes using Caddy 2.11.6 and synthetic certificates ($script:assertions assertions)")
}
catch {
    foreach ($name in @('internal', 'https-backend', 'dmz')) {
        $stderrPath = Join-Path $tempRoot "$name.stderr.log"
        if ([IO.File]::Exists($stderrPath)) { Get-Content -LiteralPath $stderrPath -Tail 5 | ForEach-Object { Write-Output $_ } }
    }
    throw
}
finally {
    Stop-Caddy $internalProcess
    Stop-Caddy $backendProcess
    Stop-Caddy $dmzProcess
    if ($null -ne $mock) { $mock.Dispose() }
    $resolvedTempRoot = [IO.Path]::GetFullPath($tempRoot)
    $tempPrefix = [IO.Path]::GetFullPath($tempBase)
    if ($resolvedTempRoot.StartsWith($tempPrefix, [StringComparison]::OrdinalIgnoreCase) -and (Split-Path -Leaf $resolvedTempRoot) -like 'eam-wp18-caddy-q245-*') {
        Remove-Item -LiteralPath $resolvedTempRoot -Recurse -Force
    }
}
