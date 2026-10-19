Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force

function Copy-EamOrdinaryPath {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$SourcePath,
          [Parameter(Mandatory = $true)][string]$DestinationPath,
          [Parameter(Mandatory = $true)][hashtable]$Budget,
          [hashtable]$ExpectedHashes,
          [switch]$ExistingEmptyDirectory)
    # 规格：08 / Q-293；预检完整快照，复制过程中不递归展开，不覆盖。
    $source=Assert-EamOrdinaryPath -Path $SourcePath
    if($DestinationPath -notmatch '^(?:[A-Za-z]:\\|\\\\[^\\]+\\[^\\]+)' -or
        $DestinationPath.StartsWith('\\?\') -or $DestinationPath.StartsWith('\\.\')) { throw '复制目标必须是普通绝对路径。' }
    $destination=[IO.Path]::GetFullPath($DestinationPath).TrimEnd('\')
    if($destination.Substring([IO.Path]::GetPathRoot($destination).Length).Contains(':')) { throw '复制目标不能指定备用数据流。' }
    $parent=Assert-EamOrdinaryPath -Path ([IO.Path]::GetDirectoryName($destination))
    if (-not $parent.PSIsContainer) { throw '复制目标父路径必须是普通目录。' }
    $sourcePrefix=$source.FullName.TrimEnd('\')+'\'
    $targetPrefix=$destination+'\'
    if ($destination -ieq $source.FullName.TrimEnd('\') -or
        $targetPrefix.StartsWith($sourcePrefix,[StringComparison]::OrdinalIgnoreCase) -or
        $sourcePrefix.StartsWith($targetPrefix,[StringComparison]::OrdinalIgnoreCase)) { throw '复制源和目标不能相互包含。' }
    $items=if($source.PSIsContainer) { @(Get-EamOrdinaryTree -Path $source.FullName) } else { @($source) }
    if ($ExistingEmptyDirectory) {
        $existing=Assert-EamOrdinaryPath -Path $destination
        if (-not $source.PSIsContainer -or -not $existing.PSIsContainer -or
            @(Get-EamOrdinaryTree -Path $existing.FullName).Count -ne 1) { throw '既存复制根必须是空普通目录。' }
    } elseif(Test-Path -LiteralPath $destination -ErrorAction Stop) { throw '复制目标已经存在，不覆盖。' }
    if ($Budget.MemberCount -isnot [int] -or $Budget.MemberCount -lt 0 -or
        $Budget.TotalBytes -isnot [long] -or $Budget.TotalBytes -lt 0) { throw '复制预算格式无效。' }
    $plans=New-Object 'Collections.Generic.List[object]'
    $names=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
    $plannedBytes=[long]0
    foreach($entry in $items) {
        $item=Assert-EamOrdinaryPath -Path $entry.FullName
        $relative=if($item.FullName -ieq $source.FullName) { '' } else { $item.FullName.Substring($sourcePrefix.Length) }
        $target=if($relative) { Join-Path $destination $relative } else { $destination }
        if (-not $names.Add($target)) { throw '复制成员路径冲突。' }
        $length=[long]0
        $hash=$null
        if(-not $item.PSIsContainer) {
            $snapshotStream=[IO.File]::Open($item.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
            $snapshotSha=[Security.Cryptography.SHA256]::Create()
            try {
                $length=$snapshotStream.Length
                if($length -gt 1073741824) { throw '复制单文件超过1GiB。' }
                $plannedBytes+=$length
                if($plannedBytes+$Budget.TotalBytes -gt 4294967296) { throw '复制总量超过4GiB。' }
                $hash=([BitConverter]::ToString($snapshotSha.ComputeHash($snapshotStream))).Replace('-','').ToLowerInvariant()
            } finally { $snapshotSha.Dispose(); $snapshotStream.Dispose() }
            if($null -ne $ExpectedHashes -and (
                -not $ExpectedHashes.ContainsKey($item.FullName) -or
                [string]$ExpectedHashes[$item.FullName] -notmatch '^[a-fA-F0-9]{64}$' -or
                $hash -ine [string]$ExpectedHashes[$item.FullName])) { throw '复制成员与已验证快照不符。' }
        }
        $plans.Add([pscustomobject]@{Source=$item.FullName; Target=$target; Directory=$item.PSIsContainer; Length=$length; Hash=$hash})
    }
    if($Budget.MemberCount+$plans.Count -gt 100000) { throw '复制成员超过100000项。' }
    # 即使后续失败也保留消耗预算与暂存，不把部分操作报告为完成。
    $Budget.MemberCount+=$plans.Count
    $Budget.TotalBytes+=$plannedBytes
    foreach($plan in $plans) {
        $actual=Assert-EamOrdinaryPath -Path $plan.Source
        if($actual.PSIsContainer -ne $plan.Directory) { throw '复制期间成员类型改变。' }
        if($plan.Directory) {
            if($ExistingEmptyDirectory -and $plan.Target -ieq $destination) { continue }
            $null=Assert-EamOrdinaryPath -Path ([IO.Path]::GetDirectoryName($plan.Target))
            $null=New-Item -ItemType Directory -Path $plan.Target -ErrorAction Stop
            $null=Assert-EamOrdinaryPath -Path $plan.Target
            continue
        }
        $inputStream=[IO.File]::Open($actual.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
        $outputStream=$null
        $sha=[Security.Cryptography.SHA256]::Create()
        try {
            if($inputStream.Length -ne $plan.Length) { throw '复制输入长度与快照不符。' }
            $inputHash=([BitConverter]::ToString($sha.ComputeHash($inputStream))).Replace('-','').ToLowerInvariant()
            if($inputHash -cne $plan.Hash) { throw '复制输入摘要与快照不符。' }
            $inputStream.Position=0
            $null=Assert-EamOrdinaryPath -Path ([IO.Path]::GetDirectoryName($plan.Target))
            $outputStream=[IO.File]::Open($plan.Target,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
            $buffer=New-Object byte[] 65536
            $copied=[long]0
            while(($read=$inputStream.Read($buffer,0,$buffer.Length)) -gt 0) {
                $copied+=$read
                if($copied -gt $plan.Length -or $copied -gt 1073741824) { throw '实际复制字节数超过快照或上限。' }
                $outputStream.Write($buffer,0,$read)
            }
            if($copied -ne $plan.Length) { throw '复制输入不完整。' }
            $outputStream.Flush($true)
        } finally {
            $sha.Dispose()
            $inputStream.Dispose()
            if($null -ne $outputStream) { $outputStream.Dispose() }
        }
        $null=Assert-EamOrdinaryPath -Path $plan.Target
        if((Get-FileHash -LiteralPath $plan.Target -Algorithm SHA256).Hash -ine $plan.Hash) { throw '复制输出摘要不符。' }
    }
}

function Get-EamVerifiedCopyHashes {
    param([Parameter(Mandatory = $true)][string]$ReleaseRoot,
          [Parameter(Mandatory = $true)][object[]]$Files)
    $root=Assert-EamOrdinaryPath -Path $ReleaseRoot
    if(-not $root.PSIsContainer) { throw '已验证发布根必须是普通目录。' }
    $prefix=$root.FullName.TrimEnd('\')+'\'
    $hashes=@{}
    foreach($file in $Files) {
        if([string]$file.Path -match '(^/|\\|:|(^|/)\.\.?(/|$))' -or
            [string]$file.Sha256 -notmatch '^[a-fA-F0-9]{64}$') { throw '已验证复制清单格式不符。' }
        $path=[IO.Path]::GetFullPath((Join-Path $root.FullName ([string]$file.Path).Replace('/','\')))
        if(-not $path.StartsWith($prefix,[StringComparison]::OrdinalIgnoreCase) -or $hashes.ContainsKey($path)) { throw '已验证复制清单路径不符。' }
        $hashes.Add($path,[string]$file.Sha256)
    }
    if($hashes.Count -eq 0) { throw '已验证复制清单为空。' }
    return $hashes
}

Export-ModuleMember -Function Copy-EamOrdinaryPath, Get-EamVerifiedCopyHashes
