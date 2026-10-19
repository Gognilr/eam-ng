Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force

function Invoke-EamLocalDiskSample {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$ExpectedTaskIdentitySid,
          [Parameter(Mandatory=$true)][ValidateRange(1,100)][int]$DiskWarnPercent)
    # 规格：08第7节 / Q-332；实际任务身份先核对，不接受参数作为身份事实。
    Assert-EamBackupTaskIdentity -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
    try {
        # 固定本机CIM查询；DriveType=3是Windows固定卷协议码，不是业务范围规则。
        # 128卷/5秒是技术预算；CIM超时参数不能代替Task Scheduler总体截止。
        $native=@(CimCmdlets\Get-CimInstance -Namespace 'root/cimv2' -ClassName Win32_Volume -Filter 'DriveType=3' -OperationTimeoutSec 5 -ErrorAction Stop)
        if($native.Count -eq 0 -or $native.Count -gt 128) { throw '固定卷完整采样不可用。' }
        $seen=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::OrdinalIgnoreCase)
        $rows=New-Object 'Collections.Generic.List[object]'
        $warning=$false
        foreach($volume in @($native | Sort-Object DeviceID)) {
            if($volume.DeviceID -isnot [string] -or [string]::IsNullOrWhiteSpace($volume.DeviceID) -or $volume.DeviceID.Length -gt 512 -or
                -not $seen.Add($volume.DeviceID) -or $volume.Capacity -isnot [uint64] -or $volume.FreeSpace -isnot [uint64] -or
                $volume.DriveType -ne 3 -or $volume.Capacity -eq 0 -or $volume.FreeSpace -gt $volume.Capacity) { throw '固定卷采样字段无效。' }
            [decimal]$capacity=$volume.Capacity
            [decimal]$free=$volume.FreeSpace
            [decimal]$used=$capacity-$free
            $over=($used*100 -gt $capacity*$DiskWarnPercent)
            if($over) { $warning=$true }
            # DeviceID只用于本次内部排序去重；不输出卷路径/盘符/GUID或用户身份。
            $rows.Add([pscustomobject][ordered]@{point=$rows.Count+1;capacityBytes=$volume.Capacity;freeBytes=$volume.FreeSpace;usedBytes=[uint64]$used;usedPercent=$used*100/$capacity;warning=[bool]$over})
        }
        return [pscustomobject][ordered]@{schemaVersion=1;observedAt=[DateTimeOffset]::UtcNow.ToString('o');status='AVAILABLE';warning=[bool]$warning;volumes=@($rows.ToArray())}
    } catch {
        # 任一读取失败整体不可用，清掉部分结果；不输出原异常或当零字节正常。
        return [pscustomobject][ordered]@{schemaVersion=1;observedAt=[DateTimeOffset]::UtcNow.ToString('o');status='UNAVAILABLE';warning=$true;volumes=@()}
    }
}
Export-ModuleMember -Function Invoke-EamLocalDiskSample
