<#
启明AI 部署脚本：构建并上传前端 / 后端，不保存任何密码。

用法（Windows PowerShell 5.1+）：
  # 方式一：临时设置环境变量（推荐，只对当前窗口生效）
  $env:QIMING_SSH_PASSWORD = '服务器 root 密码'
  powershell -NoProfile -ExecutionPolicy Bypass -File deploy\deploy.ps1

  # 方式二：不设环境变量，运行时交互式输入密码

常用参数：
  -Target all|be|fe|bot   部署范围：all 前后端+企微网关（默认），be 仅后端，fe 仅前端，bot 仅企微 AI 助理长连接网关
  -SkipBuild          跳过构建，直接用已有产物上传（例如上次构建成功但上传失败）
  -SkipVerify         跳过部署后的首页 / 入口资源 HTTP 检查

说明：
- 密码只从环境变量 QIMING_SSH_PASSWORD 读取，或运行时交互输入，不写入脚本和任何文件。
- 认证通过临时 askpass 文件完成，执行结束后立即删除。
- 服务器 SSH 对频繁失败连接会短时限流，失败后等 5~10 分钟再试，不要连续重试。
- 后端：114.55.154.26  /opt/qiming-ai/app.jar（systemd qiming-ai）
- 前端：47.111.153.78  /opt/qiming-ai/frontend（nginx 静态目录）
- 企微网关：114.55.154.26  /opt/qiming-ai/bot-gateway（systemd qiming-bot-gateway，监听 127.0.0.1:18090）
#>
param(
  [ValidateSet('all', 'be', 'fe', 'bot')]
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
    Invoke-Step '构建后端（mvn package）' 'mvn' @('-q', '-Dmaven.test.skip=true', 'package') $BackendDir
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

# 后端与企微网关共享的密钥文件（HMAC / 网关 Token / Bot Secret 加密密钥），首次部署自动生成，不写入仓库
function Prepare-BotEnv {
  Write-Host ""
  Write-Host '== 准备企微 AI 助理密钥（/opt/qiming-ai/bot.env） ==' -ForegroundColor Cyan
  $script = @'
set -e
CHANGED=0
if [ ! -f /opt/qiming-ai/bot.env ]; then
  SECRET=$(openssl rand -hex 24)
  TOKEN=$(openssl rand -hex 24)
  KEY=$(openssl rand -base64 32)
  printf 'QIMING_BOT_INTERNAL_SECRET=%s\nQIMING_BOT_GATEWAY_TOKEN=%s\nQIMING_BOT_SECRET_KEY=%s\n' "$SECRET" "$TOKEN" "$KEY" > /opt/qiming-ai/bot.env
  chmod 600 /opt/qiming-ai/bot.env
  CHANGED=1
  echo "bot.env created"
fi
UNIT=/etc/systemd/system/qiming-ai.service
if ! grep -q 'EnvironmentFile=.*/opt/qiming-ai/bot.env' "$UNIT"; then
  cp "$UNIT" "$UNIT.bak.$(date +%Y%m%d_%H%M%S)"
  sed -i '/^\[Service\]/a EnvironmentFile=-/opt/qiming-ai/bot.env' "$UNIT"
  systemctl daemon-reload
  CHANGED=1
  echo "qiming-ai.service updated with EnvironmentFile"
fi
if [ "$CHANGED" = "1" ]; then
  systemctl restart qiming-ai
  sleep 18
  systemctl is-active qiming-ai
fi
'@
  $local = Join-Path $env:TEMP 'qiming-prep-bot-env.sh'
  [System.IO.File]::WriteAllText($local, ($script -replace "`r`n", "`n"), (New-Object System.Text.UTF8Encoding($false)))
  $remote = "root@${BeHost}:/opt/qiming-ai/prep-bot-env.sh"
  Invoke-Step '上传密钥准备脚本' 'scp' ($SshCommon + @($local, $remote)) $Root
  Invoke-Step '执行密钥准备脚本' 'ssh' ($SshCommon + @("root@${BeHost}", 'bash /opt/qiming-ai/prep-bot-env.sh && rm -f /opt/qiming-ai/prep-bot-env.sh')) $Root
  Remove-Item -LiteralPath $local -Force -ErrorAction SilentlyContinue
}

# 企微 AI 助理长连接网关：上传源码、安装 Node 20 运行时与依赖、写入 .env、注册 systemd
function Deploy-Bot {
  $gatewayDir = Join-Path $Root 'wecom-bot-gateway'
  $botTar = Join-Path $Root 'qiming-bot-gateway.tar.gz'
  Invoke-Step '打包企微网关源码' 'tar' @('-czf', $botTar, '--exclude=node_modules', '--exclude=.env', 'package.json', 'package-lock.json', 'src', '.env.example') $gatewayDir
  $remoteTar = "root@${BeHost}:/opt/qiming-ai/qiming-bot-gateway.tar.gz"
  Invoke-Step '上传企微网关源码' 'scp' ($SshCommon + @($botTar, $remoteTar)) $Root
  # 可选：本机已缓存 Node 20 glibc-217 运行时包时直接上传，避免服务器跨境下载慢
  $localNodeTar = Join-Path $env:TEMP 'node20-glibc217.tar.gz'
  if (Test-Path $localNodeTar) {
    Write-Host ""
    Write-Host '== 上传本机缓存的 Node 20 运行时包 ==' -ForegroundColor Cyan
    Invoke-Step '上传 Node 20 运行时包' 'scp' ($SshCommon + @($localNodeTar, "root@${BeHost}:/opt/qiming-ai/node20-glibc217.tar.gz")) $Root
  }
  $script = @'
set -e
BASE=/opt/qiming-ai/bot-gateway
mkdir -p "$BASE"
cd "$BASE"
tar -xzf /opt/qiming-ai/qiming-bot-gateway.tar.gz
# Node 20 运行时（首次安装到网关目录，不影响系统已有 Node）
if [ ! -x "$BASE/node/bin/node" ] || ! "$BASE/node/bin/node" -v 2>/dev/null | grep -q '^v20\.'; then
  echo "installing node 20 runtime..."
  rm -rf "$BASE/node" "$BASE/node.tmp"
  mkdir -p "$BASE/node.tmp"
  NODE_TAR=/opt/qiming-ai/node20-glibc217.tar.gz
  # 服务器为 glibc 2.17（CentOS 7），使用 Node 官方 unofficial-builds 的 glibc-217 构建
  if [ ! -f "$NODE_TAR" ] || [ "$(stat -c%s "$NODE_TAR")" -lt 10000000 ]; then
    curl -fsSL --max-time 900 https://unofficial-builds.nodejs.org/download/release/v20.18.1/node-v20.18.1-linux-x64-glibc-217.tar.gz -o "$NODE_TAR"
  fi
  tar -xzf "$NODE_TAR" -C "$BASE/node.tmp" --strip-components=1
  rm -rf "$BASE/node"
  mv "$BASE/node.tmp" "$BASE/node"
fi
export PATH="$BASE/node/bin:$PATH"
echo "node $(node -v) / npm $(npm -v)"
npm ci --omit=dev --no-audit --no-fund --registry=https://registry.npmmirror.com
# 网关环境变量：首次生成，密钥与后端 bot.env 保持一致
if [ ! -f /opt/qiming-ai/bot.env ]; then
  SECRET=$(openssl rand -hex 24)
  TOKEN=$(openssl rand -hex 24)
  KEY=$(openssl rand -base64 32)
  printf 'QIMING_BOT_INTERNAL_SECRET=%s\nQIMING_BOT_GATEWAY_TOKEN=%s\nQIMING_BOT_SECRET_KEY=%s\n' "$SECRET" "$TOKEN" "$KEY" > /opt/qiming-ai/bot.env
  chmod 600 /opt/qiming-ai/bot.env
fi
if [ ! -f "$BASE/.env" ]; then
  . /opt/qiming-ai/bot.env
  cat > "$BASE/.env" <<EOF
GATEWAY_HOST=127.0.0.1
GATEWAY_PORT=18090
BACKEND_BASE_URL=http://172.16.124.183:18080
BOT_INTERNAL_SECRET=$QIMING_BOT_INTERNAL_SECRET
GATEWAY_INTERNAL_TOKEN=$QIMING_BOT_GATEWAY_TOKEN
CONFIG_POLL_MS=15000
LOG_LEVEL=info
BACKEND_CHAT_TIMEOUT_MS=90000
EOF
  chmod 600 "$BASE/.env"
fi
cat > /etc/systemd/system/qiming-bot-gateway.service <<EOF
[Unit]
Description=Qiming AI WeCom Bot Gateway (Node 20)
After=network.target qiming-ai.service

[Service]
Type=simple
WorkingDirectory=$BASE
ExecStart=$BASE/node/bin/node $BASE/src/index.js
Restart=always
RestartSec=3
Environment=NODE_ENV=production
EnvironmentFile=$BASE/.env
LimitNOFILE=65535

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable qiming-bot-gateway >/dev/null 2>&1 || true
systemctl restart qiming-bot-gateway
sleep 2
systemctl is-active qiming-bot-gateway
TOKEN=$(grep '^GATEWAY_INTERNAL_TOKEN=' "$BASE/.env" | cut -d= -f2)
curl -s --max-time 5 -H "Authorization: Bearer $TOKEN" http://127.0.0.1:18090/healthz || echo "healthz check failed"
echo
'@
  $local = Join-Path $env:TEMP 'qiming-deploy-bot.sh'
  [System.IO.File]::WriteAllText($local, ($script -replace "`r`n", "`n"), (New-Object System.Text.UTF8Encoding($false)))
  $remote = "root@${BeHost}:/opt/qiming-ai/deploy-bot.sh"
  Invoke-Step '上传网关部署脚本' 'scp' ($SshCommon + @($local, $remote)) $Root
  Invoke-Step '安装 Node 20 与依赖并启动网关' 'ssh' ($SshCommon + @("root@${BeHost}", 'bash /opt/qiming-ai/deploy-bot.sh && rm -f /opt/qiming-ai/deploy-bot.sh')) $Root
  Remove-Item -LiteralPath $local -Force -ErrorAction SilentlyContinue
}

# 前端 nginx 屏蔽公网访问 /api/internal/**（企微 AI 助理内部接口只允许本机/内网调用）
function Patch-NginxInternal {
  Write-Host ""
  Write-Host '== 前端 nginx 屏蔽 /api/internal/** ==' -ForegroundColor Cyan
  $script = @'
set -e
CONF=/usr/local/nginx/conf/vhosts/www.conf
NGINX=/usr/local/nginx/sbin/nginx
if [ ! -f "$CONF" ]; then
  echo "nginx vhost not found: $CONF"
  exit 0
fi
if grep -q 'location \^~ /qiming/api/internal/' "$CONF"; then
  echo "internal block already present"
  exit 0
fi
BAK="$CONF.bak.$(date +%Y%m%d_%H%M%S)"
cp "$CONF" "$BAK"
sed -i '/^location \/qiming\/api\/ {/i location ^~ /qiming/api/internal/ {\n    return 404;\n}\n\nlocation ^~ /api/internal/ {\n    return 404;\n}\n' "$CONF"
if "$NGINX" -t; then
  "$NGINX" -s reload
  echo "nginx internal block added and reloaded"
else
  cp "$BAK" "$CONF"
  echo "nginx config test failed, restored backup"
  exit 1
fi
'@
  $local = Join-Path $env:TEMP 'qiming-nginx-internal.sh'
  [System.IO.File]::WriteAllText($local, ($script -replace "`r`n", "`n"), (New-Object System.Text.UTF8Encoding($false)))
  $remote = "root@${FeHost}:/opt/qiming-ai/patch-nginx-internal.sh"
  Invoke-Step '上传 nginx 屏蔽脚本' 'scp' ($SshCommon + @($local, $remote)) $Root
  Invoke-Step '执行 nginx 屏蔽脚本' 'ssh' ($SshCommon + @("root@${FeHost}", 'bash /opt/qiming-ai/patch-nginx-internal.sh && rm -f /opt/qiming-ai/patch-nginx-internal.sh')) $Root
  Remove-Item -LiteralPath $local -Force -ErrorAction SilentlyContinue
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
}
if ($Target -eq 'all' -or $Target -eq 'fe' -or $Target -eq 'bot') {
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

  if ($Target -eq 'all' -or $Target -eq 'be' -or $Target -eq 'bot') { Prepare-BotEnv }
  if ($Target -eq 'all' -or $Target -eq 'be') { Deploy-Backend }
  if ($Target -eq 'all' -or $Target -eq 'fe' -or $Target -eq 'bot') { Patch-NginxInternal }
  if ($Target -eq 'all' -or $Target -eq 'fe') { Deploy-Frontend }
  if ($Target -eq 'all' -or $Target -eq 'bot') { Deploy-Bot }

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
