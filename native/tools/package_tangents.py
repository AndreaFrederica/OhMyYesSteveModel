"""Stage the native MikkTSpace JNI binary alongside pinned source provenance."""
import hashlib
import json
import platform
import shutil
import zipfile
from pathlib import Path

root = Path(__file__).resolve().parents[1]
system = {'Windows': 'windows', 'Linux': 'linux', 'Darwin': 'macos'}[platform.system()]
arch = {'amd64': 'x64', 'x86_64': 'x64', 'aarch64': 'arm64', 'arm64': 'arm64'}[platform.machine().lower()]
target = f'{system}-{arch}'
name = {'windows': 'ysmlib_tangents.dll', 'linux': 'libysmlib_tangents.so', 'macos': 'libysmlib_tangents.dylib'}[system]
source = root / 'mikktspace'
dest = root / 'build' / 'tangents-dist' / target
dest.mkdir(parents=True, exist_ok=True)
shutil.copyfile(root / 'build' / name, dest / name)
pin = json.loads((source / 'sources.json').read_text())

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

for filename, expected in pin['files'].items():
    if sha(source / filename) != expected:
        raise RuntimeError('Modified pinned MikkTSpace source: ' + filename)

archive = dest / 'tangents-sources.zip'
with zipfile.ZipFile(archive, 'w', zipfile.ZIP_DEFLATED) as output:
    for filename in (*pin['files'], 'sources.json', 'tangent_bridge.c'):
        output.write(source / filename, 'mikktspace/' + filename)
    output.write(root.parent / 'LICENSE', 'LICENSE')

(dest / 'provenance.json').write_text(json.dumps({
    'abi': 1, 'platform': target, 'mikkRevision': pin['revision'],
    'files': {path.name: sha(path) for path in (dest / name, archive)},
}, indent=2) + '\n', encoding='utf-8')
