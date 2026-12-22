import sys,collections
sys.path.insert(0,'/tmp/claude-0/s/912878048652/scratchpad')
from left import left
files=sys.argv[1:]
by=collections.defaultdict(list)
for t,(w,b) in left.items(): by[w[0].split(':')[0]].append((t,w))
for f in files or sorted(by):
    f=f if f.endswith('.kt') else f+'.kt'
    print('##',f)
    for t,w in by[f]:
        ln=w[0].split(':')[1].split(' ')
        print(ln[0],ln[1][:40] if len(ln)>1 else '','|',t.replace('\n','⏎')[:330])
