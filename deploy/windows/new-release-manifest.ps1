[CmdletBinding()]
param([Parameter(Mandatory = $true)][string]$ReleaseRoot,
      [ValidateLength(1,64)][ValidatePattern('^[0-9]+\.[0-9]+\.[0-9]+$')][string]$MinimumAppVersion)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
try {
    $root = Assert-EamReleaseOrdinaryPath -Path $ReleaseRoot
    if (-not $root.PSIsContainer) { throw '发布目录无效。' }
    $manifest = Get-EamJarReleaseManifest -JarPath (Join-Path $root.FullName 'app\eam.jar')
    $manifest | Add-Member -NotePropertyName minimumAppVersion -NotePropertyValue $(if ($MinimumAppVersion) { $MinimumAppVersion } else { $null })
    $target = Join-Path $root.FullName 'release-manifest.json'
    # 规格：08 4.1 / Q-374；排他创建，失败保留材料，不覆盖或自动重试。
    $bytes=$null
    $digest=$null
    $sha=$null
    $stream=$null
    try {
        $text=ConvertTo-Json $manifest -Depth 8
        if ($text.Length -eq 0 -or $text.Length -gt 1048576) { throw '发布清单为空或超过读取契约。' }
        $bytes=(New-Object Text.UTF8Encoding($false,$true)).GetBytes($text)
        if ($bytes.Length -eq 0 -or $bytes.Length -gt 1048576) { throw '发布清单字节超过读取契约。' }
        $sha=[Security.Cryptography.SHA256]::Create()
        $digest=$sha.ComputeHash($bytes)
        $expected=([BitConverter]::ToString($digest)).Replace('-','').ToLowerInvariant()
        $null=Assert-EamOrdinaryPath -Path $target -AllowMissingTail
        $stream=New-Object IO.FileStream($target,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        $stream.Write($bytes,0,$bytes.Length)
        $stream.Flush($true)
        $stream.Dispose()
        $stream=$null
        $actual=Read-EamOrdinaryMetadataSnapshot -Path $target -MaximumBytes 1048576
        if ($actual.Length -ne $bytes.Length -or $actual.Sha256 -cne $expected) { throw '发布清单实际字节与生成内容不一致。' }
        $null=New-EamReleaseInventory -ReleaseRoot $root.FullName -Manifest $manifest
        $verified=Get-EamVerifiedReleaseManifest -ReleaseRoot $root.FullName
        if ($verified.jarSha256 -cne $manifest.jarSha256 -or $verified.minimumAppVersion -cne $manifest.minimumAppVersion) { throw '生成期间JAR或最低App版本变化。' }
    } finally {
        try { if ($null -ne $stream) { $stream.Dispose() } }
        finally {
            try { if ($null -ne $sha) { $sha.Dispose() } }
            finally {
                if ($null -ne $digest) { [Array]::Clear($digest,0,$digest.Length) }
                if ($null -ne $bytes) { [Array]::Clear($bytes,0,$bytes.Length) }
            }
        }
    }
    Write-Output '发布清单已生成；随后须生成包含迁移清单和依赖配置清单的 checksums.sha256 和包外可信 ZIP 摘要。'
} catch { [Console]::Error.WriteLine('生成发布清单失败。'); exit 1 }
