"""SQLite checks for Tracker 0.6. Run from the project root with Python 3."""
import datetime as dt
import pathlib
import re
import sqlite3
from statistics import median

source = pathlib.Path('app/src/main/java/dev/local/expenses/Store.kt').read_text(encoding='utf-8-sig')
queries = re.findall(r'(?:@Query|execSQL)\("([^"]+)"',source)
conn = sqlite3.connect(':memory:')

def query(prefix,*args,**params):
    sql, = {s for s in queries if s.startswith(prefix)}
    return conn.execute(sql, params or args)

def day(iso):
    return (dt.date.fromisoformat(iso)-dt.date(1970,1,1)).days

conn.executescript("""
CREATE TABLE Category(id TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL);
CREATE TABLE Entry(id TEXT NOT NULL PRIMARY KEY,day INTEGER NOT NULL,cents INTEGER NOT NULL,kind TEXT NOT NULL, category TEXT);
CREATE INDEX index_Entry_day ON Entry(day);
INSERT INTO Category VALUES ('A','Groceries'),('B','Transport');
""")
rows=[('a',day('2024-01-31'),-500000,'expense','A'),
      ('b',day('2024-02-01'),-100000,'expense','A'),
      ('c',day('2024-02-29'),-200000,'expense','A'),
      ('d',day('2024-03-01'),-400000,'expense','A'),
      ('e',day('2024-04-30'),-600000,'expense','A'),
      ('f',day('2024-02-10'),-15000,'expense','B'),
      ('g',day('2024-02-15'),3000000,'income',None),
      ('h',day('2024-02-22'),7000,'adjustment',None)]
conn.executemany('INSERT INTO Entry VALUES (?,?,?,?,?)',rows)
query('CREATE TABLE IF NOT EXISTS ExpenseMonth')
query('CREATE TABLE IF NOT EXISTS MonthlyCategory')
query('INSERT INTO ExpenseMonth',-400000000000)
for month in ('01','02','03','04','06'):
    query('INSERT OR IGNORE INTO ExpenseMonth',day('2024-'+month+'-01'))
query('INSERT INTO MonthlyCategory(start,category) SELECT m.')
assert conn.execute('SELECT * FROM Entry ORDER BY rowid').fetchall()==rows
conn.commit()

def balance():
    return query('SELECT COALESCE').fetchone()[0]

def active(first,cat):
    return query('SELECT EXISTS',start=first,id=cat).fetchone()[0]

def remove(first,end,cat):
    query('DELETE FROM Entry WHERE kind',start=first,end=end,id=cat)
    assert query('DELETE FROM MonthlyCategory',start=first,id=cat).rowcount==1

def inherit(first):
    conn.execute('INSERT INTO ExpenseMonth VALUES (?)',(first,))
    query('INSERT INTO MonthlyCategory(start,category) SELECT :start',start=first)

def report():
    sums=[row[0] for row in conn.execute("SELECT -sum(cents) FROM Entry WHERE kind='expense' GROUP BY strftime('%Y-%m',day*86400,'unixepoch')")]
    return sum(sums),median(sums)

feb,mar,apr,may,jun=[day('2024-0%d-01'%m) for m in range(2,7)]
before=balance()
assert report()==(1815000,450000)
assert len(query("SELECT * FROM Entry WHERE kind",start=feb,end=mar,id='A').fetchall())==2
remove(feb,mar,'A')
conn.rollback()
assert active(feb,'A') and before==balance()
with conn:
    remove(feb,mar,'A')
assert not active(feb,'A') and active(feb,'B') and active(mar,'A')
assert balance()==before+300000
assert report()==(1515000,450000)
assert conn.execute('SELECT * FROM Entry ORDER BY rowid').fetchall()==[rows[0]]+rows[3:]
remove(apr,may,'A')
remove(apr,may,'B')
inherit(may)
assert not active(may,'A') and not active(may,'B')
assert active(jun,'A') and active(jun,'B')
assert (may,None) in query('SELECT m.start AS start').fetchall()
assert report()==(915000,400000)
conn.execute('INSERT INTO MonthlyCategory VALUES (?,?)',(may,'A'))
assert active(may,'A') and not active(apr,'A')
assert conn.execute('SELECT count(*) FROM Category').fetchone()==(2,)
assert conn.execute('PRAGMA integrity_check').fetchone()==('ok',)
print('OK: migration SQL, leap month, rollback, scoped deletion, balance, median, empty inheritance, existing month, reactivation')

