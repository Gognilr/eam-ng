$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$modulePath = Join-Path $PSScriptRoot '..\upgrade-package.psm1'
Import-Module -Name $modulePath -Force

$script:assertions = 0
function Assert-True([bool]$Condition, [string]$Message) {
    $script:assertions++
    if (-not $Condition) { throw $Message }
}
function Assert-Throws([scriptblock]$Action, [string]$Message) {
    $script:assertions++
    $threw = $false
    try { & $Action } catch { $threw = $true }
    if (-not $threw) { throw $Message }
}
function Write-ZipMember([System.IO.Compression.ZipArchive]$Archive, [string]$Name, [string]$Text, [int]$ExternalAttributes = 0) {
    $entry = $Archive.CreateEntry($Name, [System.IO.Compression.CompressionLevel]::NoCompression)
    $entry.ExternalAttributes = $ExternalAttributes
    $stream = $entry.Open()
    try {
        $bytes = [Text.Encoding]::UTF8.GetBytes($Text)
        $stream.Write($bytes, 0, $bytes.Length)
    } finally {
        $stream.Dispose()
    }
}
function New-TestPackage([string]$Path, [string]$RootName, [string[]]$MemberNames, [string]$ManifestMode = 'Correct', [int]$LinkMemberIndex = -1, [switch]$WithoutManual) {
    # Q-417：固定Q-398交付清单，合成成员仅用于ZIP结构/摘要测试。
    $manualNames = @(
        'README.md', '01-系统组成与架构图.md', '02-安装.md', '03-日常检查清单.md',
        '04-升级与回滚.md', '05-备份恢复与灾备切换.md', '06-证书管理.md',
        '07-移动终端管理.md', '08-存储卷与年度结转.md', '09-集成配置与故障处理.md',
        '10-模块启停.md', '11-常见故障处理.md', '12-恢复演练记录模板.md'
    )
    if (-not $WithoutManual) {
        foreach ($name in $manualNames) {
            $member = 'docs/运维手册/' + $name
            if ($MemberNames -cnotcontains $member) { $MemberNames += $member }
        }
    }
    $fileStream = New-Object System.IO.FileStream($Path, [IO.FileMode]::CreateNew, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
    $archive = New-Object System.IO.Compression.ZipArchive($fileStream, [IO.Compression.ZipArchiveMode]::Create, $true)
    try {
        $payload = [ordered]@{}
        for ($index = 0; $index -lt $MemberNames.Count; $index++) {
            $relative = $MemberNames[$index]
            $content = 'synthetic:' + $relative
            $payload[$relative] = $content
            $name = $RootName + '/' + $relative
            $attributes = if ($index -eq $LinkMemberIndex) { 0xA000 -shl 16 } else { 0 }
            Write-ZipMember -Archive $archive -Name $name -Text $content -ExternalAttributes $attributes
        }

        $listed = @($payload.Keys)
        if ($ManifestMode -eq 'OmitLast') { $listed = @($listed | Select-Object -First ($listed.Count - 1)) }
        $lines = @(
            foreach ($relative in $listed) {
                $bytes = [Text.Encoding]::UTF8.GetBytes([string]$payload[$relative])
                $sha = Get-BytesSha256 $bytes
                "$sha  $relative"
            }
        )
        if ($ManifestMode -eq 'Duplicate') { $lines += $lines[0] }
        if ($ManifestMode -eq 'UnsafePath') {
            $sha = '0' * 64
            $lines = @("$sha  ..\outside.txt")
        }
        if ($ManifestMode -eq 'BadFormat') { $lines = @('not-a-checksum-line') }
        if ($ManifestMode -eq 'WrongHash') { $lines[0] = ('0' * 64) + $lines[0].Substring(64) }
        if ($ManifestMode -eq 'Missing') { return }
        Write-ZipMember -Archive $archive -Name ($RootName + '/checksums.sha256') -Text (($lines -join "`n") + "`n")
    } finally {
        $archive.Dispose()
        $fileStream.Dispose()
    }
}
function Get-ZipSha256([string]$Path) {
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash
}
function Get-BytesSha256([byte[]]$Bytes) {
    $sha = [Security.Cryptography.SHA256]::Create()
    try { return ([BitConverter]::ToString($sha.ComputeHash($Bytes))).Replace('-', '').ToLowerInvariant() }
    finally { $sha.Dispose() }
}
function New-StagingRoot([string]$Parent, [string]$Name) {
    $path = Join-Path $Parent $Name
    New-Item -ItemType Directory -Path $path | Out-Null
    return $path
}

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$tempBase = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\') + '\'
$tempRoot = Join-Path $tempBase ('eam wp118 upgrade package-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null

try {
    $rootName = 'eam-1.2.3'
    $validPath = Join-Path $tempRoot 'valid release.zip'
    New-TestPackage -Path $validPath -RootName $rootName -MemberNames @('app/eam.jar', 'app/web/index.html', 'release-notes.md', 'VERSIONS.md')
    $validExpected = Get-ZipSha256 $validPath
    $stage = New-StagingRoot $tempRoot 'stage-valid'
    $result = Expand-EamVerifiedReleasePackage -PackagePath $validPath -StagingDirectory $stage -ExpectedSha256 $validExpected
    Assert-True ([IO.Directory]::Exists($result.RootPath)) 'A valid release package must be extracted to a new staging root'
    Assert-True ($result.RootPath.StartsWith($stage + '\', [StringComparison]::OrdinalIgnoreCase)) 'Extracted release must remain inside the caller staging directory'
    Assert-True ([IO.File]::ReadAllText((Join-Path $result.RootPath 'app/eam.jar')) -eq 'synthetic:app/eam.jar') 'Verified payload must be available at its package-relative path'
    Assert-True ($result.ReleaseName -eq $rootName) 'The staged package must report the single release root'

    $missingManual = Join-Path $tempRoot 'missing-manual.zip'
    New-TestPackage -Path $missingManual -RootName $rootName -MemberNames @('app/eam.jar', 'app/web/index.html', 'release-notes.md', 'VERSIONS.md') -WithoutManual
    $missingManualStage = New-StagingRoot $tempRoot 'stage-missing-manual'
    Assert-Throws { Expand-EamVerifiedReleasePackage -PackagePath $missingManual -StagingDirectory $missingManualStage -ExpectedSha256 (Get-ZipSha256 $missingManual) } 'A package missing the required operating manual must be rejected'
    Assert-True (@(Get-ChildItem -LiteralPath $missingManualStage -Force).Count -eq 0) 'A package missing the manual must not publish an extracted release'

    $before = @(Get-ChildItem -LiteralPath $stage -Force).Count
    Assert-Throws { Expand-EamVerifiedReleasePackage -PackagePath $validPath -StagingDirectory $stage -ExpectedSha256 '' } 'A missing trusted external SHA-256 must be rejected'
    Assert-Throws { Expand-EamVerifiedReleasePackage -PackagePath $validPath -StagingDirectory $stage -ExpectedSha256 'not-a-sha256' } 'A malformed trusted external SHA-256 must be rejected'
    Assert-True (@(Get-ChildItem -LiteralPath $stage -Force).Count -eq $before) 'Invalid external digests must be rejected before extraction'

    $wrongExpectedStage = New-StagingRoot $tempRoot 'stage-wrong-expected'
    Assert-Throws { Expand-EamVerifiedReleasePackage -PackagePath $validPath -StagingDirectory $wrongExpectedStage -ExpectedSha256 ('0' * 64) } 'A ZIP that does not match the external trusted SHA-256 must be rejected'
    Assert-True (@(Get-ChildItem -LiteralPath $wrongExpectedStage -Force).Count -eq 0) 'An external hash mismatch must occur before extraction'

    foreach ($mode in @('Missing', 'BadFormat', 'WrongHash', 'OmitLast', 'Duplicate', 'UnsafePath')) {
        $path = Join-Path $tempRoot ('invalid-manifest-' + $mode + '.zip')
        New-TestPackage -Path $path -RootName $rootName -MemberNames @('app/eam.jar', 'release-notes.md') -ManifestMode $mode
        $target = New-StagingRoot $tempRoot ('stage-manifest-' + $mode)
        Assert-Throws { Expand-EamVerifiedReleasePackage -PackagePath $path -StagingDirectory $target -ExpectedSha256 (Get-ZipSha256 $path) } ('An invalid internal checksum manifest must be rejected: ' + $mode)
        Assert-True (@(Get-ChildItem -LiteralPath $target -Force).Count -eq 0) ('Invalid manifest must not publish an extracted release: ' + $mode)
    }

    $unsafeMembers = @(
        @{ Name = 'eam-1.2.3/../escape.txt'; Label = 'parent traversal' },
        @{ Name = 'eam-1.2.3/C:/escape.txt'; Label = 'drive path' },
        @{ Name = 'eam-1.2.3/app/file.txt:stream'; Label = 'alternate data stream' },
        @{ Name = 'eam-1.2.3\app\file.txt'; Label = 'backslash path' },
        @{ Name = 'eam-1.2.3/app/NUL.txt'; Label = 'reserved Windows name' },
        @{ Name = 'other-root/app/file.txt'; Label = 'unknown root directory' },
        @{ Name = 'eam-1.2.3/app/file.txt'; Label = 'case-insensitive duplicate' }
    )
    foreach ($unsafe in $unsafeMembers) {
        $path = Join-Path $tempRoot ('unsafe-member-' + ($unsafe.Label -replace '[^a-zA-Z0-9]+', '-') + '.zip')
        $fileStream = New-Object System.IO.FileStream($path, [IO.FileMode]::CreateNew, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
        $archive = New-Object System.IO.Compression.ZipArchive($fileStream, [IO.Compression.ZipArchiveMode]::Create, $true)
        try {
            Write-ZipMember -Archive $archive -Name ($rootName + '/checksums.sha256') -Text ((('0' * 64) + '  app/file.txt') + "`n")
            Write-ZipMember -Archive $archive -Name $unsafe.Name -Text 'synthetic hostile entry'
            if ($unsafe.Label -eq 'case-insensitive duplicate') { Write-ZipMember -Archive $archive -Name 'eam-1.2.3/APP/FILE.TXT' -Text 'duplicate path' }
        } finally { $archive.Dispose(); $fileStream.Dispose() }
        $target = New-StagingRoot $tempRoot ('stage-unsafe-' + ($unsafe.Label -replace '[^a-zA-Z0-9]+', '-'))
        Assert-Throws { Expand-EamVerifiedReleasePackage -PackagePath $path -StagingDirectory $target -ExpectedSha256 (Get-ZipSha256 $path) } ('Unsafe archive member must be rejected: ' + $unsafe.Label)
        Assert-True (@(Get-ChildItem -LiteralPath $target -Force).Count -eq 0) ('Unsafe archive must be rejected before extraction: ' + $unsafe.Label)
    }

    $linkPath = Join-Path $tempRoot 'link-entry.zip'
    New-TestPackage -Path $linkPath -RootName $rootName -MemberNames @('app/eam.jar') -LinkMemberIndex 0
    $linkStage = New-StagingRoot $tempRoot 'stage-link'
    Assert-Throws { Expand-EamVerifiedReleasePackage -PackagePath $linkPath -StagingDirectory $linkStage -ExpectedSha256 (Get-ZipSha256 $linkPath) } 'A ZIP symbolic-link member must be rejected'
    Assert-True (@(Get-ChildItem -LiteralPath $linkStage -Force).Count -eq 0) 'A ZIP symbolic link must not be extracted'

    Write-Output ('PASS: upgrade package integrity contract (' + $script:assertions + ' assertions)')
} finally {
    $tempFull = [IO.Path]::GetFullPath($tempRoot)
    if ($tempFull.StartsWith($tempBase, [StringComparison]::OrdinalIgnoreCase) -and $tempFull -ne $tempBase.TrimEnd('\')) {
        Remove-Item -LiteralPath $tempFull -Recurse -Force
    } else {
        throw 'Test directory is outside the system temp directory; refusing cleanup.'
    }
}
