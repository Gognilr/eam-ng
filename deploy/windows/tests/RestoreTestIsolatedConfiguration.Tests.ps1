$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$modulePath = Join-Path $PSScriptRoot '..\restore-test.psm1'
Import-Module $modulePath -Force
$module = Get-Module -Name 'restore-test'
if ($null -eq $module) { throw 'Restore module did not load' }
$script:assertions = 0
function Assert-True([bool]$Condition,[string]$Message) {
    $script:assertions++
    if (-not $Condition) { throw $Message }
}
function Assert-Throws([scriptblock]$Action,[string]$Message) {
    $script:assertions++
    $threw = $false
    try { & $Action } catch { $threw = $true }
    if (-not $threw) { throw $Message }
}
function Invoke-RestoreModule([scriptblock]$Action,[object[]]$Arguments) {
    & $module $Action @Arguments
}
# AC-OPS-006 在任何解包、写状态或启动之前验证目录边界。这里只传虚构目录名。
& $module {
    Assert-EamRecoverySeparation -Directories @('X:\Fixtures\archive','X:\Fixtures\archive-new','X:\Fixtures\status','X:\Fixtures\stage')
}
foreach ($pair in @(@('X:\Fixtures\ARCHIVE','X:\Fixtures\archive\stage'),
                    @('X:\Fixtures\archive\copy','X:\Fixtures\archive'),
                    @('X:\Fixtures\restore','X:\Fixtures\RESTORE\'))) {
    Assert-Throws { & $module { param($Roots) Assert-EamRecoverySeparation -Directories $Roots } $pair } '恢复、暂存、状态和备份目录不得重叠'
}
# 使用虚构验证器确认只对全备直接调用，增量须合成后再核完整目录。
& $module {
    function Invoke-EamPostgresBackupCommand {
        param($Path,$Arguments)
        if ($Path -cne 'fixture' -or $Arguments.Count -ne 2 -or $Arguments[0] -cne '--exit-on-error' -or
            $Arguments[1] -cne 'fixture-base') { throw '验证器入参不符' }
        return 0
    }
    $base = [pscustomobject]@{Path='fixture-base'; Record=[pscustomobject]@{kind='DB_FULL'}}
    $increment = [pscustomobject]@{Path='fixture-incr'; Record=[pscustomobject]@{kind='DB_INCR'}}
    Assert-EamRestoreBase -Chain @($base,$increment) -Verifier 'fixture'
    $denied = $false
    try { Assert-EamRestoreBase -Chain @($increment) -Verifier 'fixture' } catch { $denied = $true }
    if (-not $denied) { throw '增量不能单独恢复' }
    foreach ($value in @(1,'0',$false)) {
        function Invoke-EamPostgresBackupCommand { return $value }
        $denied = $false
        try { Assert-EamRestoreBase -Chain @($base) -Verifier 'fixture' } catch { $denied = $true }
        if (-not $denied) { throw '验证退出值不明确不能合成' }
    }
}
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..'))
$devRoot = Join-Path $repoRoot '.tools\dev'
if (-not (Test-Path -LiteralPath $devRoot -PathType Container)) {
    New-Item -ItemType Directory -Path $devRoot | Out-Null
}
$devRoot = [IO.Path]::GetFullPath($devRoot)
$tempRoot = Join-Path $devRoot ('wp118-restore-config-contract-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
try {
    $runRoot = Join-Path $tempRoot 'run'
    $dataPath = Join-Path $runRoot 'data'
    New-Item -ItemType Directory -Path $runRoot | Out-Null
    New-Item -ItemType Directory -Path $dataPath | Out-Null
    Invoke-RestoreModule { param($run,$data) Assert-EamStoppedIsolatedDirectory -RunRoot $run -DataPath $data } @($runRoot,$dataPath)
    Assert-True $true 'A normal isolated data directory must be accepted'

    $otherData = Join-Path $runRoot 'other-data'
    New-Item -ItemType Directory -Path $otherData | Out-Null
    Assert-Throws { Invoke-RestoreModule { param($run,$data) Assert-EamStoppedIsolatedDirectory -RunRoot $run -DataPath $data } @($runRoot,$otherData) } 'A data directory outside the exact runRoot/data path must be rejected'

    $pidPath = Join-Path $dataPath 'postmaster.pid'
    [IO.File]::WriteAllText($pidPath,'synthetic stale pid',[Text.Encoding]::ASCII)
    Assert-Throws { Invoke-RestoreModule { param($run,$data) Assert-EamStoppedIsolatedDirectory -RunRoot $run -DataPath $data } @($runRoot,$dataPath) } 'A pre-existing postmaster.pid must prevent startup'
    [IO.File]::Delete($pidPath)

    $configText = "listen_addresses = '127.0.0.1'
# 隔离恢复"
    $configPath = Join-Path $runRoot 'isolated.conf'
    Invoke-RestoreModule { param($target,$text) Write-EamIsolatedConfiguration -Path $target -Text $text } @($configPath,$configText)
    $configBytes = [IO.File]::ReadAllBytes($configPath)
    $expectedBytes = (New-Object Text.UTF8Encoding($false,$true)).GetBytes($configText)
    Assert-True ($configBytes.Length -eq $expectedBytes.Length) 'Configuration must be encoded as strict UTF-8 bytes'
    Assert-True (-not ($configBytes.Length -ge 3 -and $configBytes[0] -eq 239 -and $configBytes[1] -eq 187 -and $configBytes[2] -eq 191)) 'Configuration must not contain a UTF-8 BOM'
    Assert-True ([Convert]::ToBase64String($configBytes) -ceq [Convert]::ToBase64String($expectedBytes)) 'Configuration bytes must match the requested text exactly'

    $beforeOverwrite = [Convert]::ToBase64String($configBytes)
    Assert-Throws { Invoke-RestoreModule { param($target,$text) Write-EamIsolatedConfiguration -Path $target -Text $text } @($configPath,'ssl = on') } 'Configuration publication must use CreateNew and reject an existing path'
    Assert-True ([Convert]::ToBase64String([IO.File]::ReadAllBytes($configPath)) -ceq $beforeOverwrite) 'Rejected overwrite must preserve the first configuration bytes'

    $emptyDeniedPath = Join-Path $runRoot 'empty-denied.conf'
    Assert-Throws { Invoke-RestoreModule { param($target) Write-EamIsolatedConfiguration -Path $target -Text '' } @($emptyDeniedPath) } 'Empty configuration must be rejected unless explicitly allowed'
    Assert-True (-not [IO.File]::Exists($emptyDeniedPath)) 'Rejected empty configuration must not create a file'
    $emptyAllowedPath = Join-Path $runRoot 'postgresql.auto.conf'
    Invoke-RestoreModule { param($target) Write-EamIsolatedConfiguration -Path $target -Text '' -AllowEmpty } @($emptyAllowedPath)
    Assert-True ([IO.File]::ReadAllBytes($emptyAllowedPath).Length -eq 0) 'An explicitly allowed empty auto.conf must remain zero bytes'

    $boundaryPath = Join-Path $runRoot 'boundary.conf'
    Invoke-RestoreModule { param($target,$text) Write-EamIsolatedConfiguration -Path $target -Text $text } @($boundaryPath,('x' * 1048576))
    Assert-True ((Get-Item -LiteralPath $boundaryPath).Length -eq 1048576) 'A configuration exactly at the byte limit must be accepted'
    $overLimitPath = Join-Path $runRoot 'over-limit.conf'
    Assert-Throws { Invoke-RestoreModule { param($target,$text) Write-EamIsolatedConfiguration -Path $target -Text $text } @($overLimitPath,('x' * 1048577)) } 'A configuration one byte over the limit must be rejected'
    Assert-True (-not [IO.File]::Exists($overLimitPath)) 'Over-limit configuration must fail before file creation'

    $invalidText = [string][char]0xD800
    $invalidPath = Join-Path $runRoot 'invalid-utf8.conf'
    Assert-Throws { Invoke-RestoreModule { param($target,$text) Write-EamIsolatedConfiguration -Path $target -Text $text } @($invalidPath,$invalidText) } 'Unpaired UTF-16 input must fail strict UTF-8 encoding'
    Assert-True (-not [IO.File]::Exists($invalidPath)) 'Invalid text must fail before file creation'

    & $module { function script:Read-EamOrdinaryMetadataSnapshot { param($Path,$MaximumBytes) throw '受控回读失败' } }
    $readbackFailurePath = Join-Path $runRoot 'readback-failure.conf'
    Assert-Throws { Invoke-RestoreModule { param($target,$text) Write-EamIsolatedConfiguration -Path $target -Text $text } @($readbackFailurePath,'safe=on') } 'Readback mismatch must fail the configuration operation'
    Assert-True ([IO.File]::Exists($readbackFailurePath)) 'Unconfirmed configuration residue must be retained for diagnosis'

    $exclusivePath = Join-Path $tempRoot 'exclusive-run-root'
    Invoke-RestoreModule { param($target) New-EamExclusiveDirectory -Path $target } @($exclusivePath)
    Assert-True ([IO.Directory]::Exists($exclusivePath)) 'A new restore run directory must be exclusively created'
    Assert-Throws { Invoke-RestoreModule { param($target) New-EamExclusiveDirectory -Path $target } @($exclusivePath) } 'An existing restore run directory must not be reused'
    Assert-True ([IO.Directory]::Exists($exclusivePath)) 'Rejected run directory reuse must preserve the existing directory'

    $preserveRunRoot = Join-Path $tempRoot 'preserve-run'
    $preserveDataPath = Join-Path $preserveRunRoot 'data'
    New-Item -ItemType Directory -Path $preserveDataPath -Force | Out-Null
    $originalNames = @('postgresql.auto.conf','standby.signal','recovery.signal')
    $originalLengths = @{}
    foreach ($name in $originalNames) {
        $path = Join-Path $preserveDataPath $name
        if ($name -ceq 'postgresql.auto.conf') { $content = [Array]::CreateInstance([byte],0) }
        else { $content = [Text.Encoding]::ASCII.GetBytes(('synthetic-' + $name)) }
        [IO.File]::WriteAllBytes($path,$content)
        $originalLengths[$name] = $content.Length
    }
    Invoke-RestoreModule { param($run,$data) Move-EamOriginalRecoverySettings -RunRoot $run -DataPath $data } @($preserveRunRoot,$preserveDataPath)
    $retainedRoot = Join-Path $preserveRunRoot 'original-recovery-settings'
    Assert-True ([IO.Directory]::Exists($retainedRoot)) 'Original recovery settings must have a dedicated retained directory'
    foreach ($name in $originalNames) {
        $source = Join-Path $preserveDataPath $name
        $retained = Join-Path $retainedRoot $name
        Assert-True (-not [IO.File]::Exists($source)) 'An original recovery setting must be moved out of the isolated data directory'
        Assert-True ([IO.File]::Exists($retained)) 'An original recovery setting must be retained under the current runRoot'
        Assert-True ((Get-Item -LiteralPath $retained).Length -eq $originalLengths[$name]) 'A retained setting must have the same length as the original file'
    }

    $missingRunRoot = Join-Path $tempRoot 'missing-run'
    $missingDataPath = Join-Path $missingRunRoot 'data'
    New-Item -ItemType Directory -Path $missingDataPath -Force | Out-Null
    Invoke-RestoreModule { param($run,$data) Move-EamOriginalRecoverySettings -RunRoot $run -DataPath $data } @($missingRunRoot,$missingDataPath)
    $missingRetainedRoot = Join-Path $missingRunRoot 'original-recovery-settings'
    Assert-True ([IO.Directory]::Exists($missingRetainedRoot)) 'The retained directory must be created even when source settings are absent'
    Assert-True (@(Get-ChildItem -LiteralPath $missingRetainedRoot -Force).Count -eq 0) 'Missing source settings must not produce fabricated retained files'

    $invalidRunRoot = Join-Path $tempRoot 'invalid-run'
    $invalidDataPath = Join-Path $invalidRunRoot 'data'
    New-Item -ItemType Directory -Path $invalidDataPath -Force | Out-Null
    $invalidAutoPath = Join-Path $invalidDataPath 'postgresql.auto.conf'
    [IO.File]::WriteAllText($invalidAutoPath,'synthetic-auto',[Text.Encoding]::ASCII)
    New-Item -ItemType Directory -Path (Join-Path $invalidDataPath 'standby.signal') | Out-Null
    Assert-Throws { Invoke-RestoreModule { param($run,$data) Move-EamOriginalRecoverySettings -RunRoot $run -DataPath $data } @($invalidRunRoot,$invalidDataPath) } 'A directory in place of a recovery setting must be rejected'
    Assert-True ([IO.File]::Exists($invalidAutoPath)) 'Invalid source metadata must be rejected before any setting is moved'
    Assert-True ([IO.Directory]::Exists((Join-Path $invalidDataPath 'standby.signal'))) 'Rejected recovery directories must be retained'

    $linkRunRoot = Join-Path $tempRoot 'link-run'
    $linkDataPath = Join-Path $linkRunRoot 'data'
    $linkTargetPath = Join-Path $tempRoot 'link-target'
    New-Item -ItemType Directory -Path $linkDataPath,$linkTargetPath -Force | Out-Null
    $linkSentinel = Join-Path $linkTargetPath 'sentinel.txt'
    [IO.File]::WriteAllText($linkSentinel,'synthetic-link-target',[Text.Encoding]::ASCII)
    $linkedSignalPath = Join-Path $linkDataPath 'standby.signal'
    New-Item -ItemType Junction -Path $linkedSignalPath -Target $linkTargetPath | Out-Null
    $linkAutoPath = Join-Path $linkDataPath 'postgresql.auto.conf'
    [IO.File]::WriteAllText($linkAutoPath,'synthetic-auto',[Text.Encoding]::ASCII)
    Assert-Throws { Invoke-RestoreModule { param($path) Assert-EamOrdinaryPath -Path $path } @($linkedSignalPath) } 'A reparse-point recovery setting must not be accepted as an ordinary path'
    Assert-Throws { Invoke-RestoreModule { param($run,$data) Move-EamOriginalRecoverySettings -RunRoot $run -DataPath $data } @($linkRunRoot,$linkDataPath) } 'A linked recovery setting must fail closed'
    Assert-True ([IO.File]::Exists($linkAutoPath)) 'A linked recovery setting must be rejected before moving any earlier file'
    Assert-True ([IO.File]::Exists($linkSentinel)) 'Rejecting a linked setting must not change its target'

    $collisionRunRoot = Join-Path $tempRoot 'collision-run'
    $collisionDataPath = Join-Path $collisionRunRoot 'data'
    $collisionRetainedRoot = Join-Path $collisionRunRoot 'original-recovery-settings'
    New-Item -ItemType Directory -Path $collisionDataPath,$collisionRetainedRoot -Force | Out-Null
    $collisionSource = Join-Path $collisionDataPath 'recovery.signal'
    [IO.File]::WriteAllText($collisionSource,'synthetic-signal',[Text.Encoding]::ASCII)
    $collisionMarker = Join-Path $collisionRetainedRoot 'preserve-me.txt'
    [IO.File]::WriteAllText($collisionMarker,'synthetic-marker',[Text.Encoding]::ASCII)
    Assert-Throws { Invoke-RestoreModule { param($run,$data) Move-EamOriginalRecoverySettings -RunRoot $run -DataPath $data } @($collisionRunRoot,$collisionDataPath) } 'An existing retained directory must fail closed instead of being reused'
    Assert-True ([IO.File]::Exists($collisionSource)) 'A retained directory conflict must leave the source recovery setting in place'
    Assert-True ([IO.File]::Exists($collisionMarker)) 'A retained directory conflict must not delete existing files'

    Write-Output ('PASS: restore isolated configuration contract ('+$script:assertions+' assertions)')
} finally {
    $full = [IO.Path]::GetFullPath($tempRoot).TrimEnd('\')
    $devFull = [IO.Path]::GetFullPath($devRoot).TrimEnd('\')
    if ([IO.Path]::GetDirectoryName($full).TrimEnd('\') -ceq $devFull -and
        [IO.Path]::GetFileName($full) -like 'wp118-restore-config-contract-*') {
        Remove-Item -LiteralPath $full -Recurse -Force
    } else { throw 'Refusing cleanup outside this test-owned temporary directory' }
}
