param(
  [string]$expr,
  # 从文件读表达式（推荐：JS 里的引号/反引号/中文走命令行参数会被 PowerShell 拆坏）
  [string]$exprFile,
  [int]$port = 9333,
  [int]$waitMs = 15000
)
if ($exprFile) {
  if (-not (Test-Path $exprFile)) { "ERR: 找不到 $exprFile"; exit 1 }
  $expr = Get-Content $exprFile -Raw -Encoding UTF8
}
if (-not $expr) { "ERR: 需要 -expr 或 -exprFile"; exit 1 }
$targets = (Invoke-WebRequest -Uri "http://127.0.0.1:$port/json" -UseBasicParsing).Content | ConvertFrom-Json
$wsUrl = $targets[0].webSocketDebuggerUrl
$ws = New-Object System.Net.WebSockets.ClientWebSocket
$ct = [System.Threading.CancellationToken]::None
$ws.ConnectAsync([Uri]$wsUrl, $ct).Wait()
$obj = @{ id = 1; method = "Runtime.evaluate" }
$obj.params = @{ expression = $expr; returnByValue = $true; awaitPromise = $true }
$msg = $obj | ConvertTo-Json -Depth 10 -Compress
$bytes = [Text.Encoding]::UTF8.GetBytes($msg)
$ws.SendAsync([ArraySegment[byte]]::new($bytes), [System.Net.WebSockets.WebSocketMessageType]::Text, $true, $ct).Wait()
$deadline = [DateTime]::UtcNow.AddMilliseconds($waitMs)
$buf = New-Object byte[] 1048576
while ([DateTime]::UtcNow -lt $deadline) {
  if ($ws.State -ne 'Open') { break }
  $seg = [ArraySegment[byte]]::new($buf)
  $task = $ws.ReceiveAsync($seg, $ct)
  if (-not $task.Wait(500)) { continue }
  $r = $task.Result
  if ($r.MessageType -eq [System.Net.WebSockets.WebSocketMessageType]::Close) { break }
  $s = [Text.Encoding]::UTF8.GetString($buf, 0, $r.Count)
  if ($r.EndOfMessage -and $s -match '"id":\s*1\b') {
    try {
      $o = $s | ConvertFrom-Json
      if ($o.result.exceptionDetails) {
        $d = $o.result.exceptionDetails.exception.description
        if (-not $d) { $d = $o.result.exceptionDetails.text }
        "EXDETAIL: " + $d
      }
      elseif ($null -ne $o.result.result.value) { $o.result.result.value }
      else { $o.result.result | ConvertTo-Json -Depth 5 }
    } catch { $s.Substring(0, [Math]::Min(2000, $s.Length)) }
    break
  }
}
$ws.Dispose()
