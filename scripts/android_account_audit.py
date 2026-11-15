"""Read-only host exit observations; never signal a process selected by name."""
import os,json,subprocess
from pathlib import Path
import psutil

def secure_system_process(pid):
    """psutil can expose the VBS Secure System process with an empty name.

    Do not whitelist a numeric PID: resolve that exact entry through Windows
    CIM and require the kernel-only metadata. Unknown/inaccessible stays failed.
    """
    if os.name!='nt' or type(pid) is not int or pid<=0:return False
    shell=Path(os.environ['SystemRoot'])/'System32/WindowsPowerShell/v1.0/powershell.exe'
    command=('$p = Get-CimInstance Win32_Process -Filter "ProcessId = '+str(pid)+'"; '
             '@{ProcessId=$p.ProcessId; Name=$p.Name; ParentProcessId=$p.ParentProcessId; '
             'SessionId=$p.SessionId; HasExecutable=[bool]$p.ExecutablePath} | ConvertTo-Json -Compress')
    result=subprocess.run([str(shell),'-NoProfile','-NonInteractive','-Command',command],capture_output=True,
                          text=True,encoding='utf-8',timeout=10,creationflags=subprocess.CREATE_NO_WINDOW)
    if result.returncode:return False
    data=json.loads(result.stdout)
    return data.get('ProcessId')==pid and data.get('Name')=='Secure System' and data.get('ParentProcessId')==4 and data.get('SessionId')==0 and data.get('HasExecutable') is False

def exit_observation(ports=(5554,5555),processes=None):
    remaining=[];errors=[];open_ports=[];kernel=[]
    if processes is None:processes=psutil.process_iter(['pid','name','create_time'])
    try:
        for process in processes:
            info=process.info;name=info.get('name')
            if not name:
                try:name=process.name()
                except psutil.NoSuchProcess:continue
                except psutil.AccessDenied:errors.append('AccessDenied');continue
                if not name:
                    try:
                        if process.is_running() and secure_system_process(info['pid']):
                            kernel.append(dict(pid=info['pid'],kind='Windows VBS Secure System; CIM verified'));continue
                    except (OSError,ValueError,subprocess.SubprocessError):pass
                    errors.append('UnresolvedProcessName');continue
            name=name.lower()
            if name.startswith(('emulator','qemu-system-')):
                remaining.append(dict(pid=info['pid'],name=name,created=info.get('create_time')))
    except (psutil.AccessDenied,psutil.NoSuchProcess) as error:errors.append(type(error).__name__)
    try:
        # A dropped SYN/timeout cannot prove absence. Query visible OS listeners
        # instead; any family/address on a dedicated port rejects isolation.
        open_ports=sorted({c.laddr.port for c in psutil.net_connections(kind='tcp') if c.status==psutil.CONN_LISTEN and c.laddr.port in ports}) if ports else []
    except (psutil.AccessDenied,OSError) as error:errors.append(type(error).__name__)
    return dict(passed=not remaining and not errors and not open_ports,remaining=remaining,errors=errors,openPorts=open_ports,kernelProcessExceptions=kernel,
                scope='Read-only visible host emulator/qemu names and OS TCP listeners; no name-based termination or kernel containment claim')
