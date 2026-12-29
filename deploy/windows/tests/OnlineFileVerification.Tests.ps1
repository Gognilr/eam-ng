Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
# AC-OPS-001 补验，Q-631。只建立虚构目录。无外部复制、状态发布和主机操作。
$module = Import-Module (Join-Path $PSScriptRoot '..\file-backup.psm1') -Force -PassThru
$root = Join-Path ([IO.Path]::GetTempPath()) ('eam-online-test-' + [guid]::NewGuid().ToString('N'))
$null = [IO.Directory]::CreateDirectory($root)
$script:checks = 0
$script:failed = 0
function Test-OnlineCase([string]$Case, [bool]$Expected) {
    $source = Join-Path $root "$Case\EAM-Files"
    $target = Join-Path $root "$Case\target"
    $status = Join-Path $root "$Case\status"
    $when = [DateTimeOffset]::Parse('2025-12-15T12:00:00Z')
    $relative = 'photos\2025\12\sample.bin'
    $stamp = [DateTimeOffset]::Parse('2025-12-31T23:58:00Z').UtcDateTime
    foreach ($dir in @($source,$target,$status)) { $null = [IO.Directory]::CreateDirectory($dir) }
    $left = Join-Path $source $relative
    $right = Join-Path $target $relative
    foreach ($file in @($left,$right)) { $null = [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($file)) }
    [IO.File]::WriteAllText($left,'sample-A')
    [IO.File]::SetLastWriteTimeUtc($left,$stamp)
    if ($Case -ne 'missing') {
        $text = switch ($Case) { 'changed' {'sample-B'} 'longer' {'sample-ABC'} default {'sample-A'} }
        [IO.File]::WriteAllText($right,$text)
        [IO.File]::SetLastWriteTimeUtc($right,$stamp)
        if ($Case -eq 'time') { [IO.File]::SetLastWriteTimeUtc($right,$stamp.AddMinutes(1)) }
    }
    if ($Case -in @('year-first','mixed')) {
        $flat = [IO.Directory]::CreateDirectory((Join-Path $source '2025\12'))
        foreach ($i in 1..7) { [IO.File]::WriteAllText((Join-Path $flat.FullName "$i.bin"),'x') }
        if ($Case -eq 'year-first') {
            [IO.Directory]::Move((Join-Path $source 'photos'), (Join-Path $root 'outside'))
        }
    }
    if ($Case -eq 'excluded') {
        foreach ($path in @('temp\2025','docs\2024')) {
            $extra = [IO.Directory]::CreateDirectory((Join-Path $source $path))
            [IO.File]::WriteAllText((Join-Path $extra.FullName 'excluded.bin'),'x')
        }
    }
    [IO.File]::WriteAllText((Join-Path $target 'keep.txt'),'keep')
    $capture = @{ Calls=0; Reports=@(); Accepted=$false }
    & $module {
        param($Source,$Target,$Status,$When,$Capture,$Case)
        function Assert-EamFileBackupRobocopy { param($Path) [pscustomobject]@{FullName='fake'} }
        function Invoke-EamRobocopy {
            param($Path,$Arguments)
            $Capture.Calls++
            if ($Case -eq 'removed') { [IO.File]::Move((Join-Path $Source 'photos\2025\12\sample.bin'),(Join-Path $Source 'removed.bin')) }
            if ($Case -eq 'expanded') { $null = [IO.Directory]::CreateDirectory((Join-Path $Source 'other\2025')) }
            if ($Case -eq 'copy-error') { return 8 }
            return 0
        }
        function Write-EamBackupStatus {
            param($StatusDirectory,$Kind,$StartedAt,$FinishedAt,$Succeeded,$SizeBytes,$TargetId,$FileScope)
            $Capture.Reports += $Succeeded
            if ($Succeeded) {
                if ($FileScope.Count -ne 1 -or $FileScope[0].fileCount -ne 1 -or $FileScope[0].sizeBytes -ne 8 -or
                    $FileScope[0].treeSha256 -cnotmatch '^[0-9a-f]{64}$' -or $FileScope[0].categorySha256 -cnotmatch '^[0-9a-f]{64}$') {
                    throw '缺少本次实际文件范围和摘要。'
                }
            }
            return 'fixture'
        }
        try {
            $null = Invoke-EamOnlineFileBackup -OnlineDirectory $Source -BackupDirectory $Target -StatusDirectory $Status -RobocopyPath 'fake' -Now $When
            $Capture.Accepted = $true
        } catch [InvalidOperationException] { }
    } $source $target $status $when $capture $Case
    $script:checks++
    $expectedCalls = if ($Case -in @('year-first','mixed')) { 0 } else { 1 }
    $ok = $capture.Accepted -eq $Expected -and $capture.Reports.Count -eq 1 -and $capture.Reports[0] -eq $Expected -and
          $capture.Calls -eq $expectedCalls -and [IO.File]::ReadAllText((Join-Path $target 'keep.txt')) -ceq 'keep'
    Write-Output "$Case expected=$Expected actual=$($capture.Accepted) reports=$($capture.Reports) calls=$($capture.Calls) match=$ok"
    if (-not $ok) { $script:failed++ }
}
try {
    Test-OnlineCase 'identical' $true
    Test-OnlineCase 'excluded' $true
    Test-OnlineCase 'year-first' $false
    Test-OnlineCase 'mixed' $false
    foreach ($name in @('missing','changed','longer','time','copy-error','removed','expanded')) { Test-OnlineCase $name $false }
    Write-Output "run=$script:checks failed=$script:failed skipped=0"
    if ($script:failed) { throw '日常文件核对结果不符。' }
} finally {
    $base = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')
    if ([IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($root)) -eq $base -and
        [IO.Path]::GetFileName($root) -match '^eam-online-test-[a-f0-9]{32}$') {
        Remove-Item -LiteralPath $root -Recurse -Force
    }
}
