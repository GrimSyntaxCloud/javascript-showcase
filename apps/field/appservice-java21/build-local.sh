#!/bin/sh
set -eu
cd "$(dirname "$0")"
# The four nonoptional runtime JARs are pinned to official MongoDB Maven 5.17.0.
# Existing downloaded artifacts are checked against the release receipt.
(cd lib && shasum -a 256 -c ../dependency-checksums.txt)
mkdir -p classes/site test-classes package/lib
javac --release 21 --add-modules jdk.httpserver -cp 'lib/*' -d classes src/*.java
javac --release 21 -cp 'classes:lib/*' -d test-classes tests/WeatherCacheTest.java
cp static/* classes/site/
cp lib/*.jar package/lib/
jar --create --file package/app.jar --manifest manifest.mf -C classes .
python3 - <<'PY'
import hashlib, zipfile
from pathlib import Path
r=Path('package')
files=sorted(p for p in r.rglob('*') if p.is_file())
expected=['app.jar','lib/bson-5.17.0.jar','lib/bson-record-codec-5.17.0.jar','lib/mongodb-driver-core-5.17.0.jar','lib/mongodb-driver-sync-5.17.0.jar']
assert [str(p.relative_to(r)) for p in files]==expected
z=Path('field-appservice-java21.zip')
with zipfile.ZipFile(z,'w',compression=zipfile.ZIP_DEFLATED,compresslevel=6) as out:
 for p in files: out.write(p,str(p.relative_to(r)))
with zipfile.ZipFile(z) as f: assert f.testzip() is None
print(z,hashlib.sha256(z.read_bytes()).hexdigest())
PY
