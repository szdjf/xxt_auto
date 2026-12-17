import re
b=open(r"tools\_course_mid.html",encoding="utf-8").read()
print("enc in url?", re.findall(r"enc=([0-9a-f]+)",b)[:3])
ids=re.findall(r"[?&]knowledgeid=(\d+)",b)
print("knowledgeids",len(set(ids)),list(dict.fromkeys(ids))[:10])
print("work links:",re.findall(r'href="([^"]*work[^"]*)"',b)[:10])
t=re.sub(r"<script.*?</script>","",b,flags=re.S)
t=re.sub(r"<[^>]+>"," ",t); t=re.sub(r"\s+"," ",t)
print(t[:600])
