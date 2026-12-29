"""Synthetic repo for ReviewEligibilityBenchTest: long pushed history, a feature branch, main moved on, main merged in.

Usage: gen_merge_repo.py OUT FILES HISTORY MAIN_COMMITS MERGED_FILES OWN_FILES CONFLICTS (OUT must not exist;
also writes OUT-inprogress and OUT-conflicted).
"""
import random, subprocess, sys, os, shutil
out, FILES, HIST, MAIN_NEW, MERGED, FEATURE, CONFLICT = sys.argv[1], *map(int, sys.argv[2:8])
random.seed(7)
def path(i): return f"mod{i%20}/src/main/java/com/acme/p{i%97}/Type{i}.java"
def body(i, vals):
    s=[f"package com.acme.p{i%97};\n","\n","import java.util.List;\n","\n",f"public class Type{i} {{\n"]
    for m,v in enumerate(vals):
        s.append(f"    public int method{m}(int a) {{\n        int x = a + {v};\n")
        for k in range(6): s.append(f"        x += helper{k}(x, {k});\n")
        s.append("        return x;\n    }\n\n")
    s.append("}\n"); return "".join(s)
state={i:[0]*20 for i in range(FILES)}
for d in (out,out+"-inprogress",out+"-conflicted"):
    if os.path.exists(d): sys.exit(d+" already exists")
os.makedirs(out); g=lambda *a,**k: subprocess.run(["git",*a],cwd=out,check=True,capture_output=True,text=True,**k).stdout
g("init","-q","-b","main"); 
for k,v in {"user.name":"Bench","user.email":"bench@example.com","commit.gpgsign":"false","gc.auto":"0","merge.renames":"false"}.items(): g("config",k,v)
p=subprocess.Popen(["git","fast-import","--quiet"],cwd=out,stdin=subprocess.PIPE)
w=lambda s:p.stdin.write(s.encode())
t=1700000000; mark=0
def commit(ref,msg,files,frm=None,st=None):
    global t,mark; mark+=1; t+=60
    w(f"commit {ref}\nmark :{mark}\ncommitter Bench <bench@example.com> {t} +0000\ndata {len(msg)}\n{msg}\n")
    if frm: w(f"from {frm}\n")
    for i in files:
        b=body(i,(st or state)[i]); w(f"M 100644 inline {path(i)}\ndata {len(b.encode())}\n{b}\n")
    return mark
rules="---\nmandatory: true\npaths: [\"**/*.java\"]\nexclude: [\"mod3/**\"]\n---\nNo method may add a negative constant.\n"
mark+=1
w(f"commit refs/heads/main\nmark :1\ncommitter Bench <bench@example.com> {t} +0000\ndata 4\ninit\nM 100644 inline .prepush-review.md\ndata {len(rules)}\n{rules}\n")
last=commit("refs/heads/main","files",range(FILES))
for c in range(HIST):
    fs=random.sample(range(FILES),4)
    for i in fs: state[i][random.randrange(20)]+=1
    last=commit("refs/heads/main",f"h{c}",fs)
fork=last; fstate={i:list(v) for i,v in state.items()}
touched=random.sample(range(FILES),MERGED); conflict=touched[:CONFLICT]
own=conflict+[i for i in random.sample(range(FILES),FEATURE*2) if i not in touched][:FEATURE-CONFLICT//2]
shared=touched[CONFLICT:CONFLICT+CONFLICT]   # both sides, different methods: clean auto-merge
for c in range(MAIN_NEW):
    fs=[touched[j] for j in range(c%len(touched),len(touched),MAIN_NEW)] or [random.choice(touched)]
    for i in fs: state[i][3]=1000+c; state[i][10]+=1
    commit("refs/heads/main",f"m{c}",fs)
prev=f":{fork}"
allown=own+shared
for c in range(30):
    fs=allown[c::30]
    for i in fs:
        fstate[i][3 if i in conflict else 17]=5000+c
        if i%2==0: fstate[i][18]=-7
    prev=f":{commit('refs/heads/feature',f'f{c}',fs,frm=prev,st=fstate)}"
p.stdin.close(); assert p.wait()==0
g("update-ref","refs/remotes/origin/main","refs/heads/main"); g("repack","-adq"); g("commit-graph","write","--reachable")
g("checkout","-q","-f","feature")
r=subprocess.run(["git","merge","--no-commit","--no-ff","main"],cwd=out,capture_output=True,text=True)
unmerged=[x for x in g("diff","--name-only","--diff-filter=U").split("\n") if x]
shutil.copytree(out,out+"-conflicted",symlinks=True)
import re
for f in unmerged:
    s=open(f"{out}/{f}").read()
    s=re.sub(r"<<<<<<< [^\n]*\n(.*?)=======\n.*?>>>>>>> [^\n]*\n",r"\1",s,flags=re.S); open(f"{out}/{f}","w").write(s)
g("add","-A")
shutil.copytree(out,out+"-inprogress",symlinks=True)
g("commit","-qm","Merge main into feature")
print("unmerged",len(unmerged),"changed vs HEAD in merge",len(g("diff","--name-only","HEAD^1","HEAD").split()),"commits",g("rev-list","--count","HEAD").strip(), "own",len(allown))
