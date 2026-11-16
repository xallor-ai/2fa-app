"""Redacted crash-buffer summary for independent driver failures only."""
import re

def summarize_crash(raw):
    if not isinstance(raw,str) or len(raw)>1024*1024:raise ValueError('Crash buffer exceeds bound')
    process=re.search(r'(?m)^Process:\s*([^,\r\n]+)',raw)
    driver=bool(process and process.group(1)=='com.xallor.device.tests')
    exception=None;causes=[];top=None
    if driver:
        for line in raw.splitlines():
            match=re.match(r'^(?:Caused by:\s*)?([A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)*?(?:Error|Exception|AssertionError))(?::|$)',line)
            if match:
                if line.startswith('Caused by:'):causes.append(match.group(1))
                elif exception is None:exception=match.group(1)
            frame=re.search(r'\bat com\.xallor\.device\.tests\.([A-Za-z_$][\w$]*\.[A-Za-z_$][\w$]*)\(',line)
            if frame and top is None:top=frame.group(1)
    return dict(driverProcess=driver,exceptionType=exception,topDriverFrame=top,causeTypes=causes,
                rawRecorded=False,scope='Filtered crash-buffer metadata only; no causal acceptance change')
