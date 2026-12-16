# 发布 GitHub Release 并上传 APK 附件（2026-12-16 加）
#
# 为什么要脚本：App 内更新只认 `releases/latest`，必须在 GitHub 上**发 Release**
# 并挂 apk 附件，普通 push 不会触发更新弹窗。
#
# 凭证：从 git 的 credential manager 取（与 git push 用同一份），不落地、不打印。
#
# 用法：
#   .\publish_release.ps1 -Tag v4.2.1 -NotesFile .\notes-4.2.1.md
#   .\publish_release.ps1 -Tag v4.2.1 -NotesFile .\notes-4.2.1.md -Draft

param(
    [Parameter(Mandatory = $true)][string]$Tag,
    [Parameter(Mandatory = $true)][string]$NotesFile,
    [string]$APK = 'E:\xxt_auto\android\app\build\outputs\apk\release\app-release.apk',
    [string]$Repo = 'szdjf/xxt_auto',
    # 附件名必须是 ASCII：中文名塞进 uploads 的 query 参数会被截断成 `-v4.2.1.apk`
    # （2026-12-16 实测踩到），所以默认按旧 Release 的约定命名。
    [string]$AssetName = '',
    [switch]$Draft
)

$ErrorActionPreference = 'Stop'
$git = 'E:\git_file\Git\cmd\git.exe'

if (-not (Test-Path -LiteralPath $APK)) { throw "APK 不存在：$APK" }
if (-not (Test-Path -LiteralPath $NotesFile)) { throw "Release 说明不存在：$NotesFile" }

# ── 1. 取令牌（走 git 的 credential helper）───────────────────
$lines = "protocol=https`nhost=github.com`n`n" | & $git credential fill 2>$null
$tok = ($lines | Where-Object { $_ -like 'password=*' }) -replace '^password=', ''
if (-not $tok) { throw '没拿到 GitHub 令牌（git credential 里没有 github.com 的凭证）' }

$hdr = @{
    Authorization          = "Bearer $tok"
    Accept                 = 'application/vnd.github+json'
    'X-GitHub-Api-Version' = '2022-11-28'
    'User-Agent'           = 'xxt-auto-release'
}

# ── 2. 建 Release ─────────────────────────────────────────────
$body = Get-Content -LiteralPath $NotesFile -Raw -Encoding UTF8
$payload = @{
    tag_name         = $Tag
    name             = $Tag
    body             = $body
    target_commitish = 'main'
    draft            = [bool]$Draft
    prerelease       = $false
} | ConvertTo-Json -Depth 5

try {
    $rel = Invoke-RestMethod -Method Post -Uri "https://api.github.com/repos/$Repo/releases" `
        -Headers $hdr -ContentType 'application/json; charset=utf-8' `
        -Body ([System.Text.Encoding]::UTF8.GetBytes($payload)) -TimeoutSec 60
} catch {
    throw "建 Release 失败：$($_.ErrorDetails.Message) $($_.Exception.Message)"
}
Write-Host "Release 已建：$($rel.tag_name)  id=$($rel.id)"

# ── 3. 上传 APK 附件 ──────────────────────────────────────────
# 附件名走 ASCII（见参数注释）：`xxt-auto-4.2.1.apk`
$name = if ($AssetName) { $AssetName } else { "xxt-auto-" + $Tag.TrimStart('v', 'V') + ".apk" }
$size = (Get-Item -LiteralPath $APK).Length
Write-Host "上传附件 $name（$([math]::Round($size/1MB,2)) MB）…"
try {
    $asset = Invoke-RestMethod -Method Post `
        -Uri "https://uploads.github.com/repos/$Repo/releases/$($rel.id)/assets?name=$name" `
        -Headers $hdr -ContentType 'application/vnd.android.package-archive' `
        -InFile $APK -TimeoutSec 600
} catch {
    throw "上传附件失败：$($_.ErrorDetails.Message) $($_.Exception.Message)"
}
Write-Host "附件已上传：$($asset.name)  $([math]::Round($asset.size/1MB,2)) MB  state=$($asset.state)"
Write-Host "Release 页面：$($rel.html_url)"
