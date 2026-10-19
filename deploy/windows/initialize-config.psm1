Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force

function ConvertTo-EamEncryptedSecret {
    param([Parameter(Mandatory = $true)][Security.SecureString]$Secret,
          [Parameter(Mandatory = $true)][string]$JavaPath,
          [Parameter(Mandatory = $true)][string]$JarPath,
          [Parameter(Mandatory = $true)][string]$KeyPath,
          [Parameter(Mandatory = $true)][string]$ConfigDirectory)
    foreach ($path in @($JavaPath,$JarPath,$KeyPath,$ConfigDirectory)) {
        $null = Assert-EamReleaseOrdinaryPath -Path $path
        if ($path -match '[\r\n\x22]') { throw '加密路径含不安全字符。' }
    }
    $target = Join-Path $ConfigDirectory ('.encrypted-' + [Guid]::NewGuid().ToString('N'))
    $start = New-Object Diagnostics.ProcessStartInfo
    $start.FileName = $JavaPath
    $start.Arguments = '-Dloader.main=com.plant.eam.common.config.crypto.ConfigEncryptionCli -cp "' + $JarPath + '" org.springframework.boot.loader.launch.PropertiesLauncher "' + $KeyPath + '" "' + $target + '"'
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    # 规格：08 / Q-290；接收口令的工具不得继承Java注入、代理或Spring环境。
    $start.WorkingDirectory = $ConfigDirectory
    $start.EnvironmentVariables.Clear()
    $start.EnvironmentVariables['SystemRoot'] = 'C:\Windows'
    $start.EnvironmentVariables['WINDIR'] = 'C:\Windows'
    $start.EnvironmentVariables['PATH'] = 'C:\Windows\System32'
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $pointer = [IntPtr]::Zero
    $secretBytes = $null
    $plaintext = $null
    $targetOwned = $false
    Initialize-EamDeploymentJsonReader
    try {
        $pointer = [Runtime.InteropServices.Marshal]::SecureStringToGlobalAllocUnicode($Secret)
        $plaintext = [Runtime.InteropServices.Marshal]::PtrToStringUni($pointer)
        $secretBytes = (New-Object Text.UTF8Encoding($false,$true)).GetBytes($plaintext)
        $plaintext = $null
        if ($secretBytes.Length -eq 0 -or $secretBytes.Length -gt 16384) { throw '配置加密输入长度无效。' }
        [Eam.Deployment.PgBackupManifestReader]::RunSilentTool($start,$secretBytes)
        $targetOwned = $true
        $plaintext = $null
        $snapshot=Read-EamOrdinaryMetadataSnapshot -Path $target -MaximumBytes 65536
        $ciphertext=$snapshot.Text
        if ($ciphertext -notmatch '^ENC\(v1:[A-Za-z0-9+/]+=*\)$') { throw '配置密文格式无效。' }
        return $ciphertext
    } catch { throw '配置加密失败或密文响应无效，保留未确认材料。' } finally {
        $plaintext = $null
        if ($null -ne $secretBytes) { [Array]::Clear($secretBytes,0,$secretBytes.Length) }
        if ($pointer -ne [IntPtr]::Zero) { [Runtime.InteropServices.Marshal]::ZeroFreeGlobalAllocUnicode($pointer) }
        if ($targetOwned) {
            $temporary=Assert-EamOrdinaryPath -Path $target -AllowMissingTail
            if ($null -ne $temporary) {
                if ($temporary.PSIsContainer) { throw '密文临时目标类型改变，保留现场。' }
                Remove-Item -LiteralPath $temporary.FullName -Force -ErrorAction Stop
            }
        }
    }
}

