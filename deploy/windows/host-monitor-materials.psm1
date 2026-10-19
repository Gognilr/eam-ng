Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force

function Read-EamHostMonitorMaterialHash {
    param([Parameter(Mandatory=$true)][string]$Path)
    # Q-385：私钥只流式摘要，不解码、不返回正文；技术1MiB强限额。
    $file=Assert-EamOrdinaryPath -Path $Path
    if($Path -cnotmatch '^[A-Za-z]:\\' -or $file.PSIsContainer -or
        (New-Object IO.DriveInfo([IO.Path]::GetPathRoot($file.FullName))).DriveType -ne [IO.DriveType]::Fixed -or
        $file.Length -le 0 -or $file.Length -gt 1048576) { throw '主机监测材料须为有界本机普通文件。' }
    $stream=$null
    $sha=$null
    $buffer=$null
    $digest=$null
    try {
        $stream=New-Object IO.FileStream($file.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
        $length=$stream.Length
        if($length -le 0 -or $length -gt 1048576) { throw '主机监测材料实际长度超限。' }
        $sha=[Security.Cryptography.SHA256]::Create()
        $buffer=New-Object byte[] 8192
        $count=[long]0
        while(($read=$stream.Read($buffer,0,$buffer.Length)) -ne 0) {
            $count+=$read
            if($count -gt 1048576 -or $count -gt $length) { throw '主机监测材料读取期间超限。' }
            $null=$sha.TransformBlock($buffer,0,$read,$buffer,0)
        }
        if($count -ne $length -or $stream.Length -ne $length) { throw '主机监测材料读取期间长度变化。' }
        $null=$sha.TransformFinalBlock($buffer,0,0)
        $digest=$sha.Hash
        $hash=([BitConverter]::ToString($digest)).Replace('-','').ToLowerInvariant()
        $current=Assert-EamOrdinaryPath -Path $file.FullName
        if($current.PSIsContainer -or $current.Length -ne $length) { throw '主机监测材料读取后路径变化。' }
        return [pscustomobject]@{Path=$file.FullName;Length=$length;Sha256=$hash}
    } finally {
        try { if($null -ne $stream) { $stream.Dispose() } }
        finally {
            try { if($null -ne $sha) { $sha.Dispose() } }
            finally {
                if($null -ne $digest) { [Array]::Clear($digest,0,$digest.Length) }
                if($null -ne $buffer) { [Array]::Clear($buffer,0,$buffer.Length) }
            }
        }
    }
}
function Assert-EamHostMonitorMaterials {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$ServerCertificatePath,
          [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ServerCertificateFileSha256,
          [Parameter(Mandatory=$true)][string]$ServerPrivateKeyPath,
          [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ServerPrivateKeyFileSha256,
          [Parameter(Mandatory=$true)][string]$ClientCaCertificatePath,
          [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ClientCaFileSha256,
          [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ServerLeafSha256,
          [Parameter(Mandatory=$true)][string]$ListenAddress)
    # 输入三个文件摘要与叶pin含义不同；每个均须独立获准，绝不自动生成批准。
    $materials=@(
        @{Path=$ServerCertificatePath;Sha256=$ServerCertificateFileSha256},
        @{Path=$ServerPrivateKeyPath;Sha256=$ServerPrivateKeyFileSha256},
        @{Path=$ClientCaCertificatePath;Sha256=$ClientCaFileSha256})
    $seen=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
    foreach($material in $materials) {
        $snapshot=Read-EamHostMonitorMaterialHash -Path $material.Path
        if(-not $seen.Add($snapshot.Path) -or $snapshot.Sha256 -ine $material.Sha256) { throw '主机监测材料路径重复或批准摘要不匹配。' }
    }
    $certificate=Read-EamOrdinaryMetadataSnapshot -Path $ServerCertificatePath -MaximumBytes 1048576
    $ca=Read-EamOrdinaryMetadataSnapshot -Path $ClientCaCertificatePath -MaximumBytes 1048576
    if($certificate.Sha256 -ine $ServerCertificateFileSha256 -or $ca.Sha256 -ine $ClientCaFileSha256) { throw '主机监测公有证书读取期间变化。' }
    Initialize-EamDeploymentJsonReader
    try {
        [Eam.Deployment.HostMonitorCertificateReader]::AssertServerPem($certificate.Text,$ServerLeafSha256,$ListenAddress,[DateTimeOffset]::UtcNow)
        [Eam.Deployment.HostMonitorCertificateReader]::AssertClientCaPem($ca.Text,[DateTimeOffset]::UtcNow)
    } catch { throw '主机监测公有材料用途、摘要或IP SAN未确认。' }
    foreach($material in $materials) {
        $snapshot=Read-EamHostMonitorMaterialHash -Path $material.Path
        if($snapshot.Sha256 -ine $material.Sha256) { throw '主机监测材料在接收完成前改变。' }
    }
}
Export-ModuleMember -Function Assert-EamHostMonitorMaterials
