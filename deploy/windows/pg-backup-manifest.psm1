Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force

function Initialize-EamDeploymentJsonReader {
    if (-not ('Eam.Deployment.PgBackupManifestReader' -as [type])) {
        $source = Assert-EamOrdinaryPath -Path (Join-Path $PSScriptRoot 'PgBackupManifestReader.cs')
        if ($source.PSIsContainer) { throw 'PG清单读取源码必须是普通文件。' }
        Add-Type -Path $source.FullName -ReferencedAssemblies 'System.dll', 'System.Core.dll' -ErrorAction Stop
    }
}

function Read-EamPgBackupManifestSnapshot {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$Path)
    # 规格：08 / Q-303；先普通祖先检查，完整清单不套小型状态上限。
    $file = Assert-EamOrdinaryPath -Path $Path
    if ($file.PSIsContainer -or $file.Name -cne 'backup_manifest' -or $file.Length -le 0) {
        throw 'PostgreSQL备份清单必须是非空普通backup_manifest文件。'
    }
    Initialize-EamDeploymentJsonReader
    try { return [Eam.Deployment.PgBackupManifestReader]::Read($file.FullName) }
    catch { throw 'PostgreSQL备份清单流式身份/摘要读取失败，拒绝使用恢复链。' }
}

Export-ModuleMember -Function Read-EamPgBackupManifestSnapshot, Initialize-EamDeploymentJsonReader
