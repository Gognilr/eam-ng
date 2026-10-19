$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot '..\service-registration.psm1') -Force
$module = Get-Module -Name 'service-registration'
if ($null -eq $module) { throw 'Service registration module did not load.' }
$script:assertions = 0

function Assert-True([bool]$Condition, [string]$Message) {
    $script:assertions++
    if (-not $Condition) { throw $Message }
}
function Assert-Rejected([scriptblock]$Action, [string]$ExpectedMessage) {
    $caught = $null
    try { & $Action | Out-Null } catch { $caught = $_.Exception.Message }
    Assert-True ($null -ne $caught) 'The actual public entry must reject the input.'
    Assert-True ($caught -like ('*' + $ExpectedMessage + '*')) 'The rejection must come from the expected public guard.'
}

# 受控禁止调用哨兵，不提供身份或注册服务；任一越过拒绝路径即失败。
& $module {
    $script:credentialCalls = 0
    $script:nativeCalls = 0
    $script:serviceCalls = 0
    $script:installCalls = 0
    function script:Get-Credential {
        $script:credentialCalls++
        throw 'TEST_CREDENTIAL_PROMPT_FORBIDDEN'
    }
    function script:Initialize-EamNativeServiceControl {
        $script:nativeCalls++
        throw 'TEST_NATIVE_SERVICE_CONTROL_FORBIDDEN'
    }
    function script:Get-Service {
        $script:serviceCalls++
        throw 'TEST_SERVICE_DISCOVERY_FORBIDDEN'
    }
    function script:Initialize-EamDeploymentJsonReader {
        $script:installCalls++
        throw 'TEST_WINSW_INSTALL_FORBIDDEN'
    }
}
foreach ($account in @('LocalSystem', 'NT AUTHORITY\SYSTEM', 'NT AUTHORITY\LocalService',
        'NT AUTHORITY\NetworkService', 'NT SERVICE\EAM-Server', 'DOMAIN\candidate$')) {
    Assert-Rejected { Get-EamVerifiedServiceCredential -Account $account } '当前入口仅接受'
}

$repoRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..\..\..'))
$devRoot = [IO.Path]::GetFullPath((Join-Path $repoRoot '.tools\dev'))
$tempRoot = Join-Path $devRoot ('wp118-service-identity-contract-' + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tempRoot | Out-Null
$wrapper = Join-Path $tempRoot 'eam-service.exe'
$xml = Join-Path $tempRoot 'eam-service.xml'
# 无可执行内容的测试文件；拒绝测试不允许执行它。
[IO.File]::WriteAllText($wrapper, 'not-an-executable', [Text.Encoding]::ASCII)
$wrapperHash = (Get-FileHash -LiteralPath $wrapper -Algorithm SHA256).Hash
foreach ($extra in @('<serviceaccount><username>synthetic-account</username></serviceaccount>',
        '<password>synthetic-non-secret-marker</password>')) {
    [IO.File]::WriteAllText($xml,
        ('<service><id>EAM-Server</id><startmode>Manual</startmode>' + $extra + '</service>'),
        [Text.UTF8Encoding]::new($false))
    Assert-Rejected {
        Register-EamWinSwService -ServiceName EAM-Server -WrapperPath $wrapper -VerifiedIdentity ([pscustomobject]@{})
    } 'WinSW XML 含不受允许的身份、口令或启动模式'
}
Assert-True ((Get-FileHash -LiteralPath $wrapper -Algorithm SHA256).Hash -ceq $wrapperHash) 'Rejected XML must not modify the wrapper.'
$counts = & $module { @($script:credentialCalls, $script:nativeCalls, $script:serviceCalls, $script:installCalls) }
foreach ($count in $counts) {
    Assert-True ($count -eq 0) 'Rejected input must not prompt, query SCM or register a service.'
}
Write-Output ('PASS: AC-OPS-007 service identity rejection contract (' + $script:assertions + ' assertions); actual low-privilege installation remains unverified')
