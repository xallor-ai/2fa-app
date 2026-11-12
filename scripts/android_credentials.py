"""Own only a newly created public emulator credential; never replace an existing PIN.

Caller must establish the dedicated emulator/non-root boundary before acquire().
This controls cleanup, not authentication; the actual test uses Android's PIN UI.
"""


class TestCredentialLease:
    def __init__(self, run, pin):
        self.run, self.pin = run, pin
        self.original_disabled = None
        self.owned = False
        self.removed = False
        self.controls_restored = False

    def acquire(self):
        if self.original_disabled is not None:
            raise RuntimeError('Credential acquisition may only be attempted once')
        disabled = self.run('shell', 'locksettings', 'get-disabled').strip()
        if disabled not in ('true', 'false'):
            raise RuntimeError('Cannot determine original lock-screen state')
        self.original_disabled = disabled
        # Intentionally no --old: a device with any existing credential must refuse.
        result = self.run('shell', 'locksettings', 'set-pin', self.pin)
        if 'Pin set to' not in result:
            raise RuntimeError('Could not establish a new test PIN; existing credentials are not replaced')
        self.owned = True

    def restore(self):
        if self.owned:
            result = self.run('shell', 'locksettings', 'clear', '--old', self.pin)
            if 'Lock credential cleared' not in result:
                raise RuntimeError('Could not remove owned test PIN')
            self.owned = False
            self.removed = True
        if self.removed and not self.controls_restored:
            self.run('shell', 'locksettings', 'set-disabled', self.original_disabled)
            actual = self.run('shell', 'locksettings', 'get-disabled').strip()
            if actual != self.original_disabled:
                raise RuntimeError('Original lock-screen state was not restored')
            self.controls_restored = True
