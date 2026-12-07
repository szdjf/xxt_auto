param(
  [string]$filePath,
  [string]$ext,
  [string]$fileName,
  [int]$port = 9333,
  [string]$mode = "kick"
)
# mode=push: 分块推 base64 到 window.__atB64；mode=kick: 页面内异步上传，结果写 window.__atResult（外部轮询）
$targets = (Invoke-WebRequest -Uri "http://127.0.0.1:$port/json" -UseBasicParsing).Content | ConvertFrom-Json
$wsUrl = $targets[0].webSocketDebuggerUrl
$ws = New-Object System.Net.WebSockets.ClientWebSocket
$ct = [System.Threading.CancellationToken]::None
$ws.ConnectAsync([Uri]$wsUrl, $ct).Wait()
$script:gid = 0
function Send-Eval($ws, $expression, $ct) {
  $script:gid++
  $obj = @{ id = $script:gid; method = "Runtime.evaluate" }
  $obj.params = @{ expression = $expression; returnByValue = $true; awaitPromise = $true }
  $msg = $obj | ConvertTo-Json -Depth 10 -Compress
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($msg)
  $ws.SendAsync([ArraySegment[byte]]::new($bytes), [System.Net.WebSockets.WebSocketMessageType]::Text, $true, $ct).Wait()
  return $script:gid
}
function Recv-Id($ws, $ct, $id, $ms) {
  $deadline = [DateTime]::UtcNow.AddMilliseconds($ms)
  $buf = New-Object byte[] 4194304
  while ([DateTime]::UtcNow -lt $deadline) {
    if ($ws.State -ne 'Open') { return $null }
    $seg = [ArraySegment[byte]]::new($buf)
    $task = $ws.ReceiveAsync($seg, $ct)
    if (-not $task.Wait(500)) { continue }
    $r = $task.Result
    if ($r.MessageType -eq [System.Net.WebSockets.WebSocketMessageType]::Close) { return $null }
    $s = [System.Text.Encoding]::UTF8.GetString($buf, 0, $r.Count)
    if ($r.EndOfMessage -and $s -match ('"id":\s*' + $id + '\b')) { return $s }
  }
  return $null
}
function Invoke-Page($expression, $ms = 8000) {
  $id = Send-Eval $ws $expression $ct
  $resp = Recv-Id $ws $ct $id $ms
  if ($resp) {
    try {
      $o = $resp | ConvertFrom-Json
      if ($o.result.result.value) { $o.result.result.value } else { $o.result.result | ConvertTo-Json -Depth 5 }
    } catch { $resp.Substring(0, [Math]::Min(2000, $resp.Length)) }
  } else { "TIMEOUT id=$id" }
}

if ($mode -eq "push") {
  [void](Invoke-Page "window.__atB64=''; window.__atChunks=0; 'inited'")
  $b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes($filePath))
  "base64 length: $($b64.Length)"
  $chunkSize = 20000
  $parts = [Math]::Ceiling($b64.Length / $chunkSize)
  for ($i = 0; $i -lt $parts; $i++) {
    $start = $i * $chunkSize
    $len = [Math]::Min($chunkSize, $b64.Length - $start)
    $chunk = $b64.Substring($start, $len)
    $r = Invoke-Page ("window.__atB64+='" + $chunk + "'; window.__atChunks++; window.__atChunks")
    if ($r -ne ($i + 1)) { "CHUNK_FAIL at $i => $r"; $ws.Dispose(); exit 1 }
  }
  "chunks pushed: $parts"
} else {
  $mime = if ($ext -eq 'docx') { 'application/vnd.openxmlformats-officedocument.wordprocessingml.document' } else { 'application/octet-stream' }
  $kick = @"
(function(){
  window.__atResult = {state:'pending'};
  (async function(){
    try {
      var b64 = window.__atB64;
      var bin = atob(b64);
      var arr = new Uint8Array(bin.length);
      for (var i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
      var blob = new Blob([arr], {type: '__MIME__'});
      var fd = new FormData();
      fd.append('fileType', '__EXT__');
      fd.append('filePart', blob, '__FILENAME__');
      var uid = document.getElementById('uploadUid').value;
      var enc = document.getElementById('uploadEnc').value;
      var t = (document.getElementById('currentTime')||{}).value || Date.now();
      var resp = await fetch('/upload-ans/edit/uploadBase64?uid=' + uid + '&enc2=' + enc + '&t=' + t + '&uploadtype=work', {
        method: 'POST', body: fd, credentials: 'include'
      });
      var txt = await resp.text();
      window.__atResult = {state:'done', body: txt};
    } catch(e) {
      window.__atResult = {state:'error', err: String(e)};
    }
  })();
  return 'started';
})()
"@
  $kick = $kick.Replace('__FILENAME__', $fileName).Replace('__EXT__', $ext).Replace('__MIME__', $mime)
  Invoke-Page $kick 5000
}
$ws.Dispose()
