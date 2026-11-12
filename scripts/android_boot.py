"""Bounded observation of an already-owned emulator; never starts or replaces it."""
import subprocess
import time


def wait_for_boot(process, probe, timeout=240, clock=time.monotonic, pause=time.sleep, note=lambda _: None):
    deadline = clock() + timeout
    while clock() < deadline:
        if process.poll() is not None:
            raise RuntimeError('Emulator exited during boot')
        remaining = deadline - clock()
        if remaining <= 0:
            break
        try:
            if probe(timeout=min(10, remaining)).strip() == '1':
                return
        except subprocess.TimeoutExpired:
            note('Boot-status observation timed out; continue observing the same process')
        pause(min(2, max(0, deadline - clock())))
    raise RuntimeError('Android boot timed out')
