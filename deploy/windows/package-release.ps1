[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$RepositoryRoot,
      [Parameter(Mandatory=$true)][string]$JarPath,
      [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$JarSha256,
      [Parameter(Mandatory=$true)][string]$WebDirectory,
      [Parameter(Mandatory=$true)][string]$ApkPath,
      [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}$')][string]$ApkSha256,
      [Parameter(Mandatory=$true)][string]$ReleaseNotesPath,
      [Parameter(Mandatory=$true)][string]$OutputDirectory,
      [string]$ExpectedVersion,
      [ValidatePattern('^\d+\.\d+\.\d+$')][string]$MinimumAppVersion)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'upgrade-package.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force

function Get-OrdinaryLocalItem([string]$Path) {
    if($Path -notmatch '^[A-Za-z]:\\') { throw '组包输入和输出必须为本机绝对路径。' }
    $item=Assert-EamOrdinaryPath -Path $Path
    $prefix=[IO.Path]::GetPathRoot($item.FullName)
    if((New-Object IO.DriveInfo($prefix)).DriveType -ne [IO.DriveType]::Fixed) { throw '组包不读取网络盘。' }
    return $item
}
function Get-OrdinaryTree([IO.DirectoryInfo]$Directory) {
    return @(Get-EamOrdinaryTree -Path $Directory.FullName | Where-Object { -not $_.PSIsContainer })
}
$members=New-Object 'Collections.Generic.Dictionary[string,object]' ([StringComparer]::OrdinalIgnoreCase)
$destinationNames=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
$totalBytes=[long]0
function Assert-PackageRelativePath([string]$Relative) {
    if(-not $Relative -or $Relative.Length -gt 32767 -or $Relative -match '[\x00-\x1f\x7f\\:<>"|?*]' -or $Relative.StartsWith('/')) { throw '发布成员路径无效。' }
    foreach($part in $Relative.Split('/')) {
        if(-not $part -or $part.Length -gt 255 -or $part -in @('.','..') -or $part.EndsWith('.') -or $part.EndsWith(' ') -or
            $part -match '^(?i:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\..*)?$') { throw '发布成员名称无效。' }
    }
}
function Add-PackageDestinationName([string]$Relative) {
    Assert-PackageRelativePath $Relative
    if($destinationNames.Contains($Relative)) { throw '发布文件与已有文件或目录冲突。' }
    $null=$destinationNames.Add($Relative)
    $parent=$Relative
    while($parent.Contains('/')) {
        $parent=$parent.Substring(0,$parent.LastIndexOf('/'))
        if($members.ContainsKey($parent)) { throw '发布成员父路径已是文件。' }
        $null=$destinationNames.Add($parent)
    }
    # 包根也计入目的路径。
    if($destinationNames.Count -gt 99999) { throw '发布目的路径含隐含目录超过100000项。' }
}
function Get-PackageFileSnapshot([string]$Path,[switch]$Archive) {
    $file=Get-OrdinaryLocalItem $Path
    if($file.PSIsContainer) { throw '组包摘要源必须是普通文件。' }
    $input=[IO.File]::Open($file.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
    $sha=$null; $buffer=$null
    try {
        $length=[long]$input.Length
        if($length -lt 0 -or (-not $Archive -and $length -gt 1073741824)) { throw '组包摘要源超过成员预算。' }
        $sha=[Security.Cryptography.SHA256]::Create()
        $buffer=New-Object byte[] 65536
        $bytes=[long]0
        while(($read=$input.Read($buffer,0,$buffer.Length)) -gt 0) {
            if($read -gt $length-$bytes) { throw '摘要读取期间源文件增长。' }
            $bytes+=$read
            $null=$sha.TransformBlock($buffer,0,$read,$buffer,0)
        }
        if($bytes -ne $length -or $input.Length -ne $length -or $input.Position -ne $length) { throw '摘要读取期间源文件长度变化。' }
        $null=$sha.TransformFinalBlock([byte[]]@(),0,0)
        return [pscustomobject]@{Source=$file.FullName;Length=$length;Sha256=([BitConverter]::ToString($sha.Hash)).Replace('-','').ToLowerInvariant()}
    } finally {
        try { if($null -ne $sha) { $sha.Dispose() } }
        finally { try { $input.Dispose() } finally { if($null -ne $buffer) { [Array]::Clear($buffer,0,$buffer.Length) } } }
    }
}
function Add-MemberFile([IO.FileInfo]$File,[string]$Relative) {
    if($members.Count -ge 99997) { throw '发布成员超过技术上限。' }
    Add-PackageDestinationName $Relative
    $snapshot=Get-PackageFileSnapshot $File.FullName
    if($snapshot.Length -gt 4294967296-$script:totalBytes) { throw '发布输入总量超过4GiB。' }
    $script:totalBytes+=$snapshot.Length
    $members.Add($Relative,$snapshot)
}
function Write-PackageMemberBytes([object]$Plan,[IO.Stream]$Output,[hashtable]$Budget) {
    $file=Get-OrdinaryLocalItem $Plan.Source
    if($file.PSIsContainer) { throw '组包写入期间源文件类型改变。' }
    $input=[IO.File]::Open($file.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
    $sha=$null; $buffer=$null
    try {
        if($input.Length -ne $Plan.Length) { throw '组包源长度与快照不符。' }
        $sha=[Security.Cryptography.SHA256]::Create()
        $buffer=New-Object byte[] 65536
        $bytes=[long]0
        while(($read=$input.Read($buffer,0,$buffer.Length)) -gt 0) {
            if($read -gt $Plan.Length-$bytes -or $read -gt 1073741824-$bytes -or $read -gt 4294967296-$Budget.TotalBytes) { throw '实际组包写入超过快照或预算。' }
            $bytes+=$read; $Budget.TotalBytes+=$read
            $null=$sha.TransformBlock($buffer,0,$read,$buffer,0)
            $Output.Write($buffer,0,$read)
        }
        if($bytes -ne $Plan.Length -or $input.Position -ne $Plan.Length -or $input.Length -ne $Plan.Length) { throw '实际组包输入不完整或长度改变。' }
        $null=$sha.TransformFinalBlock([byte[]]@(),0,0)
        if(([BitConverter]::ToString($sha.Hash)).Replace('-','').ToLowerInvariant() -cne $Plan.Sha256) { throw '实际组包输入摘要与快照不符。' }
    } finally {
        try { if($null -ne $sha) { $sha.Dispose() } }
        finally { try { $input.Dispose() } finally { if($null -ne $buffer) { [Array]::Clear($buffer,0,$buffer.Length) } } }
    }
}
function Ensure-PackageParent([string]$Root,[string]$Relative) {
    $current=$Root
    $parts=$Relative.Split('/')
    for($index=0;$index -lt $parts.Length-1;$index++) {
        $current=Join-Path $current $parts[$index]
        if(Test-Path -LiteralPath $current -ErrorAction Stop) {
            $directory=Get-OrdinaryLocalItem $current
            if(-not $directory.PSIsContainer) { throw '组包父目录被文件占用。' }
        } else { $null=New-EamExclusiveDirectory -Path $current }
    }
}
function Write-NewUtf8([string]$Path,[string]$Content,[long]$MaximumBytes=1048576) {
    $encoding=New-Object Text.UTF8Encoding($false,$true)
    $size=$encoding.GetByteCount($Content)
    if($size -gt $MaximumBytes) { throw '生成元数据超过接收预算。' }
    $null=Get-OrdinaryLocalItem ([IO.Path]::GetDirectoryName($Path))
    $stream=[IO.File]::Open($Path,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
    $bytes=$null
    try { $bytes=$encoding.GetBytes($Content); $stream.Write($bytes,0,$bytes.Length); $stream.Flush($true) }
    finally { try { $stream.Dispose() } finally { if($null -ne $bytes) { [Array]::Clear($bytes,0,$bytes.Length) } } }
}
try {
    # 规格：08 4.1 / Q-287；只组装明确的真实构建输入，不构建、不执行、不联网。
    $repo=Get-OrdinaryLocalItem $RepositoryRoot
    $output=Get-OrdinaryLocalItem $OutputDirectory
    $web=Get-OrdinaryLocalItem $WebDirectory
    $jar=Get-OrdinaryLocalItem $JarPath
    $apk=Get-OrdinaryLocalItem $ApkPath
    $notes=Get-OrdinaryLocalItem $ReleaseNotesPath
    if(-not $repo.PSIsContainer -or -not $output.PSIsContainer -or -not $web.PSIsContainer -or
        $jar.PSIsContainer -or $apk.PSIsContainer -or $notes.PSIsContainer -or $apk.Length -le 0 -or
        $notes.Length -le 0 -or $notes.Extension -ine '.md' -or
        (Join-Path $repo.FullName 'deploy\windows') -ine $PSScriptRoot) { throw '组包输入与执行源码不匹配或材料缺失。' }
    foreach($inputPath in @($jar.FullName,$apk.FullName,$notes.FullName,$web.FullName)) {
        $inputPrefix=$inputPath.TrimEnd('\')+'\'; $outputPrefix=$output.FullName.TrimEnd('\')+'\'
        if($inputPrefix.StartsWith($outputPrefix,[StringComparison]::OrdinalIgnoreCase) -or
            $outputPrefix.StartsWith($inputPrefix,[StringComparison]::OrdinalIgnoreCase)) { throw '输入与输出不得互相包含。' }
    }
    if($jar.Length -le 0 -or $jar.Length -gt 1073741824 -or $apk.Length -gt 1073741824 -or $notes.Length -gt 1073741824) { throw '组包输入文件为空或超过1GiB。' }
    $jarSnapshot=Get-PackageFileSnapshot $jar.FullName
    $apkSnapshot=Get-PackageFileSnapshot $apk.FullName
    if($jarSnapshot.Sha256 -ine $JarSha256 -or $apkSnapshot.Sha256 -ine $ApkSha256) { throw 'JAR或APK外部摘要不匹配。' }
    $manifest=Get-EamJarReleaseManifest -JarPath $jar.FullName
    if($manifest.jarSha256 -ine $JarSha256) { throw '首次JAR清单摘要与外部受信摘要不符。' }
    $version=$manifest.artifactVersion
    if($ExpectedVersion -and $version -cne $ExpectedVersion) { throw '同JAR版本与本次发布意图不匹配。' }
    if($version.Length -gt 64 -or $version -notmatch '^\d+\.\d+\.\d+(?:-[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?(?:\+[0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*)?$') { throw 'JAR发布版本不符合安全命名格式。' }
    Initialize-EamDeploymentJsonReader
    $apkInput=Get-OrdinaryLocalItem $apk.FullName
    if($apkInput.PSIsContainer) { throw 'APK解析源必须是普通文件。' }
    $apkStream=[IO.File]::Open($apkInput.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
    $apkArchive=$null
    try {
        $apkLength=[long]$apkStream.Length
        $initialApkHash=[Eam.Deployment.ReleaseArtifactReader]::HashArtifact($apkStream,$apkLength)
        if($initialApkHash -ine $ApkSha256 -or $initialApkHash -cne $apkSnapshot.Sha256) { throw 'APK解析输入与受信摘要或初始快照不符。' }
        $apkPreflightCount=[Eam.Deployment.ZipDirectoryPreflight]::Validate($apkStream)
        $apkArchive=New-Object IO.Compression.ZipArchive($apkStream,[IO.Compression.ZipArchiveMode]::Read,$true)
        if($apkArchive.Entries.Count -ne $apkPreflightCount -or $apkArchive.Entries.Count -gt 100000) { throw 'APK框架条目与预检不符或超过上限。' }
        foreach($name in @('AndroidManifest.xml','classes.dex')) {
            $entries=@($apkArchive.Entries | Where-Object { $_.FullName -ceq $name })
            if($entries.Count -ne 1 -or $entries[0].Length -le 0) { throw 'APK结构缺失或重复；不得使用占位制品。' }
        }
        if([Eam.Deployment.ReleaseArtifactReader]::HashArtifact($apkStream,$apkLength) -cne $initialApkHash) { throw 'APK解析期间输入摘要改变。' }
    } finally { try { if($null -ne $apkArchive) { $apkArchive.Dispose() } } finally { $apkStream.Dispose() } }
    Add-MemberFile $jar 'app/eam.jar'
    Add-MemberFile $apk ('apk/eam-'+$version+'.apk')
    Add-MemberFile $notes 'release-notes.md'
    Add-MemberFile (Get-OrdinaryLocalItem (Join-Path $repo.FullName 'VERSIONS.md')) 'VERSIONS.md'
    $webFiles=@(Get-OrdinaryTree $web)
    if(-not ($webFiles | Where-Object { $_.Length -gt 0 -and $_.FullName -ieq (Join-Path $web.FullName 'index.html') }) -or
        -not ($webFiles | Where-Object { $_.Length -gt 0 -and $_.FullName.StartsWith((Join-Path $web.FullName 'assets')+'\',[StringComparison]::OrdinalIgnoreCase) })) { throw 'Web构建资源缺失。' }
    foreach($file in $webFiles) { Add-MemberFile $file ('app/web/'+$file.FullName.Substring($web.FullName.Length+1).Replace('\','/')) }
    foreach($directory in @('windows','postgres')) {
        $deployRoot=Get-OrdinaryLocalItem (Join-Path $repo.FullName ('deploy\'+$directory))
        foreach($file in @(Get-OrdinaryTree $deployRoot)) {
            $relative=$file.FullName.Substring($deployRoot.FullName.Length+1).Replace('\','/')
            $allowed=if($directory -eq 'windows') {
                $relative -match '^[A-Za-z0-9-]+\.(ps1|psm1)$' -or
                $relative -ceq 'PgBackupManifestReader.cs' -or
                $relative -in @('caddy/internal.Caddyfile','caddy/dmz.Caddyfile','caddy/host-monitor.Caddyfile','host-monitor-client.yml.sample','tasks/README.md') -or
                $relative -match '^tasks/[A-Za-z0-9-]+\.json\.sample$'
            } else { $relative -in @('initialize-eam.sql','postgresql.conf.sample','pg_hba.conf.sample') }
            if($allowed) { Add-MemberFile $file ('deploy/'+$directory+'/'+$relative) }
        }
    }
    # 规格：08第10节 / Q-398；只交付十二章及索引，不递归打包未知材料。
    $manualRoot=Get-OrdinaryLocalItem (Join-Path $repo.FullName 'docs\运维手册')
    if (-not $manualRoot.PSIsContainer) { throw '运维手册目录缺失或类型错误。' }
    $manualNames=@('README.md','01-系统组成与架构图.md','02-安装.md','03-日常检查清单.md',
        '04-升级与回滚.md','05-备份恢复与灾备切换.md','06-证书管理.md','07-移动终端管理.md',
        '08-存储卷与年度结转.md','09-集成配置与故障处理.md','10-模块启停.md',
        '11-常见故障处理.md','12-恢复演练记录模板.md')
    foreach ($name in $manualNames) {
        $manual=Get-OrdinaryLocalItem (Join-Path $manualRoot.FullName $name)
        if ($manual.PSIsContainer -or $manual.Length -le 0 -or $manual.Length -gt 1048576) {
            throw '必需运维手册不是非空有界普通文件。'
        }
        $relative='docs/运维手册/'+$name
        Add-MemberFile $manual $relative
        if ($members[$relative].Length -le 0 -or $members[$relative].Length -gt 1048576) {
            throw '运维手册实际快照超出预算。'
        }
    }
    if($members['app/eam.jar'].Length -le 0 -or $members['apk/eam-'+$version+'.apk'].Length -le 0 -or
        $members['release-notes.md'].Length -le 0 -or -not $members.ContainsKey('app/web/index.html') -or
        $members['app/web/index.html'].Length -le 0 -or
        $members['app/eam.jar'].Sha256 -ine $JarSha256 -or $members['apk/eam-'+$version+'.apk'].Sha256 -ine $ApkSha256) { throw '预检快照缺少非空必需材料或JAR/APK已变更。' }
    $hasWebAsset=$false
    foreach($relative in $members.Keys) {
        if($relative.StartsWith('app/web/assets/',[StringComparison]::OrdinalIgnoreCase) -and $members[$relative].Length -gt 0) { $hasWebAsset=$true; break }
    }
    if(-not $hasWebAsset) { throw '预检快照缺少非空Web资产。' }
    Add-PackageDestinationName 'release-inventory.json'
    Add-PackageDestinationName 'release-manifest.json'
    Add-PackageDestinationName 'checksums.sha256'
    foreach($relative in $members.Keys) { Assert-PackageRelativePath ('eam-'+$version+'/'+$relative) }
    $zipPath=Join-Path $output.FullName ('eam-'+$version+'.zip')
    $hashPath=$zipPath+'.sha256'
    if((Test-Path -LiteralPath $zipPath) -or (Test-Path -LiteralPath $hashPath)) { throw '输出发布包或摘要已存在，拒绝覆盖。' }
    $stage=Join-Path $output.FullName ('package-stage-'+[Guid]::NewGuid().ToString('N'))
    $null=New-EamExclusiveDirectory -Path $stage
    $releaseRoot=Join-Path $stage ('eam-'+$version)
    $null=New-EamExclusiveDirectory -Path $releaseRoot
    $copyBudget=@{TotalBytes=[long]0}
    foreach($relative in $members.Keys) {
        $destination=Join-Path $releaseRoot $relative.Replace('/','\')
        Ensure-PackageParent $releaseRoot $relative
        $targetStream=[IO.File]::Open($destination,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        try {
            Write-PackageMemberBytes $members[$relative] $targetStream $copyBudget
            if($targetStream.Length -ne $members[$relative].Length -or $targetStream.Position -ne $members[$relative].Length) { throw '组包暂存输出长度不符。' }
            $targetStream.Flush($true)
        } finally { $targetStream.Dispose() }
        $copiedSnapshot=Get-PackageFileSnapshot $destination
        if($copiedSnapshot.Length -ne $members[$relative].Length -or $copiedSnapshot.Sha256 -cne $members[$relative].Sha256) { throw '组包暂存输出与输入快照不符。' }
    }
    if($copyBudget.TotalBytes -ne $totalBytes) { throw '暂存实际总量与预检快照不符。' }
    $actual=Get-EamJarReleaseManifest -JarPath (Join-Path $releaseRoot 'app\eam.jar')
    if($actual.jarSha256 -ine $JarSha256 -or $actual.artifactVersion -cne $version -or $actual.buildId -cne $manifest.buildId) { throw '暂存JAR清单身份与外部摘要或首次构建身份不符。' }
    $actual | Add-Member -NotePropertyName minimumAppVersion -NotePropertyValue $(if($MinimumAppVersion) { $MinimumAppVersion } else { $null })
    $manifestPath=Join-Path $releaseRoot 'release-manifest.json'
    Write-NewUtf8 $manifestPath (ConvertTo-Json $actual -Depth 8) ([Math]::Min(1048576L,4294967296-$copyBudget.TotalBytes))
    $manifestSnapshot=Get-PackageFileSnapshot $manifestPath
    $copyBudget.TotalBytes+=$manifestSnapshot.Length
    $null=New-EamReleaseInventory -ReleaseRoot $releaseRoot -Manifest $actual -MaximumBytes (4294967296L-$copyBudget.TotalBytes)
    $inventorySnapshot=Get-PackageFileSnapshot (Join-Path $releaseRoot 'release-inventory.json')
    $copyBudget.TotalBytes+=$inventorySnapshot.Length
    $zipPlans=New-Object 'Collections.Generic.Dictionary[string,object]' ([StringComparer]::Ordinal)
    foreach($relative in $members.Keys) {
        $plan=$members[$relative]
        $zipPlans.Add($relative,[pscustomobject]@{Source=(Join-Path $releaseRoot $relative.Replace('/','\'));Length=$plan.Length;Sha256=$plan.Sha256})
    }
    $zipPlans.Add('release-manifest.json',$manifestSnapshot)
    $zipPlans.Add('release-inventory.json',$inventorySnapshot)
    $checksumsPath=Join-Path $releaseRoot 'checksums.sha256'
    $checksumStream=[IO.File]::Open($checksumsPath,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
    $encoding=New-Object Text.UTF8Encoding($false,$true)
    $checksumBytes=[long]0
    try {
        foreach($relative in $zipPlans.Keys | Sort-Object) {
            $line=$encoding.GetBytes($zipPlans[$relative].Sha256+'  '+$relative+"`n")
            try {
                if($line.Length -gt 1073741824-$checksumBytes -or $line.Length -gt 4294967296-$copyBudget.TotalBytes) { throw '生成摘要清单超过成员或总量预算。' }
                $checksumBytes+=$line.Length; $copyBudget.TotalBytes+=$line.Length
                $checksumStream.Write($line,0,$line.Length)
            } finally { [Array]::Clear($line,0,$line.Length) }
        }
        if($checksumStream.Length -ne $checksumBytes -or $checksumStream.Position -ne $checksumBytes) { throw '摘要清单写入不完整。' }
        $checksumStream.Flush($true)
    } finally { $checksumStream.Dispose() }
    $checksumSnapshot=Get-PackageFileSnapshot $checksumsPath
    if($checksumSnapshot.Length -ne $checksumBytes) { throw '摘要清单长度变更。' }
    $zipPlans.Add('checksums.sha256',$checksumSnapshot)
    $zipStream=[IO.File]::Open($zipPath,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
    try {
        $archive=New-Object IO.Compression.ZipArchive($zipStream,[IO.Compression.ZipArchiveMode]::Create,$true)
        try {
            $zipBudget=@{TotalBytes=[long]0}
            foreach($relative in $zipPlans.Keys | Sort-Object) {
                $name='eam-'+$version+'/'+$relative
                $entry=$archive.CreateEntry($name,[IO.Compression.CompressionLevel]::Optimal)
                $entryStream=$entry.Open()
                try { Write-PackageMemberBytes $zipPlans[$relative] $entryStream $zipBudget }
                finally { $entryStream.Dispose() }
            }
            if($zipBudget.TotalBytes -ne $copyBudget.TotalBytes) { throw 'ZIP实际展开量与暂存快照不符。' }
        } finally { $archive.Dispose() }
        $zipStream.Flush($true)
    } finally { $zipStream.Dispose() }
    $hash=(Get-PackageFileSnapshot -Path $zipPath -Archive).Sha256
    $verified=Expand-EamVerifiedReleasePackage -PackagePath $zipPath -ExpectedSha256 $hash -StagingDirectory $stage
    $null=Get-EamVerifiedReleaseManifest -ReleaseRoot $verified.RootPath
    Write-NewUtf8 $hashPath ($hash+'  '+[IO.Path]::GetFileName($zipPath)+"`n")
    Write-Output ([pscustomobject]@{state='PACKAGE_GENERATED_NOT_ACCEPTED';version=$version;packagePath=$zipPath;sha256=$hash;apkSignatureVerified=$false;apkVersionVerified=$false;installationVerified=$false})
    exit 0
} catch {
    [Console]::Error.WriteLine('离线组包失败；保留输入和所有暂存/部分输出，不计为发布或安装验收。')
    exit 1
}
