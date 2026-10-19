Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'service-acl.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force

function Initialize-EamNativeServiceControl {
    if ('Eam.Deployment.ServiceIdentity' -as [type]) { return }
    Add-Type -TypeDefinition @'
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Security;
using System.Security.Principal;
namespace Eam.Deployment {
    public static class ServiceIdentity {
        [DllImport("advapi32.dll", CharSet=CharSet.Unicode, SetLastError=true)]
        static extern bool LogonUserW(string user, string domain, IntPtr password, int type, int provider, out IntPtr token);
        [DllImport("advapi32.dll", CharSet=CharSet.Unicode, SetLastError=true)]
        static extern IntPtr OpenSCManagerW(string machine, string database, uint access);
        [DllImport("advapi32.dll", CharSet=CharSet.Unicode, SetLastError=true)]
        static extern IntPtr OpenServiceW(IntPtr manager, string name, uint access);
        [DllImport("advapi32.dll", CharSet=CharSet.Unicode, SetLastError=true)]
        static extern bool ChangeServiceConfigW(IntPtr service, uint type, uint start, uint error,
            string path, string group, IntPtr tag, string dependencies, string account, IntPtr password, string display);
        [DllImport("advapi32.dll")] static extern bool CloseServiceHandle(IntPtr handle);
        [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr handle);
        public static void AssertReadable(string account, SecureString secret, string expectedSid, string[] paths) {
            if(secret==null || paths==null || paths.Length==0 || paths.Length>16) throw new InvalidOperationException("读取证明参数无效。");
            IntPtr password=IntPtr.Zero, token=IntPtr.Zero;
            try {
                string user=account, domain=null;
                int separator=account.IndexOf('\\');
                if(separator>=0) { domain=account.Substring(0,separator); user=account.Substring(separator+1); }
                password=Marshal.SecureStringToGlobalAllocUnicode(secret);
                if(!LogonUserW(user,domain,password,5,0,out token)) throw new InvalidOperationException("服务读取令牌未确认。");
                using(var identity=new WindowsIdentity(token)) {
                    if(identity.User.Value!=expectedSid || new WindowsPrincipal(identity).IsInRole(WindowsBuiltInRole.Administrator))
                        throw new InvalidOperationException("服务读取身份不匹配。");
                    foreach(var group in identity.Groups) if(group.Value=="S-1-5-32-544") throw new InvalidOperationException("服务读取身份具有管理权限。");
                    using(var scope=WindowsIdentity.Impersonate(token)) {
                        foreach(string path in paths) {
                            if(String.IsNullOrWhiteSpace(path) || !System.IO.Path.IsPathRooted(path)) throw new InvalidOperationException("服务读取路径无效。");
                            var attributes=System.IO.File.GetAttributes(path);
                            if((attributes & (System.IO.FileAttributes.Directory|System.IO.FileAttributes.ReparsePoint))!=0) throw new InvalidOperationException("服务读取目标不是普通文件。");
                            using(var stream=new System.IO.FileStream(path,System.IO.FileMode.Open,System.IO.FileAccess.Read,System.IO.FileShare.Read)) {
                                if(stream.Length<=0 || stream.Length>1073741824 || stream.ReadByte()<0) throw new InvalidOperationException("服务实际读取未确认。");
                            }
                        }
                    }
                }
            } finally {
                if(token!=IntPtr.Zero) CloseHandle(token);
                if(password!=IntPtr.Zero) Marshal.ZeroFreeGlobalAllocUnicode(password);
            }
        }
        public static string Validate(string account, SecureString secret, int logonType) {
            IntPtr password=IntPtr.Zero, token=IntPtr.Zero;
            try {
                string user=account, domain=null;
                int separator=account.IndexOf('\\');
                if(separator>=0) { domain=account.Substring(0,separator); user=account.Substring(separator+1); }
                password=Marshal.SecureStringToGlobalAllocUnicode(secret);
                if(logonType!=4 && logonType!=5) throw new InvalidOperationException("身份登录类型无效。");
                if(!LogonUserW(user,domain,password,logonType,0,out token)) throw new InvalidOperationException("身份未通过实际 Windows 登录验证。");
                using(var identity=new WindowsIdentity(token)) {
                    foreach(var group in identity.Groups) {
                        if(group.Value=="S-1-5-32-544") throw new InvalidOperationException("服务身份不能属于管理员组。");
                    }
                    if(new WindowsPrincipal(identity).IsInRole(WindowsBuiltInRole.Administrator))
                        throw new InvalidOperationException("服务身份属于管理员组。");
                    string sid=identity.User.Value;
                    if(sid=="S-1-5-18" || sid=="S-1-5-19" || sid=="S-1-5-20")
                        throw new InvalidOperationException("不能使用内置服务身份。");
                    return sid;
                }
            } finally {
                if(token!=IntPtr.Zero) CloseHandle(token);
                if(password!=IntPtr.Zero) Marshal.ZeroFreeGlobalAllocUnicode(password);
            }
        }
        public static void Assign(string name,string account,SecureString secret) {
            IntPtr manager=IntPtr.Zero, service=IntPtr.Zero, password=IntPtr.Zero;
            try {
                manager=OpenSCManagerW(null,null,1);
                if(manager==IntPtr.Zero) throw new InvalidOperationException("无法连接服务控制管理器。");
                service=OpenServiceW(manager,name,2);
                if(service==IntPtr.Zero) throw new InvalidOperationException("无法配置指定服务。");
                password=Marshal.SecureStringToGlobalAllocUnicode(secret);
                if(!ChangeServiceConfigW(service,0xffffffff,3,0xffffffff,null,null,IntPtr.Zero,null,account,password,null))
                    throw new InvalidOperationException("服务身份配置失败。");
            } finally {
                if(password!=IntPtr.Zero) Marshal.ZeroFreeGlobalAllocUnicode(password);
                if(service!=IntPtr.Zero) CloseServiceHandle(service);
                if(manager!=IntPtr.Zero) CloseServiceHandle(manager);
            }
        }
    }
}
'@
}

