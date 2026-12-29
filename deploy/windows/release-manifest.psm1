Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
Import-Module (Join-Path $PSScriptRoot 'ops-session.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force

function Assert-EamReleaseOrdinaryPath {
    param([Parameter(Mandatory = $true)][string]$Path)
    return Assert-EamOrdinaryPath -Path $Path
}

function Get-EamJarReleaseManifest {
    # 规格：08 4.1 / Q-269；只读同一 JAR，不启动应用、不连接数据库。
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$JarPath,
          [Collections.IDictionary]$Inventory)
    $jar = Assert-EamReleaseOrdinaryPath -Path $JarPath
    if ($jar.PSIsContainer) { throw '应用制品必须为普通 JAR。' }
    Initialize-EamDeploymentJsonReader
    if (-not ('Eam.Deployment.FlywayChecksum' -as [type])) {
        Add-Type -TypeDefinition @'
using System;
using System.IO;
using System.Text;
namespace Eam.Deployment {
    public static class FlywayChecksum {
        public static int Calculate(Stream input) {
            uint crc = 0xffffffff;
            bool first = true;
            using (var reader = new StreamReader(input, new UTF8Encoding(false, true), false, 4096, true)) {
                string line;
                while ((line = reader.ReadLine()) != null) {
                    if (first && line.Length > 0 && line[0] == '\ufeff') line = line.Substring(1);
                    first = false;
                    if (line.Contains("${")) throw new InvalidOperationException("迁移包含未定义占位符。");
                    foreach (byte value in Encoding.UTF8.GetBytes(line)) {
                        crc ^= value;
                        for (int i = 0; i < 8; i++) crc = (crc >> 1) ^ ((crc & 1) == 0 ? 0u : 0xedb88320u);
                    }
                }
            }
            return unchecked((int)(crc ^ 0xffffffff));
        }
    }
}
'@
    }
    $jarStream=[IO.File]::Open($jar.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
    $archive=$null
    try {
        $jarLength=[long]$jarStream.Length
        if($jarLength -lt 0 -or $jarLength -gt 1073741824) { throw '应用JAR超过发布成员预算。' }
        $initialJarHash=[Eam.Deployment.ReleaseArtifactReader]::HashJar($jarStream,$jarLength)
        $preflightCount=[Eam.Deployment.ZipDirectoryPreflight]::Validate($jarStream)
        $archive=New-Object IO.Compression.ZipArchive($jarStream,[IO.Compression.ZipArchiveMode]::Read,$true)
        if($archive.Entries.Count -ne $preflightCount) { throw 'JAR框架条目数与原始预检不符。' }
        # Q-269、Q-590：两种打包布局合计只能有一个精确匹配，不按优先级消解歧义。
        $buildEntries = @($archive.Entries | Where-Object {
            [string]::Equals($_.FullName, 'META-INF/build-info.properties', [StringComparison]::Ordinal) -or
            [string]::Equals($_.FullName, 'BOOT-INF/classes/META-INF/build-info.properties', [StringComparison]::Ordinal)
        })
        if ($buildEntries.Count -ne 1 -or $buildEntries[0].Length -gt 65536) { throw 'JAR 构建元数据缺失、重复或超限。' }
        $stream = $buildEntries[0].Open()
        try { $text = [Eam.Deployment.ReleaseArtifactReader]::ReadBuildText($stream,[long]$buildEntries[0].Length) }
        finally { $stream.Dispose() }
        $properties = @{}
        foreach ($line in ($text -split '\r?\n')) {
            if ($line -match '^(build\.[A-Za-z]+)=(.*)$') {
                if ($properties.ContainsKey($matches[1])) { throw '构建属性重复。' }
                $properties[$matches[1]] = $matches[2].Replace('\:', ':')
            }
        }
        if (-not $properties.ContainsKey('build.version') -or -not $properties.ContainsKey('build.time') -or
            $properties['build.version'] -notmatch '^[0-9]+\.[0-9]+\.[0-9]+(?:[-+][A-Za-z0-9.-]+)?$') {
            throw 'JAR 构建身份无效。'
        }
        $time = [DateTimeOffset]::Parse($properties['build.time'], [Globalization.CultureInfo]::InvariantCulture)
        if ($properties['build.time'] -notmatch '^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{3}(?:\d{3}(?:\d{3})?)?)?Z$') {
            throw '构建时间不是规范的 UTC Instant。'
        }
        $versions = New-Object 'Collections.Generic.HashSet[string]'
        $rows = New-Object Collections.Generic.List[object]
        [long]$inventoryBytes = 0
        foreach ($entry in $archive.Entries) {
            if ($null -ne $Inventory -and -not $entry.FullName.EndsWith('/') -and
                $entry.FullName -cmatch '^BOOT-INF/(lib/|classes/(db/seed/|application(?:-prod)?\.yml\z))') {
                $name = $entry.FullName
                if ($name.Length -gt 512 -or $name -match '[\\:\x00-\x1f]|(^|/)\.{1,2}(/|$)|//' -or
                    $Inventory.Contains($name) -or $Inventory.Count -ge 4096 -or
                    $entry.Length -le 0 -or $entry.Length -gt (1073741824L - $inventoryBytes)) {
                    throw '运行依赖或默认配置资源名称、唯一性或大小无效。'
                }
                $inventoryBytes += $entry.Length
                $source = $entry.Open()
                $bounded = $null
                $sha = $null
                try {
                    $bounded = New-Object Eam.Deployment.ReleaseMemberReadStream($source,[long]$entry.Length,[long]1073741824)
                    $sha = [Security.Cryptography.SHA256]::Create()
                    $hash = [BitConverter]::ToString($sha.ComputeHash($bounded)).Replace('-','').ToLowerInvariant()
                    $bounded.CheckComplete()
                    $Inventory.Add($name,[ordered]@{ path=$name; sizeBytes=[long]$entry.Length; sha256=$hash })
                } finally {
                    if ($null -ne $sha) { $sha.Dispose() }
                    if ($null -ne $bounded) { $bounded.Dispose() }
                    $source.Dispose()
                }
            }
            if (-not $entry.FullName.StartsWith('BOOT-INF/classes/db/migration/', [StringComparison]::Ordinal) -or
                $entry.FullName.EndsWith('/')) { continue }
            if ($entry.Name -notmatch '^V([0-9]{12})__(.+)\.sql$' -or $entry.Length -gt 10485760) {
                throw '迁移形式未知或文件超限，拒绝推断 Flyway 清单。'
            }
            $version = $matches[1]
            if (-not $versions.Add($version)) { throw 'JAR 包含重复迁移版本。' }
            $input = $entry.Open()
            $bounded=$null
            try {
                $bounded=New-Object Eam.Deployment.ReleaseMemberReadStream($input,[long]$entry.Length,[long]10485760)
                $checksum = [Eam.Deployment.FlywayChecksum]::Calculate($bounded)
                $bounded.CheckComplete()
            } finally { try { if($null -ne $bounded) { $bounded.Dispose() } } finally { $input.Dispose() } }
            $rows.Add([pscustomobject]@{ version = $version; script = $entry.Name; checksum = $checksum; success = $true })
        }
        if ($rows.Count -eq 0) { throw 'JAR 没有可验收的迁移。' }
        $finalJarHash=[Eam.Deployment.ReleaseArtifactReader]::HashJar($jarStream,$jarLength)
        if($finalJarHash -cne $initialJarHash) { throw 'JAR解析期间输入摘要改变。' }
        return [pscustomobject]@{
            schemaVersion = 1
            artifactVersion = $properties['build.version']
            buildId = $properties['build.time']
            databaseName = 'eam'
            jarSha256 = $finalJarHash
            migrations = @($rows | Sort-Object version)
        }
    } finally { try { if($null -ne $archive) { $archive.Dispose() } } finally { $jarStream.Dispose() } }
}

function Assert-EamDeclaredReleaseManifest {
    param([Parameter(Mandatory=$true)][object]$Manifest)
    # Q-350：既有七字段；错误类型不能靠PowerShell隐式比较证明同版。
    $keys=@('schemaVersion','artifactVersion','buildId','databaseName','jarSha256','migrations','minimumAppVersion')
    if($Manifest -isnot [pscustomobject] -or @($Manifest.PSObject.Properties).Count -ne $keys.Count) { throw '发布清单字段不完整或含未知字段。' }
    foreach($property in $Manifest.PSObject.Properties) {
        if($keys -cnotcontains $property.Name) { throw '发布清单含未知字段。' }
    }
    if($Manifest.schemaVersion -isnot [int] -or $Manifest.schemaVersion -ne 1 -or
        $Manifest.artifactVersion -isnot [string] -or [string]::IsNullOrWhiteSpace($Manifest.artifactVersion) -or
        $Manifest.buildId -isnot [string] -or [string]::IsNullOrWhiteSpace($Manifest.buildId) -or
        $Manifest.databaseName -isnot [string] -or $Manifest.databaseName -cne 'eam' -or
        $Manifest.jarSha256 -isnot [string] -or $Manifest.jarSha256 -cnotmatch '^[0-9a-f]{64}$' -or
        $Manifest.migrations -isnot [Array] -or $Manifest.migrations.Count -eq 0 -or $Manifest.migrations.Count -gt 100000) {
        throw '发布清单根字段实际类型或格式无效。'
    }
    if($null -ne $Manifest.minimumAppVersion -and ($Manifest.minimumAppVersion -isnot [string] -or
        $Manifest.minimumAppVersion.Length -gt 64 -or $Manifest.minimumAppVersion -cnotmatch '^[0-9]+\.[0-9]+\.[0-9]+$')) {
        throw '发布清单最低App版本变更意图无效。'
    }
}
function Assert-EamCatalogArchive {
    param([Parameter(Mandatory=$true)][string]$CatalogRoot,
          [Parameter(Mandatory=$true)][ValidatePattern('^[a-fA-F0-9]{64}\z')][string]$ExpectedSha256)
    $root = Assert-EamReleaseOrdinaryPath -Path $CatalogRoot
    $path = Join-Path $root.FullName ($ExpectedSha256.ToLowerInvariant() + '.zip')
    $file = Assert-EamReleaseOrdinaryPath -Path $path
    if (-not $root.PSIsContainer -or $file.PSIsContainer -or $file.Length -le 0) { throw '缺少目录制品。' }
    $stream = [IO.File]::Open($file.FullName,'Open','Read','Read')
    try {
        $length = $stream.Length
        $digest = Get-FileHash -InputStream $stream -Algorithm SHA256 -ErrorAction Stop
        if ($length -ne $file.Length -or $stream.Position -ne $length -or $length -ne $stream.Length -or
            $digest.Hash -ine $ExpectedSha256) { throw '恢复目录制品与受信包不一致。' }
    } finally { $stream.Dispose() }
}

function Get-EamInventoryText {
    param([Collections.IDictionary]$Inventory,$Manifest)
    [string[]]$names = @($Inventory.Keys)
    [Array]::Sort($names,[StringComparer]::Ordinal)
    if (-not ($names -cmatch '^BOOT-INF/lib/[^/]+\.jar\z') -or
        -not ($names -cmatch '^BOOT-INF/classes/db/seed/default/.+\.json\z') -or
        $names -cnotcontains 'BOOT-INF/classes/application.yml' -or
        $names -cnotcontains 'BOOT-INF/classes/application-prod.yml') {
        throw '应用制品缺少运行库、生产配置或默认包。'
    }
    $body = [ordered]@{
        schemaVersion=1
        artifactVersion=$Manifest.artifactVersion
        buildId=$Manifest.buildId
        jarSha256=$Manifest.jarSha256
        resources=@(foreach ($name in $names) { $Inventory[$name] })
    }
    return ConvertTo-Json -InputObject $body -Depth 5 -Compress -ErrorAction Stop
}

function New-EamReleaseInventory {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$ReleaseRoot,
          [Parameter(Mandatory=$true)]$Manifest,
          [long]$MaximumBytes=1048576)
    $root = Assert-EamReleaseOrdinaryPath -Path $ReleaseRoot
    $resources = @{}
    $actual = Get-EamJarReleaseManifest -JarPath (Join-Path $root.FullName 'app\eam.jar') -Inventory $resources
    if ($actual.jarSha256 -cne $Manifest.jarSha256 -or $actual.buildId -cne $Manifest.buildId -or
        $actual.artifactVersion -cne $Manifest.artifactVersion) { throw '应用制品身份已改变。' }
    $text = Get-EamInventoryText -Inventory $resources -Manifest $actual
    $target = Join-Path $root.FullName 'release-inventory.json'
    $bytes = (New-Object Text.UTF8Encoding($false,$true)).GetBytes($text)
    if ($bytes.Length -gt $MaximumBytes -or $bytes.Length -gt 1048576) { throw '依赖清单超出预算。' }
    $null = Assert-EamReleaseOrdinaryPath -Path $root.FullName
    $stream = [IO.File]::Open($target,'CreateNew','Write','None')
    try { $stream.Write($bytes,0,$bytes.Length); $stream.Flush($true) }
    finally { $stream.Dispose() }
    $check = Read-EamOrdinaryMetadataSnapshot -Path $target -MaximumBytes 1048576
    if ($check.Length -ne $bytes.Length -or -not [string]::Equals($check.Text,$text,[StringComparison]::Ordinal)) {
        throw '依赖清单写入与回读不一致。'
    }
    return $text
}

