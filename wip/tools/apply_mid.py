import json,re,glob,sys
B='/home/user/Aurel/app/src/main/assets/'; S='/tmp/claude-0/s/912878048652/scratchpad/'
L=['de','es','fr','pt','id','ru','ja','zh','hi','bn']
keys=json.load(open(S+'mid.json')); rows={}
for f in sorted(glob.glob(S+'core/mid*.dat')):
    for line in open(f):
        p=line.rstrip('\n').split('|')
        if len(p)!=11: print('BAD',len(p),line[:70]); continue
        rows[int(p[0])]=p[1:]
print('missing',[i for i in range(len(keys)) if i not in rows])
ph=lambda s:sorted(re.findall(r'\{\d+\}',s))
bad=[(i,l) for i,v in rows.items() for l,x in zip(L,v) if ph(keys[i])!=ph(x) or not x.strip()]
print('placeholders',bad)
if '--write' in sys.argv and not bad:
    for i,l in enumerate(L):
        fn=B+f'i18n_{l}.json'; d=json.load(open(fn))
        for n,v in rows.items():
            k=keys[n]; sec='exact' if k in d['exact'] else 'templates' if k in d['templates'] else ('templates' if '{0}' in k else 'exact')
            d[sec][k]=v[i]
        open(fn,'w').write(json.dumps(d,ensure_ascii=False,separators=(',',':'))+'\n')
    print('written')
