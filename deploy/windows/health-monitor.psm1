Import-Module (Join-Path $PSScriptRoot 'disk-monitor.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'health-reminder.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'health-status-acl.psm1') -Force
Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'upgrade-journal.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'service-acl.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'maintenance-lock.psm1') -Force

function Initialize-EamHealthServiceControlType {
    if ('Eam.Deployment.HealthServiceControl' -as [type]) { return }
    Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
using System.Threading;
namespace Eam.Deployment {
    public static class HealthServiceControl {
        [StructLayout(LayoutKind.Sequential)] struct Status { public uint type,state,controls,win32,specific,checkpoint,hint; }
        [DllImport("advapi32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern IntPtr OpenSCManagerW(string machine,string database,uint access);
        [DllImport("advapi32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern IntPtr OpenServiceW(IntPtr manager,string name,uint access);
        [DllImport("advapi32.dll",SetLastError=true)] static extern bool QueryServiceStatus(IntPtr service,out Status status);
        [DllImport("advapi32.dll",SetLastError=true)] static extern bool ControlService(IntPtr service,uint control,out Status status);
        [DllImport("advapi32.dll",CharSet=CharSet.Unicode,SetLastError=true)] static extern bool StartServiceW(IntPtr service,int count,IntPtr args);
        [DllImport("advapi32.dll")] static extern bool CloseServiceHandle(IntPtr handle);
        [DllImport("advapi32.dll",SetLastError=true)] static extern bool QueryServiceObjectSecurity(IntPtr service,uint information,[Out] byte[] descriptor,uint size,out uint required);
        [DllImport("advapi32.dll",SetLastError=true)] static extern bool SetServiceObjectSecurity(IntPtr service,uint information,byte[] descriptor);
        static byte[] ReadDacl(IntPtr service) {
            uint required;
            if(QueryServiceObjectSecurity(service,4,null,0,out required) || Marshal.GetLastWin32Error()!=122 || required==0 || required>65536)
                throw new InvalidOperationException("服务DACL长度读取失败。");
            byte[] bytes=new byte[(int)required];
            uint actual;
            if(!QueryServiceObjectSecurity(service,4,bytes,required,out actual) || actual!=required) {
                Array.Clear(bytes,0,bytes.Length); throw new InvalidOperationException("服务DACL快照读取失败。");
            }
            return bytes;
        }
        static bool EqualBytes(byte[] left,byte[] right) {
            if(left.Length!=right.Length) return false;
            for(int index=0;index<left.Length;index++) if(left[index]!=right[index]) return false;
            return true;
        }
        static byte[] DaclBytes(System.Security.AccessControl.RawSecurityDescriptor descriptor) {
            if(descriptor.DiscretionaryAcl==null) throw new InvalidOperationException("服务DACL为空，拒绝修改。");
            byte[] bytes=new byte[descriptor.DiscretionaryAcl.BinaryLength];
            descriptor.DiscretionaryAcl.GetBinaryForm(bytes,0); return bytes;
        }
        // Q-364：固定服务/原0x35，保留其他ACE；短复核不是原子CAS。
        public static void Grant(string identitySid) {
            if(identitySid==null || !System.Text.RegularExpressions.Regex.IsMatch(identitySid,@"\AS-1-5-21-[0-9]+-[0-9]+-[0-9]+-[0-9]+\z"))
                throw new InvalidOperationException("健康身份SID无效。");
            var sid=new System.Security.Principal.SecurityIdentifier(identitySid);
            IntPtr manager=IntPtr.Zero,service=IntPtr.Zero;
            byte[] original=null,before=null,expected=null,after=null,expectedAcl=null,actualAcl=null;
            try {
                manager=OpenSCManagerW(null,null,1);
                if(manager==IntPtr.Zero) throw new InvalidOperationException("服务控制管理器读取失败。");
                service=OpenServiceW(manager,"EAM-Server",0x60000);
                if(service==IntPtr.Zero) throw new InvalidOperationException("服务DACL管理权限不可用。");
                original=ReadDacl(service);
                var descriptor=new System.Security.AccessControl.RawSecurityDescriptor(original,0);
                if(descriptor.DiscretionaryAcl==null) throw new InvalidOperationException("服务DACL为空，拒绝修改。");
                int matching=0;
                foreach(System.Security.AccessControl.GenericAce ace in descriptor.DiscretionaryAcl) {
                    var known=ace as System.Security.AccessControl.KnownAce;
                    if(known!=null && known.SecurityIdentifier.Equals(sid)) {
                        matching++;
                        var common=ace as System.Security.AccessControl.CommonAce;
                        if(common==null || common.AceQualifier!=System.Security.AccessControl.AceQualifier.AccessAllowed ||
                           common.IsCallback || common.AceFlags!=System.Security.AccessControl.AceFlags.None || common.AccessMask!=0x35 || matching>1)
                            throw new InvalidOperationException("健康身份已有其他或重复服务权限，拒绝覆盖。");
                    }
                }
                if(matching==0) descriptor.DiscretionaryAcl.InsertAce(descriptor.DiscretionaryAcl.Count,
                    new System.Security.AccessControl.CommonAce(System.Security.AccessControl.AceFlags.None,
                        System.Security.AccessControl.AceQualifier.AccessAllowed,0x35,sid,false,null));
                expectedAcl=DaclBytes(descriptor);
                if(expectedAcl.Length>65536 || descriptor.BinaryLength>65536) throw new InvalidOperationException("服务DACL超过技术上限。");
                before=ReadDacl(service);
                if(!EqualBytes(original,before)) throw new InvalidOperationException("服务DACL读取后改变，拒绝写入。");
                if(matching==0) {
                    expected=new byte[descriptor.BinaryLength]; descriptor.GetBinaryForm(expected,0);
                    if(!SetServiceObjectSecurity(service,4,expected)) throw new InvalidOperationException("健康最小服务权限写入失败。");
                }
                after=ReadDacl(service);
                actualAcl=DaclBytes(new System.Security.AccessControl.RawSecurityDescriptor(after,0));
                if(!EqualBytes(expectedAcl,actualAcl)) throw new InvalidOperationException("健康服务权限回读不一致，保留现场。");
            } finally {
                if(service!=IntPtr.Zero) CloseServiceHandle(service);
                if(manager!=IntPtr.Zero) CloseServiceHandle(manager);
                foreach(byte[] buffer in new[]{original,before,expected,after,expectedAcl,actualAcl})
                    if(buffer!=null) Array.Clear(buffer,0,buffer.Length);
            }
        }
        static void AssertMinimum(IntPtr manager) {
            foreach(uint right in new uint[] {2,0x10000,0x40000,0x80000}) {
                IntPtr forbidden=OpenServiceW(manager,"EAM-Server",right);
                if(forbidden!=IntPtr.Zero) { CloseServiceHandle(forbidden); throw new InvalidOperationException("健康身份有额外服务管理权限。"); }
                if(Marshal.GetLastWin32Error()!=5) throw new InvalidOperationException("不能确认服务管理权限拒绝。");
            }
        }
        static Status Read(IntPtr service) {
            Status status; if(!QueryServiceStatus(service,out status)) throw new InvalidOperationException("服务状态读取失败。"); return status;
        }
        static void Wait(IntPtr service,uint state,int seconds) {
            // Q-360：配置等待使用单调时间；UTC仍仅用于历史观察时间。
            var timer=System.Diagnostics.Stopwatch.StartNew();
            long budget=(long)seconds*1000;
            while(timer.ElapsedMilliseconds<budget) {
                Status current=Read(service);
                long remaining=budget-timer.ElapsedMilliseconds;
                if(remaining<=0) break;
                if(current.state==state) return;
                Thread.Sleep((int)Math.Min(1000L,remaining));
            }
            throw new InvalidOperationException("服务状态等待超时。");
        }
        public static void Restart(int waitSeconds) {
            if(waitSeconds<10 || waitSeconds>300) throw new InvalidOperationException("服务等待配置无效。");
            IntPtr manager=IntPtr.Zero,service=IntPtr.Zero;
            try {
                manager=OpenSCManagerW(null,null,1);
                if(manager==IntPtr.Zero) throw new InvalidOperationException("服务控制不可用。");
                AssertMinimum(manager);
                service=OpenServiceW(manager,"EAM-Server",0x35);
                if(service==IntPtr.Zero) throw new InvalidOperationException("健康身份缺少最小服务控制权。");
                Status status=Read(service);
                if(status.state==4) {
                    if(!ControlService(service,1,out status)) throw new InvalidOperationException("服务停止失败。");
                    Wait(service,1,waitSeconds);
                } else if(status.state!=1) throw new InvalidOperationException("服务正在转换，拒绝重启。");
                if(!StartServiceW(service,0,IntPtr.Zero)) throw new InvalidOperationException("服务启动失败。");
                Wait(service,4,waitSeconds);
            } finally { if(service!=IntPtr.Zero) CloseServiceHandle(service); if(manager!=IntPtr.Zero) CloseServiceHandle(manager); }
        }
    }
}
'@
}

function Get-EamLatestHealthHistory {
    param([Parameter(Mandatory=$true)][string]$Directory)
    $root=Assert-EamOrdinaryPath -Path $Directory
    if(-not $root.PSIsContainer){throw '健康历史根必须为普通目录。'}
    $latest=$null
    $enumerator=$root.EnumerateFiles('health-*.json').GetEnumerator()
    try {
        while($enumerator.MoveNext()) {
            $candidate=$enumerator.Current
            if($null -eq $latest -or [StringComparer]::Ordinal.Compare($candidate.Name,$latest.Name) -gt 0){$latest=$candidate}
        }
    } finally { if($enumerator -is [IDisposable]){$enumerator.Dispose()} }
    $after=Assert-EamOrdinaryPath -Path $root.FullName
    if(-not $after.PSIsContainer){throw '健康历史目录读取期间类型改变。'}
    return $latest
}

function Write-EamHealthMonitorStatus {
    param([Parameter(Mandatory=$true)][string]$Directory,
          [Parameter(Mandatory=$true)][object]$Result,
          [Parameter(Mandatory=$true)][string]$MonitorSid,
          [Parameter(Mandatory=$true)][string]$ReaderSid)
    $bytes=$null; $stream=$null
    try {
        $bytes=(New-Object Text.UTF8Encoding($false)).GetBytes((ConvertTo-Json $Result -Compress))
        if($bytes.Length -gt 4096){throw '健康状态超过4096字节上限。'}
        $root=Assert-EamOrdinaryPath -Path $Directory
        if(-not $root.PSIsContainer){throw '健康状态目录类型无效。'}
        $stamp=[DateTimeOffset]::UtcNow.ToString('yyyyMMddTHHmmssfffffffZ',[Globalization.CultureInfo]::InvariantCulture)
        $path=Join-Path $root.FullName ('health-'+$stamp+'-'+[Guid]::NewGuid().ToString('N')+'.json')
        $pending=Join-Path $root.FullName ('.pending-'+[Guid]::NewGuid().ToString('N'))
        $stream=New-Object IO.FileStream($pending,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        $stream.Write($bytes,0,$bytes.Length); $stream.Flush($true)
        $stream.Dispose(); $stream=$null
        $temporary=Assert-EamOrdinaryPath -Path $pending
        if($temporary.PSIsContainer -or $temporary.Length -ne $bytes.Length){throw '健康状态权限设置前文件改变。'}
        Set-EamHealthStatusAcl -Path $pending -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        Assert-EamHealthStatusAcl -Path $pending -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        $before=Assert-EamOrdinaryPath -Path $root.FullName
        $temporary=Assert-EamOrdinaryPath -Path $pending
        if(-not $before.PSIsContainer -or $temporary.PSIsContainer -or $temporary.Length -ne $bytes.Length){throw '健康状态发布前路径或长度改变。'}
        [IO.File]::Move($pending,$path)
        $published=Assert-EamOrdinaryPath -Path $path
        if($published.PSIsContainer -or $published.Length -ne $bytes.Length){throw '健康状态发布后路径或长度改变。'}
        Assert-EamHealthStatusAcl -Path $path -MonitorSid $MonitorSid -ReaderSid $ReaderSid
        $persisted=Read-EamOrdinaryMetadataSnapshot -Path $path -MaximumBytes 4096
        $latest=Get-EamLatestHealthHistory -Directory $root.FullName
        if ($null -eq $latest -or $latest.FullName -ine $path -or $persisted.Length -ne $bytes.Length -or
            -not [string]::Equals($persisted.Text,[Text.Encoding]::UTF8.GetString($bytes),[StringComparison]::Ordinal)) {
            throw '健康状态未按本次内容成为最新记录。'
        }
        return $path
    } finally {
        try { if($null -ne $stream){$stream.Dispose()} }
        finally { if($null -ne $bytes){[Array]::Clear($bytes,0,$bytes.Length)} }
        # 失败技术临时或已发布状态保留，不删除未知材料或历史。
    }
}

function Set-EamHealthServiceControlGrant {
    # 只由管理员在经ShouldProcess的任务注册中调用；固定EAM-Server，不扩展其他服务或主体。
    param([Parameter(Mandatory = $true)][string]$IdentitySid)
    if ($IdentitySid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$') { throw '健康身份 SID 无效。' }
    Initialize-EamHealthServiceControlType
    try { [Eam.Deployment.HealthServiceControl]::Grant($IdentitySid) }
    catch { throw '健康最小服务权限登记或回读失败；保留现场，不启用任务。' }
}

function Test-EamLocalHealthProbe {
    param([int]$TimeoutSeconds)
    $response=$null; $memory=New-Object IO.MemoryStream
    try {
        $request=[Net.HttpWebRequest]::Create('http://127.0.0.1:8080/internal/ops/health')
        $request.Proxy=$null; $request.AllowAutoRedirect=$false; $request.Timeout=$TimeoutSeconds*1000
        $request.ReadWriteTimeout=$TimeoutSeconds*1000; $request.Method='GET'
        $response=$request.GetResponse()
        if ([int]$response.StatusCode -ne 200) { return $false }
        $stream=$response.GetResponseStream(); $buffer=New-Object byte[] 1024
        try {
            while(($count=$stream.Read($buffer,0,$buffer.Length)) -gt 0) {
                if ($memory.Length+$count -gt 4096) { return $false }; $memory.Write($buffer,0,$count)
            }
        } finally { $stream.Dispose() }
        $body=ConvertFrom-EamMetadataJsonObject -Text ((New-Object Text.UTF8Encoding($false,$true)).GetString($memory.ToArray()))
        return (@($body.PSObject.Properties).Count -eq 1 -and $body.status -ceq 'UP')
    } catch { return $false }
    finally { if ($null -ne $response) { $response.Dispose() }; $memory.Dispose() }
}

function Invoke-EamHealthMonitor {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$InstallRoot,
          [Parameter(Mandatory = $true)][string]$ExpectedTaskIdentitySid,
          [Parameter(Mandatory = $true)][ValidateRange(1,100)][int]$FailureThreshold,
          [Parameter(Mandatory = $true)][ValidateRange(1,100)][int]$DiskWarnPercent,
          [Parameter(Mandatory = $true)][ValidateRange(5,1440)][int]$MaxObservationGapMinutes,
          [Parameter(Mandatory = $true)][ValidateRange(1,30)][int]$CheckTimeoutSeconds,
          [Parameter(Mandatory = $true)][ValidateRange(10,300)][int]$ServiceWaitSeconds,
          [string]$ReminderConfigurationPath)
    $lease=$null; $statusReady=$false
    $result=[ordered]@{schemaVersion=1;observedAt=[DateTimeOffset]::UtcNow.ToString('o');status='DOWN';consecutiveFailures=0;restartAttempted=$false;restartSucceeded=$false;restartBlocked=$false;alarmRequired=$false;notification='NOT_CONFIGURED'}
    try {
        Assert-EamBackupTaskIdentity -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
        $root=Assert-EamReleaseOrdinaryPath -Path $InstallRoot
        $status=Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'health-status')
        $readerSid=Get-EamHealthReaderSid -InstallRoot $root.FullName -MonitorSid $ExpectedTaskIdentitySid
        Assert-EamHealthStatusAcl -Path $status.FullName -MonitorSid $ExpectedTaskIdentitySid -ReaderSid $readerSid
        Assert-EamServiceDirectoryAcl -Path (Join-Path $root.FullName 'maintenance-control') -IdentitySid $ExpectedTaskIdentitySid -Rights Modify
        $statusReady=$true
        $lease=Enter-EamMaintenanceFileLease -InstallRoot $root.FullName
        if ($null -eq $lease) { $statusReady=$false; $result.status='SKIPPED_MAINTENANCE'; return }
        # 持锁读取历史，避免并发任务以同一旧计数分别发起重启。
        $latestHistory=Get-EamLatestHealthHistory -Directory $status.FullName
        $previous=$null
        if ($null -ne $latestHistory) {
            $file=Assert-EamReleaseOrdinaryPath -Path $latestHistory.FullName
            if ($file.Length -gt 4096) { throw '健康历史状态过大。' }
            $historyStream=[IO.File]::Open($file.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
            try {
                $historyBytes=New-Object byte[] 4097
                $historyUsed=0
                while($historyUsed -lt $historyBytes.Length -and ($historyRead=$historyStream.Read($historyBytes,$historyUsed,$historyBytes.Length-$historyUsed)) -gt 0) { $historyUsed+=$historyRead }
                if($historyUsed -gt 4096) { throw '健康历史状态超过读取上限。' }
                $rawHistory=(New-Object Text.UTF8Encoding($false,$true)).GetString($historyBytes,0,$historyUsed)
            } finally { $historyStream.Dispose() }
            if (-not $rawHistory.TrimStart().StartsWith("{")) { throw "健康历史根必须为对象。" }
            $previous=ConvertFrom-EamMetadataJsonObject -Text $rawHistory
            if ($previous -isnot [pscustomobject] -or @($previous.PSObject.Properties).Count -ne 9 -or $previous.schemaVersion -isnot [int] -or $previous.schemaVersion -ne 1 -or
                $previous.observedAt -isnot [string] -or $previous.status -isnot [string] -or $previous.notification -isnot [string] -or $previous.notification -cnotin @('NOT_CONFIGURED','DISABLED','NOT_REQUIRED','ACKNOWLEDGED','FAILED') -or $previous.status -cnotin @('UP','DOWN','MONITOR_FAILED','SKIPPED_MAINTENANCE','UNRESOLVED_MAINTENANCE') -or
                $previous.consecutiveFailures -isnot [int] -or $previous.consecutiveFailures -lt 0 -or $previous.consecutiveFailures -gt 100 -or
                $previous.restartAttempted -isnot [bool] -or $previous.restartSucceeded -isnot [bool] -or $previous.restartBlocked -isnot [bool] -or $previous.alarmRequired -isnot [bool] -or
                ([DateTimeOffset]$previous.observedAt) -gt [DateTimeOffset]::UtcNow -or
                ($previous.restartSucceeded -and (-not $previous.restartAttempted -or $previous.status -cne "UP"))) { throw '健康历史状态无效。' }
            $previousObserved=[DateTimeOffset]::ParseExact($previous.observedAt,'o',[Globalization.CultureInfo]::InvariantCulture,[Globalization.DateTimeStyles]::None)
            if($previousObserved -gt [DateTimeOffset]::UtcNow) { throw '健康历史时间无效。' }
        }
        # 维护跳过不能清除异常重启封锁。
        $result.restartBlocked=$null -ne $previous -and $previous.restartBlocked
        $journals=Assert-EamReleaseOrdinaryPath -Path (Join-Path $root.FullName 'ops-status')
        foreach($file in $journals.EnumerateFiles('upgrade-*.jsonl')) {
            $null=Assert-EamReleaseOrdinaryPath -Path $file.FullName
            if ($file.Length -gt 1048576) { throw '维护记录过大。' }
            $journalState=Read-EamUpgradeJournal -Path $file.FullName -StatusDirectory $journals.FullName -IgnoreWhitespace
            $last=$journalState.LastEntry
            if ($last.phase -notin @('PRECHECKED','NOTICE_VERIFIED','COMPLETED','ROLLED_BACK')) {
                $result.status='UNRESOLVED_MAINTENANCE'; $result.alarmRequired=$true; return
            }
        }
        if (Test-EamLocalHealthProbe -TimeoutSeconds $CheckTimeoutSeconds) { $result.status='UP'; $result.restartBlocked=$false; return }
        # 异常后的重启封锁即使跨过观察窗口也保留，只能由真实 UP 解除。
        $result.restartBlocked=$null -ne $previous -and $previous.restartBlocked
        $continuing=($null -ne $previous -and $previous.status -in @('DOWN','MONITOR_FAILED') -and $previousObserved -ge [DateTimeOffset]::UtcNow.AddMinutes(-$MaxObservationGapMinutes))
        $result.consecutiveFailures=if(-not $continuing){1}else{[Math]::Min($FailureThreshold,[int]$previous.consecutiveFailures+1)}
        $result.restartAttempted=($continuing -and $previous.restartAttempted)
        if ($result.consecutiveFailures -ge $FailureThreshold) {
            $result.alarmRequired=$true
            if (-not $result.restartAttempted -and -not $result.restartBlocked) {
                $service=Get-CimInstance Win32_Service -Filter "Name='EAM-Server'" -ErrorAction Stop
                if ($null -eq $service -or $service.PathName.Trim('"') -ine (Join-Path $root.FullName 'app\eam-service.exe') -or
                    $service.StartName -in @('LocalSystem','NT AUTHORITY\SYSTEM')) { throw '实际 EAM 服务不符合本安装根。' }
                Initialize-EamHealthServiceControlType
                # AC-OPS-009：进程或结果发布中断时，下一轮先看到封锁，不能凭旧计数再重启。
                $guard=[ordered]@{}
                foreach ($key in $result.Keys) { $guard[$key]=$result[$key] }
                $guard.restartBlocked=$true
                $null=Write-EamHealthMonitorStatus -Directory $status.FullName -Result $guard -MonitorSid $ExpectedTaskIdentitySid -ReaderSid $readerSid
                $result.restartAttempted=$true
                [Eam.Deployment.HealthServiceControl]::Restart($ServiceWaitSeconds)
                $result.restartSucceeded=Test-EamLocalHealthProbe -TimeoutSeconds $CheckTimeoutSeconds
                if ($result.restartSucceeded) { $result.status='UP'; $result.consecutiveFailures=0 }
            }
        }
    } catch { $result.status='MONITOR_FAILED'; $result.restartBlocked=$true; $result.alarmRequired=$true; throw '健康监控运行条件未满足，拒绝进一步重启。' }
    finally {
        try {
        if ($statusReady) {
            # Q-332：服务重启决策已结束；磁盘异常只增加告警，不触发重启。
            $disk=Invoke-EamLocalDiskSample -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid -DiskWarnPercent $DiskWarnPercent
            $result.alarmRequired=[bool]($result.alarmRequired -or $disk.warning)
            $result.notification=Invoke-EamHealthReminder -ConfigurationPath $ReminderConfigurationPath -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid -AlarmRequired ([bool]$result.alarmRequired)
            $null=Write-EamHealthMonitorStatus -Directory $status.FullName -Result $result -MonitorSid $ExpectedTaskIdentitySid -ReaderSid $readerSid
        }
        } finally { if ($null -ne $lease) { $lease.Dispose() } }
        Write-Output ([pscustomobject]$result)
    }
}

Export-ModuleMember -Function Invoke-EamHealthMonitor, Set-EamHealthServiceControlGrant
