"""The highest places a body can stand on in a box, and which of them ladders, steps and jumps lead to:
    uv run --no-project --with numpy --with scipy python reach.py <jump height: 0 or 4> <x0> <x1> <y0> <y1> <z0> <z1> <start x> <start y> <start z>

Rough geometry (a body of one block, jumps in a straight line), good for choosing the goal and the start of a trip; whether he gets there says the trip.
The start is the lowest place: a pocket in leaves or a cell in the water makes the walker give up at once, so look at it with blocks.py.
"""
import sys,heapq,math; import os
LEAP,X0,X1,Y0,Y1,Z0,Z1,*START=map(int,sys.argv[1:11]); sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
import blocks as t, census, numpy as np
census.HERE=t.D; r=census.load_states(); tab=r[0] if isinstance(r,tuple) else r
CL={"ladder","vine"}
def prop(name):
    b=name.split("[")[0]
    if name in("void",): return (9.,0.)
    if name=="air" or b in CL: return (0.,9.)
    v=tab.get(name)
    if v is None: return (0.,9.)
    return (v["top"],v["bottom"])
names=t.n; P=[prop(n) for n in names]; base=[n.split("[")[0] for n in names]
top={};bot={};lad={}
for y in range(Y0-2,Y1+5):
    for z in range(Z0,Z1+1):
        for x in range(X0,X1+1):
            i=t.a[y-t.y0,z-t.z0,x-t.x0]; top[x,y,z],bot[x,y,z]=P[i]
            if base[i] in CL: lad[x,y,z]=base[i]
def free(x,y,z,lo=0.,hi=1.):  # part lo..hi of the cell free
    if (x,y,z) not in top: return False
    T,B=top[x,y,z],bot[x,y,z]
    b=top.get((x,y-1,z),0)
    if b>1 and b-1>lo: return False
    return T==0 or T<=lo+1e-4 or B>=hi-1e-4
stand={}
for (x,y,z),T in top.items():
    if y<Y0 or y>Y1: continue
    b=top[x,y-1,z] if (x,y-1,z) in top else 0
    h=None
    if 0<T<1: h=T
    elif T==0 and 1<=b<2: h=b-1
    if h is None: continue
    if free(x,y+1,z,0,min(1,h+.8)) and (h<=.2 or free(x,y+2,z,0,h-.2)): stand[x,y,z]=y+h
print(len(stand),"stand cells")
def opencol(x,z,a,b):  # feet heights a..b: body fits
    y=math.floor(a)
    while y<b+1.8-1e-3:
        lo=max(0,a-y); hi=min(1,b+1.8-y)
        if (x,y,z) not in top: return True if y>Y1 else False
        if not free(x,y,z,lo,hi): return False
        y+=1
    return True
def moves(c):
    x,y,z=c; f=stand[c]; out=[]
    for dx,dz in((1,0),(-1,0),(0,1),(0,-1)):
        q=(x+dx,z+dz)
        for dy in(1,0,-1,2):
            k=(q[0],y+dy,q[1])
            if k in stand and stand[k]-f<=1.2 and stand[k]>f-1.3: out.append((k,"walk"))
        # drop
        if opencol(q[0],q[1],f,f):
            yy=y
            while yy>Y0:
                k=(q[0],yy,q[1])
                if k in stand:
                    if stand[k]<=f-1.0: out.append((k,"drop"))
                    if stand[k]<=f+1e-3: break
                elif not free(*k): break
                yy-=1
    # ladders
    for (lx,lz) in((x,z),(x+1,z),(x-1,z),(x,z+1),(x,z-1)):
        for dy in(-1,0,1):
            if (lx,y+dy,lz) in lad and (dy>=0 or True):
                a=y+dy
                lo=a
                while (lx,lo-1,lz) in lad: lo-=1
                hi=a
                while (lx,hi+1,lz) in lad: hi+=1
                for yy in range(lo,hi+3):
                    if yy>lo and not (free(lx,yy,lz) or (lx,yy,lz) in lad): break
                    for ddx,ddz in((0,0),(1,0),(-1,0),(0,1),(0,-1)):
                        for e in(yy,yy-1):
                            k=(lx+ddx,e,lz+ddz)
                            if k in stand and k!=c and stand[k]<=hi+2.01: out.append((k,"climb"))
    if LEAP:
        R=6
        for dx in range(-R,R+1):
            for dz in range(-R,R+1):
                d=math.hypot(dx,dz)
                if d<.9 or d>6.1: continue
                for dy in range(LEAP+1,-6,-1):
                    k=(x+dx,y+dy,z+dz)
                    if k not in stand: continue
                    g=stand[k]
                    if g-f>LEAP+.05: continue
                    hi=max(f,g)+.1
                    if not opencol(x,z,f,max(f+1.0,hi)): continue
                    n=max(1,int(math.ceil(d*3))); ok=True
                    for i in range(1,n+1):
                        xx=math.floor(x+.5+dx*i/n); zz=math.floor(z+.5+dz*i/n)
                        if not opencol(xx,zz,hi,hi+.0): ok=False;break
                    if ok: out.append((k,"leap"))
    return out
def flood(starts):
    dist={s:(0,None,None) for s in starts}; q=[(0,s) for s in starts]; heapq.heapify(q)
    cost={"walk":1,"drop":3,"climb":15,"leap":12}
    while q:
        d,c=heapq.heappop(q)
        if d>dist[c][0]: continue
        for k,m in moves(c):
            n=d+cost[m]
            if k not in dist or n<dist[k][0]: dist[k]=(n,c,m); heapq.heappush(q,(n,k))
    return dist
if __name__=="__main__":
    ground=[c for c in stand if c==tuple(START)]
    print("ground",ground)
    D=flood(ground)
    best=sorted(D,key=lambda c:-stand[c])[:25]
    for c in best: print(c,stand[c],D[c][0],D[c][2])
    allb=sorted(stand,key=lambda c:-stand[c])[:12]; print("highest standing at all",[(c,stand[c]) for c in allb])
    import collections
    H=collections.Counter(c[1] for c in D); print("levels",sorted(H.items(),reverse=True)[:80])
    c=best[0]; way=[]
    while c: way.append((c,D[c][2])); c=D[c][1]
    print(" ".join(f"{m or 'start'}:{a[0]},{a[1]},{a[2]}" for a,m in way[::-1]))
