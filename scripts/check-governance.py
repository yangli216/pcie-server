#!/usr/bin/env python3
"""Check standalone PCIE Server dependency, contract and deployment boundaries."""
import hashlib
import json
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'server/src/main/java'
PACKAGE = 'com.regionalai.floatingball.server'


def check(condition, message):
    if not condition:
        raise SystemExit(message)


def main():
    check(len((ROOT / 'AGENTS.md').read_text().splitlines()) <= 150, 'AGENTS.md exceeds 150 lines')
    manifest = json.loads((ROOT / 'scripts/contract-sha256.json').read_text())
    for name, digest in manifest.items():
        check(hashlib.sha256((ROOT / name).read_bytes()).hexdigest() == digest, f'Contract bytes changed: {name}')

    for file in SOURCE.rglob('*.java'):
        relative = file.relative_to(SOURCE)
        check(relative.parts[:4] == tuple(PACKAGE.split('.')), f'Unexpected Java package tree: {relative}')
        tokens = r"""("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*')|/\*[\s\S]*?\*/|//[^\n]*"""
        text = re.sub(tokens, lambda match: match[1] or '', file.read_text())
        namespace = '.'.join(relative.parts[:-1])
        check(re.search(r'^\s*package\s+' + re.escape(namespace) + r'\s*;', text, re.M), f'Package mismatch: {relative}')
        if set(relative.parts[:-1]).intersection({'service', 'mapper', 'entity', 'dto'}):
            controller = re.escape(PACKAGE) + r'\.modules\.[\w.]*\.controller\.'
            check(not re.search(controller, text), f'Lower layer cannot depend on a controller: {relative}')
        if 'controller' in relative.parts[:-1]:
            check('"/api/consultation/' not in text, f'Local HIS Bridge route in PCIE Server: {relative}')

    for environment, profile, port in [('testing', 'xiaoshan-test', '9090'), ('production', 'xiaoshan', '8080')]:
        result = subprocess.check_output(
            ['bash', str(ROOT / 'scripts/publish-xiaoshan.sh'), environment, '--dry-run'], text=True
        )
        for expected in (f'/data/floating-ball-server-{environment}', f'Profile     : {profile}', f'Port        : {port}'):
            check(expected in result, f'Deployment mapping changed for {environment}: {expected}')
        yaml = ROOT / f'server/src/main/resources/application-{profile}.yml'
        check(re.search(rf'(?m)^server:\s*\n  port: {port}$', yaml.read_text()), f'Wrong port in {yaml.name}')
    print('PCIE Server governance passed')


if __name__ == '__main__':
    main()
