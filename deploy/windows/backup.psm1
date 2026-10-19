Set-StrictMode -Version Latest

$script:backupStatusModule = Join-Path $PSScriptRoot 'common.psm1'
Import-Module -Name $script:backupStatusModule -Force
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force

function Test-EamWalFileMatches {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string]$SourcePath,
        [Parameter(Mandatory = $true)]
        [string]$DestinationPath
    )

    if (-not [IO.File]::Exists($SourcePath) -or -not [IO.File]::Exists($DestinationPath)) {
        return $false
    }

    $source = Assert-EamOrdinaryPath -Path ([IO.Path]::GetFullPath($SourcePath))
    $destination = Assert-EamOrdinaryPath -Path ([IO.Path]::GetFullPath($DestinationPath))
    if($source.PSIsContainer -or $destination.PSIsContainer){throw 'WAL摘要对象必须是普通文件。'}
    $sourceLength=[long]$source.Length; $destinationLength=[long]$destination.Length
    if($sourceLength -ne $destinationLength){return $false}
    $sourceAttributes = [IO.File]::GetAttributes($source.FullName)
    $destinationAttributes = [IO.File]::GetAttributes($destination.FullName)
    if ((($sourceAttributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) -or
        (($destinationAttributes -band [IO.FileAttributes]::ReparsePoint) -ne 0)) {
        throw '归档文件不能是重解析点。'
    }

    $sourceHash = (Get-FileHash -LiteralPath $source.FullName -Algorithm SHA256 -ErrorAction Stop).Hash
    $destinationHash = (Get-FileHash -LiteralPath $destination.FullName -Algorithm SHA256 -ErrorAction Stop).Hash
    $sourceAfter=Assert-EamOrdinaryPath -Path $source.FullName
    $destinationAfter=Assert-EamOrdinaryPath -Path $destination.FullName
    if($sourceAfter.PSIsContainer -or $destinationAfter.PSIsContainer -or $sourceAfter.Length -ne $sourceLength -or $destinationAfter.Length -ne $destinationLength){throw 'WAL摘要期间路径或长度改变。'}
    return [string]::Equals($sourceHash, $destinationHash, [StringComparison]::OrdinalIgnoreCase)
}

