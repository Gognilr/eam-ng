Set-StrictMode -Version Latest

Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force

function Test-EamSafePackagePath {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string]$RelativePath
    )

    if ([string]::IsNullOrWhiteSpace($RelativePath) -or $RelativePath.Length -gt 32767 -or
        $RelativePath.StartsWith('/') -or
        $RelativePath.Contains('\') -or
        $RelativePath.Contains(':') -or
        $RelativePath.Contains([char]0) -or
        $RelativePath -match '[\x00-\x1F\x7F]') {
        throw '发布包成员路径无效。'
    }

    foreach ($segment in $RelativePath.Split('/')) {
        if ([string]::IsNullOrEmpty($segment) -or $segment.Length -gt 255 -or $segment -eq '.' -or $segment -eq '..' -or
            $segment.EndsWith('.') -or $segment.EndsWith(' ') -or
            $segment -match '^(?i:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\..*)?$') {
            throw '发布包成员路径无效。'
        }
    }
}

function Assert-EamPackagePathHasNoReparsePoint {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string]$LiteralPath
    )

    $null = Assert-EamOrdinaryPath -Path $LiteralPath
}

function Get-EamZipMemberPath {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [System.IO.Compression.ZipArchiveEntry]$Entry
    )

    $name = $Entry.FullName
    if ([string]::IsNullOrWhiteSpace($name) -or $name.Contains('\') -or
        $name.Contains([char]0) -or $name -match '[\x00-\x1F\x7F]') {
        throw '发布包成员路径无效。'
    }

    $isDirectory = $name.EndsWith('/')
    $relative = if ($isDirectory) { $name.Substring(0, $name.Length - 1) } else { $name }
    Test-EamSafePackagePath -RelativePath $relative

    $unixMode = ($Entry.ExternalAttributes -shr 16) -band 0xF000
    if (($Entry.ExternalAttributes -band [int][IO.FileAttributes]::ReparsePoint) -ne 0 -or
        $unixMode -eq 0xA000 -or
        ($unixMode -ne 0 -and $unixMode -ne 0x4000 -and $unixMode -ne 0x8000) -or
        ($isDirectory -and $unixMode -eq 0x8000) -or
        (-not $isDirectory -and $unixMode -eq 0x4000)) {
        throw '发布包不能包含链接或特殊文件。'
    }

    return [pscustomobject]@{
        Name = $name
        RelativePath = $relative
        IsDirectory = $isDirectory
        Entry = $Entry
    }
}

function Get-EamSha256Hex {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [System.IO.Stream]$Stream
    )

    if (-not $Stream.CanSeek) { throw '制品摘要需要可确认长度的只读文件快照。' }
    $initialLength=$Stream.Length
    $initialPosition=$Stream.Position
    if ($initialPosition -gt $initialLength) { throw '制品摘要快照位置无效。' }
    $sha=$null; $buffer=$null
    try {
        $sha=[Security.Cryptography.SHA256]::Create()
        $buffer=New-Object byte[] 65536
        $readBytes=[long]0
        while(($count=$Stream.Read($buffer,0,$buffer.Length)) -gt 0) {
            $readBytes+=$count
            if ($readBytes -gt ($initialLength - $initialPosition)) { throw '制品摘要读取超过原长度。' }
            $null=$sha.TransformBlock($buffer,0,$count,$buffer,0)
        }
        if ($readBytes -ne ($initialLength - $initialPosition) -or $Stream.Position -ne $initialLength -or $Stream.Length -ne $initialLength) {
            throw '制品摘要读取快照变化。'
        }
        $null=$sha.TransformFinalBlock([byte[]]@(),0,0)
        return ([BitConverter]::ToString($sha.Hash)).Replace('-','').ToLowerInvariant()
    } finally {
        try { if ($null -ne $sha) { $sha.Dispose() } }
        finally { if ($null -ne $buffer) { [Array]::Clear($buffer,0,$buffer.Length) } }
    }
}

