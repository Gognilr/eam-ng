Set-StrictMode -Version Latest
Import-Module (Join-Path $PSScriptRoot 'metadata-json.psm1') -Force
Import-Module (Join-Path $PSScriptRoot 'service-acl.psm1') -Force

function Assert-EamInstalledOpsOrigin {
    # 规格：08 / Q-286；必须在任何网络请求及IAM凭据提示前执行。
    param([Parameter(Mandatory=$true)][string]$InstallRoot,
          [Parameter(Mandatory=$true)][Uri]$BaseUri)
    if (-not $BaseUri.IsAbsoluteUri -or $BaseUri.Scheme -ne 'https' -or $BaseUri.Port -ne 443 -or
        $BaseUri.UserInfo -or $BaseUri.Query -or $BaseUri.Fragment -or $BaseUri.AbsolutePath -ne '/') {
        throw '运维入口必须是已安装的内网HTTPS443根地址。'
    }
    $root=[IO.Path]::GetFullPath($InstallRoot).TrimEnd('\')
    if ($InstallRoot -notmatch '^[A-Za-z]:\\' -or $root -notmatch '^[A-Za-z]:\\' -or
        (New-Object IO.DriveInfo([IO.Path]::GetPathRoot($root))).DriveType -ne [IO.DriveType]::Fixed) {
        throw '安装根必须是本机固定盘绝对目录。'
    }
    $current=[IO.Path]::GetPathRoot($root)
    foreach($part in @('') + @($root.Substring($current.Length).Split('\'))) {
        if ($part) { $current=Join-Path $current $part }
        $attributes=[IO.File]::GetAttributes($current)
        if (($attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0 -or
            ($attributes -band [IO.FileAttributes]::Directory) -eq 0) { throw '安装路径含重解析点或非目录。' }
    }
    $service=Get-CimInstance Win32_Service -Filter "Name='Caddy'" -ErrorAction Stop
    if ($null -eq $service -or $service.PathName.Trim('"') -ine (Join-Path $root 'caddy\caddy-service.exe')) {
        throw '实际Caddy服务与安装根不匹配。'
    }
    $sid=(New-Object Security.Principal.NTAccount($service.StartName)).Translate([Security.Principal.SecurityIdentifier]).Value
    if ($sid -notmatch '^S-1-5-21-\d+-\d+-\d+-\d+$') { throw 'Caddy服务没有实际低权账号。' }
    $caddyPath=Join-Path $root 'caddy'
    $xmlPath=Join-Path $caddyPath 'caddy-service.xml'
    foreach($entry in @($root,$caddyPath,$xmlPath)) {
        $attributes=[IO.File]::GetAttributes($entry)
        if (($attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0 -or
            (($entry -ne $xmlPath) -and ($attributes -band [IO.FileAttributes]::Directory) -eq 0) -or
            (($entry -eq $xmlPath) -and ($attributes -band [IO.FileAttributes]::Directory) -ne 0)) {
            throw '运维入口配置路径无效。'
        }
        $acl=Get-Acl -LiteralPath $entry -ErrorAction Stop
        if (-not $acl.AreAccessRulesProtected -or $acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -notin @('S-1-5-18','S-1-5-32-544')) {
            throw '运维入口路径ACL或owner不可信。'
        }
        if ($entry -eq $root) {
            $rules=@($acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]))
            $seen=New-Object 'Collections.Generic.HashSet[string]'
            if($rules.Count -ne 2) { throw '安装根ACL必须仅含两个可信主体。' }
            foreach($rule in $rules) {
                if($rule.IsInherited -or $rule.AccessControlType -ne 'Allow' -or
                    $rule.IdentityReference.Value -notin @('S-1-5-18','S-1-5-32-544') -or
                    -not $seen.Add($rule.IdentityReference.Value) -or
                    $rule.FileSystemRights -ne [Security.AccessControl.FileSystemRights]::FullControl) {
                    throw '安装根权限不可信。'
                }
            }
        } else {
            $rights=if($entry -eq $xmlPath) { 'Read' } else { 'ReadAndExecute' }
            Assert-EamServiceDirectoryAcl -Path $entry -IdentitySid $sid -Rights $rights -IncludeChildren $false
        }
    }
    $stream=[IO.File]::Open($xmlPath,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
    try {
        if($stream.Length -gt 65536) { throw '运维入口XML超过64KiB。' }
        $settings=New-Object Xml.XmlReaderSettings
        $settings.DtdProcessing=[Xml.DtdProcessing]::Prohibit
        $settings.XmlResolver=$null
        $settings.MaxCharactersInDocument=65536
        $reader=[Xml.XmlReader]::Create($stream,$settings)
        try {
            $document=New-Object Xml.XmlDocument
            $document.XmlResolver=$null
            $document.Load($reader)
            $ids=@($document.SelectNodes('/service/id'))
            $hosts=@($document.SelectNodes('/service/env[@name="EAM_INTERNAL_HOST"]'))
            if($document.DocumentElement.Name -cne 'service' -or $ids.Count -ne 1 -or
                $ids[0].InnerText -cne 'Caddy' -or $hosts.Count -ne 1) { throw '运维入口XML缺失或含歧义。' }
            $hostName=$hosts[0].GetAttribute('value')
            if([Uri]::CheckHostName($hostName) -eq [UriHostNameType]::Unknown -or
                $BaseUri.DnsSafeHost -ine $hostName) { throw '运维登录地址与已安装入口不匹配。' }
        } finally { $reader.Dispose() }
    } finally { $stream.Dispose() }
}


function Assert-EamOpsCsrfResponse {
    param([Parameter(Mandatory=$true)][object]$Response)
    # Q-346：只消费真实IAM的三个字符串，不能以缺失字段或隐式转换证明令牌。
    $keys=@('headerName','parameterName','token')
    if($Response -isnot [pscustomobject] -or @($Response.PSObject.Properties).Count -ne $keys.Count) { throw 'IAM CSRF响应字段无效。' }
    foreach($property in $Response.PSObject.Properties) {
        if($keys -cnotcontains $property.Name -or $property.Value -isnot [string]) { throw 'IAM CSRF响应字段或类型无效。' }
    }
    if($Response.headerName -cne 'X-XSRF-TOKEN' -or $Response.parameterName -cne '_csrf' -or
        [string]::IsNullOrWhiteSpace($Response.token) -or $Response.token -match '[\x00-\x20\x7f]') {
        throw 'IAM CSRF令牌无效。'
    }
}

function Assert-EamOpsCurrentUser {
    param([Parameter(Mandatory=$true)][object]$User,
          [object]$ExpectedUserId,
          [switch]$RequireMinimumAppVersionPermission)
    # Q-346：CurrentUser可选null字段允许省略；必需的安全字段必须真实存在且类型正确。
    $allowed=@('id','username','personId','orgUnitId','mustChangePassword','permissions','menus','deviceId','loginType','deviceKind','deviceMode')
    $required=@('id','username','mustChangePassword','permissions','menus','loginType')
    if($User -isnot [pscustomobject]) { throw 'IAM运维身份响应无效。' }
    $present=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
    foreach($property in $User.PSObject.Properties) {
        if($allowed -cnotcontains $property.Name -or -not $present.Add($property.Name)) { throw 'IAM运维身份字段无效。' }
    }
    foreach($key in $required) {
        if(-not $present.Contains($key)) { throw 'IAM运维身份缺少必需字段。' }
    }
    $parsedId=[Guid]::Empty
    if($User.id -isnot [string] -or -not [Guid]::TryParseExact($User.id,'D',[ref]$parsedId) -or $parsedId -eq [Guid]::Empty -or
        $User.username -isnot [string] -or [string]::IsNullOrWhiteSpace($User.username) -or
        $User.mustChangePassword -isnot [bool] -or $User.mustChangePassword -or
        $User.permissions -isnot [Array] -or $User.menus -isnot [Array] -or
        $User.loginType -isnot [string] -or $User.loginType -cne 'WEB') {
        throw 'IAM运维身份类型无效或需先修改口令。'
    }
    if($null -ne $ExpectedUserId -and $ExpectedUserId -isnot [string]) { throw 'IAM预期身份类型无效。' }
    $parsedExpected=[Guid]::Empty
    if($ExpectedUserId -and (-not [Guid]::TryParseExact($ExpectedUserId,'D',[ref]$parsedExpected) -or
        $parsedExpected -eq [Guid]::Empty -or $User.id -cne $ExpectedUserId)) { throw 'IAM运维操作者身份不匹配。' }
    foreach($key in @('deviceId','deviceKind','deviceMode')) {
        if($present.Contains($key) -and $null -ne $User.PSObject.Properties[$key].Value) { throw 'IAM运维会话不是Web身份。' }
    }
    foreach($key in @('personId','orgUnitId')) {
        if($present.Contains($key) -and $null -ne $User.PSObject.Properties[$key].Value) {
            $value=$User.PSObject.Properties[$key].Value
            $parsedReference=[Guid]::Empty
            if($value -isnot [string] -or -not [Guid]::TryParseExact($value,'D',[ref]$parsedReference)) { throw 'IAM关联身份类型无效。' }
        }
    }
    $permissions=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
    foreach($permission in $User.permissions) {
        if($permission -isnot [string] -or [string]::IsNullOrWhiteSpace($permission) -or -not $permissions.Add($permission)) {
            throw 'IAM权限响应类型无效或包含重复项。'
        }
    }
    foreach($permission in @('ops:health:view','ops:migration:view','ops:maintenance:manage')) {
        if(-not $permissions.Contains($permission)) { throw 'IAM操作者缺少必要运维权限或权限已撤销。' }
    }
    if($RequireMinimumAppVersionPermission -and -not $permissions.Contains('ops:maintenance:min-app-version')) {
        throw 'IAM操作者缺少最低App版本维护专用权限。'
    }
}
function New-EamOpsSession {
    # 规格：08 4.2 / Q-262；只用受信内网 HTTPS 与本进程会话，不跟随重定向。
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][Uri]$BaseUri,
          [Parameter(Mandatory = $true)][string]$InstallRoot,
          [string]$ExpectedUserId,
          [switch]$RequireMinimumAppVersionPermission)
    Assert-EamInstalledOpsOrigin -InstallRoot $InstallRoot -BaseUri $BaseUri
    $session = [pscustomobject]@{
        BaseUri = $BaseUri
        Cookies = New-Object Net.CookieContainer
        Csrf = $null
        Permissions = @()
        UserId = $null
    }
    $csrf = Invoke-EamOpsRequest -Session $session -Path '/api/v1/iam/auth/csrf'
    Assert-EamOpsCsrfResponse -Response $csrf
    $session.Csrf = $csrf.token
    $credential = Get-Credential -Message '输入已获受限运维权限的 IAM 用户；凭据仅保留在本进程内存。'
    if ($null -eq $credential) { throw '操作员取消认证。' }
    try {
        $null = Invoke-EamOpsRequest -Session $session -Method POST -Path '/api/v1/iam/auth/login' -Body @{
            username = $credential.UserName
            password = $credential.GetNetworkCredential().Password
        }
    } finally {
        $credential = $null
    }
    # IAM 登录轮换 CSRF 和 session id，不能复用登录前 token。
    $csrf = Invoke-EamOpsRequest -Session $session -Path '/api/v1/iam/auth/csrf'
    Assert-EamOpsCsrfResponse -Response $csrf
    $session.Csrf = $csrf.token
    $user = Invoke-EamOpsRequest -Session $session -Path '/api/v1/iam/auth/me'
    Assert-EamOpsCurrentUser -User $user -ExpectedUserId $ExpectedUserId -RequireMinimumAppVersionPermission:$RequireMinimumAppVersionPermission
    $session.Permissions = @($user.permissions)
    $session.UserId = [string]$user.id
    return $session
}

function Invoke-EamHttpsRequest {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][Uri]$Uri,
          [ValidateSet('GET', 'POST')][string]$Method = 'GET',
          [Net.CookieContainer]$Cookies,
          [string]$Csrf,
          [object]$Body,
          [ValidateRange(1, 67108864)][int]$MaximumBytes = 1048576)
    if ($Uri.Scheme -ne 'https' -or $Uri.UserInfo -or $Uri.Fragment) { throw '只允许受信 HTTPS 请求。' }
    $request = [Net.HttpWebRequest]::Create($Uri)
    $request.Method = $Method
    $request.AllowAutoRedirect = $false
    $request.Timeout = 30000
    $request.ReadWriteTimeout = 30000
    $request.Proxy = $null
    if ($null -ne $Cookies) { $request.CookieContainer = $Cookies }
    if ($Method -eq 'POST') {
        if ([string]::IsNullOrWhiteSpace($Csrf)) { throw '写动作缺少 CSRF。' }
        $request.Headers['X-XSRF-TOKEN'] = $Csrf
        $request.ContentType = 'application/json; charset=utf-8'
        $payload = [Text.Encoding]::UTF8.GetBytes((ConvertTo-Json -InputObject $Body -Depth 12 -Compress))
        try {
            $request.ContentLength = $payload.Length
            $output = $request.GetRequestStream()
            try { $output.Write($payload, 0, $payload.Length) } finally { $output.Dispose() }
        } finally { [Array]::Clear($payload, 0, $payload.Length); $Body = $null }
    }
    $response = $null
    $buffer = New-Object byte[] 8192
    $memory = New-Object IO.MemoryStream
    try {
        try { $response = $request.GetResponse() }
        catch [Net.WebException] {
            if ($null -eq $_.Exception.Response) { throw 'HTTPS 连接、证书或请求失败。' }
            $response = $_.Exception.Response
        }
        $input = $response.GetResponseStream()
        try {
            while (($count = $input.Read($buffer, 0, $buffer.Length)) -gt 0) {
                if ($memory.Length + $count -gt $MaximumBytes) { throw 'HTTPS 响应超过技术上限。' }
                $memory.Write($buffer, 0, $count)
            }
        } finally { $input.Dispose() }
        return [pscustomobject]@{ Status = [int]$response.StatusCode; Bytes = $memory.ToArray() }
    } finally {
        if ($null -ne $response) { $response.Dispose() }
        $memory.Dispose()
        [Array]::Clear($buffer, 0, $buffer.Length)
    }
}

