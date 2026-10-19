Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force

function Initialize-EamMaintenanceFileLeaseType {
    if ('Eam.Deployment.MaintenanceFileLease' -as [type]) { return }
    Add-Type -TypeDefinition @'
using System;
using System.Collections.Generic;
using System.IO;
using System.Threading;
namespace Eam.Deployment {
    public sealed class MaintenanceFileLease : IDisposable {
        sealed class Held { public FileStream Stream; public int Thread; public int References; }
        static readonly Dictionary<string,Held> leases=new Dictionary<string,Held>(StringComparer.OrdinalIgnoreCase);
        readonly string path; bool disposed;
        MaintenanceFileLease(string path) { this.path=path; }
        public static MaintenanceFileLease TryAcquire(string path) {
            lock(leases) {
                Held held;
                if(leases.TryGetValue(path,out held)) {
                    if(held.Thread!=Thread.CurrentThread.ManagedThreadId) return null;
                    held.References++; return new MaintenanceFileLease(path);
                }
                FileStream stream;
                try { stream=new FileStream(path,FileMode.Open,FileAccess.ReadWrite,FileShare.None); }
                catch(IOException ex) { int code=ex.HResult & 65535; if(code==32 || code==33) return null; throw; }
                leases.Add(path,new Held { Stream=stream, Thread=Thread.CurrentThread.ManagedThreadId, References=1 });
                return new MaintenanceFileLease(path);
            }
        }
        public void Dispose() {
            lock(leases) {
                if(disposed) return;
                Held held=leases[path];
                if(held.Thread!=Thread.CurrentThread.ManagedThreadId) throw new InvalidOperationException("维护锁不能跨线程释放。");
                if(--held.References==0) { held.Stream.Dispose(); leases.Remove(path); }
                disposed=true;
            }
        }
    }
}
'@
}

function Enter-EamMaintenanceFileLease {
    param([Parameter(Mandatory = $true)][string]$InstallRoot)
    $root = Assert-EamReleaseOrdinaryPath -Path $InstallRoot
    $control = Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'maintenance-control')
    $file = Assert-EamReleaseOrdinaryPath -Path (Join-Path $control.FullName 'control.lock')
    if (-not $control.PSIsContainer -or $file.PSIsContainer -or $file.Length -ne 0) { throw '维护共享锁目录或文件无效。' }
    foreach ($item in @($control,$file)) {
        $acl = Get-Acl -LiteralPath $item.FullName
        if (-not $acl.AreAccessRulesProtected) { throw '维护共享锁 ACL 必须保护。' }
        $rules = @($acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]))
        if ($rules.Count -lt 2 -or $rules.Count -gt 3) { throw '维护共享锁 ACL 主体异常。' }
        $seen = @{}
        foreach ($rule in $rules) {
            $sid = $rule.IdentityReference.Value
            if ($rule.IsInherited -or $rule.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow -or $seen.ContainsKey($sid)) { throw '维护共享锁 ACL 异常。' }
            if ($sid -notin @('S-1-5-18','S-1-5-32-544')) {
                if ($sid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$' -or
                    ([int]$rule.FileSystemRights -band (-bnot ([int][Security.AccessControl.FileSystemRights]::Modify -bor [int][Security.AccessControl.FileSystemRights]::Synchronize))) -ne 0) { throw '维护共享锁低权身份有额外管理权限。' }
            } elseif (([int]$rule.FileSystemRights -band [int][Security.AccessControl.FileSystemRights]::FullControl) -ne [int][Security.AccessControl.FileSystemRights]::FullControl) { throw '维护共享锁缺少管理员控制。' }
            $seen[$sid]=$true
        }
        if (-not $seen.ContainsKey('S-1-5-18') -or -not $seen.ContainsKey('S-1-5-32-544')) { throw '维护共享锁缺少固定管理主体。' }
    }
    Initialize-EamMaintenanceFileLeaseType
    return [Eam.Deployment.MaintenanceFileLease]::TryAcquire($file.FullName)
}

Export-ModuleMember -Function Enter-EamMaintenanceFileLease
