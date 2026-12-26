"""The blocks of an island as text, floor by floor: blocks.py <x0> <x1> <z0> <z1> <y0> <y1> (XCLIPSEN_FIND_ISLAND, default hub)

Reads the unpacked map data/research/pathfinding/blocks/work/<island>.bin (not in git). L ladder, V vine, s stairs, _ t D slab, T trapdoor, f fence,
g glass, ~ water, l leaves, c carpet, d door, "," without a body, # block. Imported, at(x, y, z) names a block.
"""
import json, os, sys, numpy as np
ISLAND=os.environ.get("XCLIPSEN_FIND_ISLAND","hub")
D="/root/workspace/xclipsen-mod/data/research/pathfinding/blocks/"
sys.path.insert(0,D)
m=json.load(open(D+f"work/{ISLAND}.json"));a=np.fromfile(D+f"work/{ISLAND}.bin",np.uint16).reshape(m["shape"]);n=m["names"]
x0,y0,z0=m["x0"],m["y0"],m["z0"]
import collections
def at(x,y,z): return n[a[y-y0,z-z0,x-x0]]
if __name__=="__main__":
    X0,X1,Z0,Z1=map(int,sys.argv[1:5]); ys=range(int(sys.argv[5]),int(sys.argv[6])+1)
    def ch(s):
        b=s.split("[")[0]
        if b in("air","cave_air","void_air") or s==n[0] : return "."
        if b=="ladder": return "L"
        if "vine" in b: return "V"
        if "stairs" in b: return "s"
        if "slab" in b: return "D" if "type=double" in s else ("t" if "type=top" in s else "_")
        if "trapdoor" in b: return "T"
        if "fence" in b or "wall" in b and "torch" not in b and "sign" not in b: return "f"
        if "glass" in b or "bars" in b: return "g"
        if "water" in b: return "~"
        if "leaves" in b: return "l"
        if "carpet" in b: return "c"
        if "door" in b: return "d"
        if any(w in b for w in("torch","sign","button","flower","grass","banner","lever","head","skull","rail","redstone_wire","tripwire","fern","sapling","lantern")) and "block" not in b: return ","
        return "#"
    for y in ys:
        print("y",y); 
        print("     "+"".join(str(abs(x)%10) for x in range(X0,X1+1)))
        for z in range(Z0,Z1+1): print("%4d "%z+"".join(ch(at(x,y,z)) for x in range(X0,X1+1)))
