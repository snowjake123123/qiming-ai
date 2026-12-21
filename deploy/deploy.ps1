<#
启明AI 部署脚本：构建并上传前端 / 后端，不保存任何密码。

用法（Windows PowerShell 5.1+）：
  # 方式一：临时设置环境变量（推荐，只对当前窗口生效）
  $env:QIMING_SSH_PASSWORD = '服务器 root 密码'
  powershell -NoProfile -ExecutionPolicy Bypass -File deploy\deploy.ps1

  # 方式二：不设环境变量，运行时交互式输入密码

常用参数：
  -Target all|be|fe   部署范围：all 前后端都发（默认），be 仅后端，fe 仅前端
  -SkipBuild          跳过构建，直接用已有产物上传（例如上次构建成功但上传失败）
  -SkipVerify         跳过部署后的首页 / 入口资源 HTTP 检查

说明：
- 密码只从环境变量 QIMING_SSH_PASSWORD 读取，或运行时交互输入，不写入脚本和任何文件。
- 认证通过临时 askpass 文件完成，执行结束后立即删除。
- 服务器 SSH 对频繁失败连接会短时限流，失败后等 5~10 分钟再试，不要连续重试。
- 后端：114.55.154.26  /opt/qiming-ai/app.jar（systemd qiming-ai）
- 前端：47.111.153.78  /opt/qiming-ai/frontend（nginx 静态目录）
#>
param(
  [ValidateSet('all', 'be', 'fe')]
  [string]$Target = 'all',
  [switch]$SkipBuild,
  [switch]$SkipVerify
)

$ErrorActionPreference = 'Stop'

$Root = Split-Path -Parent $PSScriptRoot
$BackendDir = Join-Path $Root 'backend'
$FrontendDir = Join-Path $Root 'frontend'
$DistDir = Join-Path $FrontendDir 'dist'
$DistTar = Join-Path $Root 'qiming-dist.tar.gz'

$BeHost = '114.55.154.26'
$FeHost = '47.111.153.78'
$SiteUrl = 'https://www.doudouteng.com/qiming/'

# OpenSSH 公钥默认不存在，强制走密码认证，避免先尝试公钥导致多一次失败
$SshCommon = @(
  '-o', 'StrictHostKeyChecking=no',
  '-o', 'UserKnownHostsFile=NUL',
  '-o', 'NumberOfPasswordPrompts=1',
  '-o', 'PreferredAuthentications=password',
  '-o', 'PubkeyAuthentication=no',
  '-o', 'ConnectTimeout=15'
)

function Assert-Command([string]$Name) {
  if (-not (Get-Command $Name -ErrorAction SilentlyContinue)) {
    throw "找不到命令 $Name，请确认已安装并在 PATH 中。"
  }
}

function Invoke-Step {
  param(
    [string]$Title,
    [string]$Exe,
    [string[]]$Arguments,
    [string]$Cwd
  )
  Write-Host ""
  Write-Host "== $Title ==" -ForegroundColor Cyan
  $prev = Get-Location
  if ($Cwd) { Set-Location $Cwd }
  try {
    & $Exe @Arguments
    $code = $LASTEXITCODE
  } finally {
    Set-Location $prev
  }
  if ($code -ne 0) {
    throw "$Title 失败（退出码 $code）"
  }
}

function Deploy-Backend {
  if (-not $SkipBuild) {
    Invoke-Step '构建后端（mvn package）' 'mvn' @('-q', '-DskipTests', 'package') $BackendDir
  }
  $targetDir = Join-Path $BackendDir 'target'
  $jar = Get-ChildItem -Path $targetDir -Filter '*.jar' -ErrorAction SilentlyContinue |
    Where-Object { $_.Name -notmatch '(-sources|-javadoc)\.jar$' } |
    Sort-Object LastWriteTime -Descending |
    Select-Object -First 1
  if (-not $jar) {
    throw "未找到构建产物 jar（$targetDir），请先取消 -SkipBuild 重新构建。"
  }
  Write-Host ""
  Write-Host "后端产物：$($jar.FullName)（$([math]::Round($jar.Length / 1MB, 1)) MB，$($jar.LastWriteTime)）"
  $remoteJar = "root@${BeHost}:/opt/qiming-ai/app.jar.new"
  Invoke-Step '上传后端 jar' 'scp' ($SshCommon + @($jar.FullName, $remoteJar)) $Root
  # 先传成 app.jar.new，再原子替换并重启，避免上传中断把线上 jar 写坏
  $restart = 'cd /opt/qiming-ai && mv -f app.jar.new app.jar && systemctl restart qiming-ai && sleep 20 && systemctl is-active qiming-ai'
  Invoke-Step '替换 jar 并重启后端' 'ssh' ($SshCommon + @("root@${BeHost}", $restart)) $Root
}

