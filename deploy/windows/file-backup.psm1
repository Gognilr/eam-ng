Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$script:fileBackupCommonModule = Join-Path $PSScriptRoot 'common.psm1'
Import-Module -Name $script:fileBackupCommonModule -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'native-tool-version.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'service-acl.psm1') -Force

function Get-EamFileBackupDirectory {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [string]$ExpectedLeaf
    )

    $fullPath = [IO.Path]::GetFullPath($Path)
    $trimmedPath = $fullPath.TrimEnd([char[]]@('\', '/'))
    $rootPath = [IO.Path]::GetPathRoot($fullPath)
    $trimmedRoot = $rootPath.TrimEnd([char[]]@('\', '/'))
    if ([string]::IsNullOrWhiteSpace($trimmedPath) -or $trimmedPath -eq $trimmedRoot) {
        throw '文件备份目录不能是文件系统根目录。'
    }
    if (-not [string]::IsNullOrWhiteSpace($ExpectedLeaf) -and [IO.Path]::GetFileName($trimmedPath) -cne $ExpectedLeaf) {
        throw '在线文件卷路径不符合部署目录约定。'
    }

    $directory = Assert-EamOrdinaryPath -Path $Path
    if (-not $directory.PSIsContainer) { throw '文件备份目录必须是普通目录。' }
    return $directory
}

function Assert-EamFileBackupNoReparse {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Path)
    # 创建前允许缺失尾部；已存在祖先仍从根逐级检查，创建后默认模式复验。
    $null = Assert-EamOrdinaryPath -Path $Path -AllowMissingTail
}

function Test-EamFileBackupPathContains {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Parent,[Parameter(Mandatory = $true)][string]$Child)

    $parentFull = [IO.Path]::GetFullPath($Parent).TrimEnd([char[]]@('\', '/'))
    $childFull = [IO.Path]::GetFullPath($Child).TrimEnd([char[]]@('\', '/'))
    if ([string]::Equals($parentFull, $childFull, [StringComparison]::OrdinalIgnoreCase)) {
        return $true
    }
    $prefix = $parentFull + [IO.Path]::DirectorySeparatorChar
    return $childFull.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase)
}

function Get-EamFileBackupTreeBytes {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Root)
    return (Invoke-EamOrdinaryTreeScan -Path $Root).SizeBytes
}

function Assert-EamFileBackupMatchesSource {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Source,
          [Parameter(Mandatory = $true)][string]$Destination,
          [switch]$VerifySha256)
    $sourceDirectory = Assert-EamOrdinaryPath -Path $Source
    $destinationDirectory = Assert-EamOrdinaryPath -Path $Destination
    if (-not $sourceDirectory.PSIsContainer -or -not $destinationDirectory.PSIsContainer) {
        throw '备份核对源和目标必须为普通目录。'
    }
    $sourceRoot = $sourceDirectory.FullName.TrimEnd('\')
    $destinationRoot = $destinationDirectory.FullName
    $null = Invoke-EamOrdinaryTreeScan -Path $sourceRoot -OnDirectory {
        param($directory)
        $relative = $directory.FullName.Substring($sourceRoot.Length + 1)
        $target = Assert-EamOrdinaryPath -Path (Join-Path $destinationRoot $relative)
        if (-not $target.PSIsContainer) { throw '在线文件备份缺少普通源目录。' }
    } -OnFile {
        param($sourceFile)
        $relative = $sourceFile.FullName.Substring($sourceRoot.Length + 1)
        $targetFile = Assert-EamOrdinaryPath -Path (Join-Path $destinationRoot $relative)
        if ($targetFile.PSIsContainer -or $targetFile.Length -ne $sourceFile.Length -or $targetFile.LastWriteTimeUtc -ne $sourceFile.LastWriteTimeUtc) {
            throw '在线文件备份与源文件大小或时间不一致。'
        }
        if ($VerifySha256) {
            $sourceHash = Get-FileHash -LiteralPath $sourceFile.FullName -Algorithm SHA256 -ErrorAction Stop
            $destinationHash = Get-FileHash -LiteralPath $targetFile.FullName -Algorithm SHA256 -ErrorAction Stop
            if (-not [string]::Equals($sourceHash.Hash, $destinationHash.Hash, [StringComparison]::OrdinalIgnoreCase)) {
                throw '文件副本 SHA-256 与源文件不一致。'
            }
        }
    }
}

function Assert-EamFileBackupRobocopy {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Path)

    if ([string]::IsNullOrWhiteSpace($env:SystemRoot)) {
        throw '无法读取 Windows 系统目录。'
    }
    $expectedPath = [IO.Path]::GetFullPath((Join-Path $env:SystemRoot 'System32\robocopy.exe'))
    $fullPath = [IO.Path]::GetFullPath($Path)
    if (-not [string]::Equals($fullPath, $expectedPath, [StringComparison]::OrdinalIgnoreCase)) {
        throw '只允许使用 Windows System32 中的 Robocopy。'
    }
    Assert-EamFileBackupNoReparse -Path $fullPath
    if (-not [IO.File]::Exists($fullPath)) {
        throw 'Windows Robocopy 不存在。'
    }
    $tool = Get-Item -LiteralPath $fullPath -Force -ErrorAction Stop
    if ($tool.PSIsContainer -or (($tool.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0)) {
        throw 'Windows Robocopy 路径无效。'
    }
    return $tool
}

function Get-EamArchivedFileTreeManifest {
    param([Parameter(Mandatory = $true)][string]$Root,
          [Parameter(Mandatory = $true)][string]$StatusDirectory)
    $directory = Get-EamFileBackupDirectory -Path $Root
    $status=Assert-EamOrdinaryPath -Path $StatusDirectory
    if (-not $status.PSIsContainer -or $status.FullName -notmatch '^[A-Za-z]:\\' -or
        (New-Object IO.DriveInfo([IO.Path]::GetPathRoot($status.FullName))).DriveType -ne [IO.DriveType]::Fixed -or
        (Test-EamFileBackupPathContains -Parent $directory.FullName -Child $status.FullName) -or
        (Test-EamFileBackupPathContains -Parent $status.FullName -Child $directory.FullName)) {
        throw '归档摘要临时段必须使用独立本机固定盘状态根。'
    }
    $identity=[Security.Principal.WindowsIdentity]::GetCurrent()
    try {
        $principal=New-Object Security.Principal.WindowsPrincipal($identity)
        if ($principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator) -or
            $identity.User.Value -in @('S-1-5-18','S-1-5-19','S-1-5-20')) {
            throw '归档摘要必须使用真实低权任务身份。'
        }
        Assert-EamServiceDirectoryAcl -Path $status.FullName -IdentitySid $identity.User.Value -Rights Modify -IncludeChildren $false
    } finally { $identity.Dispose() }
    Initialize-EamDeploymentJsonReader
    $builder=New-Object Eam.Deployment.ArchiveTreeDigestBuilder($status.FullName)
    try {
        $null = Invoke-EamOrdinaryTreeScan -Path $directory.FullName -OnFile {
            param($file)
            $relative = $file.FullName.Substring($directory.FullName.TrimEnd('\').Length + 1).Replace('\','/')
            $input = $null
            $fileSha = $null
            try {
                $input = New-Object IO.FileStream($file.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
                $length = $input.Length
                $fileSha = [Security.Cryptography.SHA256]::Create()
                $hash = ([BitConverter]::ToString($fileSha.ComputeHash($input))).Replace('-','').ToLowerInvariant()
                if ($input.Length -ne $length -or $input.Position -ne $length) { throw '归档文件摘要读取期间长度变化。' }
                $entry=[ordered]@{ path = $relative; sizeBytes = $length; sha256 = $hash }
                $json=ConvertTo-Json -InputObject $entry -Depth 4 -Compress -ErrorAction Stop
                $builder.Add($relative,$json)
            } finally {
                try { if ($null -ne $fileSha) { $fileSha.Dispose() } }
                finally { if ($null -ne $input) { $input.Dispose() } }
            }
        }
        $digest=$builder.Finish()
        return [pscustomobject]@{ FileCount=$builder.FileCount; TreeSha256=$digest }
    } finally { $builder.Dispose() }
}
# 在线任务按同次源卷扫描次序累计规范记录，不落地文件名，不要求写归档摘要临时段的权限。
function Get-EamOnlineManifest {
    param([string]$Root)
    $source = Get-EamFileBackupDirectory -Path $Root
    $hash = [Security.Cryptography.SHA256]::Create()
    $encoding = New-Object Text.UTF8Encoding($false,$true)
    try {
        $stats = Invoke-EamOrdinaryTreeScan -Path $source.FullName -OnFile {
            param($file)
            $relative = $file.FullName.Substring($source.FullName.TrimEnd('\').Length + 1).Replace('\','/')
            $value = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256 -ErrorAction Stop).Hash
            if ($value -notmatch '^[a-fA-F0-9]{64}\z') { throw '未取得日常文件摘要。' }
            $entry = [ordered]@{path=$relative;sizeBytes=[long]$file.Length;sha256=$value.ToLowerInvariant()}
            $line = (ConvertTo-Json -InputObject $entry -Compress -ErrorAction Stop) + [char]10
            $bytes = $encoding.GetBytes($line)
            $null = $hash.TransformBlock($bytes,0,$bytes.Length,$bytes,0)
        }
        $null = $hash.TransformFinalBlock([byte[]]@(),0,0)
        return [pscustomobject]@{
            FileCount=[long]$stats.FileCount
            SizeBytes=[long]$stats.SizeBytes
            TreeSha256=[BitConverter]::ToString($hash.Hash).Replace('-','').ToLowerInvariant()
        }
    } finally { $hash.Dispose() }
}

function Get-EamOnlineCategories {
    param([string]$Root,[string]$Year)
    foreach ($categoryPath in [IO.Directory]::GetDirectories($Root)) {
        $categoryName = [IO.Path]::GetFileName($categoryPath)
        if ($categoryName -ceq 'temp') {
            continue
        }
        Assert-EamFileBackupNoReparse -Path $categoryPath
        # 08 §5.1 只复制“分类/当年”。不能把直接按年存放的文件静默漏掉并报成功。
        if ($categoryName -ceq $year -and (Invoke-EamOrdinaryTreeScan -Path $categoryPath).FileCount -gt 0) {
            throw '发现不符合日备份目录约定的当年文件。'
        }

        $sourceYear = Join-Path $categoryPath $year
        $category = Assert-EamOrdinaryPath -Path $sourceYear -AllowMissingTail
        if ($null -eq $category) {
            continue
        }
        if (-not $category.PSIsContainer) {
            throw '当前年份路径不是目录。'
        }

        $categoryName
    }
}

function Get-EamCategoryDigest {
    param([string]$Name)
    $sha = [Security.Cryptography.SHA256]::Create()
    try {
        $bytes = (New-Object Text.UTF8Encoding($false,$true)).GetBytes($Name)
        return [BitConverter]::ToString($sha.ComputeHash($bytes)).Replace('-','').ToLowerInvariant()
    } finally { $sha.Dispose() }
}

function Invoke-EamOnlineFileBackup {
    # 规格：08 第 5.1 节、14 第 10 节及非功能需求规格第 4.5 节。
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$OnlineDirectory,
        [Parameter(Mandatory = $true)][string]$BackupDirectory,
        [Parameter(Mandatory = $true)][string]$StatusDirectory,
        [Parameter(Mandatory = $true)][string]$RobocopyPath,
        [DateTimeOffset]$Now = [DateTimeOffset]::Now
    )

    $startedAt = [DateTimeOffset]::Now
    $targetId = 'online-files-' + $Now.LocalDateTime.Year.ToString([Globalization.CultureInfo]::InvariantCulture)
    try {
        $onlineRoot = Get-EamFileBackupDirectory -Path $OnlineDirectory -ExpectedLeaf 'EAM-Files'
        $backupRoot = Get-EamFileBackupDirectory -Path $BackupDirectory
        $statusRoot = Get-EamFileBackupDirectory -Path $StatusDirectory
        if ((Test-EamFileBackupPathContains -Parent $onlineRoot.FullName -Child $backupRoot.FullName) -or (Test-EamFileBackupPathContains -Parent $backupRoot.FullName -Child $onlineRoot.FullName)) {
            throw '在线卷和备份目标不能包含彼此。'
        }
        if ((Test-EamFileBackupPathContains -Parent $onlineRoot.FullName -Child $statusRoot.FullName) -or (Test-EamFileBackupPathContains -Parent $backupRoot.FullName -Child $statusRoot.FullName)) {
            throw '状态目录不能位于在线卷或文件备份目标内。'
        }

        $robocopy = Assert-EamFileBackupRobocopy -Path $RobocopyPath
        $year = $Now.LocalDateTime.Year.ToString([Globalization.CultureInfo]::InvariantCulture)
        $jobs = New-Object 'System.Collections.Generic.List[object]'
        [long]$copiedBytes = 0

        $categories = @(Get-EamOnlineCategories -Root $onlineRoot.FullName -Year $year)
        foreach ($categoryName in $categories) {
            $sourceYear = Join-Path (Join-Path $onlineRoot.FullName $categoryName) $year
            $manifest = Get-EamOnlineManifest -Root $sourceYear
            $sizeBytes = $manifest.SizeBytes
            if ($sizeBytes -gt ([long]::MaxValue - $copiedBytes)) {
                throw '在线文件备份总大小超出支持范围。'
            }
            $copiedBytes += $sizeBytes

            $destinationCategory = Join-Path $backupRoot.FullName $categoryName
            $destinationYear = Join-Path $destinationCategory $year
            Assert-EamFileBackupNoReparse -Path $destinationYear
            if ([IO.File]::Exists($destinationCategory) -or [IO.File]::Exists($destinationYear)) {
                throw 'NAS 目标路径不是目录。'
            }
            $jobs.Add([pscustomobject]@{
                Category = $categoryName
                Manifest = $manifest
                SizeBytes = $sizeBytes
                Source = $sourceYear
                Destination = $destinationYear
            })
        }

        $robocopyArguments = @('/E', '/Z', '/COPY:DAT', '/DCOPY:DAT', '/R:3', '/W:5', '/XJ', '/NFL', '/NDL', '/NJH', '/NJS', '/NP')
        foreach ($job in $jobs) {
            $robocopyExitCode = Invoke-EamRobocopy -Path $robocopy.FullName -Arguments (@($job.Source,$job.Destination) + $robocopyArguments)
            if ($robocopyExitCode -isnot [int] -or $robocopyExitCode -lt 0 -or $robocopyExitCode -ge 8) {
                throw 'Robocopy 返回失败状态。'
            }
            Assert-EamFileBackupNoReparse -Path $job.Destination
            if (-not [IO.Directory]::Exists($job.Destination)) {
                throw 'Robocopy 未创建当前年份目标目录。'
            }
        }
        $scope = New-Object 'Collections.Generic.List[object]'
        foreach ($job in $jobs) {
            # Q-631：复制工具可能跳过同长同时间的不同内容，必须回读核对。
            Assert-EamFileBackupMatchesSource -Source $job.Source -Destination $job.Destination -VerifySha256
            $checked = Get-EamOnlineManifest -Root $job.Source
            if ($job.Manifest.TreeSha256 -cne $checked.TreeSha256 -or $job.Manifest.FileCount -ne $checked.FileCount -or
                $job.SizeBytes -ne $checked.SizeBytes) {
                throw '复制期间文件集合或内容变化，请重新备份。'
            }
            $scope.Add([pscustomobject][ordered]@{
                categorySha256 = Get-EamCategoryDigest -Name $job.Category
                fileCount = $checked.FileCount
                sizeBytes = $job.SizeBytes
                treeSha256 = $checked.TreeSha256
            })
        }
        $actual = @(Get-EamOnlineCategories -Root $onlineRoot.FullName -Year $year)
        if ($actual.Count -ne $categories.Count) { throw '复制期间备份分类改变。' }
        foreach ($name in $categories) {
            if ($actual -cnotcontains $name) { throw '复制期间备份分类改变。' }
        }
        $finishedAt = [DateTimeOffset]::Now
        $statusPath = Write-EamBackupStatus -StatusDirectory $statusRoot.FullName -Kind 'FILES' -StartedAt $startedAt -FinishedAt $finishedAt -Succeeded $true -SizeBytes $copiedBytes -TargetId $targetId -FileScope $scope.ToArray()
        return [pscustomobject]@{
            Year = $Now.LocalDateTime.Year
            CategoryCount = $jobs.Count
            CopiedBytes = $copiedBytes
            StatusPath = $statusPath
        }
    } catch {
        try {
            $null = Write-EamBackupStatus -StatusDirectory $StatusDirectory -Kind 'FILES' -StartedAt $startedAt -Succeeded $false -SizeBytes $null -TargetId $targetId
        } catch {
            # 状态目录不可用时不泄露异常正文，调用方仍通过非零结果识别失败。
        }
        throw [InvalidOperationException]::new('在线文件备份失败；请检查受控状态文件。')
    }
}


function Invoke-EamArchivedFileBackup {
    # 规格：08 第 5.1 节、14 第 10 节及非功能需求规格第 4.5 节；只复制已归档且不可变的年度卷。
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$ArchiveDirectory,
        [Parameter(Mandatory = $true)][string]$BackupRoot,
        [Parameter(Mandatory = $true)][string]$StatusDirectory,
        [Parameter(Mandatory = $true)][string]$RobocopyPath,
        [Parameter(Mandatory = $true)][ValidatePattern('^[0-9]{4}$')][string]$Year,
        [DateTimeOffset]$Now = [DateTimeOffset]::Now
    )

    $startedAt = [DateTimeOffset]::Now
    $yearNumber = [int]::Parse($Year, [Globalization.CultureInfo]::InvariantCulture)
    $targetId = 'archive-files-' + $Year
    try {
        if ($yearNumber -ge $Now.LocalDateTime.Year) {
            throw '只能一次备份已归档的历史年份。'
        }

        $sourceLeaf = 'ARCHIVE_' + $Year
        $archiveRoot = Get-EamFileBackupDirectory -Path $ArchiveDirectory -ExpectedLeaf $sourceLeaf
        $backupRootDirectory = Get-EamFileBackupDirectory -Path $BackupRoot
        $statusRoot = Get-EamFileBackupDirectory -Path $StatusDirectory
        if ((Test-EamFileBackupPathContains -Parent $archiveRoot.FullName -Child $backupRootDirectory.FullName) -or (Test-EamFileBackupPathContains -Parent $backupRootDirectory.FullName -Child $archiveRoot.FullName)) {
            throw '归档卷和归档备份目标不能包含彼此。'
        }
        if ((Test-EamFileBackupPathContains -Parent $archiveRoot.FullName -Child $statusRoot.FullName) -or (Test-EamFileBackupPathContains -Parent $backupRootDirectory.FullName -Child $statusRoot.FullName)) {
            throw '状态目录不能位于归档卷或归档备份目标内。'
        }

        $robocopy = Assert-EamFileBackupRobocopy -Path $RobocopyPath
        $sourceBytes = Get-EamFileBackupTreeBytes -Root $archiveRoot.FullName
        $sourceManifest = Get-EamArchivedFileTreeManifest -Root $archiveRoot.FullName -StatusDirectory $statusRoot.FullName
        $finalDirectory = Join-Path $backupRootDirectory.FullName $sourceLeaf
        $markerPath = $finalDirectory + '.eam-complete.json'
        if ([IO.Directory]::Exists($finalDirectory) -or [IO.File]::Exists($finalDirectory) -or [IO.File]::Exists($markerPath)) {
            throw '归档年份的正式备份目标已存在，拒绝覆盖。'
        }
        Assert-EamFileBackupNoReparse -Path $finalDirectory
        $null = New-Item -ItemType Directory -Path $finalDirectory -ErrorAction Stop

        $robocopyArguments = @('/E', '/Z', '/COPY:DAT', '/DCOPY:DAT', '/R:3', '/W:5', '/XJ', '/NFL', '/NDL', '/NJH', '/NJS', '/NP')
        $robocopyExitCode = Invoke-EamRobocopy -Path $robocopy.FullName -Arguments (@($archiveRoot.FullName,$finalDirectory) + $robocopyArguments)
        if ($robocopyExitCode -isnot [int] -or $robocopyExitCode -lt 0 -or $robocopyExitCode -ge 8) {
            throw 'Robocopy 返回失败状态。'
        }

        Assert-EamFileBackupMatchesSource -Source $archiveRoot.FullName -Destination $finalDirectory -VerifySha256
        $destinationManifest = Get-EamArchivedFileTreeManifest -Root $finalDirectory -StatusDirectory $statusRoot.FullName
        $currentManifest = Get-EamArchivedFileTreeManifest -Root $archiveRoot.FullName -StatusDirectory $statusRoot.FullName
        if ($destinationManifest.TreeSha256 -cne $sourceManifest.TreeSha256 -or
            $currentManifest.TreeSha256 -cne $sourceManifest.TreeSha256 -or
            $destinationManifest.FileCount -ne $sourceManifest.FileCount) {
            throw '归档文件集合或源文件在复制期间发生变化。'
        }
        $finishedAt = [DateTimeOffset]::Now
        # Q-275：最后创建同级完成标记，无删除身份不执行目录 rename。
        $marker = [ordered]@{ schemaVersion=1; kind='ARCHIVED_FILES'; year=$yearNumber
            finishedAt=$finishedAt.ToUniversalTime().ToString('o'); fileCount=$sourceManifest.FileCount
            sizeBytes=$sourceBytes; treeSha256=$sourceManifest.TreeSha256 }
        $markerBytes = [Text.Encoding]::UTF8.GetBytes((ConvertTo-Json $marker -Compress))
        $markerStream = New-Object IO.FileStream($markerPath,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        try { $markerStream.Write($markerBytes,0,$markerBytes.Length); $markerStream.Flush($true) }
        finally { $markerStream.Dispose() }
        $statusPath = Write-EamBackupStatus -StatusDirectory $statusRoot.FullName -Kind 'FILES' -StartedAt $startedAt -FinishedAt $finishedAt -Succeeded $true -SizeBytes $sourceBytes -TargetId $targetId
        return [pscustomobject]@{
            Year = $yearNumber
            CopiedBytes = $sourceBytes
            Destination = $finalDirectory
            CompletionMarker = $markerPath
            StatusPath = $statusPath
        }
    } catch {
        try {
            $null = Write-EamBackupStatus -StatusDirectory $StatusDirectory -Kind 'FILES' -StartedAt $startedAt -Succeeded $false -SizeBytes $null -TargetId $targetId
        } catch {
            # 状态目录不可用时不泄露异常正文，调用方仍通过非零结果识别失败。
        }
        throw [InvalidOperationException]::new('归档文件一次性备份失败；请检查受控状态文件。')
    }
}
Export-ModuleMember -Function Invoke-EamOnlineFileBackup, Invoke-EamArchivedFileBackup