function Expand-EamVerifiedReleasePackage {
    # 契约：08 第 4.1、4.2 节；Q-243。外部摘要认证包，包内摘要认证成员。
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string]$PackagePath,
        [Parameter(Mandatory = $true)]
        [string]$StagingDirectory,
        [Parameter(Mandatory = $true)]
        [string]$ExpectedSha256
    )

    if ($ExpectedSha256 -notmatch '^[A-Fa-f0-9]{64}$') {
        throw '必须提供发布包之外的可信 SHA-256 摘要。'
    }
    if (-not [IO.Path]::IsPathRooted($PackagePath) -or -not [IO.Path]::IsPathRooted($StagingDirectory)) {
        throw '发布包与暂存目录必须使用绝对路径。'
    }

    $package = Assert-EamOrdinaryPath -Path $PackagePath
    if ($package.PSIsContainer -or
        (($package.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) -or
        -not [string]::Equals($package.Extension, '.zip', [StringComparison]::OrdinalIgnoreCase)) {
        throw '发布包必须是普通 ZIP 文件。'
    }
    $staging = Assert-EamOrdinaryPath -Path $StagingDirectory
    if (-not $staging.PSIsContainer -or (($staging.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0)) {
        throw '暂存路径必须是已存在的普通目录。'
    }
    Assert-EamPackagePathHasNoReparsePoint -LiteralPath $package.FullName
    Assert-EamPackagePathHasNoReparsePoint -LiteralPath $staging.FullName

    Initialize-EamDeploymentJsonReader
    Add-Type -AssemblyName System.IO.Compression
    $packageStream = $null
    $archive = $null
    $outputDirectory = $null
    $outputCreated = $false
    try {
        $packageStream = New-Object System.IO.FileStream(
            $package.FullName,
            [IO.FileMode]::Open,
            [IO.FileAccess]::Read,
            [IO.FileShare]::Read
        )
        $actualSha256 = Get-EamSha256Hex -Stream $packageStream
        if (-not [string]::Equals($actualSha256, $ExpectedSha256, [StringComparison]::OrdinalIgnoreCase)) {
            throw '发布包外部 SHA-256 不匹配。'
        }

        $preflightCount = [Eam.Deployment.ZipDirectoryPreflight]::Validate($packageStream)
        $archive = New-Object System.IO.Compression.ZipArchive($packageStream, [IO.Compression.ZipArchiveMode]::Read, $true)
        $members = New-Object 'System.Collections.Generic.List[object]'
        $pathSet = New-Object 'System.Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
        $rootNames = New-Object 'System.Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
        if ($archive.Entries.Count -ne $preflightCount -or $archive.Entries.Count -gt 100000) { throw '发布包框架条目与预检不符或超过100000项。' }
        $declaredExpandedBytes=[long]0
        foreach ($entry in $archive.Entries) {
            $member = Get-EamZipMemberPath -Entry $entry
            if ($entry.Length -lt 0 -or ($member.IsDirectory -and $entry.Length -ne 0) -or
                (-not $member.IsDirectory -and $entry.Length -gt 1073741824) -or
                $entry.Length -gt (4294967296 - $declaredExpandedBytes)) { throw '发布成员声明超过展开预算。' }
            $declaredExpandedBytes+=$entry.Length
            if (-not $pathSet.Add($member.RelativePath)) {
                throw '发布包包含重复成员路径。'
            }
            $firstSlash = $member.RelativePath.IndexOf('/')
            if ($firstSlash -lt 0) {
                $rootName = $member.RelativePath
            } else {
                $rootName = $member.RelativePath.Substring(0, $firstSlash)
            }
            $null = $rootNames.Add($rootName)
            $members.Add($member)
        }

        if ($members.Count -eq 0 -or $rootNames.Count -ne 1) {
            throw '发布包必须且只能包含一个版本根目录。'
        }
        $releaseName = @($rootNames)[0]
        if ($releaseName -notmatch '^eam-[A-Za-z0-9][A-Za-z0-9.+-]{0,63}$') {
            throw '发布包根目录名称无效。'
        }
        $manifestRelativePath = 'checksums.sha256'
        $manifestPathInZip = $releaseName + '/' + $manifestRelativePath
        $manifestMembers = @($members | Where-Object { -not $_.IsDirectory -and [string]::Equals($_.RelativePath, $manifestPathInZip, [StringComparison]::Ordinal) })
        if ($manifestMembers.Count -ne 1) {
            throw '发布包必须包含唯一的根级 checksums.sha256。'
        }

        $files = @($members | Where-Object { -not $_.IsDirectory })
        $filePathSet = New-Object 'System.Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
        foreach ($file in $files) { $null = $filePathSet.Add($file.RelativePath) }
        $destinationPaths=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
        foreach ($file in $members) {
            if ($destinationPaths.Add($file.RelativePath) -and $destinationPaths.Count -gt 100000) { throw '发布目的路径超过100000项。' }
            $segments = $file.RelativePath.Split('/')
            for ($index = 1; $index -lt $segments.Length; $index++) {
                $ancestor = [string]::Join('/', $segments[0..($index - 1)])
                if ($destinationPaths.Add($ancestor) -and $destinationPaths.Count -gt 100000) { throw '发布隐含父路径超过100000项。' }
                if ($filePathSet.Contains($ancestor)) {
                    throw '发布包文件路径存在父子冲突。'
                }
            }
        }

        $outputName = '.eam-upgrade-' + [Guid]::NewGuid().ToString('N')
        $outputDirectory = Join-Path $staging.FullName $outputName
        $null = New-EamExclusiveDirectory -Path $outputDirectory
        $outputCreated = $true
        $outputAttributes = [IO.File]::GetAttributes($outputDirectory)
        if (($outputAttributes -band [IO.FileAttributes]::ReparsePoint) -ne 0 -or
            (@([IO.Directory]::GetFileSystemEntries($outputDirectory)).Count -ne 0)) {
            throw '升级暂存目录不是新的普通空目录。'
        }
        $outputReleaseRoot = Join-Path $outputDirectory $releaseName
        $outputPrefix = [IO.Path]::GetFullPath($outputReleaseRoot).TrimEnd('\') + '\'
        $null = [IO.Directory]::CreateDirectory($outputReleaseRoot)

        $actualExpandedBytes=[long]0
        foreach ($member in $members) {
            $rootRelative = $member.RelativePath.Substring($releaseName.Length).TrimStart('/')
            if ([string]::IsNullOrEmpty($rootRelative)) {
                if (-not $member.IsDirectory) { throw '发布包版本根必须是目录。' }
                continue
            }
            $destination = [IO.Path]::GetFullPath((Join-Path $outputReleaseRoot ($rootRelative.Replace('/', '\'))))
            if (-not $destination.StartsWith($outputPrefix, [StringComparison]::OrdinalIgnoreCase)) {
                throw '发布包成员路径超出暂存目录。'
            }
            if ($member.IsDirectory) {
                [IO.Directory]::CreateDirectory($destination) | Out-Null
                continue
            }

            $parent = [IO.Path]::GetDirectoryName($destination)
            [IO.Directory]::CreateDirectory($parent) | Out-Null
            $input = $null
            $output = $null
            $buffer = $null
            try {
                $input = $member.Entry.Open()
                $output = New-Object System.IO.FileStream(
                    $destination,
                    [IO.FileMode]::CreateNew,
                    [IO.FileAccess]::Write,
                    [IO.FileShare]::None
                )
                $buffer=New-Object byte[] 65536
                $actualMemberBytes=[long]0
                while(($count=$input.Read($buffer,0,$buffer.Length)) -gt 0) {
                    $actualMemberBytes+=$count
                    $actualExpandedBytes+=$count
                    if ($actualMemberBytes -gt $member.Entry.Length -or $actualMemberBytes -gt 1073741824 -or $actualExpandedBytes -gt 4294967296) {
                        throw '发布成员实际解包超过声明或技术预算。'
                    }
                    $output.Write($buffer,0,$count)
                }
                $output.Flush($true)
                if ($actualMemberBytes -ne $member.Entry.Length -or $output.Length -ne $member.Entry.Length -or $output.Position -ne $member.Entry.Length) {
                    throw '发布包成员长度不匹配。'
                }
            } finally {
                try { if ($null -ne $output) { $output.Dispose() } }
                finally {
                    try { if ($null -ne $input) { $input.Dispose() } }
                    finally { if ($null -ne $buffer) { [Array]::Clear($buffer,0,$buffer.Length) } }
                }
            }
        }

        if ($actualExpandedBytes -ne $declaredExpandedBytes) { throw '发布包实际展开总量与声明不符。' }
        $manifestPath = Join-Path $outputReleaseRoot 'checksums.sha256'
        $null=Assert-EamOrdinaryPath -Path $manifestPath
        $manifestPaths = New-Object 'System.Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
        $listedFiles = New-Object 'System.Collections.Generic.List[object]'
        $reader = New-Object Eam.Deployment.ChecksumLineReader($manifestPath)
        try {
            while ($null -ne ($line = $reader.ReadLine())) {
                if ($listedFiles.Count -ge 100000) { throw '发布摘要清单行数超过100000项。' }
                if ($line.Length -lt 67 -or $line.Substring(64, 2) -ne '  ') {
                    throw '发布包校验清单格式无效。'
                }
                $expectedMemberHash = $line.Substring(0, 64)
                $relativeFile = $line.Substring(66)
                if ($expectedMemberHash -notmatch '^[A-Fa-f0-9]{64}$') {
                    throw '发布包校验清单格式无效。'
                }
                Test-EamSafePackagePath -RelativePath $relativeFile
                if ([string]::Equals($relativeFile, $manifestRelativePath, [StringComparison]::OrdinalIgnoreCase) -or
                    -not $manifestPaths.Add($relativeFile)) {
                    throw '发布包校验清单包含重复或自引用路径。'
                }
                $listedFiles.Add([pscustomobject]@{ Path = $relativeFile; Sha256 = $expectedMemberHash })
            }
        } finally {
            $reader.Dispose()
        }

        $expectedFiles = @($files | Where-Object { -not [string]::Equals($_.RelativePath, $manifestPathInZip, [StringComparison]::Ordinal) })
        if ($listedFiles.Count -ne $expectedFiles.Count) {
            throw '发布包校验清单与包内文件数量不一致。'
        }
        $expectedByPath=New-Object 'Collections.Generic.Dictionary[string,object]' ([StringComparer]::Ordinal)
        foreach ($file in $expectedFiles) { $expectedByPath.Add($file.RelativePath,$file) }
        foreach ($listed in $listedFiles) {
            $relativeInZip = $releaseName + '/' + $listed.Path
            if (-not $expectedByPath.ContainsKey($relativeInZip)) {

                throw '发布包校验清单包含不存在或大小写不一致的路径。'
            }
            $filePath = Join-Path $outputReleaseRoot ($listed.Path.Replace('/', '\'))
            $input = $null
            try {
                $input = New-Object System.IO.FileStream($filePath, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::Read)
                $actualMemberHash = Get-EamSha256Hex -Stream $input
            } finally {
                if ($null -ne $input) { $input.Dispose() }
            }
            if (-not [string]::Equals($actualMemberHash, $listed.Sha256, [StringComparison]::OrdinalIgnoreCase)) {
                throw '发布包成员 SHA-256 不匹配。'
            }
        }

        # Q-398：完整交付必须包含同源手册；独立JAR清单校验不承担此约束。
        $requiredManualNames = @(
            'README.md',
            '01-系统组成与架构图.md',
            '02-安装.md',
            '03-日常检查清单.md',
            '04-升级与回滚.md',
            '05-备份恢复与灾备切换.md',
            '06-证书管理.md',
            '07-移动终端管理.md',
            '08-存储卷与年度结转.md',
            '09-集成配置与故障处理.md',
            '10-模块启停.md',
            '11-常见故障处理.md',
            '12-恢复演练记录模板.md'
        )
        foreach ($manualName in $requiredManualNames) {
            $manualPath = $releaseName + '/docs/运维手册/' + $manualName
            if (-not $expectedByPath.ContainsKey($manualPath)) {
                throw '完整发布包缺少必需运维手册。'
            }
            $manualMember = $expectedByPath[$manualPath]
            if ($manualMember.Entry.Length -le 0 -or $manualMember.Entry.Length -gt 1048576) {
                throw '完整发布包运维手册为空或超过1MiB技术预算。'
            }
        }
        return [pscustomobject]@{
            ReleaseName = $releaseName
            Sha256 = $actualSha256
            StagingPath = $outputDirectory
            RootPath = $outputReleaseRoot
            Files = $listedFiles.ToArray()
        }
    } catch {
        if ($outputCreated -and $null -ne $outputDirectory) {
            $fullOutput = [IO.Path]::GetFullPath($outputDirectory)
            $stageRoot = [IO.Path]::GetFullPath($staging.FullName).TrimEnd('\')
            $outputName = [IO.Path]::GetFileName($fullOutput)
            if ([IO.Path]::GetDirectoryName($fullOutput) -ieq $stageRoot -and
                $outputName -match '^\.eam-upgrade-[0-9a-f]{32}$') {
                try {
                    # Q-300：完整普通清单预检后逐项删除；目录删除绝不递归。
                    $items = @(Get-EamOrdinaryTree -Path $fullOutput)
                    $outputPrefix = $fullOutput.TrimEnd('\') + '\'
                    foreach ($item in @($items | Sort-Object -Property @{ Expression = { $_.FullName.Length }; Descending = $true })) {
                        if ($item.FullName -ine $fullOutput -and -not $item.FullName.StartsWith($outputPrefix,[StringComparison]::OrdinalIgnoreCase)) {
                            throw '暂存清理项超出本次唯一目录。'
                        }
                        $current = Assert-EamOrdinaryPath -Path $item.FullName
                        if ($current.PSIsContainer -ne $item.PSIsContainer) { throw '暂存清理项类型改变。' }
                        if ($current.PSIsContainer) { [IO.Directory]::Delete($current.FullName,$false) }
                        else { [IO.File]::Delete($current.FullName) }
                    }
                } catch {
                    # 清理失败时保留现场；外层升级流程仍收到失败并必须停止。
                }
            }
        }
        throw
    } finally {
        try { if ($null -ne $archive) { $archive.Dispose() } }
        finally { if ($null -ne $packageStream) { $packageStream.Dispose() } }
    }
}

Export-ModuleMember -Function Expand-EamVerifiedReleasePackage
