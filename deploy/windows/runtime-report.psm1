Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
function Write-EamRuntimeVerificationReport {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$ReportPath,
          [Parameter(Mandatory=$true)][object]$Report)
    # Q-400/Q-419：只处理字节持久化，不授予认证/安装状态或输出成功回执。
    $bytes = $null; $digest = $null; $sha = $null; $stream = $null
    try {
        $reportText = ConvertTo-Json $Report -Depth 5
        if ($reportText.Length -eq 0 -or $reportText.Length -gt 1048576) { throw '运行报告为空或超过上限。' }
        $bytes = (New-Object Text.UTF8Encoding($false,$true)).GetBytes($reportText)
        if ($bytes.Length -eq 0 -or $bytes.Length -gt 1048576) { throw '运行报告字节超过上限。' }
        $sha = [Security.Cryptography.SHA256]::Create()
        $digest = $sha.ComputeHash($bytes)
        $expectedReportHash = ([BitConverter]::ToString($digest)).Replace('-','').ToLowerInvariant()
        $null = Assert-EamOrdinaryPath -Path $ReportPath -AllowMissingTail
        $stream = New-Object IO.FileStream($ReportPath,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        $stream.Write($bytes,0,$bytes.Length)
        if ($stream.Length -ne $bytes.Length -or $stream.Position -ne $bytes.Length) { throw '运行报告写入不完整。' }
        $stream.Flush($true)
        $stream.Dispose()
        $stream = $null
        $actualReport = Read-EamOrdinaryMetadataSnapshot -Path $ReportPath -MaximumBytes 1048576
        if ($actualReport.Length -ne $bytes.Length -or $actualReport.Sha256 -cne $expectedReportHash) {
            throw '运行报告回读与本次生成字节不一致。'
        }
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
}
Export-ModuleMember -Function Write-EamRuntimeVerificationReport
