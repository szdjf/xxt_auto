param([string]$expr, [int]$waitMs = 4000)
$targets = (Invoke-WebRequest -Uri "http://127.0.0.1:9333/json" -UseBasicParsing).Content | ConvertFrom-Json
$wsUrl = $targets[0].webSocketDebuggerUrl
$ws = New-Object System.Net.WebSockets.ClientWebSocket
$ct = [System.Threading.CancellationToken]::None
$ws.ConnectAsync([Uri]$wsUrl, $ct).Wait()
function Send-Cmd($ws, $id, $method, $paramsJson, $ct) {
  $obj = New-Object psobject -Property @{ id = $id; method = $method }
  $obj | Add-Member -MemberType NoteProperty -Name "params" -Value (ConvertFrom-Json $paramsJson)
  $msg = $obj | ConvertTo-Json -Depth 10 -Compress
  $bytes = [Text.Encoding]::UTF8.GetBytes($msg)
  $ws.SendAsync([ArraySegment[byte]]::new($bytes), [System.Net.WebSockets.WebSocketMessageType]::Text, $true, $ct).Wait()
}
function Recv-Until($ws, $ct, $ms) {
  $deadline = [DateTime]::UtcNow.AddMilliseconds($ms)
  $buf = New-Object byte[] 1048576
  while ([DateTime]::UtcNow -lt $deadline) {
    if ($ws.State -ne 'Open') { return $null }
    $seg = [ArraySegment[byte]]::new($buf)
    $task = $ws.ReceiveAsync($seg, $ct)
    if (-not $task.Wait(600)) { continue }
    $r = $task.Result
    if ($r.MessageType -eq [System.Net.WebSockets.WebSocketMessageType]::Close) { return $null }
    $s = [Text.Encoding]::UTF8.GetString($buf, 0, $r.Count)
    if ($r.EndOfMessage -and $s -match '"id":\s*1\b') { return $s }
  }
  return $null
}
$wrapped = "JSON.stringify((function(){ try { return ($expr) } catch(e) { return 'ERR:' + e.message } })())"
Send-Cmd $ws 1 "Runtime.evaluate" ('{"expression":' + ($wrapped | ConvertTo-Json) + ',"returnByValue":true,"awaitPromise":true}') $ct
$resp = Recv-Until $ws $ct $waitMs
if ($resp) {
  try {
    $o = $resp | ConvertFrom-Json
    $o.result.result.value
  } catch { $resp.Substring(0, [Math]::Min(3000, $resp.Length)) }
} else { "TIMEOUT no response" }
$ws.Dispose()
