import sys,collections,re
sys.path.insert(0,'/tmp/claude-0/s/912878048652/scratchpad')
from left import left
files=sys.argv[1:]
by=collections.defaultdict(list)
for t,(w,b) in left.items(): by[w[0].split(':')[0]].append((t,w))
for f in files:
    f=f if f.endswith('.kt') else f+'.kt'
    L=[]
    for t,w in by[f]:
        ln=w[0].split(':')[1].split(' '); ctx=ln[1] if len(ln)>1 else ''
        if re.match(r'^[A-Za-z0-9.]+$',t) and ctx in('','x'): continue
        if re.search(r'(log|sb|report|b)\.(append|add|line)|SuppressLint|Deprecated',ctx): continue
        if re.match(r'^[A-Z0-9_]+$',t): continue
        L.append(f"{ln[0]} {ctx.split('>')[-1][:22]}| "+t.replace('\n','⏎')[:300])
    if L: print('##',f); print('\n'.join(L))
