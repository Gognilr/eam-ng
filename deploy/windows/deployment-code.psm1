Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force

function Get-EamDeploymentCodeSnapshot {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][object[]]$Files)
    # 规格：08 / Q-304；输入只能是已验证ZIP返回的内部Files快照。
    if($Files.Count -gt 100000) { throw '发布成员超过部署脚本技术上限。' }
    $snapshot=New-Object 'Collections.Generic.Dictionary[string,string]' ([StringComparer]::Ordinal)
    foreach($member in $Files) {
        $path=[string]$member.Path
        if(-not $path.StartsWith('deploy/windows/',[StringComparison]::Ordinal)) { continue }
        $name=$path.Substring('deploy/windows/'.Length)
        if($name.Contains('/')) { continue }
        if($name -imatch '\.cs$' -and $name -cne 'PgBackupManifestReader.cs') { throw '发布包含未许可运维C#源。' }
        if($name -cnotmatch '^[A-Za-z0-9-]+\.(ps1|psm1)$' -and $name -cne 'PgBackupManifestReader.cs') { continue }
        $hash=[string]$member.Sha256
        if($hash -notmatch '^[a-fA-F0-9]{64}$' -or $snapshot.ContainsKey($name)) { throw '部署脚本快照重复或摘要无效。' }
        $snapshot.Add($name,$hash.ToLowerInvariant())
    }
    foreach($name in @('install.ps1','upgrade.ps1','upgrade.psm1','rollback.ps1','task-runner.ps1',
        'deployment-code.psm1','deployment-materials.psm1','upgrade-journal.psm1','metadata-json.psm1','native-json-query.psm1','native-tool-version.psm1','ordinary-path.psm1','ordinary-copy.psm1','backup-association.psm1',
        'pg-backup-manifest.psm1','runtime-report.psm1','PgBackupManifestReader.cs')) {
        if(-not $snapshot.ContainsKey($name)) { throw '受信发布包缺少必需运维脚本。' }
    }
    return $snapshot
}

function Assert-EamDeploymentCodeDirectory {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Path,
          [Parameter(Mandatory=$true)][Collections.Generic.Dictionary[string,string]]$Snapshot)
    $directory=Assert-EamOrdinaryPath -Path $Path
    if(-not $directory.PSIsContainer -or $Snapshot.Count -lt 16 -or $Snapshot.Count -gt 100000) {
        throw '运维脚本目录或受信快照无效。'
    }
    $seen=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
    $hashes=@{}
    $itemCount=0
    $totalBytes=[long]0
    foreach($entry in $directory.EnumerateFiles()) {
        $itemCount++
        if($itemCount -gt 100000) { throw '运维脚本目录成员超过技术上限。' }
        if($entry.Extension -ieq '.cs' -and $entry.Name -cne 'PgBackupManifestReader.cs') { throw '运维目录含未知C#源。' }
        if($entry.Extension -notin @('.ps1','.psm1') -and $entry.Name -cne 'PgBackupManifestReader.cs') { continue }
        $file=Assert-EamOrdinaryPath -Path $entry.FullName
        if($file.PSIsContainer -or $file.Name -cnotmatch '^[A-Za-z0-9-]+\.(ps1|psm1)$' -and
            $file.Name -cne 'PgBackupManifestReader.cs' -or -not $seen.Add($file.Name) -or
            -not $Snapshot.ContainsKey($file.Name)) { throw '运维脚本集合与受信发布包不一致。' }
        $stream=[IO.File]::Open($file.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
        $sha=$null
        $buffer=$null
        try {
            $sha=[Security.Cryptography.SHA256]::Create()
            $length=$stream.Length
            if($length -le 0 -or $length -gt 1073741824 -or $totalBytes+$length -gt 4294967296) {
                throw '运维脚本长度超过发布技术边界。'
            }
            $buffer=New-Object byte[] 65536
            $readBytes=[long]0
            while(($read=$stream.Read($buffer,0,$buffer.Length)) -gt 0) {
                $readBytes+=$read
                if($readBytes -gt $length -or $readBytes -gt 1073741824 -or $totalBytes+$readBytes -gt 4294967296) {
                    throw '实际脚本读取超过预检长度或发布技术边界。'
                }
                $null=$sha.TransformBlock($buffer,0,$read,$buffer,0)
            }
            $null=$sha.TransformFinalBlock([byte[]]@(),0,0)
            $hash=([BitConverter]::ToString($sha.Hash)).Replace('-','').ToLowerInvariant()
            if($readBytes -ne $length -or $stream.Position -ne $length -or $stream.Length -ne $length -or $hash -cne $Snapshot[$file.Name]) {
                throw '运维脚本与受信发布摘要不一致。'
            }
            $totalBytes+=$length
            $hashes.Add($file.FullName,$hash)
        } finally {
            try { if($null -ne $sha) { $sha.Dispose() } }
            finally {
                try { $stream.Dispose() }
                finally { if($null -ne $buffer) { [Array]::Clear($buffer,0,$buffer.Length) } }
            }
        }
    }
    if($seen.Count -ne $Snapshot.Count) { throw '运维目录缺少受信发布脚本。' }
    return $hashes
}

function Assert-EamDeploymentCodeReadAcl {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$Path)
    $items=@(Get-EamOrdinaryTree -Path $Path)
    foreach($item in $items) {
        $null=Assert-EamOrdinaryPath -Path $item.FullName
        $acl=Get-Acl -LiteralPath $item.FullName -ErrorAction Stop
        if(-not $acl.AreAccessRulesProtected -or $acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -cne 'S-1-5-32-544') { throw '部署代码所有者或保护ACL无效。' }
        $rules=@($acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]))
        $seen=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
        foreach($rule in $rules) {
            $sid=$rule.IdentityReference.Value
            if($rule.IsInherited -or $rule.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow -or
                -not $seen.Add($sid) -or $rule.PropagationFlags -ne [Security.AccessControl.PropagationFlags]::None) { throw '部署代码ACL主体或传播无效。' }
            $administrative=$sid -in @('S-1-5-18','S-1-5-32-544')
            if(-not $administrative -and $sid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$') { throw '部署代码存在未批准读取主体。' }
            $expected=if($administrative){[Security.AccessControl.FileSystemRights]::FullControl}else{[Security.AccessControl.FileSystemRights]::ReadAndExecute}
            $mask=-bnot [Security.AccessControl.FileSystemRights]::Synchronize
            if(($rule.FileSystemRights -band $mask) -ne ($expected -band $mask)) { throw '部署代码存在非预期写权限。' }
            $inheritance=[Security.AccessControl.InheritanceFlags]::ContainerInherit -bor [Security.AccessControl.InheritanceFlags]::ObjectInherit
            if(($item.PSIsContainer -and $rule.InheritanceFlags -notin @([Security.AccessControl.InheritanceFlags]::None,$inheritance)) -or
                (-not $item.PSIsContainer -and $rule.InheritanceFlags -ne [Security.AccessControl.InheritanceFlags]::None)) { throw '部署代码ACL继承标志无效。' }
        }
        if(-not $seen.Contains('S-1-5-18') -or -not $seen.Contains('S-1-5-32-544')) { throw '部署代码缺少管理保护主体。' }
    }
}

Export-ModuleMember -Function Get-EamDeploymentCodeSnapshot, Assert-EamDeploymentCodeDirectory, Assert-EamDeploymentCodeReadAcl
