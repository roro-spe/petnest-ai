param([string]$admin,[string]$owner)
$ErrorActionPreference = "Stop"
function Wait-Web($url) {
    $deadline = [DateTime]::UtcNow.AddSeconds(75)
    do {
        try {
            $state = Invoke-RestMethod "$url/api/v1/health" -TimeoutSec 3
            if ($state.status -eq 'UP' -and $state.demo -eq $true) { return }
        } catch {
            # 等待数据库初始化和 Web 代理就绪。
        }
        Start-Sleep -Seconds 1
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "等待 $url 演示服务就绪超时。"
}

function Invoke-Api($url, $method = 'Get', $body, $token, [int]$expected = 200) {
    $request = @{ Uri = $url; Method = $method; TimeoutSec = 10; UseBasicParsing = $true }
    if ($null -ne $body) {
        $request.ContentType = 'application/json'
        $request.Body = $body | ConvertTo-Json -Compress
    }
    if ($token) { $request.Headers = @{ Authorization = "Bearer $token" } }
    $status = 0
    $content = ''
    try {
        $response = Invoke-WebRequest @request
        $status = [int]$response.StatusCode
        $content = $response.Content
    } catch {
        if ($null -eq $_.Exception.Response) { throw }
        $status = [int]$_.Exception.Response.StatusCode
        $stream = $_.Exception.Response.GetResponseStream()
        if ($null -ne $stream) {
            $reader = New-Object System.IO.StreamReader($stream)
            $content = $reader.ReadToEnd()
            $reader.Dispose()
        }
    }
    if ($status -ne $expected) {
        throw "$method $url 返回 $status，预期 $expected。"
    }
    if ($content) {
        $parsed = $content | ConvertFrom-Json
        return ,$parsed
    }
}

Wait-Web $admin
Wait-Web $owner

foreach ($url in @($admin, $owner)) {
    $page = Invoke-WebRequest $url -TimeoutSec 10 -UseBasicParsing
    if ($page.StatusCode -ne 200 -or $page.Content -notmatch '<title>[^<]+</title>') {
        throw "前端静态入口未就绪 $url"
    }
}

$staff = Invoke-Api "$admin/api/v1/auth/staff/login" Post @{ username = 'admin'; password = 'admin123' }
$customer = Invoke-Api "$owner/api/v1/auth/demo/owner" Post @{ username = 'user'; password = 'user123' }
$menu = Invoke-Api "$admin/api/v1/staff/menu" -token $staff.token
if ($menu[0].code -ne 'dashboard') { throw '员工菜单异常。' }
$state = Invoke-Api "$admin/api/v1/staff/system/dependencies" -token $staff.token
if ($state.database -ne 'UP' -or $state.redis -ne 'UP') { throw 'MySQL 或 Redis 未就绪。' }
$null = Invoke-Api "$owner/api/v1/staff/menu" -token $customer.token -expected 403
$null = Invoke-Api "$owner/api/v1/auth/logout" Post -token $customer.token -expected 204
$null = Invoke-Api "$owner/api/v1/auth/me" -token $customer.token -expected 401
