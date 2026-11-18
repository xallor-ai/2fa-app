"""Exact-pair ADB reverse ownership, shared without widening private-file access."""


class ReverseLease:
    def __init__(self, text):
        self.text = text
        self.owned = {}
        # A failed create may have reached adbd before its reply was lost.
        # Observe these sources on close, but never adopt or remove a peer.
        self.uncertain = {}

    def rows(self, source):
        return [row.split()[-2:] for row in self.text('reverse', '--list').splitlines()
                if source in row.split()]

    def ensure(self, device_port, host_port):
        if not all(type(p) is int and 1 <= p <= 65535 for p in (device_port, host_port)):
            raise ValueError('Invalid reverse ports')
        source, target = f'tcp:{device_port}', f'tcp:{host_port}'
        if source in self.uncertain:
            raise RuntimeError('Reverse acquisition is uncertain')
        rows = self.rows(source)
        if rows:
            if self.owned.get(source) != target or rows != [[source, target]]:
                raise RuntimeError('Unowned reverse mapping')
            return
        self.uncertain[source] = target
        self.text('reverse', '--no-rebind', source, target)
        if self.rows(source) != [[source, target]]:
            raise RuntimeError('Reverse mapping was not acquired exactly')
        self.owned[source] = target
        del self.uncertain[source]

    def close(self, device_port=None):
        if device_port is not None and (type(device_port) is not int or not 1 <= device_port <= 65535):
            raise ValueError('Invalid reverse port')
        source_filter = None if device_port is None else f'tcp:{device_port}'
        errors = []
        for source in list(self.uncertain):
            if source_filter is not None and source != source_filter:continue
            try:
                if self.rows(source):
                    raise RuntimeError('Uncertain reverse mapping remains')
                del self.uncertain[source]
            except Exception as error:
                errors.append(type(error).__name__)
        for source, target in list(self.owned.items()):
            if source_filter is not None and source != source_filter:continue
            try:
                rows = self.rows(source)
                if rows:
                    if rows != [[source, target]]:
                        raise RuntimeError('Reverse mapping ownership changed')
                    self.text('reverse', '--remove', source)
                if self.rows(source):
                    raise RuntimeError('Reverse mapping remains')
                del self.owned[source]
            except Exception as error:
                errors.append(type(error).__name__)
        if errors:
            raise RuntimeError('Owned reverse cleanup incomplete')
