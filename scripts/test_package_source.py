"""Test JAR provenance in a synthetic checkout, without Maven or a network."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


class PackageSourceTest(unittest.TestCase):
    def test_clean_commit_is_embedded_and_dirty_or_changed_source_is_refused(self):
        with tempfile.TemporaryDirectory(prefix='pcie-package-') as directory:
            root = Path(directory)
            scripts = root / 'scripts'
            scripts.mkdir()
            script = scripts / 'package-source.py'
            shutil.copyfile(Path(__file__).with_name(script.name), script)
            subprocess.run(['git', 'init', str(root)], check=True, capture_output=True)
            (root / '.gitignore').write_text('target/\n')
            subprocess.run(['git', '-C', str(root), 'add', '.'], check=True, capture_output=True)

            def git(*args):
                return subprocess.check_output(['git', '-C', str(root), *args], text=True).strip()

            def commit():
                git('-c', 'user.name=Fixture', '-c', 'user.email=fixture@example.invalid', 'commit', '-m', 'fixture')
                return git('rev-parse', 'HEAD')

            output = root / 'target'
            classes = output / 'classes'
            metadata = classes / 'META-INF/build-info.properties'
            metadata.parent.mkdir(parents=True)
            metadata.write_text('build.version=1.0.0\nbuild.sourceCommit=unknown\n')

            def run(action, expected='unknown'):
                return subprocess.run(
                    ['python3', str(script), action, str(output), str(classes), expected],
                    capture_output=True, text=True,
                )

            first = commit()
            self.assertEqual(run('capture').returncode, 0)
            self.assertEqual(run('require', first).returncode, 0)
            self.assertIn(f'build.sourceCommit={first}', metadata.read_text())
            self.assertIn('requested Git commit', run('require', 'a' * 40).stderr)

            (root / 'untracked').write_text('changed')
            self.assertIn('clean Git worktree', run('require').stderr)
            git('add', 'untracked')
            self.assertIn('clean Git worktree', run('require').stderr)
            second = commit()
            self.assertIn('clean Git worktree', run('require').stderr)
            self.assertEqual(run('capture').returncode, 0)
            self.assertEqual(run('require').returncode, 0)
            self.assertIn(f'build.sourceCommit={second}', metadata.read_text())


if __name__ == '__main__':
    unittest.main()