function Deploy-Frontend {
  if (-not $SkipBuild) {
    Invoke-Step '构建前端（vite build）' 'npx' @('vite', 'build', '--base=/qiming/') $FrontendDir
  }
  if (-not (Test-Path (Join-Path $DistDir 'index.html'))) {
    throw "未找到 frontend/dist/index.html，请先构建前端（去掉 -SkipBuild）。"
  }
  # 必须在 dist 目录内打包，否则会把 dist\ 前缀带进压缩包导致线上目录错位
  Invoke-Step '打包前端静态资源' 'tar' @('-czf', $DistTar, 'assets', 'index.html', '404.html', 'boot-guard.js', 'theme-boot.js', 'favicon.svg') $DistDir
  $remoteTar = "root@${FeHost}:/opt/qiming-ai/qiming-dist.tar.gz"
  Invoke-Step '上传前端资源包' 'scp' ($SshCommon + @($DistTar, $remoteTar)) $Root
  $extract = 'cd /opt/qiming-ai/frontend && tar -xzf ../qiming-dist.tar.gz && ls -1 assets/index-*.js | tail -5'
  Invoke-Step '解压前端资源' 'ssh' ($SshCommon + @("root@${FeHost}", $extract)) $Root
}

function Verify-Deploy {
  Write-Host ""
  Write-Host '== 线上验证 ==' -ForegroundColor Cyan
  # Windows PowerShell 5.1 默认可能不启用 TLS 1.2，显式打开，避免 HTTPS 校验报错
  [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
  $resp = Invoke-WebRequest -Uri $SiteUrl -UseBasicParsing -TimeoutSec 20
  Write-Host ("首页 HTTP " + [int]$resp.StatusCode)
  $entry = [regex]::Match($resp.Content, 'index-[A-Za-z0-9_-]+\.js').Value
  if ($entry) {
    $entryResp = Invoke-WebRequest -Uri ('https://www.doudouteng.com/qiming/assets/' + $entry) -UseBasicParsing -TimeoutSec 20
    Write-Host ("入口 $entry HTTP " + [int]$entryResp.StatusCode)
  } else {
    Write-Host '警告：首页未匹配到入口 index-*.js，请检查 nginx 静态目录。' -ForegroundColor Yellow
  }
}

# ---------- 读取 SSH 密码（绝不落盘到脚本内） ----------
$Password = $env:QIMING_SSH_PASSWORD
if ([string]::IsNullOrWhiteSpace($Password)) {
  if (-not [Environment]::UserInteractive) {
    throw '未设置环境变量 QIMING_SSH_PASSWORD，无法非交互式获取 SSH 密码。'
  }
  $secure = Read-Host '请输入服务器 root SSH 密码（不回显）' -AsSecureString
  $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
  try {
    $Password = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($bstr)
  } finally {
    [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
  }
}
if ([string]::IsNullOrWhiteSpace($Password)) {
  throw 'SSH 密码为空，已中止部署。'
}

Assert-Command 'ssh'
Assert-Command 'scp'
if (-not $SkipBuild -and ($Target -eq 'all' -or $Target -eq 'be')) { Assert-Command 'mvn' }
if (-not $SkipBuild -and ($Target -eq 'all' -or $Target -eq 'fe')) {
  Assert-Command 'npx'
  Assert-Command 'tar'
}

# ---------- 临时 askpass：通过文件内容输出密码，避免密码中的特殊字符被 cmd 解析 ----------
$stamp = [guid]::NewGuid().ToString('N')
$pwFile = Join-Path $env:TEMP ("qiming-askpass-$stamp.txt")
$askpass = Join-Path $env:TEMP ("qiming-askpass-$stamp.cmd")
$oldDisplay = $env:DISPLAY
$oldAskpass = $env:SSH_ASKPASS
$oldRequire = $env:SSH_ASKPASS_REQUIRE

try {
  [System.IO.File]::WriteAllText($pwFile, $Password, (New-Object System.Text.ASCIIEncoding))
  $askpassContent = "@echo off`r`ntype `"$pwFile`"`r`n"
  [System.IO.File]::WriteAllText($askpass, $askpassContent, (New-Object System.Text.ASCIIEncoding))
  $env:SSH_ASKPASS = $askpass
  $env:SSH_ASKPASS_REQUIRE = 'force'
  $env:DISPLAY = 'localhost:0'

  if ($Target -eq 'all' -or $Target -eq 'be') { Deploy-Backend }
  if ($Target -eq 'all' -or $Target -eq 'fe') { Deploy-Frontend }

  if (-not $SkipVerify) { Verify-Deploy }

  Write-Host ""
  Write-Host '部署完成。' -ForegroundColor Green
  Write-Host '访问地址：https://www.doudouteng.com/qiming/'
} catch {
  Write-Host ""
  Write-Host ("部署失败：" + $_.Exception.Message) -ForegroundColor Red
  exit 1
} finally {
  Remove-Item -LiteralPath $askpass, $pwFile -Force -ErrorAction SilentlyContinue
  if ($null -eq $oldAskpass) { Remove-Item Env:SSH_ASKPASS -ErrorAction SilentlyContinue } else { $env:SSH_ASKPASS = $oldAskpass }
  if ($null -eq $oldRequire) { Remove-Item Env:SSH_ASKPASS_REQUIRE -ErrorAction SilentlyContinue } else { $env:SSH_ASKPASS_REQUIRE = $oldRequire }
  if ($null -eq $oldDisplay) { Remove-Item Env:DISPLAY -ErrorAction SilentlyContinue } else { $env:DISPLAY = $oldDisplay }
}
