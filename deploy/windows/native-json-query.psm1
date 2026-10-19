Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'ordinary-path.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force

function Invoke-EamNativeJsonQuery {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][string]$PsqlPath,
          [Parameter(Mandatory=$true)][string[]]$Arguments,
          [ValidateRange(1,1048576)][int]$MaximumBytes=1048576,
          [switch]$WalReadOnly)
    $tool=Assert-EamOrdinaryPath -Path $PsqlPath
    if ($tool.PSIsContainer -or $tool.Name -ine 'psql.exe') { throw '固定数据库查询需要普通psql.exe。' }
    # 仅内部固定单次JSON查询；不接受脚本/交互入口，口令不通过命令参数。
    if ($Arguments -notcontains '-X' -or $Arguments -notcontains '-t' -or
        $Arguments -notcontains '-A' -or $Arguments -notcontains '-c' -or
        ($Arguments -notcontains '-w' -and $Arguments -notcontains '--no-password') -or
        $Arguments -contains '-f') { throw '数据库查询参数不符合固定JSON入口。' }
    Initialize-EamDeploymentJsonReader
    try { return [Eam.Deployment.PgBackupManifestReader]::ReadNativeQuery($tool.FullName,$Arguments,$MaximumBytes,[bool]$WalReadOnly) }
    catch { throw '固定数据库查询失败、超时或响应格式无效，拒绝当次操作。' }
}

Export-ModuleMember -Function Invoke-EamNativeJsonQuery