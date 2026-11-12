"""Reject compiled @Test methods that JUnit cannot discover (e.g. Kotlin inferred non-Unit).

Reads class metadata only; no test-class initialization or execution. This is a discovery
shape guard, not proof that any test ran. JUnit XML remains the execution evidence.
"""
from pathlib import Path
import json
import os
import struct
import sys


class Reader:
    def __init__(self, data): self.data, self.pos = data, 0
    def read(self, count):
        value = self.data[self.pos:self.pos+count]
        if len(value) != count: raise ValueError('Truncated class metadata')
        self.pos += count
        return value
    def u1(self): return self.read(1)[0]
    def u2(self): return struct.unpack('>H', self.read(2))[0]
    def u4(self): return struct.unpack('>I', self.read(4))[0]


def methods(data):
    r = Reader(data)
    if r.u4() != 0xCAFEBABE: raise ValueError('Invalid class magic')
    r.read(4)
    pool = {}; index = 1; count = r.u2()
    widths = {3:4, 4:4, 5:8, 6:8, 7:2, 8:2, 9:4, 10:4, 11:4, 12:4, 15:3, 16:2, 17:4, 18:4, 19:2, 20:2}
    while index < count:
        tag = r.u1()
        if tag == 1: pool[index] = r.read(r.u2()).decode('utf-8', errors='replace')
        else: r.read(widths[tag])
        index += 2 if tag in (5,6) else 1
    r.read(6); r.read(2*r.u2())

    def attributes():
        return [(pool[r.u2()], r.read(r.u4())) for _ in range(r.u2())]
    def annotation(ar):
        name = pool[ar.u2()]
        for _ in range(ar.u2()): ar.u2(); element(ar)
        return name
    def element(ar):
        tag = chr(ar.u1())
        if tag == '@': annotation(ar)
        elif tag == '[':
            for _ in range(ar.u2()): element(ar)
        elif tag == 'e': ar.read(4)
        else: ar.read(2)

    for _ in range(r.u2()): r.read(6); attributes()
    result = []
    for _ in range(r.u2()):
        flags, name, descriptor = r.u2(), pool[r.u2()], pool[r.u2()]
        annotations = []
        for attr, payload in attributes():
            if attr in ('RuntimeVisibleAnnotations','RuntimeInvisibleAnnotations'):
                ar = Reader(payload)
                annotations.extend(annotation(ar) for _ in range(ar.u2()))
        result.append((flags, name, descriptor, annotations))
    return result


def extended_windows_path(absolute):
    """Use Win32 extended paths without changing host registry/path policy."""
    if absolute.startswith('\\\\?\\'):
        return absolute
    if absolute.startswith('\\\\'):
        return '\\\\?\\UNC\\' + absolute[2:]
    return '\\\\?\\' + absolute


def main():
    root = Path(__file__).resolve().parents[1]
    # Kotlin's descriptive test names produce long nested class filenames.
    # Prefix the traversal root as well as reads, so long directory components
    # are supported too. Relative diagnostic names still use the same root.
    if os.name == 'nt':
        root = Path(extended_windows_path(str(root)))
    classes = []
    for module in ('core/*', 'extension/*', 'provider/*', 'protocol', 'server'):
        classes.extend(root.glob(module+'/build/classes/kotlin/test/**/*.class'))
        classes.extend(root.glob(module+'/build/classes/java/test/**/*.class'))
    if not classes: sys.exit('No compiled JVM tests; build tests before auditing discovery.')
    failures = []; tests = 0
    recognized = {'Lorg/junit/Test;', 'Lorg/junit/jupiter/api/Test;', 'Lorg/junit/jupiter/api/RepeatedTest;',
                  'Lorg/junit/jupiter/params/ParameterizedTest;'}
    for path in sorted(classes):
        for flags, name, descriptor, annotations in methods(path.read_bytes()):
            if not recognized.intersection(annotations): continue
            tests += 1
            if not descriptor.endswith(')V') or flags & (0x0002 | 0x0008 | 0x0400) or ('Lorg/junit/Test;' in annotations and not flags & 0x0001):
                failures.append(dict(file=path.relative_to(root).as_posix(), method=name, descriptor=descriptor,
                                     reason='Test must return void and must not be private/static/abstract'))
    print(json.dumps(dict(compiledClasses=len(classes), annotatedMethods=tests, invalidMethods=failures), indent=2))
    return bool(failures)


if __name__ == '__main__': sys.exit(main())
