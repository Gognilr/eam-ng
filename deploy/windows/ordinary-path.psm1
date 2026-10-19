Set-StrictMode -Version Latest

function Assert-EamOrdinaryPath {
    param([Parameter(Mandatory = $true)][string]$Path,
          [switch]$AllowMissingTail)
    if ($Path -notmatch '^(?:[A-Za-z]:\\|\\\\[^\\]+\\[^\\]+)' -or
        $Path.StartsWith('\\?\') -or $Path.StartsWith('\\.\')) { throw '路径必须是普通绝对路径。' }
    $fullPath = [IO.Path]::GetFullPath($Path)
    $root = [IO.Path]::GetPathRoot($fullPath)
    $relative = $fullPath.Substring($root.Length).TrimEnd('\')
    if ($relative.Contains(':')) { throw '路径不能指定备用数据流。' }
    $current = $root
    $segments = @($relative.Split('\') | Where-Object { $_.Length -gt 0 })
    for ($index = 0; $index -le $segments.Count; $index++) {
        try { $attributes = [IO.File]::GetAttributes($current) }
        catch [IO.FileNotFoundException] { if ($AllowMissingTail -and $index -gt 0) { return $null }; throw }
        catch [IO.DirectoryNotFoundException] { if ($AllowMissingTail -and $index -gt 0) { return $null }; throw }
        if (($attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw '路径不能包含重解析点。' }
        if ($index -lt $segments.Count) {
            if (($attributes -band [IO.FileAttributes]::Directory) -eq 0) { throw '路径祖先必须是普通目录。' }
            $current = Join-Path $current $segments[$index]
        }
    }
    return Get-Item -LiteralPath $fullPath -Force -ErrorAction Stop
}

function Get-EamOrdinaryTree {
    param([Parameter(Mandatory = $true)][string]$Path,
          [bool]$IncludeRoot = $true)
    # 规格：08 / Q-292；完整有界盘点后才返回，禁止递归先穿越链接。
    $root = Assert-EamOrdinaryPath -Path $Path
    if (-not $root.PSIsContainer) { throw '目录盘点根必须是普通目录。' }
    $items = New-Object 'Collections.Generic.List[object]'
    $pending = New-Object 'Collections.Generic.Stack[string]'
    $items.Add($root)
    $pending.Push($root.FullName)
    while ($pending.Count -gt 0) {
        $directory = Assert-EamOrdinaryPath -Path $pending.Pop()
        if (-not $directory.PSIsContainer) { throw '目录盘点期间路径类型改变。' }
        foreach ($entry in $directory.EnumerateFileSystemInfos()) {
            if ($items.Count -ge 100000) { throw '目录盘点超过100000项，不修改权限。' }
            if (($entry.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw '目录盘点含重解析点，不修改权限。' }
            $item = Assert-EamOrdinaryPath -Path $entry.FullName
            $items.Add($item)
            if ($item.PSIsContainer) { $pending.Push($item.FullName) }
        }
    }
    if ($IncludeRoot) { return $items.ToArray() }
    return @($items | Select-Object -Skip 1)
}

function Invoke-EamOrdinaryTreeScan {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Path,
          [scriptblock]$OnFile,
          [scriptblock]$OnDirectory)
    # Q-299：备份按 TB 规模设计，不套用发布/ACL 的完整清单项数限制。
    $root = Assert-EamOrdinaryPath -Path $Path
    if (-not $root.PSIsContainer) { throw '备份扫描根必须是普通目录。' }
    $pending = New-Object 'Collections.Generic.Stack[object]'
    $stats = @{ SizeBytes = [long]0; FileCount = [long]0; DirectoryCount = [long]1 }
    try {
        $pending.Push([pscustomobject]@{ Path = $root.FullName; Enumerator = $root.EnumerateFileSystemInfos().GetEnumerator() })
        while ($pending.Count -gt 0) {
            $frame = $pending.Peek()
            $scanDirectory = Assert-EamOrdinaryPath -Path $frame.Path
            if (-not $scanDirectory.PSIsContainer) { throw '扫描期间目录类型改变。' }
            if (-not $frame.Enumerator.MoveNext()) {
                $completed = $pending.Pop()
                if ($completed.Enumerator -is [IDisposable]) { $completed.Enumerator.Dispose() }
                continue
            }
            $entry = $frame.Enumerator.Current
            if (($entry.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw '备份扫描含重解析点。' }
            $item = Assert-EamOrdinaryPath -Path $entry.FullName
            if ($item.PSIsContainer) {
                if ($stats.DirectoryCount -eq [long]::MaxValue) { throw '备份目录计数溢出。' }
                $stats.DirectoryCount++
                if ($null -ne $OnDirectory) { $null = & $OnDirectory $item }
                $pending.Push([pscustomobject]@{ Path = $item.FullName; Enumerator = $item.EnumerateFileSystemInfos().GetEnumerator() })
            } else {
                $length = [long]$item.Length
                if ($length -lt 0 -or $length -gt ([long]::MaxValue - $stats.SizeBytes) -or $stats.FileCount -eq [long]::MaxValue) {
                    throw '备份文件统计溢出。'
                }
                $stats.SizeBytes += $length
                $stats.FileCount++
                if ($null -ne $OnFile) { $null = & $OnFile $item }
            }
        }
        return [pscustomobject]$stats
    } finally {
        $disposeFailed = $false
        while ($pending.Count -gt 0) {
            $remaining = $pending.Pop()
            try {
                if ($remaining.Enumerator -is [IDisposable]) { $remaining.Enumerator.Dispose() }
            } catch { $disposeFailed = $true }
        }
        if ($disposeFailed) { throw '备份扫描枚举器未能全部确认释放。' }
    }
}

function Assert-EamAdministrativeDirectoryAcl {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Path)
    $directory=Assert-EamOrdinaryPath -Path $Path
    if (-not $directory.PSIsContainer) { throw '安装管理根必须是普通目录。' }
    $acl=Get-Acl -LiteralPath $directory.FullName -ErrorAction Stop
    if (-not $acl.AreAccessRulesProtected -or
        $acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -cne 'S-1-5-32-544') {
        throw '安装管理根所有者或保护ACL无效。'
    }
    $rules=@($acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]))
    if ($rules.Count -ne 2) { throw '安装管理根包含非预期ACL规则。' }
    $seen=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
    $inheritance=[Security.AccessControl.InheritanceFlags]::ContainerInherit -bor [Security.AccessControl.InheritanceFlags]::ObjectInherit
    foreach($rule in $rules) {
        $sid=$rule.IdentityReference.Value
        if ($sid -notin @('S-1-5-18','S-1-5-32-544') -or -not $seen.Add($sid) -or $rule.IsInherited -or
            $rule.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow -or
            $rule.FileSystemRights -ne [Security.AccessControl.FileSystemRights]::FullControl -or
            $rule.InheritanceFlags -ne $inheritance -or
            $rule.PropagationFlags -ne [Security.AccessControl.PropagationFlags]::None) {
            throw '安装管理根ACL主体、权限或传播方式不符。'
        }
    }
}

function New-EamExclusiveDirectory {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Path,
          [switch]$ProtectedForAdministrators)
    # Q-300：Directory.CreateDirectory复用已存在目录，不能作为本次归属证据。
    $existing = Assert-EamOrdinaryPath -Path $Path -AllowMissingTail
    if ($null -ne $existing) { throw '排他创建目标已存在，拒绝复用。' }
    $fullPath = [IO.Path]::GetFullPath($Path).TrimEnd('\')
    $parent = Assert-EamOrdinaryPath -Path ([IO.Path]::GetDirectoryName($fullPath))
    if (-not $parent.PSIsContainer) { throw '排他创建父目录必须已是普通目录。' }
    if (-not ('Eam.Deployment.ExclusiveDirectory' -as [type])) {
        Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
namespace Eam.Deployment {
    public static class ExclusiveDirectory {
        [StructLayout(LayoutKind.Sequential)]
        private struct SecurityAttributes {
            public int Length;
            public IntPtr Descriptor;
            [MarshalAs(UnmanagedType.Bool)] public bool InheritHandle;
        }
        [DllImport("kernel32.dll", EntryPoint="CreateDirectoryW", CharSet=CharSet.Unicode, ExactSpelling=true, SetLastError=true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        private static extern bool CreateDirectory(string path, IntPtr securityAttributes);
        public static void Create(string path) { Create(path, null); }
        public static void Create(string path, byte[] descriptor) {
            GCHandle pin = default(GCHandle);
            IntPtr attributes = IntPtr.Zero;
            try {
                if (descriptor != null) {
                    if (descriptor.Length == 0) throw new InvalidOperationException("目录保护描述符无效。");
                    pin = GCHandle.Alloc(descriptor, GCHandleType.Pinned);
                    var security = new SecurityAttributes();
                    security.Length = Marshal.SizeOf(typeof(SecurityAttributes));
                    security.Descriptor = pin.AddrOfPinnedObject();
                    security.InheritHandle = false;
                    attributes = Marshal.AllocHGlobal(security.Length);
                    Marshal.StructureToPtr(security, attributes, false);
                }
                if (!CreateDirectory(path, attributes))
                    throw new InvalidOperationException("普通目录排他创建失败，不复用或覆盖。");
            } finally {
                try { if (attributes != IntPtr.Zero) Marshal.FreeHGlobal(attributes); }
                finally { if (pin.IsAllocated) pin.Free(); }
            }
        }
    }
}
'@
    }
    $descriptor=$null
    try {
        if ($ProtectedForAdministrators) {
            $acl=New-Object Security.AccessControl.DirectorySecurity
            $acl.SetSecurityDescriptorSddlForm('O:BAG:BAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)')
            $descriptor=$acl.GetSecurityDescriptorBinaryForm()
            [Eam.Deployment.ExclusiveDirectory]::Create($fullPath,$descriptor)
        } else { [Eam.Deployment.ExclusiveDirectory]::Create($fullPath) }
    } finally { if ($null -ne $descriptor) { [Array]::Clear($descriptor,0,$descriptor.Length) } }
    # 调用方成功取得结果才记录所有权；复核失败保留未知现场。
    $created = Assert-EamOrdinaryPath -Path $fullPath
    if (-not $created.PSIsContainer) { throw '排他创建后的目录类型改变。' }
    if ($ProtectedForAdministrators) { Assert-EamAdministrativeDirectoryAcl -Path $fullPath }
    return $created
}

function Read-EamOrdinaryMetadataSnapshot {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Path,
          [Parameter(Mandatory=$true)][ValidateRange(1,1048576)][int]$MaximumBytes)
    # Q-302：仅小型运维元数据；不套用到PG完整清单或业务备份。
    $file = Assert-EamOrdinaryPath -Path $Path
    if ($file.PSIsContainer) { throw '元数据必须是普通文件。' }
    $stream = $null
    $buffer = $null
    $sha = $null
    try {
        $stream = New-Object IO.FileStream($file.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
        $length = $stream.Length
        if ($length -gt $MaximumBytes) { throw '元数据超过读取上限。' }
        $buffer = New-Object byte[] ($MaximumBytes + 1)
        $count = 0
        while ($count -lt $buffer.Length) {
            $read = $stream.Read($buffer,$count,$buffer.Length - $count)
            if ($read -eq 0) { break }
            $count += $read
            if ($count -gt $MaximumBytes) { throw '元数据实际读取超过上限。' }
        }
        if ($count -ne $length -or $stream.Length -ne $length) { throw '元数据读取期间长度变化。' }
        $sha = [Security.Cryptography.SHA256]::Create()
        $hash = ([BitConverter]::ToString($sha.ComputeHash($buffer,0,$count))).Replace('-','').ToLowerInvariant()
        $offset = 0
        if ($count -ge 3 -and $buffer[0] -eq 239 -and $buffer[1] -eq 187 -and $buffer[2] -eq 191) { $offset = 3 }
        $text = (New-Object Text.UTF8Encoding($false,$true)).GetString($buffer,$offset,$count - $offset)
        return [pscustomobject]@{ Text=$text; Sha256=$hash; Length=[long]$count }
    } finally {
        try { if ($null -ne $sha) { $sha.Dispose() } }
        finally {
            try { if ($null -ne $stream) { $stream.Dispose() } }
            finally { if ($null -ne $buffer) { [Array]::Clear($buffer,0,$buffer.Length) } }
        }
    }
}

function Read-EamOrdinaryJsonLinesSnapshot {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Path,
          [Parameter(Mandatory=$true)][ValidateRange(1,1048576)][int]$MaximumBytes,
          [Parameter(Mandatory=$true)][ValidateRange(1,2048)][int]$MaximumRecords,
          [switch]$IgnoreWhitespace)
    # Q-305：小型journal按已读快照逐行，不将文件无界展开为记录数组。
    $snapshot=Read-EamOrdinaryMetadataSnapshot -Path $Path -MaximumBytes $MaximumBytes
    $lines=New-Object 'Collections.Generic.List[string]'
    $reader=New-Object IO.StringReader($snapshot.Text)
    try {
        while($null -ne ($line=$reader.ReadLine())) {
            if($line.Length -eq 0 -or ($IgnoreWhitespace -and [string]::IsNullOrWhiteSpace($line))) { continue }
            if($lines.Count -ge $MaximumRecords) { throw '维护记录数量超过技术读取上限。' }
            $lines.Add($line)
        }
        if($lines.Count -eq 0) { throw '维护记录为空。' }
        return [pscustomobject]@{ Lines=$lines.ToArray(); Sha256=$snapshot.Sha256; Length=$snapshot.Length }
    } finally { $reader.Dispose() }
}

function Assert-EamOrdinaryEmptyDirectory {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Path)
    # Q-342：空目录断言只需第一个条目，不为拒绝已有业务卷收集完整目录。
    $directory=Assert-EamOrdinaryPath -Path $Path
    if(-not $directory.PSIsContainer) { throw '必须指定已有普通空目录。' }
    $enumerator=$null
    try {
        $enumerator=[IO.Directory]::EnumerateFileSystemEntries($directory.FullName).GetEnumerator()
        if($enumerator.MoveNext()) { throw '目录非空，拒绝接管既有材料。' }
    } finally { if($null -ne $enumerator) { $enumerator.Dispose() } }
    $after=Assert-EamOrdinaryPath -Path $directory.FullName
    if(-not $after.PSIsContainer -or $after.FullName -ine $directory.FullName) { throw '空目录核对期间路径变化。' }
    return $after
}
Export-ModuleMember -Function Assert-EamOrdinaryPath, Assert-EamOrdinaryEmptyDirectory, Get-EamOrdinaryTree, Invoke-EamOrdinaryTreeScan, New-EamExclusiveDirectory, Assert-EamAdministrativeDirectoryAcl, Read-EamOrdinaryMetadataSnapshot, Read-EamOrdinaryJsonLinesSnapshot
