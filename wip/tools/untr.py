import json,re,subprocess,os,sys
S='/tmp/claude-0/s/912878048652/scratchpad/'
c=json.load(open(S+'cands.json'))
os.makedirs(S+'dump',exist_ok=True)
VAL=['7','Radarr','12 MB','3','9','4','8','2','5','6','1','10','11']
inp={}
for t in c:
    a=re.sub(r'\{(\d+)\}',lambda m:VAL[0] if int(m.group(1))%2==0 else '3',t)
    b=re.sub(r'\{(\d+)\}',lambda m:'Radarr' if int(m.group(1))==0 else '3',t)
    inp[t+'\x01a']=a; inp[t+'\x01b']=b
json.dump(inp,open(S+'dump/in.json','w'),ensure_ascii=False)
env=dict(os.environ,AUREL_SHOTS=S+'dump')
r=subprocess.run(f"timeout 580 ./gradlew -I {S}fast.gradle :app:testDebugUnitTest --tests '*TranslateDump' --rerun-tasks -x lint 2>&1 | tail -3" if False else f"rm -f {S}dump/out.json; timeout 580 ./gradlew -I {S}fast.gradle :app:testDebugUnitTest --tests '*TranslateDump' 2>&1 | grep -E '^e:|FAILED|BUILD'",shell=True,capture_output=True,text=True,env=env,cwd='/home/user/Aurel')
print(r.stdout)
