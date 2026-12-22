"""All new texts in one numbered list; says what the dictionaries have already and what nobody covers."""
import json,glob,re
S='/tmp/claude-0/s/912878048652/scratchpad/'
def texts():
    out=[]
    for i in range(1,20):
        try: raw=open(S+f'new/en{i}.txt',encoding='utf-8').read()
        except FileNotFoundError: continue
        for l in raw.split('\n'):
            l=l.replace('⏎','\n')
            if l and l not in out: out.append(l)
    return out
if __name__=='__main__':
    ar=json.load(open('/home/user/Aurel/app/src/main/assets/i18n_ar.json'))
    have={**ar['exact'],**ar['templates']}
    T=texts(); old=[t for t in T if t in have]
    print(len(T),'texts;',len(old),'exist'); 
    for t in old: print('  =',t[:80],'→',have[t][:80])
