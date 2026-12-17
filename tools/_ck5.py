import sqlite3,urllib.request
db=sqlite3.connect(r"tools\_cookies.db")
all_rows=db.execute("select host_key,name,value from cookies").fetchall()
def hdr(pred):
    return "; ".join(f"{n}={v}" for h,n,v in all_rows if pred(h))
variants={
 "dotonly": hdr(lambda h: h==".chaoxing.com"),
 "mooc1only": hdr(lambda h: h=="mooc1.chaoxing.com"),
 "both": hdr(lambda h: h in (".chaoxing.com","mooc1.chaoxing.com")),
}
tests=[("https://mooc1.chaoxing.com/visit/interaction",{}),
       ("https://i.chaoxing.com/base",{})]
for name,ck in variants.items():
    for url,_ in tests:
        try:
            r=urllib.request.urlopen(urllib.request.Request(url,headers={"Cookie":ck,"User-Agent":"Mozilla/5.0 (Linux; Android 14) Chrome/120 Mobile Safari/537.36","Referer":"https://i.chaoxing.com/"}),timeout=20)
            b=r.read(400).decode("utf-8","ignore")
            print(name,url,r.status,len(b),"|",b[:80].replace("\n"," "))
        except Exception as e: print(name,url,"ERR",e)
