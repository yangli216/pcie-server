#!/usr/bin/env python3
"""Record Maven's starting checkout and require the same clean source before creating a JAR."""
import json
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]


def source():
    def git(*args):
        return subprocess.check_output(['git', '-C', str(ROOT), *args], stderr=subprocess.DEVNULL)

    try:
        commit = git('rev-parse', '--verify', 'HEAD').decode().strip()
        clean = not git('status', '--porcelain=v1', '--untracked-files=all', '--ignore-submodules=none')
        if Path(git('rev-parse', '--show-toplevel').decode().strip()).resolve() == ROOT:
            return {'commit': commit, 'clean': clean}
    except (OSError, subprocess.CalledProcessError):
        pass
    return {'commit': None, 'clean': False}


def main():
    action, output, classes, expected = sys.argv[1:]
    receipt = Path(output) / 'pcie-package-source.json'
    current = source()
    if action == 'capture':
        receipt.parent.mkdir(parents=True, exist_ok=True)
        receipt.write_text(json.dumps(current) + '\n')
        return
    if action != 'require':
        raise SystemExit('Use capture or require.')
    if not receipt.is_file() or not current['clean'] or json.loads(receipt.read_text()) != current:
        raise SystemExit('JAR packaging requires the same clean Git worktree from Maven initialization.')
    if expected != 'unknown' and expected != current['commit']:
        raise SystemExit('JAR source does not match the requested Git commit.')

    metadata = Path(classes) / 'META-INF/build-info.properties'
    contents = metadata.read_text(encoding='utf-8')
    updated, count = re.subn(r'(?m)^build\.sourceCommit=.*$', 'build.sourceCommit=' + current['commit'], contents)
    if count != 1:
        raise SystemExit('JAR build-info is missing its source metadata.')
    metadata.write_text(updated, encoding='utf-8')


if __name__ == '__main__':
    main()