function Copy-EamWalSegment {
    # 契约：PostgreSQL 18 连续归档；08 第 3.3、5.1 节；P4 第 7.2 节/Q-192、Q-197。
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string]$SourcePath,
        [Parameter(Mandatory = $true)]
        [string]$FileName,
        [Parameter(Mandatory = $true)]
        [string]$ArchiveDirectory,
        [Parameter(Mandatory = $true)]
        [string]$StatusDirectory,
        [Parameter(Mandatory = $true)]
        [string]$TargetId
    )

    $startedAt = [DateTimeOffset]::Now
    $succeeded = $false
    $sizeBytes = $null
    $temporaryPath = $null

    try {
        if ($FileName -notmatch '^[A-Za-z0-9][A-Za-z0-9.]{0,63}$') {
            throw 'WAL 文件名无效。'
        }
        if ($TargetId -notmatch '^[A-Za-z0-9_.-]{1,128}$') {
            throw '归档目标标识无效。'
        }

        $sourceItem = Assert-EamOrdinaryPath -Path ([IO.Path]::GetFullPath($SourcePath))
        $sourceAttributes = [IO.File]::GetAttributes($sourceItem.FullName)
        if ($sourceItem.PSIsContainer -or (($sourceAttributes -band [IO.FileAttributes]::ReparsePoint) -ne 0)) {
            throw 'WAL 源必须是普通文件。'
        }
        if (-not [string]::Equals($sourceItem.Name, $FileName, [StringComparison]::OrdinalIgnoreCase)) {
            throw 'WAL 源名称与归档文件名不一致。'
        }
        $sizeBytes = [long]$sourceItem.Length

        $archiveItem = Assert-EamOrdinaryPath -Path ([IO.Path]::GetFullPath($ArchiveDirectory))
        $archiveAttributes = [IO.File]::GetAttributes($archiveItem.FullName)
        if (-not $archiveItem.PSIsContainer -or (($archiveAttributes -band [IO.FileAttributes]::ReparsePoint) -ne 0)) {
            throw 'WAL 归档目标必须是普通目录。'
        }

        $destinationPath = Join-Path $archiveItem.FullName $FileName
        if (Test-Path -LiteralPath $destinationPath) {
            $destinationItem = Assert-EamOrdinaryPath -Path $destinationPath
            $destinationAttributes = [IO.File]::GetAttributes($destinationItem.FullName)
            if ($destinationItem.PSIsContainer -or (($destinationAttributes -band [IO.FileAttributes]::ReparsePoint) -ne 0)) {
                throw '已存在的 WAL 目标不是普通文件。'
            }
            if (-not (Test-EamWalFileMatches -SourcePath $sourceItem.FullName -DestinationPath $destinationItem.FullName)) {
                throw '同名 WAL 文件内容不一致，拒绝覆盖。'
            }
        } else {
            $temporaryName = '.{0}.{1}.tmp' -f $FileName, [Guid]::NewGuid().ToString('N')
            $temporaryPath = Join-Path $archiveItem.FullName $temporaryName
            $sourceStream = $null
            $destinationStream = $null
            $copyBuffer = $null
            try {
                $sourceStream = New-Object System.IO.FileStream(
                    $sourceItem.FullName,
                    [IO.FileMode]::Open,
                    [IO.FileAccess]::Read,
                    [IO.FileShare]::Read
                )
                $destinationStream = New-Object System.IO.FileStream(
                    $temporaryPath,
                    [IO.FileMode]::CreateNew,
                    [IO.FileAccess]::Write,
                    [IO.FileShare]::None
                )
                $sourceLength=[long]$sourceStream.Length
                if($sourceLength -ne $sizeBytes){throw 'WAL源打开前长度改变。'}
                $copyBuffer=New-Object byte[] 65536
                $remaining=$sourceLength
                while($remaining -gt 0){
                    $wanted=[int][Math]::Min([long]$copyBuffer.Length,$remaining)
                    $read=$sourceStream.Read($copyBuffer,0,$wanted)
                    if($read -le 0){throw 'WAL源提前结束。'}
                    $destinationStream.Write($copyBuffer,0,$read)
                    $remaining-=$read
                }
                if($sourceStream.Length -ne $sourceLength -or $sourceStream.Position -ne $sourceLength -or $destinationStream.Length -ne $sourceLength -or $destinationStream.Position -ne $sourceLength){throw 'WAL复制期间长度改变。'}
                $destinationStream.Flush($true)
            } finally {
                try { if ($null -ne $destinationStream) { $destinationStream.Dispose() } }
                finally {
                    try { if ($null -ne $sourceStream) { $sourceStream.Dispose() } }
                    finally { if ($null -ne $copyBuffer) { [Array]::Clear($copyBuffer,0,$copyBuffer.Length) } }
                }
            }

            if (-not (Test-EamWalFileMatches -SourcePath $sourceItem.FullName -DestinationPath $temporaryPath)) {
                throw 'WAL 临时副本摘要校验失败。'
            }

            $archiveBeforeMove=Assert-EamOrdinaryPath -Path $archiveItem.FullName
                $sourceBeforeMove=Assert-EamOrdinaryPath -Path $sourceItem.FullName
                $temporaryBeforeMove=Assert-EamOrdinaryPath -Path $temporaryPath
                if(-not $archiveBeforeMove.PSIsContainer -or $sourceBeforeMove.PSIsContainer -or $temporaryBeforeMove.PSIsContainer -or $sourceBeforeMove.Length -ne $sizeBytes -or $temporaryBeforeMove.Length -ne $sizeBytes){throw 'WAL发布前路径或长度改变。'}
            try {
                [IO.File]::Move($temporaryPath, $destinationPath)
                $temporaryPath = $null
            } catch {
                if (-not (Test-Path -LiteralPath $destinationPath) -or
                    -not (Test-EamWalFileMatches -SourcePath $sourceItem.FullName -DestinationPath $destinationPath)) {
                    throw
                }
            }
        }

        $succeeded = $true
        $finishedAt = [DateTimeOffset]::Now
        $null = Write-EamBackupStatus -StatusDirectory $StatusDirectory -Kind 'WAL_ARCHIVE' -StartedAt $startedAt -FinishedAt $finishedAt -Succeeded $true -SizeBytes $sizeBytes -TargetId $TargetId
        return $true
    } catch {
        if (-not $succeeded) {
            try {
                $null = Write-EamBackupStatus -StatusDirectory $StatusDirectory -Kind 'WAL_ARCHIVE' -StartedAt $startedAt -Succeeded $false -SizeBytes $null -TargetId $TargetId
            } catch {
                # WAL 源仍由 PostgreSQL 保留；归档命令以非零退出让服务端重试。
            }
        }
        throw [InvalidOperationException]::new('WAL 归档失败；PostgreSQL 将保留源段并稍后重试。')
    } finally {
        if ($null -ne $temporaryPath -and [IO.File]::Exists($temporaryPath)) {
            try {
                $cleanupFile=Assert-EamOrdinaryPath -Path $temporaryPath
                if(-not $cleanupFile.PSIsContainer){[IO.File]::Delete($cleanupFile.FullName)}
            } catch { # 普通路径无法确认则保留技术临时材料。
            }
        }
    }
}

Export-ModuleMember -Function Copy-EamWalSegment
