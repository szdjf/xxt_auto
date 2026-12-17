import sqlite3

con = sqlite3.connect(r"file:E:\xxt_auto\tools\_cookies.db?mode=ro", uri=True)
rows = con.execute("select host_key,name,value,length(encrypted_value) from cookies").fetchall()
print("total", len(rows))
nz = [r for r in rows if r[2]]
print("with value", len(nz))
for h, n, v, el in rows[:200]:
    if "chaoxing" in h:
        print(f"{h[:34]:<36}{n[:22]:<24} val={len(v or '')} enc={el}")
