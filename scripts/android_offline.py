"""Radio isolation for a dedicated emulator; ADB stays on the host transport.

Record before/after state and restore all controls even when a command fails.
This verifies no active default network at each checkpoint, not packet capture.
"""
import json
import re
import time


class OfflineNetwork:
    def __init__(self, device, output):
        self.device, self.output = device, output
        self.original = None
        self.report = {}

    def snapshot(self, name):
        airplane = self.device('shell', 'cmd', 'connectivity', 'airplane-mode').strip()
        wifi = self.device('shell', 'settings', 'get', 'global', 'wifi_on').strip()
        mobile = self.device('shell', 'settings', 'get', 'global', 'mobile_data').strip()
        connectivity = self.device('shell', 'dumpsys', 'connectivity')
        (self.output / f'network-{name}.log').write_text(connectivity, encoding='utf-8')
        match = re.search(r'^\s*Active default network:\s*(\S+)\s*$', connectivity, re.M)
        if airplane not in ('enabled', 'disabled') or wifi not in ('0', '1') or mobile not in ('0', '1') or not match:
            raise RuntimeError('Unsupported network state; inspect network diagnostic')
        return dict(airplane=airplane, wifi=wifi, mobile=mobile, defaultNetwork=match[1])

    def save(self):
        (self.output / 'offline-network.json').write_text(json.dumps(self.report, indent=2)+'\n', encoding='utf-8')

    def disable(self):
        self.original = self.snapshot('before')
        self.report['before'] = self.original
        self.save()
        self.device('shell', 'cmd', 'connectivity', 'airplane-mode', 'enable')
        self.device('shell', 'svc', 'wifi', 'disable')
        self.device('shell', 'svc', 'data', 'disable')
        self.check('isolated')

    def check(self, name):
        deadline = time.monotonic()+20
        while True:
            value = self.snapshot(name)
            if value == dict(airplane='enabled', wifi='0', mobile='0', defaultNetwork='none'):
                self.report[name] = value
                self.save()
                return
            if time.monotonic() >= deadline:
                raise RuntimeError('Offline checkpoint failed: active network or radios remain enabled')
            time.sleep(.5)

    def restore(self):
        if self.original is None:
            return
        original = self.original
        controls = [
            ('cmd', 'connectivity', 'airplane-mode', 'enable' if original['airplane']=='enabled' else 'disable'),
            ('svc', 'wifi', 'enable' if original['wifi']=='1' else 'disable'),
            ('svc', 'data', 'enable' if original['mobile']=='1' else 'disable'),
        ]
        errors = []
        for command in controls:
            try:
                self.device('shell', *command)
            except Exception as error:
                errors.append(type(error).__name__)
        # Restore controls, not a particular DHCP lease or network ID.
        deadline = time.monotonic()+20
        while True:
            try:
                value = self.snapshot('restored')
                self.report['restored'] = value
                restored = all(value[k] == original[k] for k in ('airplane','wifi','mobile'))
            except Exception as error:
                errors.append(type(error).__name__)
                restored = False
                break
            if restored or time.monotonic() >= deadline:
                break
            time.sleep(.5)
        self.report['restoreErrors'] = errors
        self.report['controlsRestored'] = restored and not errors
        self.save()
        if not self.report['controlsRestored']:
            raise RuntimeError('Could not verify all emulator radio controls restored')
