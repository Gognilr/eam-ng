Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force

function Get-EamInstallationMaterialSnapshot {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][object[]]$Files)
    $required=@('postgres/initialize-eam.sql','postgres/postgresql.conf.sample',
        'postgres/pg_hba.conf.sample','windows/caddy/internal.Caddyfile')
    if ($Files.Count -gt 100000) { throw '安装材料清单超过发布边界。' }
    $snapshot=New-Object 'Collections.Generic.Dictionary[string,string]' ([StringComparer]::Ordinal)
    foreach($member in $Files) {
        $name=[string]$member.Path
        if (-not $name.StartsWith('deploy/',[StringComparison]::Ordinal)) { continue }
        $relative=$name.Substring('deploy/'.Length)
        if ($relative.StartsWith('postgres/',[StringComparison]::Ordinal) -and $relative -cnotin $required) {
            throw '发布包包含未许可PostgreSQL安装材料。'
        }
        if ($relative -cnotin $required) { continue }
        if ([string]$member.Sha256 -notmatch '^[a-fA-F0-9]{64}$' -or $snapshot.ContainsKey($relative)) {
            throw '安装材料快照重复或摘要无效。'
        }
        $snapshot.Add($relative,([string]$member.Sha256).ToLowerInvariant())
    }
    foreach($name in $required) { if (-not $snapshot.ContainsKey($name)) { throw '受信发布包缺少必需安装材料。' } }
    return $snapshot
}

function Read-EamInstallationMaterials {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$DeploymentRoot,
          [Parameter(Mandatory=$true)][Collections.Generic.Dictionary[string,string]]$Snapshot)
    $root=Assert-EamOrdinaryPath -Path $DeploymentRoot
    if (-not $root.PSIsContainer -or $Snapshot.Count -ne 4) { throw '安装材料根或快照无效。' }
    $sources=@{}
    $hashes=@{}
    $template=$null
    foreach($relative in @('postgres/initialize-eam.sql','postgres/postgresql.conf.sample',
        'postgres/pg_hba.conf.sample','windows/caddy/internal.Caddyfile')) {
        if (-not $Snapshot.ContainsKey($relative)) { throw '安装材料快照不完整。' }
        $path=Join-Path $root.FullName $relative.Replace('/','\')
        $file=Read-EamOrdinaryMetadataSnapshot -Path $path -MaximumBytes 1048576
        if ($file.Sha256 -cne $Snapshot[$relative]) { throw '安装材料与受信发布包不一致。' }
        $sources.Add($relative,$path)
        $hashes.Add($path,$file.Sha256)
        if ($relative -ceq 'windows/caddy/internal.Caddyfile') { $template=$file.Text }
    }
    return [pscustomobject]@{Sources=$sources; Hashes=$hashes; CaddyTemplate=$template}
}

function Copy-EamVerifiedCatalogArchive {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$SourcePath,
          [Parameter(Mandatory=$true)][string]$DestinationPath,
          [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ExpectedSha256)
    $source=Assert-EamOrdinaryPath -Path $SourcePath
    if ($source.PSIsContainer -or $DestinationPath -notmatch '^[A-Za-z]:\\' -or
        $DestinationPath.StartsWith('\\?\') -or $DestinationPath.StartsWith('\\.\')) {
        throw '制品目录复制需要本机普通文件路径。'
    }
    $target=[IO.Path]::GetFullPath($DestinationPath)
    if ($target.Substring([IO.Path]::GetPathRoot($target).Length).Contains(':') -or
        $target -ieq $source.FullName) { throw '目录制品复制路径无效。' }
    $parent=Assert-EamOrdinaryPath -Path ([IO.Path]::GetDirectoryName($target))
    if (-not $parent.PSIsContainer) { throw '目录制品父路径必须为普通目录。' }
    $input=$null; $output=$null; $sha=$null; $buffer=$null
    try {
        $input=[IO.File]::Open($source.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
        $length=$input.Length
        if ($length -le 0) { throw '目录制品必须为非空文件。' }
        $sha=[Security.Cryptography.SHA256]::Create()
        $buffer=New-Object byte[] 65536
        $output=[IO.File]::Open($target,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        $copied=[long]0
        while(($count=$input.Read($buffer,0,$buffer.Length)) -gt 0) {
            $copied+=$count
            if ($copied -gt $length) { throw '目录制品实际读取超过原长度。' }
            $null=$sha.TransformBlock($buffer,0,$count,$buffer,0)
            $output.Write($buffer,0,$count)
        }
        $null=$sha.TransformFinalBlock([byte[]]@(),0,0)
        $hash=([BitConverter]::ToString($sha.Hash)).Replace('-','').ToLowerInvariant()
        if ($copied -ne $length -or $input.Position -ne $length -or $input.Length -ne $length -or
            $hash -ine $ExpectedSha256) { throw '目录制品复制快照与受信摘要不符。' }
        $output.Flush($true)
        $output.Dispose(); $output=$null
        $result=Assert-EamOrdinaryPath -Path $target
        if ($result.PSIsContainer -or $result.Length -ne $length -or
            (Get-FileHash -LiteralPath $result.FullName -Algorithm SHA256).Hash -ine $ExpectedSha256) {
            throw '目录制品复制结果不符。'
        }
    } catch { throw '目录制品复制失败，保留现场并拒绝后续安装。' }
    finally {
        try { if ($null -ne $output) { $output.Dispose() } }
        finally {
            try { if ($null -ne $input) { $input.Dispose() } }
            finally {
                try { if ($null -ne $sha) { $sha.Dispose() } }
                finally { if ($null -ne $buffer) { [Array]::Clear($buffer,0,$buffer.Length) } }
            }
        }
    }
}

Export-ModuleMember -Function Get-EamInstallationMaterialSnapshot, Read-EamInstallationMaterials, Copy-EamVerifiedCatalogArchive