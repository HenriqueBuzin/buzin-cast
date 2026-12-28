"""Unit tests for the signed-upgrade harness; no device or actual release APK."""
import argparse
import json
from pathlib import Path
import plistlib
import socket
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from check_fireos_release import ROOT, expected, load_plan
from test_legacy_upgrade import (
    PORT, emulator_serial, parse_settings_response, receiver_snapshot, rtsp_info, run,
)


def native_info(name):
    return {"name":name, "deviceID":"0A:11:22:33:44:55", "pk":bytes(range(32)),
            "features":(1<<18)|(1<<19)|(1<<9),
            "displays":[{"width":1280,"height":720,"widthPixels":1280,"heightPixels":720,
                         "maxFPS":24,"overscanned":True,"refreshRate":1/24}]}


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
        self.settings={}
        self.reset_setting=None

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
                if self.reset_setting:self.settings.pop(self.reset_setting)
            else:self.version=self.old_version
            return "Success\n"
        if command[:3]==("shell","dumpsys","package"):
            return f"  userId={self.uid}\n  versionCode={self.version} targetSdk=37\n  primaryCpuAbi=armeabi-v7a\n  firstInstallTime={self.first_install}\n"
        if command[:3]==("shell","am","start"):return "Status: ok\n"
        if command[:3]==("shell","am","broadcast"):
            action=command[command.index("-a")+1]
            if action=="io.github.jqssun.airplay.SET_SETTING":
                if self.version!=self.old_version:raise AssertionError("Upgrade rewrote a preference")
                key,value=command[-4],command[-1]
                self.settings[key]=value if key=="server_name" else json.loads(value)
                return "Broadcast completed: result=-1\n"
            if action=="io.github.jqssun.airplay.LIST_SETTINGS":
                data={key:dict(value=value,default=None) for key,value in self.settings.items()}
                data["other"]={"value":"unrelated setting","default":""}
                return 'Broadcast completed: result=-1, data="'+json.dumps(data)+'"\n'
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
            ("test_legacy_upgrade.wait_for_identity",self.identity),
            ("test_legacy_upgrade.wait_for_stopped",lambda *_:None),
        ):
            mock=patch(target,side_effect=value)
            mock.start()
            self.addCleanup(mock.stop)
        self.adb=FakeAdb()
        self.adb.new_version=metadata[new]["versionCode"]
        self.report={"status":"failed"}
        self.after_change={}

    def identity(self,port,name):
        self.assertEqual(45000,port)
        info=native_info(name)
        info["_display"]={"fps":24,"overscanned":True}
        if self.adb.version==self.adb.new_version:
            info.update(self.after_change)
        return info

    def test_replace_preserves_package_and_receiver_without_data_clear(self):
        run(self.args,self.report,self.adb)
        self.assertEqual("pass",self.report["status"])
        self.assertEqual("uninstalled",self.report["cleanup"])
        self.assertEqual(self.report["previous_rtsp"],self.report["legacy_rtsp"])
        self.assertEqual(["server_name","server_port","max_fps","overscanned","alac_enabled","aac_enabled"],
                         self.report["preferences_preserved"])
        self.assertEqual(self.report["previous_settings"],self.report["legacy_settings"])
        self.assertEqual(24,self.report["legacy_settings"]["max_fps"])
        self.assertIs(True,self.report["legacy_settings"]["overscanned"])
        self.assertIs(True,self.report["legacy_settings"]["alac_enabled"])
        self.assertIs(False,self.report["legacy_settings"]["aac_enabled"])
        self.assertEqual(2,sum("io.github.jqssun.airplay.LIST_SETTINGS" in cmd for cmd in self.adb.calls))
        saved=json.dumps(self.report)
        self.assertNotIn("unrelated setting",saved)
        self.assertNotIn("0A:11:22:33:44:55",saved)
        self.assertNotIn(bytes(range(32)).hex(),saved)
        installs=[cmd for cmd in self.adb.calls if cmd[0]=="install"]
        self.assertEqual(2,len(installs))
        self.assertNotIn("-r",installs[0])
        self.assertIn("-r",installs[1])
        self.assertTrue(all("-d" not in cmd and "-k" not in cmd for cmd in installs))
        deletes=[index for index,cmd in enumerate(self.adb.calls) if cmd[0]=="uninstall"]
        self.assertEqual([len(self.adb.calls)-1],deletes)
        self.assertFalse(any(cmd[:3]==("shell","pm","clear") for cmd in self.adb.calls))

    def test_missing_stored_preference_fails_even_if_native_offer_survives(self):
        self.adb.reset_setting="alac_enabled"
        with self.assertRaisesRegex(AssertionError,"alac_enabled"):
            run(self.args,self.report,self.adb)
        self.assertEqual("uninstalled",self.report["cleanup"])
        self.assertNotIn("preferences_preserved",self.report)

    def test_native_reset_after_upgrade_fails_even_when_preferences_match(self):
        for changes in ({"features":(1<<18)|(1<<20)|(1<<21)}, {"features":None},
                        {"deviceID":"0A:11:22:33:44:56"}, {"pk":bytes(reversed(range(32)))},
                        {"_display":{"fps":30,"overscanned":True}}, {"_display":{"fps":24,"overscanned":False}}):
            with self.subTest(changes=changes):
                self.after_change=changes
                report={"status":"failed"}
                with self.assertRaises(ValueError):
                    run(self.args,report,self.adb)
                self.assertEqual("uninstalled",report["cleanup"])
                self.assertNotIn("preferences_preserved",report)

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


class ListedSettingsTest(unittest.TestCase):
    def test_android_quoted_plain_and_json_encoded_results(self):
        expected={"overscanned":{"value":True,"default":False},"server_name":{"value":'A "TV"',"default":""}}
        data=json.dumps(expected)
        for body in ('"'+data+'"',data,json.dumps(data)):
            response='Broadcasting: Intent { ... }\r\nBroadcast completed: result=-1, data='+body+'\r\n'
            self.assertEqual(expected,parse_settings_response(response))

    def test_rejects_cancelled_ambiguous_or_malformed_results(self):
        prefix='Broadcast completed: result=-1, data='
        valid=prefix+'{"key":{"value":1,"default":2}}'
        for response in (valid.replace("result=-1","result=0"),valid+"\n"+valid,
                         prefix+'{"key":{"value":1}}',prefix+'{}',prefix+'[]',prefix+'"{'):
            with self.assertRaises(ValueError):
                parse_settings_response(response)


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
        result=self.exchange(self.response(plistlib.dumps(native_info(name),fmt=plistlib.FMT_BINARY)))
        seen=receiver_snapshot(result,b'a'*32)
        self.assertEqual(name,seen["name"])
        self.assertEqual(24,seen["max_fps"])
        self.assertIs(True,seen["overscanned"])
        other=receiver_snapshot(result,b'b'*32)
        for key in ("device_id_token","public_key_token"):
            self.assertNotEqual(seen[key],other[key])
        for key,value in (("pk",bytes(32)),("pk",b"short"),("deviceID","02:00:00:00:00:00"),("deviceID",None)):
            with self.assertRaisesRegex(ValueError,"AirPlay identity"):
                receiver_snapshot(dict(result,**{key:value}),b'a'*32)

    def test_rejects_inconsistent_display_from_native_plist(self):
        for key,value in (("maxFPS",30),("maxFPS",24.0),("overscanned",1),("refreshRate",24)):
            info=native_info("example")
            info["displays"][0][key]=value
            with self.assertRaises(ValueError):
                self.exchange(self.response(plistlib.dumps(info,fmt=plistlib.FMT_BINARY)))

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
