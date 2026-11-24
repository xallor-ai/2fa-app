"""Check local inline Markdown file links against Git's index (not ignored workstation files).

External URLs, heading anchors, fenced examples and reference-style links are outside this check.
"""
from pathlib import Path
import posixpath
import re
import subprocess
import sys
from urllib.parse import unquote, urlsplit


def main():
    root = Path(__file__).resolve().parents[1]
    data = subprocess.check_output(['git', 'ls-files', '-z'], cwd=root)
    files = set(data.decode('utf-8').split('\0')) - {''}
    dirs = {parent.as_posix() for name in files for parent in Path(name).parents}
    count = 0
    missing = []
    for name in sorted(files):
        if not name.lower().endswith('.md'):
            continue
        body = (root / name).read_text(encoding='utf-8-sig')
        body = re.sub(r'(?ms)^ {0,3}(`{3,}|~{3,})[^\n]*\n.*?^ {0,3}\1[ \t]*$', '', body)
        for match in re.finditer(r'\]\((?:<([^>\n]+)>|([^\s)]+))(?:\s+"[^"\n]*")?\)', body):
            target = urlsplit(match[1] or match[2])
            if target.scheme or target.netloc or not target.path:
                continue
            path = unquote(target.path)
            relative = posixpath.normpath(posixpath.join(posixpath.dirname(name), path))
            count += 1
            if relative not in files and relative not in dirs:
                missing.append(f'{name}: {path}')
    if missing:
        print('\n'.join(missing), file=sys.stderr)
        return 1
    print(f'{count} relative inline file/directory links resolve in the Git index.')
    return 0


if __name__ == '__main__':
    sys.exit(main())
