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


class UiCredentialLease(TestCredentialLease):
    """Reserve an empty dedicated emulator; the test creates its PIN via Settings UI.

    Even if instrumentation fails after committing the PIN, cleanup recognizes only
    the known public credential. An unexpected credential is never cleared.
    """
    VERIFIED = 'Lock credential verified successfully'

    def __init__(self, run, pin):
        super().__init__(run, pin)
        self.armed = False

    def acquire(self):
        raise RuntimeError('UI credential lease must use prepare_ui, not shell set-pin')

    def prepare_ui(self):
        if self.original_disabled is not None:
            raise RuntimeError('UI credential preparation may only be attempted once')
        disabled = self.run('shell', 'locksettings', 'get-disabled').strip()
        if disabled not in ('true', 'false'):
            raise RuntimeError('Cannot determine original lock-screen state')
        if self.VERIFIED not in self.run('shell', 'locksettings', 'verify'):
            raise RuntimeError('UI credential setup requires an empty original credential')
        self.original_disabled = disabled
        self.armed = True

    def restore(self):
        if self.armed and not self.owned and not self.removed:
            try:
                verified = self.VERIFIED in self.run('shell', 'locksettings', 'verify', '--old', self.pin)
            except RuntimeError:
                verified = False
            if verified:
                self.owned = True
            elif self.VERIFIED in self.run('shell', 'locksettings', 'verify'):
                # Flow failed before creating a credential: no clear is needed.
                self.removed = True
            else:
                raise RuntimeError('Unexpected credential after UI setup; refusing to clear it')
        super().restore()
        if self.controls_restored:
            self.armed = False
