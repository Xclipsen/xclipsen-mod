"""Camera positions per picture from trip logs: shots.py out.txt clips.json fps log:trip ..."""
import re,sys,json,math
T=re.compile(r'\[Trips t=(\d+)\] TICK (\d+) (\S+) (\S+) (\S+) (\S+) (\S+) (\S+) (\S+) slot=(\d+) ground=(\d) fall=(\S+) click=(-?\d+)')
out,meta,fps=sys.argv[1],sys.argv[2],int(sys.argv[3])
logs={}
def rows(path,trip):
    if path not in logs:
        d=logs[path]={}
        for l in open(path,encoding='utf-8',errors='replace'):
            m=T.search(l)
            if m: d.setdefault(int(m[2]),[]).append((int(m[1]),*(float(m[i]) for i in range(3,8)),m[8],int(m[10])))
    return logs[path][trip]
def cubic(a,b,c,d,s): return b+0.5*s*(c-a+s*(2*a-5*b+4*c-d+s*(3*(b-c)+d-a)))
lines,clips=[],[]
for n,arg in enumerate(sys.argv[4:]):
    path,trip=arg.rsplit(':',1); R=rows(path,int(trip)); first=len(lines)
    # unwrap yaw
    yaw=[R[0][4]]
    for r in R[1:]: yaw.append(yaw[-1]+((r[4]-yaw[-1]+180)%360-180))
    down=[]; e=0.0
    for r in R:
        e+=((0.35 if 'C' in r[6] else 0.0)-e)*0.5; down.append(e)
    warps=0; hold=8
    total=(R[-1][0]-R[0][0])
    count=int(total/20*fps)+1
    i=0
    for f in range(count):
        t=R[0][0]+f*20/fps
        while i+1<len(R) and R[i+1][0]<=t: i+=1
        j=min(i+1,len(R)-1); s=min(1.0,max(0.0,(t-R[i][0])/max(1,R[j][0]-R[i][0])))
        a,b=R[i],R[j]
        jump=math.dist(a[1:4],b[1:4])>2.0
        p=[a[k] if jump else a[k]+(b[k]-a[k])*s for k in (1,2,3)]
        g=lambda v,k:v[max(0,min(len(R)-1,k))]
        P=[r[5] for r in R]
        y=cubic(g(yaw,i-1),g(yaw,i),g(yaw,j),g(yaw,j+1),s); q=cubic(g(P,i-1),g(P,i),g(P,j),g(P,j+1),s)
        d=down[i]+(down[j]-down[i])*s
        lines.append(f'{n} {p[0]:.4f} {p[1]-d:.4f} {p[2]:.4f} {y:.3f} {max(-90,min(90,q)):.3f} {a[7]}')
    clips.append(dict(arg=arg,first=first,count=count,ticks=total,warps=sum(1 for a,b in zip(R,R[1:]) if math.dist(a[1:4],b[1:4])>2.0)))
open(out,'w').write('\n'.join(lines)+'\n'); json.dump(clips,open(meta,'w'),indent=1); print(len(lines),clips)
