"""Unit tests for the signed-upgrade harness; no device or actual release APK."""
import argparse
from pathlib import Path
import plistlib
import socket
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from check_fireos_release import ROOT, expected, load_plan
from test_legacy_upgrade import PORT, emulator_serial, rtsp_info, run


class FakeAdb:
    def __init__(self):
        self.calls=[]
        self.sdk="22"
        self.qemu="1"
        self.existing=""
        self.version=None
        self.old_version=42
        self.new_version=48
        self.uid=10042
        self.first_install="2026-12-26 10:00:00"
        self.reset_uid=False
        self.replace_fails=False

    def __call__(self,*command,timeout=60):
        self.calls.append(command)
        properties={"ro.kernel.qemu":self.qemu,"ro.build.version.sdk":self.sdk,
                    "ro.product.cpu.abilist":"armeabi-v7a","ro.product.cpu.abi":"armeabi-v7a"}
        if command[:2]==("shell","getprop"):
            return properties[command[2]]+"\n"
        if command==("shell","pm","list","packages"):
            return self.existing
        if command[0]=="install":
            if "-r" in command:
                if self.replace_fails:return "Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]\n"
                self.version=self.new_version
                if self.reset_uid:self.uid+=1
            else:self.version=self.old_version
            return "Success\n"
        if command[:3]==("shell","dumpsys","package"):
            return f"  userId={self.uid}\n  versionCode={self.version} targetSdk=37\n  primaryCpuAbi=armeabi-v7a\n  firstInstallTime={self.first_install}\n"
        if command[:3]==("shell","am","start"):return "Status: ok\n"
        if command[:3]==("shell","am","broadcast"):return "Broadcast completed: result=-1\n"
        if command[:3]==("shell","am","force-stop") or command[:2]==("shell","input"):return ""
        if command[:2]==("forward","tcp:0"):return "45000\n"
        if command[:2]==("forward","--remove"):return ""
        if command[0]=="uninstall":return "Success\n"
        raise AssertionError("Unexpected ADB command: "+str(command))


