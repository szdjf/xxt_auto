import sqlite3
db=sqlite3.connect(r"tools\_cookies.db")
for h,n,v in db.execute("select host_key,name,value from cookies order by host_key,name"):
    if n in ("_uid","uf","fid","_d","UID","vc3","cx_p_token") or "mooc" in h:
        print(h,"|",n,"|",v[:40])
