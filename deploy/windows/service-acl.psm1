Set-StrictMode -Version Latest

Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force

function Set-EamServiceDirectoryAcl {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Path,
          [Parameter(Mandatory = $true)][string]$IdentitySid,
          [Parameter(Mandatory = $true)][ValidateSet('ReadAndExecute','Modify')][string]$Rights)
    if ($IdentitySid -in @('S-1-5-18','S-1-5-19','S-1-5-20','S-1-5-32-544')) { throw '服务目录不能授予内置高权服务身份。' }
    $root = Assert-EamOrdinaryPath -Path $Path
    if (-not $root.PSIsContainer -or ($root.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw '服务目录必须是普通目录。' }
    $children = @(Get-EamOrdinaryTree -Path $root.FullName -IncludeRoot $false)
    foreach ($item in @($root) + $children) {
        if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw '服务目录含重解析点。' }
    }
    foreach ($item in @($root) + $children) {
        $null = Assert-EamOrdinaryPath -Path $item.FullName
        $acl = if ($item.PSIsContainer) { New-Object Security.AccessControl.DirectorySecurity } else { New-Object Security.AccessControl.FileSecurity }
        $acl.SetAccessRuleProtection($true, $false)
        $acl.SetOwner((New-Object Security.Principal.SecurityIdentifier('S-1-5-32-544')))
        foreach ($sid in @('S-1-5-18','S-1-5-32-544',$IdentitySid)) {
            $principal = New-Object Security.Principal.SecurityIdentifier($sid)
            $access = if ($sid -eq $IdentitySid) { [Security.AccessControl.FileSystemRights]::$Rights } else { [Security.AccessControl.FileSystemRights]::FullControl }
            if ($item.PSIsContainer) {
                $rule = New-Object Security.AccessControl.FileSystemAccessRule($principal,$access,
                    ([Security.AccessControl.InheritanceFlags]::ContainerInherit -bor [Security.AccessControl.InheritanceFlags]::ObjectInherit),
                    [Security.AccessControl.PropagationFlags]::None,[Security.AccessControl.AccessControlType]::Allow)
            } else { $rule = New-Object Security.AccessControl.FileSystemAccessRule($principal,$access,[Security.AccessControl.AccessControlType]::Allow) }
            $acl.AddAccessRule($rule)
        }
        Set-Acl -LiteralPath $item.FullName -AclObject $acl -ErrorAction Stop
    }
}

function Assert-EamServiceDirectoryAcl {
    param([Parameter(Mandatory = $true)][string]$Path,
          [Parameter(Mandatory = $true)][string]$IdentitySid,
          [Parameter(Mandatory = $true)][ValidateSet('Read','ReadAndExecute','Modify')][string]$Rights,
          [bool]$IncludeChildren = $true)
    $items = @(Assert-EamOrdinaryPath -Path $Path)
    if ($IncludeChildren -and $items[0].PSIsContainer) { $items = @(Get-EamOrdinaryTree -Path $Path) }
    foreach ($item in $items) {
        $null = Assert-EamOrdinaryPath -Path $item.FullName
        $acl = Get-Acl -LiteralPath $item.FullName -ErrorAction Stop
        if (-not $acl.AreAccessRulesProtected) { throw '服务目录 ACL 未保护。' }
        $rules = @($acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]))
        if ($rules.Count -ne 3) { throw '服务目录 ACL 包含额外规则。' }
        $seen = New-Object 'Collections.Generic.HashSet[string]'
        foreach ($rule in $rules) {
            $sid = $rule.IdentityReference.Value
            if ($rule.IsInherited -or $rule.AccessControlType -ne 'Allow' -or -not $seen.Add($sid) -or
                $sid -notin @('S-1-5-18','S-1-5-32-544',$IdentitySid)) { throw '服务目录 ACL 主体不匹配。' }
            $required = if ($sid -eq $IdentitySid) { [Security.AccessControl.FileSystemRights]::$Rights } else { [Security.AccessControl.FileSystemRights]::FullControl }
            # Win32 为非拒绝规则自动添加 Synchronize，仅允许该附加位。
            $actual = $rule.FileSystemRights -band (-bnot [Security.AccessControl.FileSystemRights]::Synchronize)
            $expected = $required -band (-bnot [Security.AccessControl.FileSystemRights]::Synchronize)
            if ($actual -ne $expected) { throw '服务目录 ACL 权限不匹配。' }
        }
    }
}

function Set-EamServiceFileAcl {
    param([Parameter(Mandatory = $true)][string]$Path,
          [Parameter(Mandatory = $true)][string]$IdentitySid,
          [Parameter(Mandatory = $true)][ValidateSet('Read','ReadAndExecute','Modify')][string]$Rights,
          [bool]$IncludeSystem = $true)
    $item = Assert-EamOrdinaryPath -Path $Path
    if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0 -or
        $IdentitySid -in @('S-1-5-18','S-1-5-19','S-1-5-20','S-1-5-32-544')) { throw '受保护文件或低权身份无效。' }
    $acl = New-Object Security.AccessControl.FileSecurity
    $acl.SetAccessRuleProtection($true,$false)
    $acl.SetOwner((New-Object Security.Principal.SecurityIdentifier('S-1-5-32-544')))
    $principals = @('S-1-5-32-544',$IdentitySid)
    if ($IncludeSystem) { $principals += 'S-1-5-18' }
    foreach ($sid in $principals) {
        $rightsValue = if ($sid -eq $IdentitySid) { [Security.AccessControl.FileSystemRights]::$Rights } else { [Security.AccessControl.FileSystemRights]::FullControl }
        $acl.AddAccessRule((New-Object Security.AccessControl.FileSystemAccessRule(
            (New-Object Security.Principal.SecurityIdentifier($sid)),$rightsValue,[Security.AccessControl.AccessControlType]::Allow)))
    }
    Set-Acl -LiteralPath $item.FullName -AclObject $acl -ErrorAction Stop
}

function Add-EamDirectoryReader {
    param([Parameter(Mandatory = $true)][string]$Path,
          [Parameter(Mandatory = $true)][string]$IdentitySid)
    if ($IdentitySid -in @('S-1-5-18','S-1-5-19','S-1-5-20','S-1-5-32-544')) { throw '只可增加明确低权读取身份。' }
    $items=@(Get-EamOrdinaryTree -Path $Path)
    $updates=New-Object 'Collections.Generic.List[object]'
    $sid=New-Object Security.Principal.SecurityIdentifier($IdentitySid)
    foreach ($item in $items) {
        $null = Assert-EamOrdinaryPath -Path $item.FullName
        if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw '共享脚本目录存在重解析点。' }
        $acl=Get-Acl -LiteralPath $item.FullName
        if (-not $acl.AreAccessRulesProtected) { throw '共享脚本目录尚未保护 ACL。' }
        $rule=New-Object Security.AccessControl.FileSystemAccessRule($sid,[Security.AccessControl.FileSystemRights]::ReadAndExecute,[Security.AccessControl.AccessControlType]::Allow)
        $acl.AddAccessRule($rule)
        $updates.Add([pscustomobject]@{Path=$item.FullName; Acl=$acl})
    }
    foreach($update in $updates) {
        $null=Assert-EamOrdinaryPath -Path $update.Path
        Set-Acl -LiteralPath $update.Path -AclObject $update.Acl -ErrorAction Stop
    }
}

Export-ModuleMember -Function Set-EamServiceDirectoryAcl, Assert-EamServiceDirectoryAcl, Set-EamServiceFileAcl, Add-EamDirectoryReader
