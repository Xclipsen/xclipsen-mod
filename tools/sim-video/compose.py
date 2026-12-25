import json,subprocess,sys
from PIL import Image,ImageDraw,ImageFont
S=sys.argv[1]; out=sys.argv[2]; font_path=sys.argv[3]
clips=json.load(open(f'{S}/clips.json')); W,H,FPS=960,540,30
font=ImageFont.truetype(font_path,26); small=ImageFont.truetype(font_path,20)
enc=subprocess.Popen(['ffmpeg','-y','-loglevel','error','-f','rawvideo','-pix_fmt','rgb24','-s',f'{W}x{2*H+4}','-r',str(FPS),'-i','-','-c:v','libx264','-preset','slow','-crf','25','-pix_fmt','yuv420p','-movflags','+faststart',out],stdin=subprocess.PIPE)
def half(clip,f):
    k=min(f,clip['count']-1)
    return Image.open(f"{S}/shots.txt.frames/{clip['first']+k:05d}.png").convert('RGB')
def label(img,x,y,lines):
    d=ImageDraw.Draw(img,'RGBA')
    w=max(d.textlength(t,font=f) for t,f,_ in lines); h=sum(f.size+8 for _,f,_ in lines)
    d.rounded_rectangle((x,y,x+w+28,y+h+14),8,fill=(12,12,18,190))
    yy=y+7
    for t,f,c in lines: d.text((x+14,yy),t,font=f,fill=c); yy+=f.size+8
frames=0
for n in range(0,len(clips),2):
    old,new=clips[n],clips[n+1]
    for f in range(max(old['count'],new['count'])+24):
        page=Image.new('RGB',(W,2*H+4),(12,12,18))
        for row,(clip,name) in enumerate(((old,'Vorher'),(new,'Jetzt'))):
            page.paste(half(clip,f),(0,row*(H+4)))
            secs=min(f/FPS,clip['ticks']/20); done=f/FPS>=clip['ticks']/20
            text=f'{secs:.1f} s'.replace('.',',')+(' angekommen' if done else '')
            label(page,16,row*(H+4)+16,[(name,font,(255,255,255)),(text,small,(150,230,170) if done else (200,200,210))])
        label(page,W-176,16,[(f'Weg {n//2+1} von {len(clips)//2}',small,(200,200,210))])
        enc.stdin.write(page.tobytes()); frames+=1
enc.stdin.close(); print(enc.wait(),frames/FPS)