function Get-EamVerifiedServiceCredential {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Account,
          [ValidateSet('Service','Batch')][string]$LogonKind = 'Service')
    if ($Account -in @('LocalSystem','NT AUTHORITY\SYSTEM','NT AUTHORITY\LocalService','NT AUTHORITY\NetworkService') -or
        $Account.StartsWith('NT SERVICE\',[StringComparison]::OrdinalIgnoreCase) -or $Account.EndsWith('$')) {
        throw '虚拟服务账号/gMSA 仍需 Server 2022 实测；当前入口仅接受信息中心预建的普通低权服务账号。'
    }
    Initialize-EamNativeServiceControl
    $credential = Get-Credential -UserName $Account -Message '通过受保护进程内存向 SCM 配置预建低权服务账号；凭据不进入 XML 或命令行。'
    if ($null -eq $credential -or $credential.UserName -ine $Account) { throw '服务身份输入不匹配。' }
    $logonType = if ($LogonKind -eq 'Service') { 5 } else { 4 }
    $sid = [Eam.Deployment.ServiceIdentity]::Validate($Account,$credential.Password,$logonType)
    $expected = (New-Object Security.Principal.NTAccount($Account)).Translate([Security.Principal.SecurityIdentifier]).Value
    if ($sid -ne $expected) { throw '服务登录令牌与账号 SID 不匹配。' }
    return [pscustomobject]@{ Account=$Account; Sid=$sid; Credential=$credential }
}

