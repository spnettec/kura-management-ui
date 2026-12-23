#!/usr/bin/env python3
# SPDX-License-Identifier: EPL-2.0
"""Exercise the UI package metadata checks without installing a package."""
import tarfile
import unittest

from verify_console_deb import verify_jar_entry


class JarEntryTests(unittest.TestCase):
    def setUp(self):
        self.entry = tarfile.TarInfo('./opt/eclipse/kura/siblings/management-ui/6s/org.eclipse.kura.web.react.jar')
        self.entry.uid = self.entry.gid = 0
        self.entry.uname = self.entry.gname = 'root'
        self.entry.mode = 0o644

    def test_numeric_root_with_or_without_names(self):
        verify_jar_entry(self.entry)
        self.entry.uname = self.entry.gname = ''
        verify_jar_entry(self.entry)

    def test_owner_names_and_ids_must_agree(self):
        for field, value in (('uid', 1), ('gid', 1), ('uname', 'kurad'), ('gname', 'kurad')):
            with self.subTest(field=field):
                original = getattr(self.entry, field)
                setattr(self.entry, field, value)
                with self.assertRaisesRegex(ValueError, 'root:root'):
                    verify_jar_entry(self.entry)
                setattr(self.entry, field, original)

    def test_mode_includes_special_bits(self):
        for mode in (0o664, 0o755, 0o4644):
            with self.subTest(mode=oct(mode)), self.assertRaisesRegex(ValueError, '0644'):
                self.entry.mode = mode
                verify_jar_entry(self.entry)

    def test_only_regular_jars_directly_under_the_start_level(self):
        with self.assertRaisesRegex(ValueError, 'directory'):
            verify_jar_entry(tarfile.TarInfo(self.entry.name.replace('/6s/', '/6s/other/')))
        for kind in (tarfile.SYMTYPE, tarfile.LNKTYPE, tarfile.DIRTYPE):
            with self.subTest(kind=kind), self.assertRaisesRegex(ValueError, 'regular JAR'):
                self.entry.type = kind
                verify_jar_entry(self.entry)


if __name__ == '__main__':
    unittest.main()