class UpgradeRunnerTest(unittest.TestCase):
    def setUp(self):
        folder=TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        root=Path(folder.name)
        old,new=root/"published.apk",root/"candidate.apk"
        old.write_bytes(b"mock published bytes");new.write_bytes(b"mock candidate bytes")
        plan_path=ROOT/"gradle/fireos-release.properties"
        plan=load_plan(plan_path)
        self.args=argparse.Namespace(serial="emulator-5554",adb_server_port=5037,abi="armeabi-v7a",
            edition="legacy.general",plan=plan_path,previous_apk=old,candidate_apk=new,aapt="aapt",apksigner_jar=Path("apksigner.jar"))
        metadata={old:dict(expected(plan,"compat.general"),versionCode=42),new:expected(plan,"legacy.general")}
        for target,value in (
            ("check_legacy_release.read_apk",lambda path,_:metadata[path]),
            ("check_legacy_release.signer_fingerprint",lambda *_:"a"*64),
            ("check_legacy_release.receiver_abis",lambda *_:{"armeabi-v7a","x86"}),
            ("test_legacy_upgrade.receiver_abis",lambda *_:{"armeabi-v7a"}),
            ("test_legacy_upgrade.wait_for_identity",lambda port,name:dict(name=name,port=PORT,native_rtsp="pass")),
            ("test_legacy_upgrade.wait_for_stopped",lambda *_:None),
        ):
            mock=patch(target,side_effect=value)
            mock.start()
            self.addCleanup(mock.stop)
        self.adb=FakeAdb()
        self.adb.new_version=metadata[new]["versionCode"]
        self.report={"status":"failed"}

    def test_replace_preserves_package_and_receiver_without_data_clear(self):
        run(self.args,self.report,self.adb)
        self.assertEqual("pass",self.report["status"])
        self.assertEqual("uninstalled",self.report["cleanup"])
        self.assertEqual(self.report["previous_rtsp"],self.report["legacy_rtsp"])
        self.assertEqual(["server_name","server_port"],self.report["preferences_preserved"])
        installs=[cmd for cmd in self.adb.calls if cmd[0]=="install"]
        self.assertEqual(2,len(installs))
        self.assertNotIn("-r",installs[0])
        self.assertIn("-r",installs[1])
        self.assertTrue(all("-d" not in cmd and "-k" not in cmd for cmd in installs))
        deletes=[index for index,cmd in enumerate(self.adb.calls) if cmd[0]=="uninstall"]
        self.assertEqual([len(self.adb.calls)-1],deletes)
        self.assertFalse(any(cmd[:3]==("shell","pm","clear") for cmd in self.adb.calls))

    def test_refuses_non_emulator_or_wrong_api_before_install(self):
        for serial,sdk,qemu in (("physical-device","22","1"),("emulator-5554","17","1"),("emulator-5554","22","0")):
            with self.subTest(serial=serial,sdk=sdk,qemu=qemu):
                self.args.serial=serial;self.adb.sdk=sdk;self.adb.qemu=qemu;self.adb.calls.clear()
                with self.assertRaisesRegex(ValueError,"isolated"):
                    run(self.args,self.report,self.adb)
                self.assertFalse(any(cmd[0] in ("install","uninstall") for cmd in self.adb.calls))

    def test_refuses_existing_store_package_in_either_listing(self):
        self.adb.existing="package:com.buzincast.tv.deat\n"
        with self.assertRaisesRegex(ValueError,"already installed"):
            run(self.args,self.report,self.adb)
        self.assertFalse(any(cmd[0] in ("install","uninstall") for cmd in self.adb.calls))

    def test_refuses_no_common_abi_before_install(self):
        with patch("test_legacy_upgrade.receiver_abis",return_value={"x86"}):
            with self.assertRaisesRegex(ValueError,"do not share"):
                run(self.args,self.report,self.adb)
        self.assertFalse(any(cmd[0]=="install" for cmd in self.adb.calls))

    def test_failed_replace_cleans_only_its_test_install(self):
        self.adb.replace_fails=True
        with self.assertRaisesRegex(AssertionError,"In-place legacy update failed"):
            run(self.args,self.report,self.adb)
        self.assertEqual("uninstalled",self.report["cleanup"])
        self.assertNotIn("preferences_preserved",self.report)

    def test_changed_installed_uid_is_not_an_upgrade_pass(self):
        self.adb.reset_uid=True
        with self.assertRaisesRegex(AssertionError,"did not retain"):
            run(self.args,self.report,self.adb)
        self.assertEqual("uninstalled",self.report["cleanup"])
        self.assertNotIn("preferences_preserved",self.report)

    def test_serial_must_address_local_emulator_console_range(self):
        for serial in ("emulator-5554","127.0.0.1:5555","emulator-5682","127.0.0.1:5683"):
            self.assertTrue(emulator_serial(serial))
        for serial in ("emulator-5555","127.0.0.1:5554","emulator-5684","192.0.2.1:5555","device"):
            self.assertFalse(emulator_serial(serial))


class RtspInfoTest(unittest.TestCase):
    def response(self,payload,sequence="1",length=None):
        return (f"RTSP/1.0 200 OK\r\nCSeq: {sequence}\r\nContent-Length: {len(payload) if length is None else length}\r\n\r\n".encode()+payload)

    def exchange(self,response):
        client,server=socket.socketpair()
        with client,server:
            server.sendall(response);server.shutdown(socket.SHUT_WR)
            with patch("test_legacy_upgrade.socket.create_connection",return_value=client):
                result=rtsp_info(45000)
            self.assertTrue(server.recv(1024).startswith(b"GET /info RTSP/1.0"))
            return result

    def test_reads_real_plist_identity(self):
        name="BuzinUpgrade-abcdef123456"
        self.assertEqual(name,self.exchange(self.response(plistlib.dumps({"name":name})))["name"])

    def test_rejects_wrong_sequence_and_truncated_body(self):
        body=plistlib.dumps({"name":"example"})
        with self.assertRaisesRegex(ValueError,"sequence"):
            self.exchange(self.response(body,sequence="2"))
        with self.assertRaisesRegex(ValueError,"Truncated"):
            self.exchange(self.response(body,length=len(body)+1))

    def test_empty_response_is_not_receiver_ready(self):
        with self.assertRaises(ConnectionError):
            self.exchange(b"")


if __name__=="__main__":
    unittest.main()
