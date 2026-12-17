# 一次性小工具：把 jobdeck/.env 的 GLM_API_KEY 写进手机的 SP 槽位 apiKey_zhipu
# 不改仓库、不打印明文 key
import io, os, re, subprocess, sys

ADB = r'E:\JDK\platform-tools\adb.exe'
DEV = 'b6c3e379'
SP = '/data/data/top.xxtauto.app/shared_prefs/xxt_auto.xml'
TMP = r'E:\xxt_auto\recon\tmp_xxt_auto.xml'

key = ''
for l in io.open(r'E:\jobdeck\.env', encoding='utf-8', errors='ignore'):
    if l.startswith('GLM_API_KEY='):
        key = l.split('=', 1)[1].strip().strip('"').strip("'")
if not key:
    print('no GLM_API_KEY'); sys.exit(1)

r = subprocess.run([ADB, '-s', DEV, 'shell', "su -c 'cat " + SP + "'"], capture_output=True)
xml = r.stdout.decode('utf-8', errors='ignore')
if 'apiKey_zhipu' in xml:
    xml = re.sub(r'<string name="apiKey_zhipu">[^<]*</string>',
                 '<string name="apiKey_zhipu">' + key + '</string>', xml)
    mode = 'updated'
else:
    xml = xml.replace('</map>', '    <string name="apiKey_zhipu">' + key + '</string>\n</map>')
    mode = 'inserted'
io.open(TMP, 'w', encoding='utf-8', newline='').write(xml)
subprocess.run([ADB, '-s', DEV, 'push', TMP, '/sdcard/tmp_xxt_auto.xml'], capture_output=True)
cmd = ("su -c 'cp /sdcard/tmp_xxt_auto.xml " + SP +
       " && chown u0_a287:u0_a287 " + SP +
       " && chmod 660 " + SP +
       " && rm /sdcard/tmp_xxt_auto.xml'")
subprocess.run([ADB, '-s', DEV, 'shell', cmd], capture_output=True)
os.remove(TMP)
r2 = subprocess.run([ADB, '-s', DEV, 'shell', "su -c 'grep -c apiKey_zhipu " + SP + "'"], capture_output=True)
print(mode, 'len', len(key), 'grep:', r2.stdout.decode().strip())