function Get-EamVerifiedReleaseManifest {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$ReleaseRoot)
    $root = Assert-EamReleaseOrdinaryPath -Path $ReleaseRoot
    if (-not $root.PSIsContainer) { throw '发布根目录无效。' }
    $file = Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'release-manifest.json')
    if ($file.PSIsContainer -or $file.Length -gt 1048576) { throw '发布清单无效。' }
    $snapshot=Read-EamOrdinaryMetadataSnapshot -Path $file.FullName -MaximumBytes 1048576
    if(-not $snapshot.Text.TrimStart().StartsWith('{')) { throw '发布清单JSON根必须为对象。' }
    $declared=ConvertFrom-EamMetadataJsonObject -Text $snapshot.Text
    Assert-EamDeclaredReleaseManifest -Manifest $declared
    $resources = @{}
    $actual = Get-EamJarReleaseManifest -JarPath (Join-Path $root.FullName 'app\eam.jar') -Inventory $resources
    $inventory = Read-EamOrdinaryMetadataSnapshot -Path (Join-Path $root.FullName 'release-inventory.json') -MaximumBytes 1048576
    $expected = Get-EamInventoryText -Inventory $resources -Manifest $actual
    if (-not [string]::Equals($inventory.Text,$expected,[StringComparison]::Ordinal) -or
        $inventory.Length -ne [Text.Encoding]::UTF8.GetByteCount($expected)) {
        throw '依赖或配置清单与同包 JAR 不一致。'
    }
    if ($declared.schemaVersion -ne 1 -or $declared.databaseName -cne 'eam' -or
        $declared.artifactVersion -cne $actual.artifactVersion -or $declared.buildId -cne $actual.buildId -or
        $declared.jarSha256 -cne $actual.jarSha256) { throw '发布清单与同一 JAR 不一致。' }
    Assert-EamMigrationRows -ExpectedRows @($actual.migrations) -ActualRows @($declared.migrations)
    $expectedRows = ConvertTo-Json -InputObject @($actual.migrations) -Depth 4 -Compress
    $declaredRows = ConvertTo-Json -InputObject @($declared.migrations) -Depth 4 -Compress
    if ($expectedRows -cne $declaredRows) { throw '发布清单迁移集合与 JAR 不一致。' }
    $actual | Add-Member -NotePropertyName minimumAppVersion -NotePropertyValue $declared.minimumAppVersion
    return $actual
}

