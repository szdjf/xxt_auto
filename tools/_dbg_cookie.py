import sqlite3,json
db=sqlite3.connect(r"tools\_cookies.db")
rows=db.execute("select host_key,name,value,length(encrypted_value),expires_utc from cookies").fetchall()
print("total",len(rows))
enc=[r for r in rows if r[3]]
print("encrypted",len(enc),"plain",len(rows)-len(enc))
for r in rows[:10]: print(r[0],r[1],r[2][:20],r[3])
