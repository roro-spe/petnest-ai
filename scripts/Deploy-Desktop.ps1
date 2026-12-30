#Requires -Version 5.1
param([switch]$Stop)
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot
$data=if($env:PETNEST_DATA){[System.IO.Path]::GetFullPath($env:PETNEST_DATA)}else{Join-Path $root 'local-data\desktop'}
$env:PETNEST_DATA=$data.Replace('\','/')
$compose=@('compose','--project-name','petnest-desktop','--project-directory',$root,
    '--env-file',"$data\deploy.env",'-f',"$root\docker-compose.yml",'-f',"$root\docker\desktop.yml")
function Invoke-DeploymentStep {
    param($Command)
    $previous=$ErrorActionPreference
    $ErrorActionPreference='Continue'
    try { & $Command @args } finally { $ErrorActionPreference=$previous }
    if ($LASTEXITCODE) { throw "$Command 执行失败，退出码 $LASTEXITCODE" }
}
function Set-EnvFileValue {
    param([string]$Path,[string]$Key,[string]$Value)
    $lines=[System.Collections.Generic.List[string]]::new()
    if (Test-Path -LiteralPath $Path) { Get-Content -LiteralPath $Path | ForEach-Object { $lines.Add($_) } }
    $pattern='^\s*'+[regex]::Escape($Key)+'='
    $found=$false
    for ($i=0; $i -lt $lines.Count; $i++) {
        if ($lines[$i] -match $pattern) {
            if (-not $found) { $lines[$i]="$Key=$Value"; $found=$true }
            else { $lines.RemoveAt($i); $i-- }
        }
    }
    if (-not $found) { $lines.Add("$Key=$Value") }
    Set-Content -LiteralPath $Path -Value $lines -Encoding ascii
}
if ((docker context show) -ne 'desktop-linux') { throw '请先启动 Docker Desktop 并选择 desktop-linux' }
if ($Stop) { Invoke-DeploymentStep docker @compose down; return }
New-Item -ItemType Directory -Force "$data\mysql","$data\redis","$data\vector-redis","$data\app" | Out-Null
if (!(Test-Path "$data\deploy.env")) {
    @("DEMO_DB_PASSWORD=$([guid]::NewGuid().ToString('N'))","PETNEST_DATA=$($data.Replace('\','/'))") |
        Set-Content "$data\deploy.env" -Encoding ascii
}
if (!(Select-String -Quiet -LiteralPath "$data\deploy.env" -Pattern '^PETNEST_NGINX=')) {
    $image=if($env:PETNEST_NGINX){$env:PETNEST_NGINX}else{'nginx:alpine'}
    if ($image -notmatch '^[a-zA-Z0-9._:/@-]+$') {throw '无效的 Nginx 镜像名'}
    $null=docker image inspect $image --format '{{.Id}}'
    if ($LASTEXITCODE) {throw '缺少本地 Nginx 镜像，请先准备 nginx:alpine'}
    Add-Content -LiteralPath "$data\deploy.env" -Value "PETNEST_NGINX=$image" -Encoding ascii
}
# 仅显式传入的非敏感开关/配置会写回 deploy.env，未配置时保持 compose 默认关闭；不覆盖既有密钥。
foreach ($key in @('AI_CHAT_ENABLED','AI_ASSESSMENT_ENABLED','AI_REPORT_ENABLED','AI_KEY_ENV','AI_BASE_URL','AI_MODEL','AI_TIMEOUT_MS',
        'KNOWLEDGE_RETRIEVAL','KNOWLEDGE_VECTOR_ENABLED','EMBEDDING_BASE_URL','EMBEDDING_MODEL','EMBEDDING_DIMENSIONS','EMBEDDING_TIMEOUT_MS',
        'VECTOR_URL','VECTOR_INDEX','OSS_ENABLED','OSS_BUCKET','OSS_ENDPOINT')) {
    $value=[Environment]::GetEnvironmentVariable($key,'Process')
    if (-not [string]::IsNullOrWhiteSpace($value)) { Set-EnvFileValue -Path "$data\deploy.env" -Key $key -Value $value }
}
$env:DEMO_ADMIN_PORT='28083'
$env:DEMO_OWNER_PORT='28084'
$env:TEMP=$data
$env:TMP=$data
$env:npm_config_cache="$data\..\npm"
$env:JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=$data -XX:-UsePerfData"
Invoke-DeploymentStep docker @compose config --quiet
Invoke-DeploymentStep mvn.cmd -B -ntp -s "$root\petnest-server\.mvn\settings.xml" -f "$root\petnest-server\pom.xml" verify
foreach($name in 'petnest-admin','petnest-mini'){
    $dir=Join-Path $root $name
    if(!(Test-Path "$dir\node_modules")){Invoke-DeploymentStep npm.cmd --prefix $dir ci --no-audit --no-fund}
    $task=if($name -eq 'petnest-admin'){'build'}else{'build:h5'}
    Invoke-DeploymentStep npm.cmd --prefix $dir run $task
}
Copy-Item -LiteralPath "$root\petnest-server\petnest-admin\target\petnest-admin-0.1.0-SNAPSHOT.jar" -Destination "$data\app\petnest.jar" -Force
foreach($pair in @(@('petnest-admin\dist','admin'),@('petnest-mini\dist\build\h5','owner'))){
    $target=Join-Path "$data\app" $pair[1]
    New-Item -ItemType Directory -Force $target | Out-Null
    Copy-Item -Path "$root\$($pair[0])\*" -Destination $target -Recurse -Force
}
Invoke-DeploymentStep docker @compose up --detach --no-build --pull never --wait --wait-timeout 120 mysql redis vector-redis
Invoke-DeploymentStep docker @compose up --detach --no-build --pull never --force-recreate --no-deps server web
& "$PSScriptRoot\Check-Deployment.ps1" 'http://127.0.0.1:28083' 'http://127.0.0.1:28084'
Invoke-DeploymentStep docker @compose ps
