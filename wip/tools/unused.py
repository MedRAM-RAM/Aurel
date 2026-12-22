import re,subprocess,sys
files=subprocess.run("git diff --name-only HEAD -- '*.kt'; git ls-files -o --exclude-standard -- '*.kt'",shell=True,capture_output=True,text=True).stdout.split()
import os
n=0
for f in files:
    if not os.path.exists(f): continue
    s=open(f).read(); body='\n'.join(l for l in s.split('\n') if not l.startswith('import '))
    out=[]
    for l in s.split('\n'):
        m=re.match(r'import ([\w.]+?)(?: as (\w+))?$',l)
        if m:
            name=m.group(2) or m.group(1).split('.')[-1]
            if name not in('getValue','setValue','*') and not re.search(r'\b'+re.escape(name)+r'\b',body):
                n+=1; print('drop',f.split('/')[-1],l); continue
        out.append(l)
    t='\n'.join(out)
    if t!=s: open(f,'w').write(t)
print(n)
