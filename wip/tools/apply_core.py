import json,re,glob,sys
B='/home/user/Aurel/app/src/main/assets/'
S='/tmp/claude-0/s/912878048652/scratchpad/'
L=['de','es','fr','pt','id','ru','ja','zh','hi','bn']
rows={}
for f in sorted(glob.glob(S+'core/*.txt')):
    for n,line in enumerate(open(f),1):
        line=line.rstrip('\n')
        if not line: continue
        p=line.split('|')
        if len(p)!=11: print('BAD',f,n,len(p),line[:80]); continue
        if p[0] in rows and rows[p[0]]!=p[1:]: print('dup',p[0])
        rows[p[0]]=p[1:]
ar=json.load(open(B+'i18n_ar.json')); keys=set(ar['exact'])|set(ar['templates'])
low={}
for k in keys: low.setdefault(k.lower(),[]).append(k)
missing=[k for k in rows if k.lower() not in low]
print(len(rows),'rows; not in dictionary:',missing)
ph=lambda s:sorted(re.findall(r'\{\d+\}',s))
bad=[(k,l) for k,v in rows.items() for l,x in zip(L,v) if ph(k)!=ph(x) or not x.strip()]
print('placeholder problems',bad)
if '--write' in sys.argv and not bad:
    exactrow={k:v for k,v in rows.items()}
    for i,l in enumerate(L):
        fn=B+f'i18n_{l}.json'; d=json.load(open(fn)); n=0
        for k,v in rows.items():
            for kk in low.get(k.lower(),[]):
                if kk!=k and kk in exactrow: continue
                x=v[i]
                if kk[:1].islower() and k[:1].isupper() and l in('de','es','fr','pt','id','ru') and not(l=='de' and kk in('files','filters','indexer','indexers','subtitles','update available')): x=x[:1].lower()+x[1:]
                sec='exact' if kk in d['exact'] else 'templates' if kk in d['templates'] else ('templates' if '{0}' in kk else 'exact')
                if d[sec].get(kk)!=x: d[sec][kk]=x; n+=1
        open(fn,'w').write(json.dumps(d,ensure_ascii=False,separators=(',',':'))+'\n')
        print(l,n)
