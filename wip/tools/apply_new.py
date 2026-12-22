"""apply_new.py <lang…>: puts new/t/<lang>N.txt (number|text) into the dictionaries. Refuses gaps and wrong placeholders."""
import json,re,sys,glob
S='/tmp/claude-0/s/912878048652/scratchpad/new/'
A='/home/user/Aurel/app/src/main/assets/i18n_%s.json'
T=json.load(open(S+'all.json'))
def load(l):
    out={}
    for f in sorted(glob.glob(S+f't/{l}[0-9].txt')):
        for ln in open(f,encoding='utf-8'):
            ln=ln.rstrip('\n')
            if not ln.strip(): continue
            n,v=ln.split('|',1); assert int(n) not in out,(f,n); out[int(n)]=v.replace('⏎','\n')
    return out
def save(p,d,raw):
    SEP=(',',':') if '":"' in raw[:4000] else (', ',': ')
    s=json.dumps(d,ensure_ascii=False,separators=SEP)
    open(p,'w',encoding='utf-8').write(s+('\n' if raw.endswith('\n') else ''))
if __name__=='__main__':
    for l in sys.argv[1:]:
        t=load(l); miss=[i for i in range(len(T)) if i not in t]
        bad=[(i,T[i],t[i]) for i in t if i<len(T) and sorted(re.findall(r'\{\d+\}',T[i]))!=sorted(re.findall(r'\{\d+\}',t[i]))]
        nl=[i for i in t if i<len(T) and T[i].count('\n')!=t[i].count('\n')]
        assert not miss and not bad and not nl and max(t)<len(T),(l,miss[:20],bad[:5],nl[:5],max(t))
        p=A%l; raw=open(p,encoding='utf-8').read(); d=json.loads(raw); n=0
        for i,k in enumerate(T):
            g=d['templates' if re.search(r'\{\d+\}',k) else 'exact']
            if g.get(k)!=t[i]: g[k]=t[i]; n+=1
        save(p,d,raw); print(l,n,'written')
