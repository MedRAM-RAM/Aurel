"""The literals a person could see, joined over '+', with samples for the placeholders."""
import re,json,glob,sys
sys.path.insert(0,'/tmp/claude-0/s/912878048652/scratchpad')
from extract import scan,ROOT
SKIPCALL=re.compile(r'(^|\.)(Log\.\w+|w|optString|optInt|optLong|optDouble|optBoolean|optJSONObject|optJSONArray|getString|getInt|getBoolean|getLong|putString|putInt|putBoolean|putLong|remove|has|startsWith|endsWith|contains|equals|indexOf|lastIndexOf|Regex|toRegex|replace|replaceFirst|split|substringAfter|substringBefore|substringAfterLast|substringBeforeLast|removePrefix|removeSuffix|File|getSharedPreferences|setRequestProperty|SimpleDateFormat|URL|parse|encode|getInstance|getTimeZone|InetSocketAddress|ProcessBuilder|rawQuery|execSQL|getHeaderField|Suppress|forName|getMethod|loadLibrary|getDeclaredField|getDeclaredMethod|Thread|http|request|parseHexColor|Intent|ComponentName|getIdentifier|getProperty|setProperty|compile|header|putExtra|getStringExtra|hasExtra|getBooleanExtra|appendLogLocked|optJSONArray|toByteArray|getBytes|open|setDataAndType|Color|parseColor|ServiceSecurityMapping|URI|loadClass)$')
SKIPFILE=re.compile(r'(gateway/GatewayHttp|services/ServiceSecurity|I18n\.kt)')
def joined(toks,k,lit):
    """The whole 'a + b + c' expression around literal token k."""
    # walk back to the start of the chain
    def isplus(i): return 0<=i<len(toks) and toks[i][0]=='p' and toks[i][1]=='+'
    parts=[('s',k)]
    # forward
    j=k+1
    while isplus(j):
        j+=1; st=j; d=0
        while j<len(toks):
            t=toks[j]
            if t[0]=='p':
                if t[1] in '([{': d+=1
                elif t[1] in ')]}':
                    if d==0: break
                    d-=1
                elif d==0 and t[1] in (',',';','+'): break
            if d==0 and j>st and toks[j][2]!=toks[j-1][2] and t[1] not in('.','?.','?:','+'): break
            j+=1
        op=toks[st:j]
        if len(op)==1 and op[0][0]=='s': parts.append(('s',st))
        else:
            parts.append(('e',st))
    lead=isplus(k-1)
    return lead,parts
def cands():
    out=[]
    for f in sorted(glob.glob(ROOT+'**/*.kt',recursive=True)):
        res,toks=scan(f)
        if SKIPFILE.search(f): continue
        bytok={r['tok']:r for r in res if r['tok']<len(toks) and toks[r['tok']][0]=='s'}
        used=set()
        for r in res:
            k=r['tok']
            if k in used: continue
            if toks[k][0]=='s':
                lead,parts=joined(toks,k,r)
                n=0; txt=''
                if lead: txt='{0}'; n=1
                for kind,idx in parts:
                    if kind=='s':
                        used.add(idx)
                        t=toks[idx][1]; m=len(toks[idx][3])
                        txt+=re.sub('\x00(\\d+)\x00',lambda mm:'{%d}'%(int(mm.group(1))+n),t); n+=m
                    else: txt+='{%d}'%n; n+=1
            else: txt=r['text']
            r=dict(r); r['text']=txt
            out.append(r)
    return out
LET=re.compile(r'[A-Za-z]{2,}')
def visible(r):
    t=r['text']; bare=re.sub(r'\{\d+\}','',t)
    if not LET.search(bare): return False
    if any(SKIPCALL.search(c[0]) for c in r['stack'][-1:] ): return False
    if any(re.match(r'(Log\.|android\.util\.Log)',c[0]) for c in r['stack']): return False
    s=bare.strip()
    if re.match(r'^[a-z0-9_./:\-?=&%$#@*+,;|\\<>\[\](){}"\'^~!]+$',s) and ' ' not in s: return False   # keys, paths
    if re.search(r'(https?://|</|/>|SELECT |UPDATE |PRAGMA|CREATE |INSERT |content://|application/|android\.)',t): return False
    if ' ' not in s and not s[0].isupper(): return False
    if re.match(r'^[A-Z0-9_]+$',s) and len(s)<=1: return False
    return True
if __name__=='__main__':
    c=[r for r in cands() if visible(r)]
    seen={}
    for r in c: seen.setdefault(r['text'],[]).append(r['file'].split('/')[-1]+':'+str(r['line'])+' '+'>'.join(x[0]+('#%d'%x[1])+(':'+x[2] if x[2] else '') for x in r['stack'][-2:]))
    print(len(c),len(seen))
    json.dump(seen,open('/tmp/claude-0/s/912878048652/scratchpad/cands.json','w'),ensure_ascii=False,indent=0)
