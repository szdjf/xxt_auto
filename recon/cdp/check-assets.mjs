// 校验 APK 里的 assets/inject.js 与 dist/xxt-auto.user.js **完全一致**。
//
// 为什么需要（2026-11-04 踩过）：Gradle 的 assets 拷贝偶尔会漏掉 dist 的更新 →
// APK 里塞的是**旧的注入脚本** → App 跑的是上一版逻辑，
// 表现为"我明明改了代码但行为没变"，极难排查。这个脚本把它变成**可自动发现**。
//
// 用法： node check-assets.mjs [apkPath]
import { readFileSync, mkdirSync, rmSync } from "node:fs";
import { execFileSync } from "node:child_process";

const apkPath = process.argv[2] || "E:/xxt_auto/android/app/build/outputs/apk/debug/app-debug.apk";
const distPath = "E:/xxt_auto/dist/xxt-auto.user.js";
const tmp = "E:/xxt_auto/recon/tmp-check";

mkdirSync(tmp, { recursive: true });
const outFile = tmp.replace(/\//g, "\\") + "\\inject.js";

const dist = readFileSync(distPath);

const ps = [
  "Add-Type -AssemblyName System.IO.Compression.FileSystem;",
  `$z=[System.IO.Compression.ZipFile]::OpenRead('${apkPath.replace(/\//g, "\\")}');`,
  `$e=$z.Entries | Where-Object { $_.FullName -eq 'assets/inject.js' };`,
  `if($e){ [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, '${outFile}', $true) }`,
  `$z.Dispose()`,
].join(" ");

execFileSync("powershell.exe", ["-NoProfile", "-Command", ps], { stdio: "pipe" });

let injected;
try {
  injected = readFileSync(outFile);
} catch {
  console.error("APK 里没有 assets/inject.js");
  process.exit(1);
} finally {
  rmSync(tmp, { recursive: true, force: true });
}

const same = Buffer.compare(dist, injected) === 0;
console.log("dist  : " + dist.length + " bytes");
console.log("apk内 : " + injected.length + " bytes");
console.log(same ? "OK 一致" : "MISMATCH APK 里是旧的注入脚本");
if (!same) {
  console.log("");
  console.log("修法：");
  console.log("  cd E:/xxt_auto && npm run build");
  console.log("  cd E:/xxt_auto/android && gradlew assembleDebug");
}
process.exit(same ? 0 : 1);