function Invoke-EamOpsRequest {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][object]$Session,
          [Parameter(Mandatory = $true)][string]$Path,
          [ValidateSet('GET', 'POST')][string]$Method = 'GET',
          [object]$Body)
    $reads = @('/api/v1/iam/auth/csrf', '/api/v1/iam/auth/me', '/api/v1/ops/health',
        '/api/v1/ops/releases', '/api/v1/ops/migrations', '/api/v1/ops/maintenance-notices/current', '/api/v1/ops/maintenance-notices/min-app-version')
    $allowed = if ($Method -eq 'GET') { $reads -contains $Path } else {
        $Path -eq '/api/v1/iam/auth/login' -or $Path -eq '/api/v1/ops/maintenance-notices' -or
        $Path -match '^/api/v1/ops/maintenance-notices/[0-9a-fA-F-]{36}/actions/(start|cancel|complete|min-app-version)$'
    }
    if (-not $allowed) { throw '请求不属于升级运维接口白名单。' }
    $reply = Invoke-EamHttpsRequest -Uri (New-Object Uri($Session.BaseUri, $Path)) -Method $Method `
        -Cookies $Session.Cookies -Csrf $Session.Csrf -Body $Body
    try {
        if ($reply.Status -lt 200 -or $reply.Status -ge 300) { throw '受保护运维请求被拒绝。' }
        $raw=(New-Object Text.UTF8Encoding($false,$true)).GetString($reply.Bytes)
        if ($Method -eq 'GET' -and $Path -ceq '/api/v1/ops/releases') {
            return ConvertFrom-EamMetadataJsonObjectArray -Text $raw
        }
        return ConvertFrom-EamMetadataJsonObject -Text $raw
    } catch { throw '运维请求失败或响应格式无效，维护封锁保持原状。' }
    finally { [Array]::Clear($reply.Bytes, 0, $reply.Bytes.Length) }
}

function Assert-EamMigrationSnapshot {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][object]$Expected,
          [Parameter(Mandatory = $true)][object]$Actual)
    $keys=@('artifactVersion','buildId','validationSuccessful','migrations')
    if($Actual -isnot [pscustomobject] -or @($Actual.PSObject.Properties).Count -ne $keys.Count) { throw '迁移快照字段不完整或包含未知字段。' }
    foreach($property in $Actual.PSObject.Properties) {
        if($keys -cnotcontains $property.Name) { throw '迁移快照包含未知字段。' }
    }
    if($Expected.artifactVersion -isnot [string] -or $Expected.buildId -isnot [string] -or
        [string]::IsNullOrWhiteSpace($Expected.artifactVersion) -or [string]::IsNullOrWhiteSpace($Expected.buildId) -or
        $Actual.artifactVersion -isnot [string] -or $Actual.buildId -isnot [string] -or
        $Actual.artifactVersion -cne $Expected.artifactVersion -or $Actual.buildId -cne $Expected.buildId -or
        $Actual.validationSuccessful -isnot [bool] -or -not $Actual.validationSuccessful -or
        $Actual.migrations -isnot [Array] -or $Expected.migrations -isnot [Array]) {
        throw '运行制品身份或 Flyway 校验状态不匹配。'
    }
    Assert-EamMigrationRows -ExpectedRows @($Expected.migrations) -ActualRows @($Actual.migrations)
}

function Assert-EamMigrationRow {
    param([Parameter(Mandatory=$true)][object]$Row)
    # Q-345：原HTTP/SQL四字段，不能强转小数或字符串制造CRC32相等。
    $keys=@('version','script','checksum','success')
    if($Row -isnot [pscustomobject] -or @($Row.PSObject.Properties).Count -ne $keys.Count) { throw '迁移行字段不完整或包含未知字段。' }
    foreach($property in $Row.PSObject.Properties) {
        if($keys -cnotcontains $property.Name) { throw '迁移行包含未知字段。' }
    }
    if($Row.version -isnot [string] -or [string]::IsNullOrWhiteSpace($Row.version) -or
        $Row.script -isnot [string] -or [string]::IsNullOrWhiteSpace($Row.script) -or
        $Row.checksum -isnot [int] -or $Row.success -isnot [bool] -or -not $Row.success) {
        throw '迁移行实际类型或成功状态无效。'
    }
}

function Assert-EamMigrationRows {
    param([Parameter(Mandatory = $true)][object[]]$ExpectedRows,
          [Parameter(Mandatory = $true)][object[]]$ActualRows)
    $expectedRows = @($ExpectedRows)
    $actualRows = @($ActualRows)
    if ($expectedRows.Count -eq 0 -or $expectedRows.Count -ne $actualRows.Count -or $expectedRows.Count -gt 100000) { throw '迁移集合不匹配或超过技术预算。' }
    $expectedByVersion=New-Object 'Collections.Generic.Dictionary[string,object]' ([StringComparer]::Ordinal)
    foreach($row in $expectedRows) {
        Assert-EamMigrationRow -Row $row
        if($expectedByVersion.ContainsKey($row.version)) { throw '受信迁移集合包含重复版本。' }
        $expectedByVersion.Add($row.version,$row)
    }
    $seen = New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
    foreach ($row in $actualRows) {
        Assert-EamMigrationRow -Row $row
        if (-not $seen.Add($row.version) -or -not $expectedByVersion.ContainsKey($row.version)) { throw '迁移集合包含重复或未知项。' }
        $expectedRow=$expectedByVersion[$row.version]
        if ($expectedRow.script -cne $row.script -or $expectedRow.checksum -ne $row.checksum) {
            throw '迁移脚本或 Flyway CRC32 不匹配。'
        }
    }
}
function ConvertFrom-EamOpsTimestamp {
    param([Parameter(Mandatory=$true)][object]$Value)
    # Q-347：只消费带明确偏移的ISO时间；同版最终仍由Flyway buildId字符串独立证明。
    $parsed=[DateTimeOffset]::MinValue
    if($Value -isnot [string] -or $Value -cnotmatch '^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?(Z|[+-]\d{2}:\d{2})$' -or
        -not [DateTimeOffset]::TryParse($Value,[Globalization.CultureInfo]::InvariantCulture,[Globalization.DateTimeStyles]::None,[ref]$parsed)) {
        throw '运行验收时间格式或类型无效。'
    }
    return $parsed
}

function Assert-EamOpsHealthResponse {
    param([Parameter(Mandatory=$true)][object]$Health)
    $keys=@('status','observedAt','metrics','storage','integrations','modules','terminalsAvailable')
    if($Health -isnot [pscustomobject] -or @($Health.PSObject.Properties).Count -ne $keys.Count) { throw '整体健康响应字段无效。' }
    foreach($property in $Health.PSObject.Properties) {
        if($keys -cnotcontains $property.Name) { throw '整体健康响应含未知字段。' }
    }
    if($Health.status -isnot [string] -or $Health.status -cne 'UP' -or
        $Health.metrics -isnot [pscustomobject] -or $Health.storage -isnot [pscustomobject] -or
        $Health.integrations -isnot [Array] -or $Health.modules -isnot [Array] -or $Health.terminalsAvailable -isnot [bool]) {
        throw '应用未通过整体健康检查或响应类型无效。'
    }
    $null=ConvertFrom-EamOpsTimestamp -Value $Health.observedAt
}

function Assert-EamOpsReleaseRows {
    param([Parameter(Mandatory=$true)][object[]]$Rows,
          [Parameter(Mandatory=$true)][object]$Manifest)
    if($Rows.Count -eq 0 -or $Rows.Count -gt 500) { throw '运行发布历史为空或超过接口资源上限。' }
    $allowed=@('id','releaseVersion','buildTime','gitCommit','firstStartedAt','previousVersion')
    $required=@('id','releaseVersion','firstStartedAt')
    $ids=New-Object 'Collections.Generic.HashSet[Guid]'
    foreach($row in $Rows) {
        if($row -isnot [pscustomobject]) { throw '运行发布历史行类型无效。' }
        $present=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
        foreach($property in $row.PSObject.Properties) {
            if($allowed -cnotcontains $property.Name -or -not $present.Add($property.Name)) { throw '运行发布历史含未知字段。' }
        }
        foreach($key in $required) { if(-not $present.Contains($key)) { throw '运行发布历史缺少必需字段。' } }
        $id=[Guid]::Empty
        if($row.id -isnot [string] -or -not [Guid]::TryParseExact($row.id,'D',[ref]$id) -or $id -eq [Guid]::Empty -or -not $ids.Add($id) -or
            $row.releaseVersion -isnot [string] -or $row.releaseVersion -cnotmatch '^[A-Za-z0-9_.+-]{1,20}$') { throw '运行发布历史身份或版本无效。' }
        $null=ConvertFrom-EamOpsTimestamp -Value $row.firstStartedAt
        if($present.Contains('buildTime') -and $null -ne $row.PSObject.Properties['buildTime'].Value) {
            $null=ConvertFrom-EamOpsTimestamp -Value $row.buildTime
        }
        foreach($key in @('gitCommit','previousVersion')) {
            if($present.Contains($key) -and $null -ne $row.PSObject.Properties[$key].Value) {
                $value=$row.PSObject.Properties[$key].Value
                $pattern=if($key -ceq 'gitCommit') { '^[0-9a-fA-F]{7,40}$' } else { '^[A-Za-z0-9_.+-]{1,20}$' }
                if($value -isnot [string] -or $value -cnotmatch $pattern) { throw '运行发布历史可选字段类型或格式无效。' }
            }
        }
    }
    $first=$Rows[0]
    if($Manifest.artifactVersion -isnot [string] -or $first.releaseVersion -cne $Manifest.artifactVersion -or
        $null -eq $first.PSObject.Properties['buildTime'] -or $first.buildTime -isnot [string]) { throw '运行发布版本或构建时间不匹配。' }
    $actual=ConvertFrom-EamOpsTimestamp -Value $first.buildTime
    $expected=ConvertFrom-EamOpsTimestamp -Value $Manifest.buildId
    if($actual.ToUniversalTime() -ne $expected.ToUniversalTime()) { throw '运行发布构建时间不匹配。' }
}

function Assert-EamOpsAnonymousProblem {
    param([Parameter(Mandatory=$true)][object]$Problem)
    $allowed=@('type','title','status','detail','instance','code','traceId')
    $required=@('title','status','detail','code')
    if($Problem -isnot [pscustomobject]) { throw '匿名响应不是ProblemDetail对象。' }
    $present=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
    foreach($property in $Problem.PSObject.Properties) {
        if($allowed -cnotcontains $property.Name -or -not $present.Add($property.Name)) { throw '匿名响应包含非预期字段。' }
        if($property.Name -cne 'status' -and ($property.Value -isnot [string] -or [string]::IsNullOrWhiteSpace($property.Value))) {
            throw '匿名响应字段类型无效。'
        }
    }
    foreach($key in $required) { if(-not $present.Contains($key)) { throw '匿名ProblemDetail缺少必需字段。' } }
    if($Problem.status -isnot [int] -or $Problem.status -ne 401 -or $Problem.code -cne 'COMMON-401') {
        throw '匿名响应不符合IAM ProblemDetail契约。'
    }
}
function Assert-EamMaintenanceNotice {
    param([Parameter(Mandatory=$true)][object]$Notice,
          [string]$ExpectedId,[string]$ExpectedStatus,[switch]$RequireStarted)
    # Q-348：按真实DTO允许可选null省略，封锁必须由ACTIVE及开始状态共同证明。
    $allowed=@('id','createdAt','title','plannedStartAt','expectedEndAt','expectedImpact','securityNote','noticeWaitMinutes','status','startedAt','endedAt','version')
    $required=@('id','createdAt','title','plannedStartAt','expectedImpact','securityNote','noticeWaitMinutes','status','version')
    if($Notice -isnot [pscustomobject]) { throw '维护公告响应类型无效。' }
    $present=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
    foreach($property in $Notice.PSObject.Properties) {
        if($allowed -cnotcontains $property.Name -or -not $present.Add($property.Name)) { throw '维护公告包含非预期字段。' }
    }
    foreach($key in $required) { if(-not $present.Contains($key)) { throw '维护公告缺少必需字段。' } }
    $id=[Guid]::Empty
    if($Notice.id -isnot [string] -or -not [Guid]::TryParseExact($Notice.id,'D',[ref]$id) -or $id -eq [Guid]::Empty -or
        $Notice.status -isnot [string] -or @('ACTIVE','COMPLETED','CANCELLED') -cnotcontains $Notice.status -or
        $Notice.version -isnot [int] -or $Notice.version -lt 0 -or $Notice.noticeWaitMinutes -isnot [int] -or
        $Notice.noticeWaitMinutes -lt 1 -or $Notice.noticeWaitMinutes -gt 120 -or
        ($ExpectedId -and $Notice.id -cne $ExpectedId) -or ($ExpectedStatus -and $Notice.status -cne $ExpectedStatus)) { throw '维护公告身份、状态或版本无效。' }
    foreach($key in @('title','expectedImpact','securityNote')) {
        $value=$Notice.PSObject.Properties[$key].Value
        $limit=if($key -ceq 'title'){100}else{1000}
        if($value -isnot [string] -or [string]::IsNullOrWhiteSpace($value) -or $value.Length -gt $limit) { throw '维护公告文本类型或长度无效。' }
    }
    $created=ConvertFrom-EamOpsTimestamp -Value $Notice.createdAt
    $planned=ConvertFrom-EamOpsTimestamp -Value $Notice.plannedStartAt
    $started=$null; $ended=$null
    foreach($key in @('expectedEndAt','startedAt','endedAt')) {
        if($present.Contains($key) -and $null -ne $Notice.PSObject.Properties[$key].Value) {
            $time=ConvertFrom-EamOpsTimestamp -Value $Notice.PSObject.Properties[$key].Value
            if($key -ceq 'expectedEndAt' -and $time -le $planned) { throw '维护预计结束时间无效。' }
            if($key -ceq 'startedAt'){ $started=$time }
            if($key -ceq 'endedAt'){ $ended=$time }
        }
    }
    if(($null -ne $started -and $started -lt $created) -or ($null -ne $ended -and $ended -lt $created) -or
        ($null -ne $started -and $null -ne $ended -and $ended -lt $started) -or
        ($Notice.status -ceq 'ACTIVE' -and $null -ne $ended) -or
        ($Notice.status -ceq 'COMPLETED' -and ($null -eq $started -or $null -eq $ended)) -or
        ($Notice.status -ceq 'CANCELLED' -and ($null -ne $started -or $null -eq $ended)) -or
        ($RequireStarted -and $null -eq $started)) { throw '维护公告状态与时间不一致。' }
}

function Get-EamCurrentMaintenanceNotice {
    param([Parameter(Mandatory=$true)][object]$Session)
    $response=Invoke-EamOpsRequest -Session $Session -Path '/api/v1/ops/maintenance-notices/current'
    if($response -isnot [pscustomobject] -or @($response.PSObject.Properties).Count -ne 1 -or
        @($response.PSObject.Properties)[0].Name -cne 'current') { throw '当前维护响应必须明确包含current字段。' }
    if($null -ne $response.current) { Assert-EamMaintenanceNotice -Notice $response.current -ExpectedStatus ACTIVE }
    return $response.current
}

function Assert-EamMaintenanceCreateResponse {
    param([Parameter(Mandatory=$true)][object]$Response)
    $keys=@('notice','serverTime','waitMinutes')
    if($Response -isnot [pscustomobject] -or @($Response.PSObject.Properties).Count -ne 3){throw '维护发布回执字段无效。'}
    foreach($property in $Response.PSObject.Properties){if($keys -cnotcontains $property.Name){throw '维护发布回执含未知字段。'}}
    Assert-EamMaintenanceNotice -Notice $Response.notice -ExpectedStatus ACTIVE
    $started=$Response.notice.PSObject.Properties['startedAt']
    if(($null -ne $started -and $null -ne $started.Value) -or $Response.waitMinutes -isnot [int] -or
        $Response.waitMinutes -lt 1 -or $Response.waitMinutes -gt 120 -or $Response.waitMinutes -ne $Response.notice.noticeWaitMinutes){throw '维护发布等待快照或开始状态无效。'}
    $serverTime=ConvertFrom-EamOpsTimestamp -Value $Response.serverTime
    $created=ConvertFrom-EamOpsTimestamp -Value $Response.notice.createdAt
    if($created -gt $serverTime){throw '维护发布服务器时间不一致。'}
}
function Assert-EamMinimumAppVersionResponse {
    param([Parameter(Mandatory=$true)][object]$Response)
    # Q-349：真实GET单字段，不把对象或Unicode数字转换成最低版本。
    if($Response -isnot [pscustomobject] -or @($Response.PSObject.Properties).Count -ne 1 -or
        @($Response.PSObject.Properties)[0].Name -cne 'value') { throw '最低App版本响应字段无效。' }
    if($Response.value -isnot [string] -or $Response.value.Length -gt 64 -or
        $Response.value -cnotmatch '^[0-9]+\.[0-9]+\.[0-9]+$') { throw '最低App版本响应格式或类型无效。' }
}

function Assert-EamMinimumAppVersionParameter {
    param([Parameter(Mandatory=$true)][object]$Response,
          [Parameter(Mandatory=$true)][object]$ExpectedVersion)
    $allowed=@('code','moduleCode','name','valueType','value','defaultValue','minValue','maxValue','description','editable','version')
    $required=@('code','moduleCode','name','valueType','value','editable','version')
    if($Response -isnot [pscustomobject]) { throw '最低App版本参数回执类型无效。' }
    $present=New-Object 'Collections.Generic.HashSet[string]' ([StringComparer]::Ordinal)
    foreach($property in $Response.PSObject.Properties) {
        if($allowed -cnotcontains $property.Name -or -not $present.Add($property.Name)) { throw '最低App版本参数回执字段无效。' }
    }
    foreach($key in $required) { if(-not $present.Contains($key)) { throw '最低App版本参数回执缺少字段。' } }
    if($Response.code -isnot [string] -or $Response.code -cne 'sync.min-app-version' -or
        $Response.moduleCode -isnot [string] -or $Response.moduleCode -cne 'sync' -or
        $Response.valueType -isnot [string] -or $Response.valueType -cne 'STRING' -or
        $Response.name -isnot [string] -or [string]::IsNullOrWhiteSpace($Response.name) -or
        $Response.value -isnot [string] -or $Response.value.Length -gt 64 -or $Response.value -cnotmatch '^[0-9]+\.[0-9]+\.[0-9]+$' -or
        $ExpectedVersion -isnot [string] -or $Response.value -cne $ExpectedVersion -or $Response.editable -isnot [bool] -or
        ($Response.version -isnot [int] -and $Response.version -isnot [long]) -or $Response.version -lt 0) {
        throw '最低App版本参数回执类型或目标值不一致。'
    }
    foreach($key in @('defaultValue','minValue','maxValue','description')) {
        if($present.Contains($key) -and $null -ne $Response.PSObject.Properties[$key].Value -and
            $Response.PSObject.Properties[$key].Value -isnot [string]) { throw '最低App版本参数可选字段类型无效。' }
    }
}
function Assert-EamUpgradeRuntime {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][object]$Session,
          [Parameter(Mandatory = $true)][object]$Manifest)
    $user = Invoke-EamOpsRequest -Session $Session -Path '/api/v1/iam/auth/me'
    if($Session.UserId -isnot [string] -or [string]::IsNullOrWhiteSpace($Session.UserId)) { throw '运维会话缺少已认证身份。' }
    Assert-EamOpsCurrentUser -User $user -ExpectedUserId $Session.UserId
    $health = Invoke-EamOpsRequest -Session $Session -Path '/api/v1/ops/health'
    Assert-EamOpsHealthResponse -Health $health
    $releases = @(Invoke-EamOpsRequest -Session $Session -Path '/api/v1/ops/releases')
    Assert-EamOpsReleaseRows -Rows $releases -Manifest $Manifest
    $snapshot = Invoke-EamOpsRequest -Session $Session -Path '/api/v1/ops/migrations'
    Assert-EamMigrationSnapshot -Expected $Manifest -Actual $snapshot
    # 规格：Q-262/Q-283；每个保护接口独立检查，单个401不能代替其他边界。
    foreach ($path in @('/api/v1/ops/health','/api/v1/ops/health-monitor','/api/v1/ops/releases','/api/v1/ops/migrations')) {
        $anonymous = Invoke-EamHttpsRequest -Uri (New-Object Uri($Session.BaseUri, $path))
        try {
            if ($anonymous.Status -ne 401) { throw '未认证运维请求未按预期拒绝。' }
            $raw = (New-Object Text.UTF8Encoding($false,$true)).GetString($anonymous.Bytes)
            $problem = ConvertFrom-EamMetadataJsonObject -Text $raw
            Assert-EamOpsAnonymousProblem -Problem $problem
            # instance 可含原请求路径；只检测运维字段键，不把路径中的 migrations 误判为泄露。
            if ($raw -match 'jdbc:' -or $raw -match '"(artifactVersion|buildId|releaseVersion|buildTime|migrations|metrics|storage|integrations|terminalsAvailable)"\s*:') {
                throw '未认证响应泄露运维数据。'
            }
        } finally { [Array]::Clear($anonymous.Bytes, 0, $anonymous.Bytes.Length) }
    }
}

Export-ModuleMember -Function Assert-EamMinimumAppVersionResponse, Assert-EamMinimumAppVersionParameter, Assert-EamMaintenanceNotice, Get-EamCurrentMaintenanceNotice, Assert-EamMaintenanceCreateResponse, New-EamOpsSession, Invoke-EamOpsRequest, Assert-EamMigrationSnapshot, Assert-EamMigrationRows, Assert-EamUpgradeRuntime, Invoke-EamHttpsRequest
