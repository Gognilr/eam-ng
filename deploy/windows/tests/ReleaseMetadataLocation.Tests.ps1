# Q-269 / Q-590，Windows PowerShell 5.1。仅生成内存内容的临时 ZIP，不运行制品。
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
Import-Module (Join-Path $PSScriptRoot '..\release-manifest.psm1') -Force
$loaded = $null -ne ('System.IO.Compression.ZipArchiveMode' -as [type])
Write-Output "compression loaded on import=$loaded"
if (-not $loaded) { Add-Type -AssemblyName System.IO.Compression }
$root = 'META-INF/build-info.properties'
$boot = 'BOOT-INF/classes/' + $root
$props = "build.version=1.2.3`nbuild.time=2025-01-01T00:00:00Z`n"
$folder = Join-Path ([IO.Path]::GetTempPath()) ('eam-jar-test-' + [guid]::NewGuid().ToString('N'))
$null = [IO.Directory]::CreateDirectory($folder)
$script:count = 1
$script:fail = [int](-not $loaded)
function Add-TestEntry($Zip, $Name, $Text) {
    $stream = $Zip.CreateEntry($Name).Open()
    try {
        $bytes = [Text.Encoding]::UTF8.GetBytes($Text)
        $stream.Write($bytes, 0, $bytes.Length)
    } finally { $stream.Dispose() }
}
function Test-Metadata($Name, [string[]]$Paths, $Expected, $Text=$props, $SqlCount=1) {
    $path = Join-Path $folder "$Name.zip"
    $zip = [IO.Compression.ZipFile]::Open($path,[IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach ($entry in $Paths) { Add-TestEntry $zip $entry $Text }
        for ($i=0; $i -lt $SqlCount; $i++) {
            Add-TestEntry $zip "BOOT-INF/classes/db/migration/test/V202501011010__test_$i.sql" "select 1;"
        }
    } finally { $zip.Dispose() }
    $ok = $false
    try {
        $result = Get-EamJarReleaseManifest -JarPath $path
        $ok = $true
    } catch { if ($Expected) { Write-Output $_.Exception.Message } }
    $match = $ok -eq $Expected
    if ($ok -and $Expected) {
        $match = $result.artifactVersion -ceq '1.2.3' -and $result.buildId -ceq '2025-01-01T00:00:00Z' -and
            $result.jarSha256 -eq (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -and
            $result.migrations.Count -eq 1 -and $result.migrations[0].version -eq '202501011010'
    }
    Write-Output "$Name expected=$Expected actual=$ok match=$match"
    $script:count++
    if (-not $match) { $script:fail++ }
}
try {
    # AC-OPS-006 仅用虚构 JAR 核同包清单，不运行任何包内成员。
    $app = [IO.Directory]::CreateDirectory((Join-Path $folder 'app'))
    $jar = Join-Path $app.FullName 'eam.jar'
    $zip = [IO.Compression.ZipFile]::Open($jar,[IO.Compression.ZipArchiveMode]::Create)
    try {
        Add-TestEntry $zip $boot $props
        Add-TestEntry $zip 'BOOT-INF/classes/db/migration/test/V202501011010__test.sql' 'select 1;'
        Add-TestEntry $zip 'BOOT-INF/classes/application.yml' 'fixture: do-not-export'
        Add-TestEntry $zip 'BOOT-INF/classes/application-prod.yml' 'fixture: do-not-export'
        Add-TestEntry $zip 'BOOT-INF/classes/db/seed/default/config/sample.json' '{"fixture":1}'
        Add-TestEntry $zip 'BOOT-INF/lib/fixture-1.2.3.jar' 'fixture'
    } finally { $zip.Dispose() }
    $sample = Get-EamJarReleaseManifest -JarPath $jar
    $sample | Add-Member -NotePropertyName minimumAppVersion -NotePropertyValue $null
    $utf8 = New-Object Text.UTF8Encoding($false)
    [IO.File]::WriteAllText((Join-Path $folder 'release-manifest.json'), (ConvertTo-Json $sample -Depth 8),$utf8)
    # 只核虚构目录和摘要，使用临时 ZIP 夹具作为目录成员。
    $catalog = [IO.Directory]::CreateDirectory((Join-Path $folder 'catalog'))
    $catalogMember = Join-Path $catalog.FullName ($sample.jarSha256 + '.zip')
    $absent = $false
    try { Assert-EamCatalogArchive $catalog.FullName $sample.jarSha256 } catch { $absent = $true }
    if (-not $absent) { throw '缺少回退制品未被阻断。' }
    [IO.File]::Copy($jar,$catalogMember)
    Assert-EamCatalogArchive $catalog.FullName $sample.jarSha256
    [IO.File]::AppendAllText($catalogMember,'changed')
    $corrupt = $false
    try { Assert-EamCatalogArchive $catalog.FullName $sample.jarSha256 } catch { $corrupt = $true }
    if (-not $corrupt) { throw '回退制品与包外摘要不符。' }
    $inventory = New-EamReleaseInventory -ReleaseRoot $folder -Manifest $sample
    if ($inventory -match 'do-not-export' -or $inventory -notmatch 'fixture-1.2.3.jar' -or
        $inventory -notmatch 'sample.json' -or $inventory -notmatch 'application-prod.yml') { throw '清单范围或保密错误。' }
    $null = Get-EamVerifiedReleaseManifest -ReleaseRoot $folder
    [IO.File]::WriteAllText((Join-Path $folder 'release-inventory.json'),$inventory.Replace('1.2.3.jar','1.2.4.jar'),$utf8)
    $blocked = $false
    try { $null = Get-EamVerifiedReleaseManifest -ReleaseRoot $folder } catch { $blocked = $true }
    if (-not $blocked) { throw '错误版本清单未被拦截。' }
    Test-Metadata root @($root) $true
    Test-Metadata boot @($boot) $true
    Test-Metadata missing @() $false
    Test-Metadata both @($root,$boot) $false
    Test-Metadata wrong-case @($root.ToUpperInvariant()) $false
    Test-Metadata arbitrary @("other/$root") $false
    foreach ($key in @('root','boot')) {
        $entry = if ($key -eq 'root') { $root } else { $boot }
        Test-Metadata "duplicate-$key" @($entry,$entry) $false
        Test-Metadata "limit-$key" @($entry) $true ($props.PadRight(65536,'#'))
        Test-Metadata "oversized-$key" @($entry) $false ($props.PadRight(65537,'#'))
        Test-Metadata "duplicate-version-$key" @($entry) $false ($props+'build.version=1.2.3')
        Test-Metadata "bad-time-$key" @($entry) $false ($props.Replace('00Z','00+00:00'))
        Test-Metadata "missing-sql-$key" @($entry) $false $props 0
        Test-Metadata "duplicate-sql-$key" @($entry) $false $props 2
    }
    Write-Output "run=$script:count failed=$script:fail skipped=0"
    if ($script:fail) { throw '发布元数据核验不符。' }
} finally {
    $base = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')
    if ([IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($folder)) -eq $base -and
        [IO.Path]::GetFileName($folder) -match '^eam-jar-test-[a-f0-9]{32}$') {
        Remove-Item -LiteralPath $folder -Recurse -Force
    }
}
