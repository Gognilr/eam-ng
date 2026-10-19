[Console]::InputEncoding=New-Object Text.UTF8Encoding($false)
[Console]::OutputEncoding=New-Object Text.UTF8Encoding($false)
$ErrorActionPreference='Stop'
Set-StrictMode -Version Latest
function Assert-StateAcl($item,$monitorSid,$readerSid) {
    if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw '状态路径无效' }
    $acl=Get-Acl -LiteralPath $item.FullName -ErrorAction Stop
    $owner=$acl.GetOwner([Security.Principal.SecurityIdentifier]).Value
    if ($owner -notin @("S-1-5-18","S-1-5-32-544",$monitorSid)) { throw "状态所有者无效" }
    $rules=@($acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]))
    if (-not $acl.AreAccessRulesProtected -or $rules.Count -ne 4) { throw '状态ACL无效' }
    $seen=@{}
    foreach($rule in $rules) {
        $sid=$rule.IdentityReference.Value
        if ($seen.ContainsKey($sid) -or $sid -notin @('S-1-5-18','S-1-5-32-544',$monitorSid,$readerSid) -or $rule.IsInherited -or $rule.AccessControlType -ne 'Allow') { throw '状态主体无效' }
        $seen[$sid]=$true
        $expected=if($sid -eq $monitorSid){[Security.AccessControl.FileSystemRights]::Modify}elseif($sid -eq $readerSid){[Security.AccessControl.FileSystemRights]::ReadAndExecute}else{[Security.AccessControl.FileSystemRights]::FullControl}
        if (($rule.FileSystemRights -band (-bnot [Security.AccessControl.FileSystemRights]::Synchronize)) -ne ($expected -band (-bnot [Security.AccessControl.FileSystemRights]::Synchronize))) { throw '状态权限无效' }
    }
}
try {
    $raw=[Console]::In.ReadToEnd()
    if ($raw.Length -gt 4096) { throw '读取请求无效' }
    $request=ConvertFrom-Json $raw
    if ([IO.Path]::GetPathRoot($request.path) -notmatch '^[A-Za-z]:\\$' -or [string]::IsNullOrWhiteSpace($request.monitorAccount) -or [string]::IsNullOrWhiteSpace($request.readerAccount)) { throw '配置无效' }
    $monitorSid=(New-Object Security.Principal.NTAccount($request.monitorAccount)).Translate([Security.Principal.SecurityIdentifier]).Value
    $readerSid=(New-Object Security.Principal.NTAccount($request.readerAccount)).Translate([Security.Principal.SecurityIdentifier]).Value
    $identity=[Security.Principal.WindowsIdentity]::GetCurrent()
    try {
        $principal=New-Object Security.Principal.WindowsPrincipal($identity)
        if ($identity.User.Value -ne $readerSid -or $identity.IsSystem -or $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator) -or
            $monitorSid -eq $readerSid -or $monitorSid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$' -or $readerSid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$') { throw '读取身份无效' }
        foreach($group in $identity.Groups) { if ($group.Value -eq 'S-1-5-32-544') { throw '读取身份属于管理员组' } }
    } finally { $identity.Dispose() }
        if ($request.path -match '[\x00-\x1f*?]' -or $request.path.Substring(2).Contains(':')) { throw '路径文字无效' }
    $full=[IO.Path]::GetFullPath($request.path)
    if ([IO.Path]::GetFileName($full.TrimEnd([char]'\')) -ine 'nas-status') { throw '状态目录不是固定NAS叶目录' }
    $root=[IO.Path]::GetPathRoot($full)
    $drive=New-Object IO.DriveInfo($root)
    if ($drive.DriveType -ne [IO.DriveType]::Fixed) { throw '状态目录不是本机固定盘' }
    $prefix=$root
    foreach($part in $full.Substring($root.Length).Split([char]'\')) {
        if ([string]::IsNullOrEmpty($part)) { continue }
        $prefix=Join-Path $prefix $part
        $attributes=[IO.File]::GetAttributes($prefix)
        if (($attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0 -or ($attributes -band [IO.FileAttributes]::Directory) -eq 0) { throw '状态祖先路径无效' }
    }
    $directory=Get-Item -LiteralPath $full -Force -ErrorAction Stop
    if (-not $directory.PSIsContainer) { throw '状态目录无效' }
    Assert-StateAcl $directory $monitorSid $readerSid
    $latest=$null; $count=0
    foreach($path in [IO.Directory]::EnumerateFileSystemEntries($directory.FullName)) {
        $count++
        if ($count -gt 100000) { throw '目录超过读取上限' }
        $name=[IO.Path]::GetFileName($path)
        if ($name -like 'nas-*.json') {
            if ($name -cnotmatch '^nas-\d{8}T\d{13}Z-[a-f0-9]{32}\.json$') { throw '状态文件名无效' }
            if ($null -eq $latest -or [string]::CompareOrdinal($name,[IO.Path]::GetFileName($latest)) -gt 0) { $latest=$path }
        }
    }
    if ($null -eq $latest) { throw '状态缺失' }
    $file=Get-Item -LiteralPath $latest -Force -ErrorAction Stop
    Assert-StateAcl $file $monitorSid $readerSid
    if ($file.PSIsContainer -or $file.Length -gt 65536) { throw '状态文件无效' }
    $stream=New-Object IO.FileStream($file.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
    try {
        $bytes=New-Object byte[] 65537
        $used=0
        while($used -lt $bytes.Length -and ($read=$stream.Read($bytes,$used,$bytes.Length-$used)) -gt 0) { $used+=$read }
        if ($used -gt 65536) { throw '状态超过读取上限' }
        $rawState=(New-Object Text.UTF8Encoding($false,$true)).GetString($bytes,0,$used)
        if (-not $rawState.TrimStart().StartsWith("{")) { throw "状态根必须为对象" }
    } finally { $stream.Dispose() }
    # Q-338：保留原字节JSON语义，后端严格拒绝重复键；不经ConvertFrom-Json重序列化。
    $prefix=$root
    foreach($part in $full.Substring($root.Length).Split([char]'\')) {
        if ([string]::IsNullOrEmpty($part)) { continue }
        $prefix=Join-Path $prefix $part
        $attributes=[IO.File]::GetAttributes($prefix)
        if (($attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0 -or ($attributes -band [IO.FileAttributes]::Directory) -eq 0) { throw '状态祖先读取期间变化' }
    }
    $afterDirectory=Get-Item -LiteralPath $full -Force -ErrorAction Stop
    $afterFile=Get-Item -LiteralPath $latest -Force -ErrorAction Stop
    Assert-StateAcl $afterDirectory $monitorSid $readerSid
    Assert-StateAcl $afterFile $monitorSid $readerSid
    if (-not $afterDirectory.PSIsContainer -or $afterFile.PSIsContainer -or $afterFile.Length -ne $used) { throw '状态读取期间变化' }
    [Console]::Out.Write($rawState)
} catch { exit 1 }