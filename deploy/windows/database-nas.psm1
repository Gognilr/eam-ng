Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'backup-association.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'release-manifest.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'common.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'database-backup.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'backup-lock.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'native-tool-version.psm1') -Force

function Assert-EamImmutableDirectoryCopy {
    param([Parameter(Mandatory = $true)][string]$Source,
          [Parameter(Mandatory = $true)][string]$Destination)
    $sourceRoot=Assert-EamReleaseOrdinaryPath -Path $Source
    $destinationRoot=Assert-EamReleaseOrdinaryPath -Path $Destination
    if(-not $sourceRoot.PSIsContainer -or -not $destinationRoot.PSIsContainer){throw '不可变副本根必须为普通目录。'}
    # Q-355：空目录也是PG备份结构；两个方向流式核对，不物化整树路径集合。
    $sourceStats=Invoke-EamOrdinaryTreeScan -Path $sourceRoot.FullName -OnDirectory {
        param($directory)
        $relative=$directory.FullName.Substring($sourceRoot.FullName.Length+1)
        $copy=Assert-EamReleaseOrdinaryPath -Path (Join-Path $destinationRoot.FullName $relative)
        if(-not $copy.PSIsContainer){throw '不可变副本目录结构不一致。'}
    } -OnFile {
        param($file)
        $relative=$file.FullName.Substring($sourceRoot.FullName.Length+1)
        $copy=Assert-EamReleaseOrdinaryPath -Path (Join-Path $destinationRoot.FullName $relative)
        $length=[long]$file.Length
        if($copy.PSIsContainer -or $copy.Length -ne $length -or
            (Get-FileHash -LiteralPath $copy.FullName -Algorithm SHA256 -ErrorAction Stop).Hash -cne (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256 -ErrorAction Stop).Hash){
            throw '不可变副本逐文件SHA-256不匹配。'
        }
        $sourceAfter=Assert-EamReleaseOrdinaryPath -Path $file.FullName
        $copyAfter=Assert-EamReleaseOrdinaryPath -Path $copy.FullName
        if($sourceAfter.PSIsContainer -or $copyAfter.PSIsContainer -or $sourceAfter.Length -ne $length -or $copyAfter.Length -ne $length){throw '不可变副本摘要读取期间路径或长度改变。'}
    }
    $destinationStats=Invoke-EamOrdinaryTreeScan -Path $destinationRoot.FullName -OnDirectory {
        param($directory)
        $relative=$directory.FullName.Substring($destinationRoot.FullName.Length+1)
        $original=Assert-EamReleaseOrdinaryPath -Path (Join-Path $sourceRoot.FullName $relative)
        if(-not $original.PSIsContainer){throw '不可变副本存在非预期目录。'}
    } -OnFile {
        param($file)
        $relative=$file.FullName.Substring($destinationRoot.FullName.Length+1)
        $original=Assert-EamReleaseOrdinaryPath -Path (Join-Path $sourceRoot.FullName $relative)
        if($original.PSIsContainer -or $original.Length -ne $file.Length){throw '不可变副本反向文件路径或长度不一致。'}
    }
    if($sourceStats.DirectoryCount -ne $destinationStats.DirectoryCount -or
        $sourceStats.FileCount -ne $destinationStats.FileCount -or $sourceStats.SizeBytes -ne $destinationStats.SizeBytes){throw '不可变副本目录或文件集合不一致。'}
}
function Copy-EamNasVerifiedFile {
    param([Parameter(Mandatory=$true)][string]$Source,
          [Parameter(Mandatory=$true)][string]$Destination,
          [Parameter(Mandatory=$true)][long]$ExpectedLength,
          [string]$ExpectedSha256)
    $sourceFile=Assert-EamOrdinaryPath -Path $Source
    $parent=Assert-EamOrdinaryPath -Path ([IO.Path]::GetDirectoryName($Destination))
    $null=Assert-EamOrdinaryPath -Path $Destination -AllowMissingTail
    if($sourceFile.PSIsContainer -or -not $parent.PSIsContainer -or $ExpectedLength -lt 0 -or $sourceFile.Length -ne $ExpectedLength){throw 'NAS文件复制源或目标无效。'}
    $input=$null; $output=$null; $sha=$null; $buffer=$null
    try {
        $input=[IO.File]::Open($sourceFile.FullName,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
        if($input.Length -ne $ExpectedLength){throw 'NAS文件复制源长度改变。'}
        $sha=[Security.Cryptography.SHA256]::Create()
        $hash=([BitConverter]::ToString($sha.ComputeHash($input))).Replace('-','').ToLowerInvariant()
        if($input.Length -ne $ExpectedLength -or $input.Position -ne $ExpectedLength -or ($ExpectedSha256 -and $hash -cne $ExpectedSha256)){throw 'NAS文件复制与预检字节快照不一致。'}
        $input.Position=0
        $output=New-Object IO.FileStream($Destination,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::None)
        $buffer=New-Object byte[] 65536
        $remaining=$ExpectedLength
        while($remaining -gt 0){
            $read=$input.Read($buffer,0,[int][Math]::Min([long]$buffer.Length,$remaining))
            if($read -le 0){throw 'NAS文件复制源提前结束。'}
            $output.Write($buffer,0,$read); $remaining-=$read
        }
        if($input.Length -ne $ExpectedLength -or $input.Position -ne $ExpectedLength -or $output.Length -ne $ExpectedLength -or $output.Position -ne $ExpectedLength){throw 'NAS文件复制长度改变。'}
        $output.Flush($true)
    } finally {
        try { if($null -ne $output){$output.Dispose()} }
        finally {
            try { if($null -ne $input){$input.Dispose()} }
            finally { try { if($null -ne $sha){$sha.Dispose()} } finally { if($null -ne $buffer){[Array]::Clear($buffer,0,$buffer.Length)} } }
        }
    }
    $sourceAfter=Assert-EamOrdinaryPath -Path $sourceFile.FullName
    $targetAfter=Assert-EamOrdinaryPath -Path $Destination
    if($sourceAfter.PSIsContainer -or $targetAfter.PSIsContainer -or $sourceAfter.Length -ne $ExpectedLength -or $targetAfter.Length -ne $ExpectedLength -or
        (Get-FileHash -LiteralPath $sourceAfter.FullName -Algorithm SHA256 -ErrorAction Stop).Hash.ToLowerInvariant() -cne $hash -or
        (Get-FileHash -LiteralPath $targetAfter.FullName -Algorithm SHA256 -ErrorAction Stop).Hash.ToLowerInvariant() -cne $hash){throw 'NAS文件复制实际路径、长度或SHA不一致。'}
}
function Copy-EamDatabaseBackupsToNas {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$BackupArchiveRoot,
          [Parameter(Mandatory = $true)][string]$NasRoot,
          [Parameter(Mandatory = $true)][string]$RobocopyPath,
          [Parameter(Mandatory = $true)][string]$ExpectedTaskIdentitySid,
          [Parameter(Mandatory = $true)][string]$StatusDirectory,
          [Parameter(Mandatory = $true)][string]$TargetId)
    $started=[DateTimeOffset]::UtcNow
    $archiveMutex=$null
    try {
        Assert-EamBackupTaskIdentity -ExpectedTaskIdentitySid $ExpectedTaskIdentitySid
        if ($NasRoot -notmatch '^\\\\[^\\]+\\[^\\]+(?:\\.*)?$') { throw 'NAS 必须使用信息中心指定的 UNC，不能使用映射盘或本地回退。' }
        $source=Assert-EamReleaseOrdinaryPath -Path $BackupArchiveRoot
        $nas=Assert-EamReleaseOrdinaryPath -Path $NasRoot
        $tool=Assert-EamReleaseOrdinaryPath -Path $RobocopyPath
        if (-not $source.PSIsContainer -or -not $nas.PSIsContainer -or $tool.PSIsContainer) { throw 'NAS 同步路径/程序无效。' }
        if ($tool.FullName -ine (Join-Path $env:SystemRoot 'System32\robocopy.exe')) { throw 'NAS 复制只允许系统 Robocopy。' }
        $archiveMutex=Enter-EamBackupArchiveMutex -BackupArchiveRoot $source.FullName
        $bytes=[long]0
        foreach ($kind in @('base','incr')) {
            $kindSource=Assert-EamReleaseOrdinaryPath -Path (Join-Path $source.FullName $kind)
            $kindDestination=Join-Path $nas.FullName $kind
            if (-not (Test-Path -LiteralPath $kindDestination)) { $null=New-Item -ItemType Directory -Path $kindDestination -ErrorAction Stop }
            $null=Assert-EamReleaseOrdinaryPath -Path $kindDestination
            foreach ($directory in @(Get-ChildItem -LiteralPath $kindSource.FullName -Directory -Force)) {
                if ($directory.Name -notmatch '^\d{8}-\d{4}-(full|incr)$') { throw '备份根包含未知目录，拒绝推断复制。' }
                $associationSnapshot=Get-EamBackupAssociationSnapshot -BackupDirectory $directory.FullName
                $association=$associationSnapshot.Record
                $destination=Join-Path $kindDestination $directory.Name
                if (Test-Path -LiteralPath $destination) {
                    $copyAssociation=Get-EamBackupAssociation -BackupDirectory $destination
                    if ((Get-EamManifestHash -Manifest $association) -cne (Get-EamManifestHash -Manifest $copyAssociation)) { throw '既有 NAS 副本关联不一致，拒绝覆盖。' }
                    Assert-EamImmutableDirectoryCopy -Source $directory.FullName -Destination $destination
                    continue
                }
                $null=Invoke-EamOrdinaryTreeScan -Path $directory.FullName
                $null=New-Item -ItemType Directory -Path $destination -ErrorAction Stop
                $robocopyExitCode=Invoke-EamRobocopy -Path $tool.FullName -Arguments @($directory.FullName,$destination,'/E','/COPY:DAT','/DCOPY:T','/R:1','/W:1','/XJ','/NP','/NFL','/NDL')
                if ($robocopyExitCode -isnot [int] -or $robocopyExitCode -lt 0 -or $robocopyExitCode -ge 8) { throw '数据库 NAS 复制失败。' }
                Assert-EamImmutableDirectoryCopy -Source $directory.FullName -Destination $destination
                $copyStats=Invoke-EamOrdinaryTreeScan -Path $destination
                if ($copyStats.SizeBytes -gt ([long]::MaxValue - $bytes)) { throw 'NAS备份总字节数溢出。' }
                $bytes += $copyStats.SizeBytes
                $associationSource=$directory.FullName+'.eam.json'
                $associationTarget=$destination+'.eam.json'
                Copy-EamNasVerifiedFile -Source $associationSource -Destination $associationTarget -ExpectedLength $associationSnapshot.Length -ExpectedSha256 $associationSnapshot.Sha256
                $null=Get-EamBackupAssociation -BackupDirectory $destination
            }
        }
        $walSource=Assert-EamReleaseOrdinaryPath -Path (Join-Path $source.FullName 'wal')
        $walTarget=Join-Path $nas.FullName 'wal'
        if (-not (Test-Path -LiteralPath $walTarget)) { $null=New-Item -ItemType Directory -Path $walTarget -ErrorAction Stop }
        $null=Assert-EamReleaseOrdinaryPath -Path $walTarget
        foreach ($wal in @(Get-ChildItem -LiteralPath $walSource.FullName -Force)) {
            $null=Assert-EamReleaseOrdinaryPath -Path $wal.FullName
            if ($wal.PSIsContainer -or $wal.Name -notmatch '^(?:[A-F0-9]{24}(?:\.[A-F0-9]{8}\.backup)?|[A-F0-9]{8}\.history)$') { throw 'WAL 目录含未知项，拒绝猜测。' }
            $destination=Join-Path $walTarget $wal.Name
            if (Test-Path -LiteralPath $destination) {
                $existingWal=Assert-EamReleaseOrdinaryPath -Path $destination
                if($existingWal.PSIsContainer -or $existingWal.Length -ne $wal.Length){throw '既有NAS WAL类型或长度不一致。'}
                if ((Get-FileHash -LiteralPath $wal.FullName -Algorithm SHA256 -ErrorAction Stop).Hash -cne (Get-FileHash -LiteralPath $destination -Algorithm SHA256 -ErrorAction Stop).Hash) { throw '既有 NAS WAL 不一致，拒绝覆盖。' }
                continue
            }
            Copy-EamNasVerifiedFile -Source $wal.FullName -Destination $destination -ExpectedLength $wal.Length
            if ($wal.Length -gt ([long]::MaxValue - $bytes)) { throw 'NAS备份总字节数溢出。' }
            $bytes += $wal.Length
        }
        $null=Write-EamBackupStatus -StatusDirectory $StatusDirectory -Kind FILES -StartedAt $started -FinishedAt ([DateTimeOffset]::UtcNow) -Succeeded $true -SizeBytes $bytes -TargetId $TargetId
    } catch {
        try { $null=Write-EamBackupStatus -StatusDirectory $StatusDirectory -Kind FILES -StartedAt $started -Succeeded $false -SizeBytes $null -TargetId $TargetId } catch { }
        throw '数据库 NAS 同步失败，保留本地备份及未完成目标；不覆盖、不删除。'
    } finally {
        if ($null -ne $archiveMutex) { $archiveMutex.ReleaseMutex(); $archiveMutex.Dispose() }
    }
}

Export-ModuleMember -Function Copy-EamDatabaseBackupsToNas
