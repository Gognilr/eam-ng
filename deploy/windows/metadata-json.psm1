Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'pg-backup-manifest.psm1') -Force

function ConvertFrom-EamMetadataJsonObject {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$Text)
    # Q-306：先严格语法/重复字段拒绝，再保留原PowerShell对象类型与后续字段校验。
    try {
        Initialize-EamDeploymentJsonReader
        [Eam.Deployment.PgBackupManifestReader]::ValidateMetadataObject($Text)
        $document=ConvertFrom-Json -InputObject $Text -ErrorAction Stop
        if($document -isnot [pscustomobject]) { throw '运维JSON根必须为对象。' }
        return $document
    } catch { throw '运维JSON格式、重复字段或资源边界无效，拒绝当次操作。' }
}

function ConvertFrom-EamMetadataJsonObjectArray {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$Text)
    try {
        Initialize-EamDeploymentJsonReader
        [Eam.Deployment.PgBackupManifestReader]::ValidateMetadataObjectArray($Text)
        # Windows PowerShell会展开数组；合法空数组返回零项，调用方用@(...)收集。
        $documents=ConvertFrom-Json -InputObject $Text -ErrorAction Stop
        foreach($document in $documents) {
            if($document -isnot [pscustomobject]) { throw '运维JSON数组成员必须为对象。' }
            $document
        }
    } catch { throw '运维JSON格式、重复字段或资源边界无效，拒绝当次操作。' }
}

Export-ModuleMember -Function ConvertFrom-EamMetadataJsonObject, ConvertFrom-EamMetadataJsonObjectArray
