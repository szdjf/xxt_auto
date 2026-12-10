# Tap native Compose UI via uiautomator accessibility tree.
# (CDP cannot see the native UI layer - it only sees the WebView page.)
# Usage: .\tapui.ps1 -Text "xxx" [-Index 0] [-Contains] [-Class "android.view.View"]
param(
  [string]$Text = "",
  [string]$Class = "",
  [int]$Index = 0,
  [switch]$Contains,
  [string]$Match = "",
  [switch]$AnyText,
  [switch]$List
)

$adb = "E:\JDK\platform-tools\adb.exe"
$dump = "$env:TEMP\uiauto-tap.xml"

& $adb shell uiautomator dump /data/local/tmp/tap.xml 2>$null | Out-Null
& $adb pull /data/local/tmp/tap.xml $dump 2>&1 | Out-Null
if (-not (Test-Path $dump)) { Write-Output "dump failed"; exit 1 }

$xml = [System.IO.File]::ReadAllText($dump, [System.Text.Encoding]::UTF8)
$pattern = if ($AnyText) { '<node[^>]*>' } else { '<node[^>]*clickable="true"[^>]*>' }
$nodes = [regex]::Matches($xml, $pattern)

$hits = New-Object System.Collections.ArrayList
foreach ($n in $nodes) {
  $s = $n.Value
  $cls = ""
  $txt = ""
  if ($s -match 'class="([^"]*)"') { $cls = $Matches[1] }
  if ($s -match 'text="([^"]*)"') { $txt = $Matches[1] }

  $skip = $false
  if ($Class.Length -gt 0 -and $cls -ne $Class) { $skip = $true }
  if ($skip -eq $false -and $Match.Length -gt 0) {
    if ($txt -notmatch $Match) { $skip = $true }
  }
  if ($skip -eq $false -and $Text.Length -gt 0) {
    if ($Contains) {
      if ($txt.IndexOf($Text) -lt 0) { $skip = $true }
    } else {
      if ($txt -ne $Text) { $skip = $true }
    }
  }

  if ($skip -eq $false) {
    $bm = [regex]::Match($s, 'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
    if ($bm.Success) {
      $x1 = [int]$bm.Groups[1].Value
      $y1 = [int]$bm.Groups[2].Value
      $x2 = [int]$bm.Groups[3].Value
      $y2 = [int]$bm.Groups[4].Value
      $o = New-Object psobject
      $o | Add-Member -NotePropertyName X -NotePropertyValue ([int](($x1 + $x2) / 2))
      $o | Add-Member -NotePropertyName Y -NotePropertyValue ([int](($y1 + $y2) / 2))
      $o | Add-Member -NotePropertyName Text -NotePropertyValue $txt
      $o | Add-Member -NotePropertyName Class -NotePropertyValue $cls
      [void]$hits.Add($o)
    }
  }
}

if ($hits.Count -eq 0) {
  Write-Output "no clickable node (Text='$Text' Class='$Class')"
  exit 1
}

if ($List) {
  for ($k = 0; $k -lt $hits.Count; $k++) {
    $h = $hits[$k]
    Write-Output ("[{0}] '{1}' [{2}] -> ({3},{4})" -f $k, $h.Text, $h.Class, $h.X, $h.Y)
  }
  exit 0
}

$i = [Math]::Min($Index, $hits.Count - 1)
$h = $hits[$i]
Write-Output ("tap #{0}: '{1}' [{2}] -> ({3},{4})" -f $i, $h.Text, $h.Class, $h.X, $h.Y)
& $adb shell input tap $h.X $h.Y | Out-Null
Remove-Item $dump -Force -ErrorAction SilentlyContinue