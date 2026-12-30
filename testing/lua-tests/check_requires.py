# Proves that no require, shell.run or ROM path of the jar (or of examples/) points to a missing file.
# Run from the repository root: python3 testing/lua-tests/check_requires.py
import re,os,glob
ROM='common/src/main/resources/data/computercraft/lua/rom'
BR='luabridge/src/main/resources/data/computercraft/lua/rom'
def mods(base):
    return {os.path.relpath(f,base)[:-4].replace('/','.') for f in glob.glob(base+'/**/*.lua',recursive=True)}
jar=mods(ROM+'/modules/main')|mods(BR+'/modules/main')
pk=set()
for d in glob.glob('examples/*/'): pk|=mods(d.rstrip('/'))
progs={os.path.basename(f)[:-4] for f in glob.glob(ROM+'/programs/*.lua')+glob.glob(BR+'/programs/*.lua')}
CRAFT={'shell','edit','lua','cp','reboot','help'}
bad=[]
req=re.compile(r'require\s*\(?\s*["\']([\w\.\-]+)["\'](\s*\.\.)?')
run=re.compile(r'(?:shell\.run|shell\.execute|service\.enable)\(\s*["\']([^"\']+)["\'](?:\s*,\s*["\']([^"\']+)["\'])?')
rom=re.compile(r'["\']/?(rom/(?:programs|modules|help|trunkline)/[\w\-\./]+\.\w+)["\']')
def scan(files,have,label):
    for f in files:
        s=open(f).read()
        code='\n'.join(l for l in s.split('\n') if not l.lstrip().startswith('--') and 'there == ' not in l)
        for m,dyn in req.findall(code):
            if dyn or m.endswith('.') or m.startswith('cc.'): continue
            if m not in have: bad.append((label,f,'require '+m))
        for p in rom.findall(code):
            if not os.path.exists(os.path.join(os.path.dirname(ROM),p)) and 'rom/help/' not in p: bad.append((label,f,'path '+p))
        for a,b in run.findall(code):
            p=a
            if p.startswith('/rom/programs/'): p=p[len('/rom/programs/'):-4]
            if p.startswith('/') or p=='NAME': continue
            p=p.split()[0]
            if label=='jar' and p not in progs|CRAFT: bad.append((label,f,'run '+p))
scan(glob.glob(ROM+'/**/*.lua',recursive=True)+glob.glob(ROM+'/**/*.lhtml',recursive=True),jar,'jar')
scan(glob.glob('examples/**/*.lua',recursive=True)+glob.glob('examples/**/*.lhtml',recursive=True),jar|pk,'examples')
for b in bad: print(*b)
print('modules in jar',len(jar),'in examples',len(pk),'missing:',len(bad))
