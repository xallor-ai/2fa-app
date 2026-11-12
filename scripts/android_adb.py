"""Own one loopback ADB server for a test run; never restart the user's default server."""
import os
from pathlib import Path
import socket
import subprocess
import time


class IsolatedAdb:
    def __init__(self, adb: str, output: Path):
        self.adb, self.output = adb, output
        self.process = None
        self.log = None
        self.port = None
        self.previous = {}

    def __enter__(self):
        try:
            with socket.socket() as listener:
                listener.bind(('127.0.0.1', 0))
                self.port = listener.getsockname()[1]
            for key, value in {'ADB_SERVER_SOCKET': f'tcp:{self.port}',
                               'ANDROID_ADB_SERVER_PORT': str(self.port)}.items():
                self.previous[key] = os.environ.get(key)
                os.environ[key] = value
            self.log = (self.output / 'adb-server.log').open('w', encoding='utf-8')
            # Without -a, ADB binds loopback only. Explicit host in -L is rejected
            # by the Windows platform-tools build; tcp:PORT is the supported form.
            self.process = subprocess.Popen([self.adb, '-L', f'tcp:{self.port}', 'nodaemon', 'server'],
                stdout=self.log, stderr=subprocess.STDOUT,
                creationflags=subprocess.CREATE_NO_WINDOW if os.name == 'nt' else 0)
            deadline = time.monotonic() + 20
            while time.monotonic() < deadline:
                if self.process.poll() is not None:
                    raise RuntimeError('Isolated ADB exited; inspect adb-server.log')
                try:
                    with socket.create_connection(('127.0.0.1', self.port), timeout=1):
                        return self
                except OSError:
                    time.sleep(.2)
            raise RuntimeError('Isolated ADB did not start listening')
        except BaseException:
            self.close()
            raise

    def __exit__(self, *_):
        self.close()

    def close(self):
        try:
            if self.process is not None and self.process.poll() is None:
                self.process.terminate()
                try:
                    self.process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    self.process.kill()
                    self.process.wait(timeout=15)
        finally:
            if self.log is not None:
                self.log.close()
            for key, value in self.previous.items():
                if value is None:
                    os.environ.pop(key, None)
                else:
                    os.environ[key] = value

