import sys
from PIL import Image
out,w=sys.argv[1],int(sys.argv[2]); ims=[Image.open(p).convert('RGB') for p in sys.argv[3:]]
def trim(im):
    # cut the empty bottom (same colour as the last row)
    px=im.load(); W,H=im.size; bg=px[W//2,H-1]; y=H-1
    while y>50 and all(px[x,y]==bg for x in range(0,W,7)): y-=6
    return im.crop((0,0,W,min(H,y+30)))
ims=[trim(i) for i in ims]
ims=[i.resize((w,int(i.height*w/i.width)),Image.LANCZOS) for i in ims]
H=max(i.height for i in ims); sheet=Image.new('RGB',(sum(i.width for i in ims)+16*(len(ims)-1),H),(128,128,128)); x=0
for i in ims: sheet.paste(i,(x,0)); x+=i.width+16
sheet.save(out); print(sheet.size)
