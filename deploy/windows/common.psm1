Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force

function Write-EamBackupStatus {
    # 契约：P4 第 7.2 节/Q-192；08 第 5.1 节。
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [string]$StatusDirectory,
        [Parameter(Mandatory = $true)]
        [ValidateSet('DB_FULL', 'DB_INCR', 'WAL_ARCHIVE', 'FILES', 'RESTORE_TEST')]
        [string]$Kind,
        [Parameter(Mandatory = $true)]
        [DateTimeOffset]$StartedAt,
        [object]$FinishedAt,
        [Parameter(Mandatory = $true)]
        [bool]$Succeeded,
        [object]$SizeBytes,
        [string]$TargetId
    )

    $Kind=$Kind.ToUpperInvariant()
    $observedAt=[DateTimeOffset]::UtcNow
    if ($null -eq $FinishedAt -and $Succeeded) {
        throw '成功状态必须包含完成时间。'
    }
    if ($null -ne $FinishedAt -and $FinishedAt -isnot [DateTimeOffset]) {
        throw '状态完成时间格式无效。'
    }
    if ($null -ne $FinishedAt -and $FinishedAt -lt $StartedAt) {
        throw '状态完成时间早于开始时间。'
    }
    if($StartedAt -gt $observedAt -or ($null -ne $FinishedAt -and $FinishedAt -gt $observedAt)){throw '状态时间不能晚于本次观察时间。'}
    $integerTypes = @([byte], [sbyte], [int16], [uint16], [int32], [uint32], [int64])
    if ($null -ne $SizeBytes -and $integerTypes -notcontains $SizeBytes.GetType()) {
        throw '状态字节数格式无效。'
    }
    if ($null -eq $SizeBytes -and $Succeeded) {
        throw '成功状态必须包含备份字节数。'
    }
    if ($null -ne $SizeBytes -and $SizeBytes -lt 0) {
        throw '状态字节数不能为负数。'
    }
    if (-not [string]::IsNullOrWhiteSpace($TargetId) -and $TargetId -notmatch '^[A-Za-z0-9_.-]{1,128}$') {
        throw '状态目标标识无效。'
    }

    $directory = Assert-EamOrdinaryPath -Path ([IO.Path]::GetFullPath($StatusDirectory))
    if (-not $directory.PSIsContainer -or (($directory.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0)) {
        throw '状态目录必须是普通目录。'
    }

    $status = if ($Succeeded) { 'OK' } else { 'FAILED' }
    $message = if ($Succeeded) { '备份任务成功' } else { '备份任务失败' }
    $finishedTimestamp = if ($null -eq $FinishedAt) {
        $null
    } else {
        $FinishedAt.ToUniversalTime().ToString('o', [Globalization.CultureInfo]::InvariantCulture)
    }
    $document = [ordered]@{
        kind = $Kind
        startedAt = $StartedAt.ToUniversalTime().ToString('o', [Globalization.CultureInfo]::InvariantCulture)
        finishedAt = $finishedTimestamp
        status = $status
        sizeBytes = $SizeBytes
        target = if ([string]::IsNullOrWhiteSpace($TargetId)) { $null } else { $TargetId }
        message = $message
    }
    $json = ConvertTo-Json -InputObject $document -Depth 3 -Compress
    $encoding = New-Object System.Text.UTF8Encoding($false)
    $bytes = $encoding.GetBytes($json)
    if ($bytes.Length -gt 65536) {
        throw '状态文件超过 64 KiB 上限。'
    }

    $fileStampSource = if ($null -eq $FinishedAt) { $StartedAt } else { $FinishedAt }
    $stamp = $fileStampSource.UtcDateTime.ToString('yyyyMMddTHHmmssfffZ', [Globalization.CultureInfo]::InvariantCulture)
    $name = '{0}-{1}-{2}.json' -f $Kind, $stamp, [Guid]::NewGuid().ToString('N')
    $destination = Join-Path $directory.FullName $name
    $temporary = Join-Path $directory.FullName ('.{0}.{1}.tmp' -f $name, [Guid]::NewGuid().ToString('N'))
    $stream = $null
    try {
        $directoryBeforeCreate=Assert-EamOrdinaryPath -Path $directory.FullName
        if(-not $directoryBeforeCreate.PSIsContainer){throw '状态创建前目录已改变。'}
        $stream = New-Object System.IO.FileStream(
            $temporary,
            [IO.FileMode]::CreateNew,
            [IO.FileAccess]::Write,
            [IO.FileShare]::None
        )
        $stream.Write($bytes, 0, $bytes.Length)
        $stream.Flush($true)
        $stream.Dispose()
        $stream = $null
        $directoryBeforePublish=Assert-EamOrdinaryPath -Path $directory.FullName
        $temporaryBeforePublish=Assert-EamOrdinaryPath -Path $temporary
        if(-not $directoryBeforePublish.PSIsContainer -or $temporaryBeforePublish.PSIsContainer -or $temporaryBeforePublish.Length -ne $bytes.Length){throw '状态发布前路径或长度改变。'}
        [IO.File]::Move($temporary, $destination)
        $published=Assert-EamOrdinaryPath -Path $destination
        if($published.PSIsContainer -or $published.Length -ne $bytes.Length){throw '状态发布后路径或长度改变。'}
        return $destination
    } finally {
        try { if($null -ne $stream){$stream.Dispose()} }
        finally {
            try {
                if([IO.File]::Exists($temporary)){
                    try {
                        $cleanup=Assert-EamOrdinaryPath -Path $temporary
                        if(-not $cleanup.PSIsContainer){[IO.File]::Delete($cleanup.FullName)}
                    } catch { # 普通路径无法确认则保留本次技术临时材料。
                    }
                }
            } finally { [Array]::Clear($bytes,0,$bytes.Length) }
        }
    }
}

function Assert-EamSupportedHost {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)]
        [int]$ProductType,
        [Parameter(Mandatory = $true)]
        [int]$BuildNumber
    )

    $supportedBuildNumbers = @(17763, 20348, 26100)
    if ($ProductType -ne 3 -or $supportedBuildNumbers -notcontains $BuildNumber) {
        throw '主机必须为 Windows Server 2019、2022 或 2025。'
    }
}

Export-ModuleMember -Function Write-EamBackupStatus, Assert-EamSupportedHost
