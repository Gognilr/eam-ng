$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$modulePath = Join-Path $PSScriptRoot '..\health-status-acl.psm1'
Import-Module -Name $modulePath -Force
$module = Get-Module -Name 'health-status-acl'
if ($null -eq $module) { throw 'Health status ACL module did not load' }
$script:assertions = 0
function Assert-True([bool]$Condition,[string]$Message) { $script:assertions++; if(-not $Condition){throw $Message} }
function Assert-Throws([scriptblock]$Action,[string]$Message) { $script:assertions++; $threw=$false; try { & $Action } catch { $threw=$true }; if(-not $threw){throw $Message} }
function Get-Sha256([byte[]]$Value) {
    $sha=[Security.Cryptography.SHA256]::Create()
    try { return ([BitConverter]::ToString($sha.ComputeHash($Value))).Replace('-','').ToLowerInvariant() }
    finally { $sha.Dispose() }
}
$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..'))
$devRoot = Join-Path $repoRoot '.tools\dev'
if (-not [IO.Directory]::Exists($devRoot)) { New-Item -ItemType Directory -Path $devRoot | Out-Null }
$devRoot = [IO.Path]::GetFullPath($devRoot).TrimEnd('\')
$tempRoot = Join-Path $devRoot ('wp118-health-status-publication-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
try {
    # 受控模块内只替代ACL调用及回读注入点；普通路径与文件发布使用真实实现。
    & $module {
        $script:setAclCalls=0
        $script:assertAclCalls=0
        $script:failSnapshotLeaf=$null
        function script:Set-EamHealthStatusAcl { param($Path,$MonitorSid,$ReaderSid) $script:setAclCalls++ }
        function script:Assert-EamHealthStatusAcl { param($Path,$MonitorSid,$ReaderSid) $script:assertAclCalls++ }
        function script:Read-EamOrdinaryMetadataSnapshot {
            param($Path,$MaximumBytes)
            if($null -ne $script:failSnapshotLeaf -and [IO.Path]::GetFileName($Path).StartsWith($script:failSnapshotLeaf,[StringComparison]::Ordinal)) { throw '受控回读失败' }
            $ordinary=Assert-EamOrdinaryPath -Path $Path
            if($ordinary.PSIsContainer -or $ordinary.Length -gt $MaximumBytes) { throw '文件类型或大小不符' }
            $stream=$null
            $sha=$null
            try {
                $stream=New-Object IO.FileStream($ordinary.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
                $length=$stream.Length
                $sha=[Security.Cryptography.SHA256]::Create()
                $hash=([BitConverter]::ToString($sha.ComputeHash($stream))).Replace('-','').ToLowerInvariant()
                if($stream.Length -ne $length -or $stream.Position -ne $length) { throw '快照长度变化' }
                return [pscustomobject]@{Length=$length;Sha256=$hash}
            } finally { if($null -ne $sha){$sha.Dispose()}; if($null -ne $stream){$stream.Dispose()} }
        }
    }

    $statusRoot = Join-Path $tempRoot 'status'
    New-Item -ItemType Directory -Path $statusRoot | Out-Null
    $monitorSid='S-1-5-21-1111111111-2222222222-3333333333-1001'
    $readerSid='S-1-5-21-1111111111-2222222222-3333333333-1002'

    $hostBytes=[Text.Encoding]::UTF8.GetBytes('{"schemaVersion":1,"hostRole":"BACKUP"}')
    $hostLength=$hostBytes.Length
    $hostSha=Get-Sha256 $hostBytes
    $hostResult=Write-EamProtectedMonitorStatus -Directory $statusRoot -Prefix host -Bytes $hostBytes -MonitorSid $monitorSid -ReaderSid $readerSid
    Assert-True ($null -eq $hostResult) 'Host history writer must not return a success receipt'
    Assert-True (@($hostBytes | Where-Object { $_ -ne 0 }).Count -eq 0) 'Host input bytes must be cleared after successful publication'
    $hostFiles=@(Get-ChildItem -LiteralPath $statusRoot -File -Filter 'host-*.json')
    Assert-True ($hostFiles.Count -eq 1) 'Host publication must create one uniquely named history file'
    Assert-True ($hostFiles[0].Length -eq $hostLength) 'Host history must retain the submitted byte length'
    Assert-True ((Get-Sha256 ([IO.File]::ReadAllBytes($hostFiles[0].FullName))) -ceq $hostSha) 'Host history must retain the submitted SHA-256'

    $nasBytes=[Text.Encoding]::UTF8.GetBytes('{"schemaVersion":1,"capacity":null}')
    $nasLength=$nasBytes.Length
    $nasSha=Get-Sha256 $nasBytes
    Write-EamProtectedMonitorStatus -Directory $statusRoot -Prefix nas -Bytes $nasBytes -MonitorSid $monitorSid -ReaderSid $readerSid
    Assert-True (@($nasBytes | Where-Object { $_ -ne 0 }).Count -eq 0) 'NAS input bytes must be cleared after successful publication'
    $nasFiles=@(Get-ChildItem -LiteralPath $statusRoot -File -Filter 'nas-*.json')
    Assert-True ($nasFiles.Count -eq 1 -and $nasFiles[0].Length -eq $nasLength) 'NAS publication must create one bounded uniquely named history file'
    Assert-True ((Get-Sha256 ([IO.File]::ReadAllBytes($nasFiles[0].FullName))) -ceq $nasSha) 'NAS history must retain the submitted SHA-256'

    $filesBefore=@(Get-ChildItem -LiteralPath $statusRoot -File).Count
    $emptyBytes=[Array]::CreateInstance([byte],0)
    Assert-Throws { Write-EamProtectedMonitorStatus -Directory $statusRoot -Prefix host -Bytes $emptyBytes -MonitorSid $monitorSid -ReaderSid $readerSid } 'Empty status bytes must be rejected'
    $oversizedBytes=[Array]::CreateInstance([byte],65537)
    Assert-Throws { Write-EamProtectedMonitorStatus -Directory $statusRoot -Prefix host -Bytes $oversizedBytes -MonitorSid $monitorSid -ReaderSid $readerSid } 'Status bytes over 64 KiB must be rejected'
    Assert-True (@($oversizedBytes | Where-Object { $_ -ne 0 }).Count -eq 0) 'Rejected oversized input bytes must be cleared'
    Assert-True ((Get-ChildItem -LiteralPath $statusRoot -File).Count -eq $filesBefore) 'Invalid size must fail before creating status files'

    $boundaryBytes=[Array]::CreateInstance([byte],65536)
    for($i=0;$i -lt $boundaryBytes.Length;$i++){ $boundaryBytes[$i]=[byte]90 }
    Write-EamProtectedMonitorStatus -Directory $statusRoot -Prefix nas -Bytes $boundaryBytes -MonitorSid $monitorSid -ReaderSid $readerSid
    Assert-True (@($boundaryBytes | Where-Object { $_ -ne 0 }).Count -eq 0) 'Exact 64 KiB input must be accepted then cleared'
    Assert-True (@(Get-ChildItem -LiteralPath $statusRoot -File -Filter 'nas-*.json').Count -eq 2) 'Exact 64 KiB status must be published'

    $aclCounts=& $module { [pscustomobject]@{Set=$script:setAclCalls;Assert=$script:assertAclCalls} }
    Assert-True ($aclCounts.Set -ge 3 -and $aclCounts.Assert -ge 12) 'Every publication must execute pending and final ACL boundary checks'

    & $module { $script:failSnapshotLeaf='.pending-' }
    $pendingFailureBytes=[Text.Encoding]::UTF8.GetBytes('{"schemaVersion":1,"hostRole":"DMZ"}')
    Assert-Throws { Write-EamProtectedMonitorStatus -Directory $statusRoot -Prefix host -Bytes $pendingFailureBytes -MonitorSid $monitorSid -ReaderSid $readerSid } 'Pending-file readback failure must fail publication'
    Assert-True (@($pendingFailureBytes | Where-Object { $_ -ne 0 }).Count -eq 0) 'Pending readback failure must clear input bytes'
    Assert-True (@(Get-ChildItem -LiteralPath $statusRoot -File -Filter '.pending-*').Count -eq 1) 'Unconfirmed pending file must remain for diagnosis'
    Assert-True (@(Get-ChildItem -LiteralPath $statusRoot -File -Filter 'host-*.json').Count -eq 1) 'Pending readback failure must not publish a final file'

    & $module { $script:failSnapshotLeaf='host-' }
    $publishedFailureBytes=[Text.Encoding]::UTF8.GetBytes('{"schemaVersion":1,"hostRole":"DMZ"}')
    Assert-Throws { Write-EamProtectedMonitorStatus -Directory $statusRoot -Prefix host -Bytes $publishedFailureBytes -MonitorSid $monitorSid -ReaderSid $readerSid } 'Post-move readback failure must fail publication'
    Assert-True (@($publishedFailureBytes | Where-Object { $_ -ne 0 }).Count -eq 0) 'Post-move readback failure must clear input bytes'
    Assert-True (@(Get-ChildItem -LiteralPath $statusRoot -File -Filter 'host-*.json').Count -eq 2) 'Unconfirmed published status must remain without claiming success'
    & $module { $script:failSnapshotLeaf=$null }

    Assert-Throws { Write-EamProtectedMonitorStatus -Directory $statusRoot -Prefix nas -Bytes ([Text.Encoding]::UTF8.GetBytes('{}')) -MonitorSid $monitorSid -ReaderSid $readerSid -PublishCurrent } 'NAS status must not publish the host current pointer'
    $linkedTarget=Join-Path $tempRoot 'linked-target'
    $linkedRoot=Join-Path $tempRoot 'linked-status'
    New-Item -ItemType Directory -Path $linkedTarget | Out-Null
    New-Item -ItemType Junction -Path $linkedRoot -Target $linkedTarget | Out-Null
    $linkedBytes=[Text.Encoding]::UTF8.GetBytes('{"schemaVersion":1}')
    Assert-Throws { Write-EamProtectedMonitorStatus -Directory $linkedRoot -Prefix host -Bytes $linkedBytes -MonitorSid $monitorSid -ReaderSid $readerSid } 'A linked status directory must be rejected'
    Assert-True (@($linkedBytes | Where-Object { $_ -ne 0 }).Count -eq 0) 'Rejected linked-root input bytes must be cleared'

    Write-Output ('PASS: host and NAS status publication contract ('+$script:assertions+' assertions)')
} finally {
    $full=[IO.Path]::GetFullPath($tempRoot).TrimEnd('\')
    if([IO.Path]::GetDirectoryName($full).TrimEnd('\') -ceq $devRoot -and [IO.Path]::GetFileName($full) -like 'wp118-health-status-publication-*') {
        Remove-Item -LiteralPath $full -Recurse -Force
    } else { throw 'Refusing cleanup outside this test-owned temporary directory' }
}
