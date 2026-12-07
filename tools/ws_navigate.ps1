param([string]$wsUrl, [string]$url)
$ws = New-Object System.Net.WebSockets.ClientWebSocket
$ct = [System.Threading.CancellationToken]::None
$ws.ConnectAsync([Uri]$wsUrl, $ct).Wait()
function Send-Cmd($ws, $id, $method, $paramsJson, $ct) {
  $obj = New-Object psobject -Property @{ id = $id; method = $method }
  $obj | Add-Member -MemberType NoteProperty -Name "params" -Value (ConvertFrom-Json $paramsJson)
  $msg = $obj | ConvertTo-Json -Depth 5 -Compress
  $bytes = [Text.Encoding]::UTF8.GetBytes($msg)
  $seg = [ArraySegment[byte]]::new($bytes)
  $ws.SendAsync($seg, [System.Net.WebSockets.WebSocketMessageType]::Text, $true, $ct).Wait()
}
function Recv-All($ws, $ct, $ms) {
  $deadline = [DateTime]::UtcNow.AddMilliseconds($ms)
  $out = New-Object System.Text.StringBuilder
  $buf = New-Object byte[] 65536
  while ([DateTime]::UtcNow -lt $deadline) {
    if ($ws.State -ne 'Open') { break }
    $seg = [ArraySegment[byte]]::new($buf)
    $task = $ws.ReceiveAsync($seg, $ct)
    if (-not $task.Wait(500)) { continue }
    $r = $task.Result
    if ($r.MessageType -eq [System.Net.WebSockets.WebSocketMessageType]::Close) { break }
    [void]$out.Append([Text.Encoding]::UTF8.GetString($buf, 0, $r.Count))
    if ($r.EndOfMessage) { $out.ToString() | Write-Output; $out.Clear() | Out-Null }
  }
}
Send-Cmd $ws 1 "Page.enable" "{}" $ct
Send-Cmd $ws 2 "Page.navigate" ('{"url":"' + $url + '"}') $ct
Recv-All $ws $ct 8000 | Select-Object -Last 6
$ws.Dispose()
