#!/usr/bin/env python3
# SPDX-License-Identifier: EPL-2.0
"""Check a local build's UI variant and embedded assets before installing it."""
import argparse
import hashlib
import io
import json
from email.parser import BytesParser
from pathlib import Path, PurePosixPath
import subprocess
import tarfile
from zipfile import ZipFile

LOCAL = 'org.eclipse.kura.management.local'
REACT = 'org.eclipse.kura.web.react'
GWT = 'org.eclipse.kura.web2'
CSV = 'org.apache.commons.commons-csv'
VARIANTS = {'react': {LOCAL, REACT}, 'dual': {LOCAL, REACT, GWT, CSV}, 'web2': {LOCAL, GWT, CSV}}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def archive(deb, part):
    raw = subprocess.check_output(['ar', '-p', str(deb.resolve()), part + '.tar.gz'])
    return tarfile.open(fileobj=io.BytesIO(raw), mode='r:gz')


def verify_web(jar):
    content = {name[4:] for name in jar.namelist() if name.startswith('www/') and not name.endswith('/')}
    manifest = json.loads(jar.read('www/manifest.json'))
    require(manifest['format'] == 1 and manifest['base'] == '/console/', 'Wrong UI entry')
    require(content == set(manifest['sha256']) | {'manifest.json'} and 'index.html' in content,
            'Incomplete or stale assets in the React bundle')
    for path, expected in manifest['sha256'].items():
        require(hashlib.sha256(jar.read('www/' + path)).hexdigest() == expected, 'Corrupt asset ' + path)


def verify_jar_entry(entry):
    require(entry.isfile(), f'Expected a regular JAR file: {entry.name}')
    require(PurePosixPath(entry.name).parent == PurePosixPath('opt/eclipse/kura/siblings/management-ui/6s'),
            f'Wrong UI start level or directory: {entry.name}')
    require(entry.uid == entry.gid == 0 and entry.uname in ('', 'root') and entry.gname in ('', 'root')
            and entry.mode == 0o644,
            f'Expected root:root 0644 for {entry.name}, got '
            f'{entry.uname}({entry.uid}):{entry.gname}({entry.gid}) {entry.mode:04o}')


def verify(deb, mode):
    with archive(deb, 'control') as control:
        fields = BytesParser().parsebytes(control.extractfile('./control').read())
        require(fields['Package'] == 'kura-management-ui' and fields['Architecture'] == 'all',
                'Unexpected package or architecture')
        require(fields['Version'].endswith({'react': '.pure', 'dual': '.dual', 'web2': '-1'}[mode]),
                'Unexpected version for ' + mode)
    bundles = {}
    with archive(deb, 'data') as data:
        for entry in data:
            if mode == 'react' and entry.isfile():
                require('/kura/console/' not in entry.name, 'Unexpected Web2 skin')
            if not entry.name.endswith('.jar'):
                continue
            verify_jar_entry(entry)
            raw = data.extractfile(entry).read()
            with ZipFile(io.BytesIO(raw)) as jar:
                manifest = jar.read('META-INF/MANIFEST.MF').replace(b'\r\n ', b'')
                name = BytesParser().parsebytes(manifest)['Bundle-SymbolicName'].split(';')[0]
                require(name not in bundles, 'Duplicate bundle ' + name)
                bundles[name] = hashlib.sha256(raw).hexdigest()
                if name == REACT:
                    verify_web(jar)
                if mode == 'react':
                    require(not any(p.startswith('com/google/gwt/') or p.endswith(('.gwt.rpc', '.nocache.js'))
                                    for p in jar.namelist()), 'Unexpected GWT payload')
                if name == GWT:
                    require(any(p.endswith('.gwt.rpc') for p in jar.namelist()), 'Missing GWT policies')
    require(set(bundles) == VARIANTS[mode], f'Expected {mode}, found {sorted(bundles)}')
    return {'mode': mode, 'version': fields['Version'], 'bundles': bundles}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('deb', type=Path)
    parser.add_argument('--mode', choices=VARIANTS, default='react')
    args = parser.parse_args()
    print(json.dumps(verify(args.deb, args.mode), indent=2))
