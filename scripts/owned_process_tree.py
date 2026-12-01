"""Birth-time guarded cleanup of a spawned process and observed descendants.

This is not a kernel job/container: an unobserved, already-reparented descendant
cannot be claimed as owned. Emulator callers require a descendant observation.
No process names, global servers or unrelated peers are termination targets.
"""
from dataclasses import dataclass,asdict
import time
import psutil

@dataclass(frozen=True)
class ProcessIdentity:
    pid:int
    created:float

def checked_process(identity):
    process=psutil.Process(identity.pid)
    if process.create_time()!=identity.created:raise ValueError('Process identity changed')
    return process

class OwnedProcessTree:
    def __init__(self,process,require_descendant=False):
        self.process=process;self.pid=process.pid;self.require_descendant=require_descendant
        self.identities={};self.discovery_errors=[];self.root=None
        try:
            # Popen retains the original child/Windows handle. Never rediscover
            # a root by PID after that child has been reaped. Check both sides
            # of acquiring psutil's cached identity, before any root is owned.
            if process.poll() is not None:return
            root=psutil.Process(process.pid);value=ProcessIdentity(root.pid,root.create_time())
            if process.poll() is not None or not root.is_running():return
            self.root=value;self.identities[root.pid]=value
        except psutil.NoSuchProcess:
            # A launcher that exited before ownership was observed is not proof
            # that it never spawned anything. require_descendant stays unsatisfied.
            pass
        self.capture()
    def capture(self):
        pending=list(self.identities.values());visited=set()
        while pending:
            identity=pending.pop(0)
            if identity in visited:continue
            visited.add(identity)
            try:
                parent=checked_process(identity)
                if parent.status()==psutil.STATUS_ZOMBIE:continue
                # Recursive children() can use a stale PID-to-parent snapshot.
                # Validate each direct edge and both cached identities before
                # registration; a reparented child is not first-time ownership.
                for child in parent.children(recursive=False):
                    if not child.is_running() or child.ppid()!=identity.pid:continue
                    created=child.create_time()
                    if not parent.is_running() or not child.is_running() or child.ppid()!=identity.pid:continue
                    checked_process(identity)
                    if self.root is not None and created<self.root.created:raise ValueError('Invalid descendant identity')
                    prior=self.identities.get(child.pid)
                    value=ProcessIdentity(child.pid,created)
                    if prior is not None and prior!=value:raise ValueError('Observed PID identity changed')
                    self.identities[child.pid]=value
                    pending.append(value)
            except psutil.NoSuchProcess:pass
            except (psutil.AccessDenied,ValueError) as error:
                kind=type(error).__name__
                if kind not in self.discovery_errors:self.discovery_errors.append(kind)
    def poll(self):
        self.capture();return self.process.poll()
    def wait(self,timeout=None):
        self.capture();return self.process.wait(timeout=timeout)
    def _active(self,identity):
        try:
            process=checked_process(identity)
            return process.is_running() and process.status()!=psutil.STATUS_ZOMBIE
        except psutil.NoSuchProcess:return False
    def _await(self,seconds):
        deadline=time.monotonic()+seconds
        while time.monotonic()<deadline:
            # Shutdown itself can spawn helpers. Capture while their verified
            # parent still lives, rather than rediscovering orphan PIDs later.
            self.capture()
            self.process.poll()
            if not any(self._active(x) for x in self.identities.values()):return
            time.sleep(min(.05,max(0,deadline-time.monotonic())))
    def close(self,grace_seconds=3,kill_seconds=3):
        if grace_seconds<0 or kill_seconds<0:raise ValueError('Invalid shutdown bounds')
        self.capture();errors=list(self.discovery_errors)
        for method in ('terminate','kill'):
            self.capture()
            ordered=list(self.identities.values())
            if self.root is not None:ordered=[x for x in ordered if x!=self.root]+[self.root]
            for identity in ordered:
                try:
                    if self._active(identity):getattr(checked_process(identity),method)()
                except psutil.NoSuchProcess:pass
                except (psutil.AccessDenied,ValueError) as error:errors.append(type(error).__name__)
            try:self._await(grace_seconds if method=='terminate' else kill_seconds)
            except (psutil.AccessDenied,ValueError) as error:errors.append(type(error).__name__)
        ordered=list(self.identities.values())
        errors.extend(x for x in self.discovery_errors if x not in errors)
        remaining=[]
        for identity in ordered:
            try:
                if self._active(identity):remaining.append(identity.pid)
            except (psutil.AccessDenied,ValueError) as error:errors.append(type(error).__name__)
        descendant=any(x.pid!=self.pid for x in ordered)
        return dict(stopped=self.root is not None and not remaining and not errors and (descendant or not self.require_descendant),
                    descendantObserved=descendant,remaining=remaining,errors=errors,
                    tracked=[asdict(x) for x in ordered],scope='Spawned root and birth-time verified observed descendants only')