function ConvertTo-EamProductionYamlScalar {
    param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$Value)
    # 规格：08 / Q-388；包含派生主密钥路径，不输出原标量。
    if ($Value.Length -gt 4096 -or $Value -match '[\x00-\x1f\x7f-\x9f]') {
        throw '生产配置标量长度或字符无效。'
    }
    return "'" + $Value.Replace("'", "''") + "'"
}
function ConvertTo-EamProductionFileUri {
    param([Parameter(Mandatory=$true)][string]$Path)
    # 规格：08 / Q-391；逐段编码实际文件名，逗号不能成为Spring配置分隔符。
    if ($Path.Length -gt 4096 -or $Path -cnotmatch '^[A-Za-z]:\\' -or
        $Path -match '[\x00-\x1f\x7f-\x9f]') { throw '生产配置导入路径无效。' }
    $segments=@($Path.Substring(3).Split('\') | ForEach-Object {
        if ([string]::IsNullOrEmpty($_) -or $_ -in @('.','..')) { throw '生产配置导入路径段无效。' }
        [Uri]::EscapeDataString($_)
    })
    return 'file:///' + $Path.Substring(0,2) + '/' + ($segments -join '/')
}
function Initialize-EamProductionConfiguration {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$InstallRoot,
          [Parameter(Mandatory = $true)][string]$JavaPath,
          [Parameter(Mandatory = $true)][string]$ServerCertificatePath,
          [Parameter(Mandatory = $true)][string]$ServerPrivateKeyPath,
          [Parameter(Mandatory = $true)][string]$InternalProxyCertificatePath,
          [Parameter(Mandatory = $true)][string]$FileRoot,
          [Parameter(Mandatory = $true)][string[]]$TrustedProxyAddresses)
    $root = Assert-EamReleaseOrdinaryPath -Path $InstallRoot
    $config = Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'config')
    $target = Join-Path $config.FullName 'application-prod.yml'
    if (Test-Path -LiteralPath $target) { throw '生产配置已经存在，拒绝覆盖。' }
    $keyPath = Join-Path $config.FullName 'master.key'
    # 规格：08 / Q-388；静态输入检查先于密钥写入和口令交互。
    foreach ($path in @($ServerCertificatePath,$ServerPrivateKeyPath,$InternalProxyCertificatePath,$FileRoot)) {
        $null = Assert-EamReleaseOrdinaryPath -Path $path
        if ($path -match '[\r\n\x27]') { throw '生产配置路径包含不安全字符。' }
    }
    if ($TrustedProxyAddresses.Count -lt 1 -or $TrustedProxyAddresses.Count -gt 128) {
        throw '受信代理数量无效。'
    }
    foreach ($address in $TrustedProxyAddresses) {
        $parsed = $null
        if ([string]::IsNullOrWhiteSpace($address) -or -not [Net.IPAddress]::TryParse($address,[ref]$parsed)) {
            throw '受信代理必须为明确 IP 地址。'
        }
    }
    $hostConfigurationPath=Join-Path $config.FullName 'host-monitor-client.yml'
    $hostConfigurationUri=ConvertTo-EamProductionFileUri -Path $hostConfigurationPath
    $hostImportYaml=ConvertTo-EamProductionYamlScalar -Value ('optional:'+$hostConfigurationUri)
    $keyYaml = ConvertTo-EamProductionYamlScalar -Value $keyPath.Replace('\','/')
    $proxyYaml = ConvertTo-EamProductionYamlScalar -Value ($TrustedProxyAddresses -join ',')
    $fileYaml = ConvertTo-EamProductionYamlScalar -Value $FileRoot.Replace('\','/')
    $certificateYaml = ConvertTo-EamProductionYamlScalar -Value $ServerCertificatePath.Replace('\','/')
    $privateKeyYaml = ConvertTo-EamProductionYamlScalar -Value $ServerPrivateKeyPath.Replace('\','/')
    $internalCertificateYaml = ConvertTo-EamProductionYamlScalar -Value $InternalProxyCertificatePath.Replace('\','/')
    if (Test-Path -LiteralPath $keyPath) {
        $key = Assert-EamReleaseOrdinaryPath -Path $keyPath
        if ($key.PSIsContainer -or $key.Length -ne 32) { throw '已有主密钥长度错误。' }
    } else {
        $bytes = New-Object byte[] 32
        $random = [Security.Cryptography.RandomNumberGenerator]::Create()
        try {
            $random.GetBytes($bytes)
            $keyWriter=[IO.File]::Open($keyPath,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
            try { $keyWriter.Write($bytes,0,$bytes.Length); $keyWriter.Flush($true) }
            finally { $keyWriter.Dispose() }
        }
        finally { $random.Dispose(); [Array]::Clear($bytes,0,$bytes.Length) }
        Write-Warning '新主密钥已生成，请管理员立即按运维手册保存两份离线备份。'
    }

    $jarPath = Join-Path $root.FullName 'app\eam.jar'
    $appSecret = $null
    $ownerSecret = $null
    try {
        $appSecret = Read-Host '输入预建 eam_app 数据库口令（只经标准输入加密）' -AsSecureString
        $ownerSecret = Read-Host '输入预建 eam_owner 迁移口令（只经标准输入加密）' -AsSecureString
        $appCipher = ConvertTo-EamEncryptedSecret -Secret $appSecret -JavaPath $JavaPath -JarPath $jarPath -KeyPath $keyPath -ConfigDirectory $config.FullName
        $ownerCipher = ConvertTo-EamEncryptedSecret -Secret $ownerSecret -JavaPath $JavaPath -JarPath $jarPath -KeyPath $keyPath -ConfigDirectory $config.FullName
    } finally {
        if ($null -ne $appSecret) { $appSecret.Dispose() }
        if ($null -ne $ownerSecret) { $ownerSecret.Dispose() }
    }
    $content = @"
spring:
  config:
    import: $hostImportYaml
  datasource:
    url: jdbc:postgresql://127.0.0.1:5432/eam
    username: eam_app
    password: '$appCipher'
    hikari:
      schema: sys
  flyway:
    url: jdbc:postgresql://127.0.0.1:5432/eam
    user: eam_owner
    password: '$ownerCipher'
    default-schema: public
  session:
    cookie:
      secure: true
eam:
  security:
    master-key-file: $keyYaml
    trusted-proxies: $proxyYaml
  file:
    storage-root: $fileYaml
  deployment:
    dmz-https:
      enabled: true
      address: 0.0.0.0
      port: 8443
      certificate-file: $certificateYaml
      private-key-file: $privateKeyYaml
    internal-proxy:
      certificate-file: $internalCertificateYaml
    dmz-proxy:
      certificate-file: '' # Q-328：信息中心交付获准本机公有副本前保持不可用，不复用应用证书。
    ntp-monitor:
      peer-address: '' # Q-388：厂内批准来源未交付前保持不可用。
    host-monitor:
      # 专用mTLS bundle/显式key.alias及材料须独立交付，不生成默认信任。
      backup:
        uri: ''
        ssl-bundle: ''
        peer-certificate-sha256: ''
      dmz:
        uri: ''
        ssl-bundle: ''
        peer-certificate-sha256: ''
"@
    $configurationBytes=$null
    $configurationDigest=$null
    $configurationHash=$null
    $configurationWriter=$null
    try {
        if ($content.Length -eq 0 -or $content.Length -gt 65536) { throw '生产配置字符预算无效。' }
        $configurationBytes=(New-Object Text.UTF8Encoding($false,$true)).GetBytes($content)
        if ($configurationBytes.Length -eq 0 -or $configurationBytes.Length -gt 65536) { throw '生产配置字节预算无效。' }
        $configurationHash=[Security.Cryptography.SHA256]::Create()
        $configurationDigest=$configurationHash.ComputeHash($configurationBytes)
        $expected=([BitConverter]::ToString($configurationDigest)).Replace('-','').ToLowerInvariant()
        $null=Assert-EamOrdinaryPath -Path $target -AllowMissingTail
        $configurationWriter=[IO.File]::Open($target,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        $configurationWriter.Write($configurationBytes,0,$configurationBytes.Length)
        $configurationWriter.Flush($true)
        $configurationWriter.Dispose()
        $configurationWriter=$null
        $actual=Read-EamOrdinaryMetadataSnapshot -Path $target -MaximumBytes 65536
        if ($actual.Length -ne $configurationBytes.Length -or $actual.Sha256 -cne $expected) {
            throw '生产配置回读与本次生成字节不一致，保留现场。'
        }
    } finally {
        try { if ($null -ne $configurationWriter) { $configurationWriter.Dispose() } }
        finally {
            try { if ($null -ne $configurationHash) { $configurationHash.Dispose() } }
            finally {
                if ($null -ne $configurationDigest) { [Array]::Clear($configurationDigest,0,$configurationDigest.Length) }
                if ($null -ne $configurationBytes) { [Array]::Clear($configurationBytes,0,$configurationBytes.Length) }
            }
        }
    }
}

Export-ModuleMember -Function Initialize-EamProductionConfiguration
