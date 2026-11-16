"""Failure-only read-only metadata. Never save raw activity dumps, editors or images."""
import re,json,time

def summarize_system(source):
    proof=dict(bootCompleted=source.get('boot','').strip()=='1',memoryKiB={},productProcesses=[],
        productResumedAtObservation=bool(re.search(r'(?m)^\s*mResumedActivity:[^\r\n]*\bcom\.xallor\.app/\.MainActivity\b',source.get('activities',''))),
        scope='Post-failure metadata at observation time; not a causal diagnosis or launch retry',changesAcceptanceResult=False,rawSystemTextRecorded=False)
    for name,value in re.findall(r'(?m)^(MemTotal|MemFree|MemAvailable|Cached):\s*([0-9]+) kB\s*$',source.get('memory','')):proof['memoryKiB'][name]=int(value)
    uptime=source.get('uptime','').split()
    if len(uptime)==2 and all(re.fullmatch(r'[0-9]+(?:\.[0-9]+)?',x) for x in uptime):proof['uptimeSeconds']=float(uptime[0])
    load=source.get('load','').split()
    if len(load)>=3 and all(re.fullmatch(r'[0-9]+(?:\.[0-9]+)?',x) for x in load[:3]):proof['loadAverages']=[float(x) for x in load[:3]]
    for match in re.finditer(r'(?m)^\s*([0-9]+)\s+([0-9]+)\s+([A-Z<>+Nsl]+)\s+([0-9]+)\s+com\.xallor\.app\s*$',source.get('processes','')):
        proof['productProcesses'].append(dict(pid=int(match[1]),parentPid=int(match[2]),state=match[3],rssKiB=int(match[4])))
    return proof

def collect_launch_failure(device,output):
    started=time.monotonic();source={};errors=[]
    queries={'boot':('shell','getprop','sys.boot_completed'),'uptime':('shell','cat','/proc/uptime'),
        'memory':('shell','cat','/proc/meminfo'),'load':('shell','cat','/proc/loadavg'),
        'processes':('shell','ps','-A','-o','PID,PPID,STAT,RSS,NAME'),'activities':('shell','dumpsys','activity','activities')}
    for name,query in queries.items():
        try:
            raw=device.call(*query,timeout=5)
            if not isinstance(raw,str) or len(raw)>2*1024*1024:raise ValueError('Diagnostic input exceeds bound')
            source[name]=raw
        except Exception as error:errors.append(dict(field=name,failureType=type(error).__name__))
    proof=summarize_system(source);proof.update(errors=errors,elapsedSeconds=round(time.monotonic()-started,3))
    output.write_text(json.dumps(proof,indent=2)+'\n',encoding='utf-8')