function Assert-EamWebRelease {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][object]$Session,
          [Parameter(Mandatory = $true)][string]$ReleaseRoot)
    $webRoot = Assert-EamReleaseOrdinaryPath -Path (Join-Path $ReleaseRoot 'app\web')
    $index = Assert-EamReleaseOrdinaryPath -Path (Join-Path $webRoot.FullName 'index.html')
    if (-not $webRoot.PSIsContainer -or $index.PSIsContainer) { throw '发布 Web 根或 index 类型无效。' }
    # Q-298：完整普通路径盘点及全部摘要预检成功后才进行静态资源网络验收。
    $assets = @(Get-EamOrdinaryTree -Path (Join-Path $webRoot.FullName 'assets'))
    if ($assets.Count -ge 100000) { throw 'Web 资源盘点含 index 超过100000项。' }
    $files = @($index) + @($assets | Where-Object { -not $_.PSIsContainer })
    if ($files.Count -lt 2) { throw '发布 Web 静态资源缺失。' }
    $snapshots = New-Object 'Collections.Generic.List[object]'
    $totalBytes = [long]0
    foreach ($file in $files) {
        $ordinary = Assert-EamReleaseOrdinaryPath -Path $file.FullName
        if ($ordinary.PSIsContainer) { throw '静态资源类型已改变。' }
        $input = $null
        $sha = $null
        try {
            $input = New-Object IO.FileStream($ordinary.FullName, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::Read)
            $length = $input.Length
            if ($length -gt 67108864 -or $totalBytes -gt (4294967296 - $length)) {
                throw '发布 Web 静态资源超出完整 HTTPS 验收界限，拒绝部分验收。'
            }
            $sha = [Security.Cryptography.SHA256]::Create()
            $hash = ([BitConverter]::ToString($sha.ComputeHash($input))).Replace('-', '').ToLowerInvariant()
            if ($input.Length -ne $length -or $input.Position -ne $length) { throw '静态资源预检期间长度改变。' }
            $totalBytes += $length
            $snapshots.Add([pscustomobject]@{ FullName = $ordinary.FullName; Length = $length; Sha256 = $hash })
        } finally {
            if ($null -ne $sha) { $sha.Dispose() }
            if ($null -ne $input) { $input.Dispose() }
        }
    }
    foreach ($file in $snapshots) {
        $relative = $file.FullName.Substring($webRoot.FullName.Length + 1).Replace('\', '/')
        $urlPath = '/' + (($relative -split '/' | ForEach-Object { [Uri]::EscapeDataString($_) }) -join '/')
        $reply = Invoke-EamHttpsRequest -Uri (New-Object Uri($Session.BaseUri, $urlPath)) -MaximumBytes 67108864
        try {
            if ($reply.Status -ne 200 -or $reply.Bytes.LongLength -ne $file.Length) { throw 'Caddy HTTPS 静态资源状态或长度不匹配。' }
            $sha = [Security.Cryptography.SHA256]::Create()
            try { $actualHash = ([BitConverter]::ToString($sha.ComputeHash($reply.Bytes))).Replace('-', '').ToLowerInvariant() }
            finally { $sha.Dispose() }
            if ($actualHash -cne $file.Sha256) { throw 'Caddy HTTPS 静态资源与目标发布包不一致。' }
        } finally { [Array]::Clear($reply.Bytes, 0, $reply.Bytes.Length) }
    }
}

Export-ModuleMember -Function Assert-EamCatalogArchive, New-EamReleaseInventory, Get-EamJarReleaseManifest, Get-EamVerifiedReleaseManifest, Assert-EamReleaseOrdinaryPath, Assert-EamWebRelease
