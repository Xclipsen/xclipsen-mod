"""What happened on every trip of a client log: summary.py <client.log> [trip,trip...]

End, ticks, highest point and farthest distance from the start, counted events, and every stop as tick+length@place (! while it climbs or leaps).
Then one line per trip over its repeats: arrived, seconds (median/best/worst), wait at the start, stops, failed leaps, planned falls.
The typical run for a video is the one nearest to the median.
"""
import re,sys,math,collections
T=re.compile(r"\[Trips t=(\d+)\] TICK (\S+) (\S+) (\S+) (\S+) (\S+) (\S+) (\S+) (\S+) slot=(\d+) ground=(\d)")
E=re.compile(r"\[Trips t=(\d+)\] (.*)")
table=collections.defaultdict(list)
rows=collections.defaultdict(list); ev=collections.defaultdict(list); cur=None; meta={}
for l in open(sys.argv[1],errors="replace"):
    if "[Trips" not in l: continue
    m=T.search(l)
    if m: rows[m[2]].append((int(m[1]),float(m[3]),float(m[4]),float(m[5]),float(m[6]),float(m[7]),m[8],m[9],m[11]=="1")); continue
    m=E.search(l)
    if not m: continue
    x=m[2]
    b=re.match(r"TRIP (\S+) begin",x)
    if b: cur=b[1]; meta[cur]=dict(t0=int(m[1]))
    if cur: ev[cur].append((int(m[1])-meta[cur]["t0"],x))
    b=re.match(r"TRIP (\S+) end (\S+) ticks=(\d+)",x)
    if b: meta[cur].update(end=b[2],ticks=int(b[3]))
    b=re.match(r"REST (\S+) at=(\S+)",x)
    if b: meta[cur]["rest"]=b[2]
only=sys.argv[2].split(",") if len(sys.argv)>2 else None
for k in sorted(meta,key=lambda k:(k.split("#")[0],int(k.split("#")[1]))):
    m=meta[k]
    if "ticks" not in m or only and k.split("#")[0] not in only and k not in only: continue
    r=rows[k][:m["ticks"]]; stops=[]; run=0
    ydown=0
    for i in range(1,len(r)+1):
        s= i<len(r) and r[i][8] and math.hypot(r[i][1]-r[i-1][1],r[i][3]-r[i-1][3])<.03
        if s: run+=1
        else:
            if run>=6: stops.append((i-run,run,tuple(round(v,1) for v in r[i-1][1:4]),r[i-1][7]))
            run=0
    c=collections.Counter()
    for t,x in ev[k]:
        for w in("LEAP start","LEAP failed","LEAP done","CLIMB start","CLIMB failed","CLIMB done","STALL","WARP landed","AOTV landed","cancelled","elsewhere"):
            if x.startswith("EVENT") and w in x: c[w]+=1
        if x.startswith("FELL"): c["FELL"]+=1
    far=max(math.hypot(a[1]-r[0][1],a[3]-r[0][3]) for a in r); top=max(a[2] for a in r)
    print(k,m["end"],m["ticks"],"rest",m.get("rest"),"top %.1f far %.0f"%(top,far),dict(c))
    print("    stops:"," ".join(f"{a}+{n}@{p[0]},{p[1]},{p[2]}{'!' if ph=='MOVING' else ''}" for a,n,p,ph in stops))
    later=[n for a,n,p,ph in stops if a>1]
    table[k.split("#")[0]].append((m["end"]=="arrived",m["ticks"],sum(n for a,n,p,ph in stops if a<=1),len(later),sum(later)/20,c["LEAP failed"],c["FELL"]))
print()
import statistics
for k,v in table.items():
    s=lambda l:f"{statistics.median(l)/20:.1f}/{min(l)/20:.1f}/{max(l)/20:.1f} s" if l else "-"
    print(k,f"{sum(r[0] for r in v)} of {len(v)}, arrived",s([r[1] for r in v if r[0]]),"| gave up",s([r[1] for r in v if not r[0]]),f"| wait {statistics.median(r[2] for r in v)/20:.1f} s",
          "| stops",[r[3] for r in v],"seconds",[r[4] for r in v],"| failed leaps",[r[5] for r in v],"| falls",[r[6] for r in v])
