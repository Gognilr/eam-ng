Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
function Get-EamHealthReaderSid {
    param([Parameter(Mandatory=$true)][string]$InstallRoot,[Parameter(Mandatory=$true)][string]$MonitorSid)
    $service=Get-CimInstance Win32_Service -Filter "Name='EAM-Server'" -ErrorAction Stop
    if ($null -eq $service -or $service.PathName.Trim('"') -ine (Join-Path $InstallRoot 'app\eam-service.exe')) { throw '健康读取服务与安装根不匹配。' }
    $sid=(New-Object Security.Principal.NTAccount($service.StartName)).Translate([Security.Principal.SecurityIdentifier]).Value
    if ($sid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$' -or $sid -eq $MonitorSid) { throw '健康读取与控制身份必须分离。' }
    return $sid
}
function Get-EamHealthStatusItems {
    param([Parameter(Mandatory=$true)][string]$Path)
    # Q-361：包括祖先的普通路径证明；完整目录盘点保持原100000项技术上限。
    $root=Assert-EamOrdinaryPath -Path $Path
    if($root.PSIsContainer){return Get-EamOrdinaryTree -Path $root.FullName}
    return $root
}
function Set-EamHealthStatusAcl {
    param([Parameter(Mandatory=$true)][string]$Path,[Parameter(Mandatory=$true)][string]$MonitorSid,[Parameter(Mandatory=$true)][string]$ReaderSid)
    if ($MonitorSid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$' -or $ReaderSid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$' -or $ReaderSid -eq $MonitorSid) { throw '健康状态身份无效。' }
    $items=@(Get-EamHealthStatusItems -Path $Path)
    $root=$items[0]
    foreach($item in $items) {
        if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw '健康状态含重解析点。' }
        $acl=if($item.PSIsContainer){New-Object Security.AccessControl.DirectorySecurity}else{New-Object Security.AccessControl.FileSecurity}
        $acl.SetAccessRuleProtection($true,$false)
        if ($root.PSIsContainer) { $acl.SetOwner((New-Object Security.Principal.SecurityIdentifier("S-1-5-32-544"))) }
        foreach($sid in @('S-1-5-18','S-1-5-32-544',$MonitorSid,$ReaderSid)) {
            $rights=if($sid -eq $MonitorSid){[Security.AccessControl.FileSystemRights]::Modify}elseif($sid -eq $ReaderSid){[Security.AccessControl.FileSystemRights]::ReadAndExecute}else{[Security.AccessControl.FileSystemRights]::FullControl}
            $principal=New-Object Security.Principal.SecurityIdentifier($sid)
            $rule=if($item.PSIsContainer){New-Object Security.AccessControl.FileSystemAccessRule($principal,$rights,([Security.AccessControl.InheritanceFlags]::ContainerInherit -bor [Security.AccessControl.InheritanceFlags]::ObjectInherit),[Security.AccessControl.PropagationFlags]::None,[Security.AccessControl.AccessControlType]::Allow)}else{New-Object Security.AccessControl.FileSystemAccessRule($principal,$rights,[Security.AccessControl.AccessControlType]::Allow)}
            $acl.AddAccessRule($rule)
        }
        $current=Assert-EamOrdinaryPath -Path $item.FullName
        if($current.PSIsContainer -ne $item.PSIsContainer){throw '健康ACL设置前路径类型改变。'}
        Set-Acl -LiteralPath $current.FullName -AclObject $acl -ErrorAction Stop
    }
}
function Assert-EamHealthStatusAcl {
    param([Parameter(Mandatory=$true)][string]$Path,[Parameter(Mandatory=$true)][string]$MonitorSid,[Parameter(Mandatory=$true)][string]$ReaderSid)
    if ($MonitorSid -eq $ReaderSid) { throw '健康状态身份未分离。' }
    $items=@(Get-EamHealthStatusItems -Path $Path)
    $root=$items[0]
    foreach($item in $items) {
        if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw '健康状态含重解析点。' }
        $current=Assert-EamOrdinaryPath -Path $item.FullName
        if($current.PSIsContainer -ne $item.PSIsContainer){throw '健康ACL读取前路径类型改变。'}
        $acl=Get-Acl -LiteralPath $current.FullName -ErrorAction Stop
        $owner=$acl.GetOwner([Security.Principal.SecurityIdentifier]).Value
        if ($owner -notin @("S-1-5-18","S-1-5-32-544",$MonitorSid)) { throw "健康状态所有者不可信。" }
        $rules=@($acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]))
        if (-not $acl.AreAccessRulesProtected -or $rules.Count -ne 4) { throw '健康状态ACL未保护或主体数量无效。' }
        $seen=@{}
        foreach($rule in $rules) {
            $sid=$rule.IdentityReference.Value
            if ($seen.ContainsKey($sid) -or $sid -notin @('S-1-5-18','S-1-5-32-544',$MonitorSid,$ReaderSid) -or $rule.IsInherited -or $rule.AccessControlType -ne 'Allow') { throw '健康状态ACL主体无效。' }
            $seen[$sid]=$true
            $expected=if($sid -eq $MonitorSid){[Security.AccessControl.FileSystemRights]::Modify}elseif($sid -eq $ReaderSid){[Security.AccessControl.FileSystemRights]::ReadAndExecute}else{[Security.AccessControl.FileSystemRights]::FullControl}
            if (($rule.FileSystemRights -band (-bnot [Security.AccessControl.FileSystemRights]::Synchronize)) -ne ($expected -band (-bnot [Security.AccessControl.FileSystemRights]::Synchronize))) { throw '健康状态ACL权限无效。' }
        }
    }
}
function Write-EamProtectedHostCurrent {
    param([Parameter(Mandatory=$true)][string]$Directory,
          [Parameter(Mandatory=$true)][byte[]]$Bytes,
          [Parameter(Mandatory=$true)][string]$ExpectedSha256,
          [Parameter(Mandatory=$true)][string]$MonitorSid,
          [Parameter(Mandatory=$true)][string]$ReaderSid)
    # 规格：08 / Q-383；只更新安全状态指针，历史和被替换的原件均保留。
    $lock=$null
    $stream=$null
    try {
        if($Bytes.Length -eq 0 -or $Bytes.Length -gt 65536) { throw '主机当前状态超过技术预算。' }
        $root=Assert-EamOrdinaryPath -Path $Directory
        if(-not $root.PSIsContainer) { throw '主机当前状态根须为普通目录。' }
        Assert-EamHealthStatusAcl -Path $root.FullName -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        $lockPath=Join-Path $root.FullName '.current-publish.lock'
        if(Test-Path -LiteralPath $lockPath) {
            $item=Assert-EamOrdinaryPath -Path $lockPath
            if($item.PSIsContainer -or $item.Length -ne 0) { throw '主机发布锁形状无效。' }
            Assert-EamHealthStatusAcl -Path $lockPath -MonitorSid $MonitorSid -ReaderSid $ReaderSid
            $lock=New-Object IO.FileStream($lockPath,[IO.FileMode]::Open,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)
        } else {
            $lock=New-Object IO.FileStream($lockPath,[IO.FileMode]::CreateNew,[IO.FileAccess]::ReadWrite,[IO.FileShare]::None)
            Set-EamHealthStatusAcl -Path $lockPath -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        }
        if($lock.Length -ne 0) { throw '主机发布锁内容无效。' }
        Assert-EamHealthStatusAcl -Path $lockPath -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        $current=Join-Path $root.FullName 'current.json'
        $prior=$null
        if(Test-Path -LiteralPath $current) {
            Assert-EamHealthStatusAcl -Path $current -MonitorSid $MonitorSid -ReaderSid $ReaderSid
            $prior=Read-EamOrdinaryMetadataSnapshot -Path $current -MaximumBytes 65536
            if($prior.Length -eq 0) { throw '原主机当前状态为空。' }
        }
        $pending=Join-Path $root.FullName ('.pending-current-'+[Guid]::NewGuid().ToString('N'))
        $stream=New-Object IO.FileStream($pending,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        $stream.Write($Bytes,0,$Bytes.Length)
        $stream.Flush($true)
        $stream.Dispose()
        $stream=$null
        Set-EamHealthStatusAcl -Path $pending -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        Assert-EamHealthStatusAcl -Path $pending -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        $snapshot=Read-EamOrdinaryMetadataSnapshot -Path $pending -MaximumBytes 65536
        if($snapshot.Length -ne $Bytes.Length -or $snapshot.Sha256 -cne $ExpectedSha256) { throw '主机当前临时状态内容不一致。' }
        $null=Assert-EamOrdinaryPath -Path $root.FullName
        Assert-EamHealthStatusAcl -Path $root.FullName -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        $null=Assert-EamOrdinaryPath -Path $pending
        if($null -eq $prior) {
            [IO.File]::Move($pending,$current)
        } else {
            Assert-EamHealthStatusAcl -Path $current -MonitorSid $MonitorSid -ReaderSid $ReaderSid
            $again=Read-EamOrdinaryMetadataSnapshot -Path $current -MaximumBytes 65536
            if($again.Length -ne $prior.Length -or $again.Sha256 -cne $prior.Sha256) { throw '原主机当前状态在发布前改变。' }
            $retained=Join-Path $root.FullName ('host-replaced-'+[Guid]::NewGuid().ToString('N')+'.json')
            if(Test-Path -LiteralPath $retained) { throw '主机旧状态保留目标已存在。' }
            [IO.File]::Replace($pending,$current,$retained,$false)
            Assert-EamHealthStatusAcl -Path $retained -MonitorSid $MonitorSid -ReaderSid $ReaderSid
            $saved=Read-EamOrdinaryMetadataSnapshot -Path $retained -MaximumBytes 65536
            if($saved.Length -ne $prior.Length -or $saved.Sha256 -cne $prior.Sha256) { throw '主机旧状态保留内容不一致。' }
        }
        Assert-EamHealthStatusAcl -Path $current -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        $actual=Read-EamOrdinaryMetadataSnapshot -Path $current -MaximumBytes 65536
        if($actual.Length -ne $Bytes.Length -or $actual.Sha256 -cne $ExpectedSha256) { throw '主机当前状态发布后内容不一致。' }
    } finally {
        try { if($null -ne $stream) { $stream.Dispose() } }
        finally { if($null -ne $lock) { $lock.Dispose() } }
    }
}

function Write-EamProtectedMonitorStatus {
    param([Parameter(Mandatory=$true)][string]$Directory,
          [Parameter(Mandatory=$true)][ValidateSet('host','nas')][string]$Prefix,
          [Parameter(Mandatory=$true)][byte[]]$Bytes,
          [Parameter(Mandatory=$true)][string]$MonitorSid,
          [Parameter(Mandatory=$true)][string]$ReaderSid,
          [switch]$PublishCurrent)
    # 规格：08 / Q-378、Q-383；本机发布证据不代表远程身份或可信传输。
    $stream=$null
    $sha=$null
    $digest=$null
    try {
        if ($PublishCurrent -and $Prefix -cne 'host') { throw '只有主机状态可发布current指针。' }
        if ($Bytes.Length -eq 0 -or $Bytes.Length -gt 65536) { throw '监测状态超过技术字节预算。' }
        $root=Assert-EamOrdinaryPath -Path $Directory
        if (-not $root.PSIsContainer) { throw '监测状态根必须为普通目录。' }
        Assert-EamHealthStatusAcl -Path $root.FullName -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        $stamp=[DateTimeOffset]::UtcNow.ToString('yyyyMMddTHHmmssfffffffZ',[Globalization.CultureInfo]::InvariantCulture)
        $path=Join-Path $root.FullName ($Prefix+'-'+$stamp+'-'+[Guid]::NewGuid().ToString('N')+'.json')
        $pending=Join-Path $root.FullName ('.pending-'+[Guid]::NewGuid().ToString('N'))
        $sha=[Security.Cryptography.SHA256]::Create()
        $digest=$sha.ComputeHash($Bytes)
        $expected=([BitConverter]::ToString($digest)).Replace('-','').ToLowerInvariant()
        $stream=New-Object IO.FileStream($pending,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        $stream.Write($Bytes,0,$Bytes.Length)
        $stream.Flush($true)
        $stream.Dispose()
        $stream=$null
        Set-EamHealthStatusAcl -Path $pending -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        Assert-EamHealthStatusAcl -Path $pending -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        $snapshot=Read-EamOrdinaryMetadataSnapshot -Path $pending -MaximumBytes 65536
        if ($snapshot.Length -ne $Bytes.Length -or $snapshot.Sha256 -cne $expected) { throw '监测状态临时文件内容不一致。' }
        $null=Assert-EamOrdinaryPath -Path $root.FullName
        Assert-EamHealthStatusAcl -Path $root.FullName -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        $null=Assert-EamOrdinaryPath -Path $pending
        [IO.File]::Move($pending,$path)
        $actual=Read-EamOrdinaryMetadataSnapshot -Path $path -MaximumBytes 65536
        if ($actual.Length -ne $Bytes.Length -or $actual.Sha256 -cne $expected) { throw '监测状态发布后内容不一致。' }
        Assert-EamHealthStatusAcl -Path $path -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        if ($PublishCurrent) {
            Write-EamProtectedHostCurrent -Directory $root.FullName -Bytes $Bytes -ExpectedSha256 $expected -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        }
    } finally {
        try { if ($null -ne $stream) { $stream.Dispose() } }
        finally {
            try { if ($null -ne $sha) { $sha.Dispose() } }
            finally {
                if ($null -ne $digest) { [Array]::Clear($digest,0,$digest.Length) }
                [Array]::Clear($Bytes,0,$Bytes.Length)
            }
        }
    }
}
Export-ModuleMember -Function Get-EamHealthReaderSid,Set-EamHealthStatusAcl,Assert-EamHealthStatusAcl,Write-EamProtectedMonitorStatus