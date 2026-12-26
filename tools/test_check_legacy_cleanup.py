import subprocess
import unittest
from unittest.mock import Mock

from test_legacy_gestures import uninstall_verified


class CleanupTest(unittest.TestCase):
    def test_confirm_absence_after_success(self):
        adb=Mock(side_effect=["Success",""])
        uninstall_verified(adb,"com.buzincast.tv.legacy.preview")
        self.assertEqual(2,adb.call_count)

    def test_timeout_after_actual_uninstall(self):
        adb=Mock(side_effect=[subprocess.TimeoutExpired("adb",90),""])
        uninstall_verified(adb,"com.buzincast.tv.legacy.preview")
        self.assertEqual(2,adb.call_count)

    def test_retry_after_timeout_and_package_still_exists(self):
        package="com.buzincast.tv.legacy.preview"
        adb=Mock(side_effect=[subprocess.TimeoutExpired("adb",90),"package:"+package,"Success",""])
        uninstall_verified(adb,package)
        self.assertEqual(4,adb.call_count)

    def test_refuse_unverified_cleanup(self):
        package="com.buzincast.tv.legacy.preview"
        adb=Mock(side_effect=["Success","package:"+package,"Success","Error: package manager offline"])
        with self.assertRaises(RuntimeError):uninstall_verified(adb,package)
        self.assertEqual(4,adb.call_count)

    def test_exact_package_absence_does_not_confuse_other_packages(self):
        package="com.buzincast.tv.legacy.preview"
        adb=Mock(side_effect=["Success","package:"+package+".test"])
        uninstall_verified(adb,package)
