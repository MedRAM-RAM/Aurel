"""Every string literal of the app's sources that a person could see, with where it is used."""
import re,glob,json,sys,collections
ROOT='/home/user/Aurel/app/src/main/java/com/medram/aurelserver/'
def lex(src):
    i=0;n=len(src);line=1;out=[]
    def string(i,line,nested=False):
        # returns (text with {k}, exprs, i, line)
        raw=src.startswith('"""',i)
        i+=3 if raw else 1
        buf=[];ex=[]
        while i<n:
            c=src[i]
            if raw and src.startswith('"""',i):
                i+=3
                while i<n and src[i]=='"': buf.append('"'); i+=1
                break
            if not raw and c=='"': i+=1; break
            if not raw and c=='\\':
                e=src[i+1]
                if e=='u': buf.append(chr(int(src[i+2:i+6],16))); i+=6
                else: buf.append({'n':'\n','t':'\t','r':'\r','b':'\b'}.get(e,e)); i+=2
                continue
            if c=='$' and i+1<n and src[i+1]=='{':
                d=1;j=i+2;st=j
                while j<n and d:
                    if src[j]=='"':
                        _,_,j,_=string(j,line); continue
                    if src[j]=='{': d+=1
                    elif src[j]=='}': d-=1
                    j+=1
                ex.append(src[st:j-1]); buf.append('\x00%d\x00'%(len(ex)-1)); i=j; continue
            if c=='$' and i+1<n and (src[i+1].isalpha() or src[i+1]=='_'):
                m=re.compile(r'\w+').match(src,i+1); ex.append(m.group()); buf.append('\x00%d\x00'%(len(ex)-1)); i=m.end(); continue
            if c=='\n': line+=1
            buf.append(c); i+=1
        return ''.join(buf),ex,i,line
    while i<n:
        c=src[i]
        if c=='\n': line+=1;i+=1;continue
        if c.isspace(): i+=1;continue
        if src.startswith('//',i):
            j=src.find('\n',i); i=n if j<0 else j; continue
        if src.startswith('/*',i):
            d=1;j=i+2
            while j<n and d:
                if src.startswith('/*',j): d+=1;j+=2
                elif src.startswith('*/',j): d-=1;j+=2
                else:
                    if src[j]=='\n': line+=1
                    j+=1
            i=j;continue
        if c=='"':
            l=line; t,ex,i,line=string(i,line); out.append(('s',t,l,ex)); 
            for e in ex:
                if '"' in e:
                    for tok in lex(e):
                        out.append(('x',)+tok[1:]) if tok[0]=='s' else None
            continue
        if c=="'":
            j=i+1
            if src[j]=='\\': j+=2 if src[j+1]!='u' else 6
            else: j+=1
            out.append(('c',src[i:j+1],line)); i=j+1; continue
        m=re.compile(r'[A-Za-z_`]\w*`?').match(src,i)
        if m: out.append(('i',m.group(),line)); i=m.end(); continue
        m=re.compile(r'\d[\w.]*').match(src,i)
        if m: out.append(('n',m.group(),line)); i=m.end(); continue
        two=src[i:i+2]
        if two in('->','?.','!!','::','==','!=','&&','||','<=','>=','?:','+=','-='): out.append(('p',two,line)); i+=2; continue
        out.append(('p',c,line)); i+=1
    return out
def norm(t,k0=0):
    return re.sub('\x00(\\d+)\x00',lambda m:'{%d}'%(int(m.group(1))+k0),t)
def scan(path):
    src=open(path).read(); toks=lex(src); res=[]
    stack=[] # (callee, argindex, name)
    named=None
    for k,t in enumerate(toks):
        if t[0]=='p' and t[1] in '([{':
            cal=''
            if t[1]=='(':
                j=k-1
                if j>=0 and toks[j][0]=='i': 
                    cal=toks[j][1]
                    if j>=2 and toks[j-1][1] in('.','?.') and toks[j-2][0]=='i': cal=toks[j-2][1]+'.'+cal
                elif j>=0 and toks[j][1]=='>': 
                    d=0
                    while j>=0:
                        if toks[j][1]=='>': d+=1
                        if toks[j][1]=='<': d-=1
                        if d==0: break
                        j-=1
                    if j>0 and toks[j-1][0]=='i': cal=toks[j-1][1]
            else: cal=t[1]
            stack.append([cal,0,None]); continue
        if t[0]=='p' and t[1] in ')]}':
            if stack: stack.pop()
            continue
        if t[0]=='p' and t[1]==',' and stack: stack[-1][1]+=1; stack[-1][2]=None
        if t[0]=='i' and k+1<len(toks) and toks[k+1][1]=='=' and stack: stack[-1][2]=t[1]
        if t[0] in 'sx':
            prev=toks[k-1] if k else ('','',0); nxt=toks[k+1] if k+1<len(toks) else ('','',0)
            var=None
            j=k-1
            if toks[j][1]=='=' : var=toks[j-1][1] if toks[j-1][0]=='i' else None
            res.append(dict(file=path.replace(ROOT,''),line=t[2],text=norm(t[1]),n=len(t[3]) if len(t)>3 else 0,stack=[(a,b,c) for a,b,c in stack if a not in '{['][-3:],prev=prev[1] if prev[0]!='s' else '"',next=nxt[1] if nxt[0]!='s' else '"',tok=k,var=var))
    return res,toks
if __name__=='__main__':
    al=[]
    for f in sorted(glob.glob(ROOT+'**/*.kt',recursive=True)): al+=scan(f)[0]
    print(len(al))
    json.dump(al,open('/tmp/claude-0/s/912878048652/scratchpad/literals.json','w'),ensure_ascii=False)
    c=collections.Counter(x['stack'][-1][0] if x['stack'] else '' for x in al)
    print(c.most_common(260))