function Get-EamRegisteredService {
    param([Parameter(Mandatory=$true)][ValidateSet('EAM-Server','Caddy','EAM-HostMonitor')][string]$ServiceName,
          [Parameter(Mandatory=$true)][string]$WrapperPath)
    $services=@(Get-CimInstance Win32_Service -Filter ("Name='"+$ServiceName+"'") -ErrorAction Stop)
    if($services.Count -ne 1){throw '服务注册后实际目标不唯一或缺失。'}
    $actual=$services[0]
    if($actual.Name -cne $ServiceName -or $actual.PathName -isnot [string] -or
       ($actual.PathName -ine $WrapperPath -and $actual.PathName -ine ('"'+$WrapperPath+'"')) -or $actual.State -ne 'Stopped' -or $actual.StartMode -ne 'Manual'){
        throw '服务注册后程序路径、状态或启动模式不一致，拒绝继续。'
    }
    return $actual
}

function Register-EamWinSwService {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][ValidateSet('EAM-Server','Caddy','EAM-HostMonitor')][string]$ServiceName,
          [Parameter(Mandatory = $true)][string]$WrapperPath,
          [Parameter(Mandatory = $true)][object]$VerifiedIdentity)
    $wrapper = Assert-EamReleaseOrdinaryPath -Path $WrapperPath
    $expectedName=if($ServiceName -ceq 'EAM-Server'){'eam-service.exe'}elseif($ServiceName -ceq 'Caddy'){'caddy-service.exe'}else{'host-monitor-service.exe'}
    if($wrapper.PSIsContainer -or $wrapper.Name -ine $expectedName){throw '服务包装程序不是本次固定普通程序。'}
    $xml = Assert-EamReleaseOrdinaryPath -Path ([IO.Path]::ChangeExtension($wrapper.FullName,'.xml'))
    $document = New-Object Xml.XmlDocument
    $document.XmlResolver = $null
    if ($xml.Length -gt 65536) { throw 'WinSW XML 超限。' }
    $settings = New-Object Xml.XmlReaderSettings
    $settings.DtdProcessing = [Xml.DtdProcessing]::Prohibit
    $settings.XmlResolver = $null
    $reader = [Xml.XmlReader]::Create($xml.FullName,$settings)
    try { $document.Load($reader) } finally { $reader.Dispose() }
    if ($document.service.id -cne $ServiceName -or $document.service.startmode -cne 'Manual' -or
        $null -ne $document.SelectSingleNode('//serviceaccount') -or $null -ne $document.SelectSingleNode('//password')) {
        throw 'WinSW XML 含不受允许的身份、口令或启动模式。'
    }
    if (Get-Service -Name $ServiceName -ErrorAction SilentlyContinue) { throw '服务已经存在，安装入口拒绝覆盖。' }
    Initialize-EamDeploymentJsonReader
    try { $installExitCode=[Eam.Deployment.PgBackupManifestReader]::RunWinSwInstall($wrapper.FullName,$ServiceName) }
    catch { throw 'WinSW注册未完成；保留可能已注册的服务和目录，不启动。' }
    if($installExitCode -isnot [int] -or $installExitCode -ne 0){throw 'WinSW服务注册结果无效，不启动。'}
    $null=Get-EamRegisteredService -ServiceName $ServiceName -WrapperPath $wrapper.FullName
    Initialize-EamNativeServiceControl
    [Eam.Deployment.ServiceIdentity]::Assign($ServiceName,$VerifiedIdentity.Account,$VerifiedIdentity.Credential.Password)
    $actual=Get-EamRegisteredService -ServiceName $ServiceName -WrapperPath $wrapper.FullName
    $actualSid = (New-Object Security.Principal.NTAccount($actual.StartName)).Translate([Security.Principal.SecurityIdentifier]).Value
    if ($actualSid -ne $VerifiedIdentity.Sid -or $actual.State -ne 'Stopped' -or $actual.StartMode -ne 'Manual') {
        throw '服务注册后身份或状态核验失败，不启动。'
    }
}

Export-ModuleMember -Function Get-EamVerifiedServiceCredential, Register-EamWinSwService
