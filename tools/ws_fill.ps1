param([string]$htmlFile, [switch]$Next)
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
function Recv-Until($ws, $ct, $ms, $wantId) {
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
    if ($r.EndOfMessage -and $s -match ('"id":\s*' + $wantId + '\b')) { return $s }
  }
  return $null
}
$html = [IO.File]::ReadAllText($htmlFile)
$htmlLit = $html | ConvertTo-Json   # JS string literal, e.g. "<p>..."
$nextFlag = 'false'
if ($Next) { $nextFlag = 'true' }
$parts = @()
$parts += '(function(){'
$parts += 'var inst=null; for (var k in window.UE.instants){ inst=window.UE.instants[k]; }'
$parts += 'if(!inst) return "ERR:no-instant";'
$parts += 'var html=' + $htmlLit + ';'
$parts += 'try{ inst.setContent(html); inst.sync(); }catch(e){ return "ERR:set-"+e.message; }'
$parts += 'var ta=document.getElementById("ueditor_textarea_editorValue");'
$parts += 'var r={taLen: ta?ta.value.length:-1, cLen: String(inst.getContent()).length};'
$parts += 'if(' + $nextFlag + '){var nb=null; document.querySelectorAll("li, a, div").forEach(function(n){ if(!nb && (n.innerText||"").trim()==="\u4e0b\u4e00\u9898" && n.children.length===0) nb=n; });'
$parts += 'r.next= nb?true:false; if(nb){ setTimeout(function(){ nb.click(); },50); } }'
$parts += 'return JSON.stringify(r);'
$parts += '})()'
$expr = $parts -join "`n"
$wrapped = 'JSON.stringify((function(){ try { return (' + $expr + ') } catch(e) { return "ERR:"+e.message } })())'
Send-Cmd $ws 1 "Runtime.evaluate" ('{"expression":' + ($wrapped | ConvertTo-Json) + ',"returnByValue":true,"awaitPromise":true}') $ct
$resp = Recv-Until $ws $ct 6000 1
if ($resp) {
  try { ($resp | ConvertFrom-Json).result.result.value } catch { $resp.Substring(0,[Math]::Min(1000,$resp.Length)) }
} else { "TIMEOUT" }
$ws.Dispose()
