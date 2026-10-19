Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force

function Enter-EamBackupArchiveMutex {
    param([Parameter(Mandatory = $true)][string]$BackupArchiveRoot)
    $root = Assert-EamReleaseOrdinaryPath -Path $BackupArchiveRoot
    if (-not $root.PSIsContainer) { throw '备份归档锁目标必须为普通目录。' }
    $identity = $root.FullName.TrimEnd('\').ToUpperInvariant()
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $digest=([BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($identity)))).Replace('-','') }
    finally { $sha.Dispose() }
    $mutex = New-Object Threading.Mutex($false,('Global\EAM-BackupArchive-'+$digest))
    try {
        if (-not $mutex.WaitOne(0)) { throw '同一备份根正在被其他运维任务使用。' }
        return $mutex
    } catch [Threading.AbandonedMutexException] {
        $mutex.ReleaseMutex(); $mutex.Dispose()
        throw '前次备份根操作异常退出，必须先核对保留现场。'
    } catch { $mutex.Dispose(); throw }
}

Export-ModuleMember -Function Enter-EamBackupArchiveMutex
