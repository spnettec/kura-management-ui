#!/usr/bin/env python3
# SPDX-License-Identifier: EPL-2.0
"""Run only inside a new disposable Linux container, without Kura or any key."""
import os
from pathlib import Path
import pwd
import shutil
import subprocess
import unittest


class InstallerCodeOwnershipTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        assert os.geteuid() == 0 and Path('/.dockerenv').exists()
        assert not Path('/etc/kura').exists() and not Path('/var/lib/kura-key-service').exists()
        assert not Path('/opt/eclipse').exists(), 'Never adopt an installed gateway'
        subprocess.run(['useradd', '--system', 'kurad'], check=True)
        cls.account = pwd.getpwnam('kurad')

    def setUp(self):
        self.framework = Path('/opt/eclipse/kura/framework')
        self.framework.mkdir(parents=True, mode=0o755)
        self.registry = self.framework / 'sibling-install-order'
        self.target = Path('/tmp/registry-preservation-probe')
        self.target.write_bytes(b'opaque fixture bytes, no key material\x00')
        self.original = self.target.read_bytes()

    def tearDown(self):
        shutil.rmtree('/opt/eclipse')
        self.target.unlink()

    def install(self):
        return subprocess.run(['bash', '/installer.sh', 'install', '/opt/eclipse', 'kura'], capture_output=True)

    def test_fresh_code_registry_is_root_owned_and_readable(self):
        self.assertEqual(0, self.install().returncode)
        self.assertEqual(b'management-ui\n', self.registry.read_bytes())
        self.assertEqual((0, 0, 0o644), (self.registry.stat().st_uid, self.registry.stat().st_gid, self.registry.stat().st_mode & 0o777))

    def test_legacy_registry_order_and_single_registration_survive(self):
        self.registry.write_text('cloud\nmanagement-ui\nnetworking\n')
        os.chown(self.registry, self.account.pw_uid, self.account.pw_gid)
        self.registry.chmod(0o664)
        self.assertEqual(0, self.install().returncode)
        self.assertEqual('cloud\nmanagement-ui\nnetworking\n', self.registry.read_text())
        self.assertEqual(0, self.registry.stat().st_uid)
        self.assertEqual(0o644, self.registry.stat().st_mode & 0o777)

    def test_registry_symlink_is_refused_without_touching_target(self):
        self.registry.symlink_to(self.target)
        self.assertNotEqual(0, self.install().returncode)
        self.assertEqual(self.original, self.target.read_bytes())

    def test_registry_hardlink_is_refused_without_touching_target(self):
        os.link(self.target, self.registry)
        self.assertNotEqual(0, self.install().returncode)
        self.assertEqual(self.original, self.target.read_bytes())

    def test_daemon_owned_framework_is_refused(self):
        os.chown(self.framework, self.account.pw_uid, self.account.pw_gid)
        self.assertNotEqual(0, self.install().returncode)
        self.assertFalse(self.registry.exists())

    def test_group_writable_framework_is_refused(self):
        self.framework.chmod(0o775)
        self.assertNotEqual(0, self.install().returncode)
        self.assertFalse(self.registry.exists())

    def test_postinst_propagates_failed_pipeline(self):
        destination = Path('/opt/eclipse/kura/libexec/addons/management-ui')
        destination.mkdir(parents=True)
        shutil.copyfile('/installer.sh', destination / 'kura_management_ui_install.sh')
        shutil.copyfile('/sibling_registry.sh', destination / 'sibling_registry.sh')
        self.registry.symlink_to(self.target)
        result = subprocess.run(['bash', '/postinst', 'configure'], capture_output=True)
        self.assertNotEqual(0, result.returncode)
        self.assertIn(b'addon installation failed', result.stdout)
        self.assertEqual(self.original, self.target.read_bytes())


if __name__ == '__main__':
    unittest.main()
