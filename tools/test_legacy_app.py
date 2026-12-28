"""Exercise native legacy UI/RTSP on an isolated API17 or API22 emulator."""
import argparse
import datetime
import hashlib
import json
from pathlib import Path
import plistlib
import re
import socket
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
from PIL import Image
from check_fireos_release import read_apk
from legacy_ui_wait import UiHierarchyUnavailable, wait_for_labels, scroll_down
from check_about_brand import verify_about_logo
from brand_focus import NATIVE_ABOUT_TRANSMISSION, is_focus_pixel


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb',default='adb')
    parser.add_argument('--adb-server-port',type=int,default=5037,help='ADB server port; isolate concurrent emulator runs when needed.')
    parser.add_argument('--serial',required=True)
    parser.add_argument('--device-sdk',type=int,choices=(17,22),default=17,help='API17 or API22 (About/Tools/Appearance/Settings smoke only on API22).')
    parser.add_argument('--startup-timeout',type=int,default=60,help='Maximum seconds to wait for a fresh Home hierarchy after launch.')
    parser.add_argument('--aapt',help='Verify the APK preview identity before installing.')
    parser.add_argument('--apk',type=Path,required=True)
    parser.add_argument('--package',default='com.buzincast.tv.legacy.preview',choices=[
        'com.buzincast.tv.legacy.preview','com.buzincast.tv.deat.legacy.preview'])
    parser.add_argument('--locales',nargs='+',help='Omit to capture every app locale.')
    parser.add_argument('--lifecycle-checks',action='store_true',help='Check Home/Back, background opt-out and boot opt-in/out; reboots only the selected emulator twice.')
    parser.add_argument('--lifecycle-only',action='store_true',help='Run only service lifecycle/recovery checks; defaults to English, reboots only this emulator twice.')
    parser.add_argument('--about-only',action='store_true',help='Capture and verify only Home/About, saving their real accessibility tree for layout review.')
    parser.add_argument('--settings-only',action='store_true',help='Check the protected settings API, live RTSP updates and process restart on a fresh English preview.')
    parser.add_argument('--tools-only',action='store_true',help='Capture Tools and verify recording prepare/stop controls, or their absence in DE/AT. Omit --locales for every app language.')
    parser.add_argument('--appearance-only',action='store_true',help='Verify light/dark/system selection, persisted settings, live receiver continuity and both logo variants (English by default).')
    parser.add_argument('--output',type=Path,default=Path('outputs/legacy-ui-checks'))
    args=parser.parse_args()
    if args.about_only and (args.lifecycle_only or args.lifecycle_checks):parser.error('Choose About-only or lifecycle checks.')
    if args.tools_only and (args.about_only or args.lifecycle_only or args.lifecycle_checks):parser.error('Choose Tools-only or another UI scenario.')
    if args.appearance_only and (args.about_only or args.tools_only or args.lifecycle_only or args.lifecycle_checks):parser.error('Choose Appearance-only or another UI scenario.')
    if args.settings_only and (args.appearance_only or args.about_only or args.tools_only or args.lifecycle_only or args.lifecycle_checks or args.locales not in (None,['en']) or not args.aapt):
        parser.error('Settings requires --aapt, English and no other UI scenarios.')
    if args.device_sdk==22 and not (args.about_only or args.tools_only or args.appearance_only or args.settings_only):parser.error('API22 supports About-only, Tools-only, Appearance-only or Settings-only smoke in this runner.')
    if not 1<=args.startup_timeout<=300:parser.error('Startup timeout must be between 1 and 300 seconds.')
    if not 1 <= args.adb_server_port <= 65535: parser.error('Invalid ADB server port.')
    local=re.fullmatch(r'127\.0\.0\.1:(\d+)',args.serial)
    local_emulator=local and 5555<=int(local[1])<=5683 and int(local[1])%2==1
    if not re.fullmatch(r'emulator-\d+',args.serial) and not local_emulator:parser.error('Only an isolated emulator is accepted.')
    root=Path(__file__).resolve().parents[1]
    resources=root/'app/src/main/res'
    locales={'en':'values'}
    for folder in resources.glob('values-*'):
        suffix=folder.name[7:]
        if re.fullmatch(r'[a-z]{2}(-r[A-Z]{2})?',suffix): locales[suffix.replace('-r','-')]=folder.name
    wanted=args.locales or (['en'] if args.lifecycle_only or args.appearance_only or args.settings_only else sorted(locales))
    if any(locale not in locales for locale in wanted): parser.error('Unsupported app locale.')
    args.output.mkdir(parents=True,exist_ok=True)
    report={'locales':{},'scope':'Native legacy UI and receiver control, not a real sender session or physical Fire OS',
            'status':'running','scenario':'settings' if args.settings_only else 'about' if args.about_only else 'tools' if args.tools_only else 'appearance' if args.appearance_only else 'full',
            'package':args.package,'apk_sha256':hashlib.sha256(args.apk.read_bytes()).hexdigest(),
            'native_rtsp':'not_run','apk_identity':'not_checked'}
    if args.aapt:
        actual=read_apk(args.apk,args.aapt)
        if (actual['package']!=args.package or actual['minSdk']!=17 or actual['versionCode']!=1 or not actual['debuggable']):
            parser.error('Expected the matching API17 debug preview APK, not a signed store candidate.')
        report['apk_identity']='pass'
    forwards=[]

    def adb(*command):
        result=subprocess.check_output([args.adb,'-P',str(args.adb_server_port),'-s',args.serial,*map(str,command)],timeout=60).decode('utf-8','replace')
        if command[:2]==('shell','input') and 'usage: input' in result.lower():raise AssertionError('Unsupported API17 input invocation')
        return result

    def labels(locale):
        result={}
        for directory in ('values',locales[locale]):
            for file in (resources/directory).glob('*.xml'):
                for node in ET.parse(file).getroot().findall('string'):
                    result[node.get('name')]=''.join(node.itertext()).replace('\\n','\n').replace("\\'", "'")
        return result

    def ui():
        # Old UiAutomator sometimes cannot acquire the hierarchy during startup.
        # Remove the previous dump so retries cannot accidentally accept stale UI.
        last=''
        for attempt in range(3):
            adb('shell','rm','-f','/data/local/tmp/buzin-legacy-ui.xml')
            last=adb('shell','uiautomator','dump','/data/local/tmp/buzin-legacy-ui.xml')
            document=adb('shell','cat','/data/local/tmp/buzin-legacy-ui.xml')
            try:return ET.fromstring(document)
            except ET.ParseError:
                last+='; '+document[:200]
                time.sleep(.5)
        raise UiHierarchyUnavailable('Could not obtain a fresh UI hierarchy: '+last)

    def expect(*texts,timeout=30,contains=False):
        return wait_for_labels(ui,texts,timeout,contains)

    def expect_recording_state(button,status):
        expect(button)
        return wait_for_labels(ui,(button,status),30,reveal=lambda tree:scroll_down(tree,lambda *coords:adb('shell','input','swipe',*coords)))

    def tap(label,prefix=False):
        for attempt in range(6):
            tree=ui();parents={child:parent for parent in tree.iter() for child in parent};candidates=[]
            for node in tree.iter():
                value=node.get('text','')
                if (value.startswith(label) if prefix else value==label):
                    while node.get('clickable')!='true' and node in parents:node=parents[node]
                    if node.get('clickable')=='true' and node not in candidates:candidates.append(node)
            if len(candidates)>1:raise AssertionError('Ambiguous clickable control: '+label)
            if candidates:
                x1,y1,x2,y2=map(int,re.findall(r'\d+',candidates[0].get('bounds')))
                if x2-x1>2 and y2-y1>2:
                    adb('shell','input','tap',(x1+x2)//2,(y1+y2)//2);return
            scrolls=[node for node in tree.iter() if node.get('class')=='android.widget.ScrollView' and node.get('scrollable')=='true']
            if len(scrolls)!=1:break
            x1,y1,x2,y2=map(int,re.findall(r'\d+',scrolls[0].get('bounds')))
            # API17 input swipe accepts four coordinates, without a duration.
            adb('shell','input','swipe',(x1+x2)//2,y2-30,(x1+x2)//2,y1+80)
        raise AssertionError('Expected one visible clickable control: '+label)

    def capture(path):
        previous=None
        for attempt in range(8):
            with tempfile.TemporaryDirectory(dir=args.output.resolve()) as folder:
                if not local_emulator:adb('emu','screenrecord','screenshot',folder)
                else:
                    token=(Path.home()/'.emulator_console_auth_token').read_text(encoding='utf-8').strip()
                    if not token or any(c in token+folder for c in '\r\n'):raise AssertionError('Invalid emulator console capture input')
                    with socket.create_connection(('127.0.0.1',int(local[1])-1),timeout=10) as connection:
                        connection.settimeout(10)
                        with connection.makefile('rb') as response:
                            def accepted():
                                for _ in range(100):
                                    line=response.readline()
                                    if not line or line.startswith(b'KO'):raise AssertionError('Emulator console rejected capture')
                                    if line.strip()==b'OK':return
                                raise AssertionError('Emulator console did not finish capture')
                            accepted();connection.sendall(('auth '+token+'\n').encode('utf-8'));accepted()
                            connection.sendall(('screenrecord screenshot '+folder+'\n').encode('utf-8'));accepted()
                images=list(Path(folder).glob('*.png'))
                if len(images)!=1:raise AssertionError('Emulator screenshot missing')
                path.write_bytes(images[0].read_bytes())
            with Image.open(path) as frame:pixels=frame.convert('RGB').tobytes()
            if pixels==previous:return
            previous=pixels;time.sleep(.25)
        raise AssertionError('UI pixels did not settle before capture: '+path.name)

    def selected_border(path,tree,overview,theme=None):
        controls=[n for n in tree.iter() if n.get('text')==overview and n.get('selected')=='true']
        if len(controls)!=1:raise AssertionError('Active overview destination lost its selected state')
        bounds=list(map(int,re.findall(r'\d+',controls[0].get('bounds'))))
        with Image.open(path) as image:
            crop=image.convert('RGB').crop(tuple(bounds)); count=0
            for y in range(crop.height):
                for x in range(crop.width):
                    if x>4 and y>4 and x<crop.width-5 and y<crop.height-5:continue
                    count+=is_focus_pixel(crop.getpixel((x,y)),transmission=NATIVE_ABOUT_TRANSMISSION,theme=theme)
            if count<40:raise AssertionError('The active sidebar border is not visible')

    def check_modal_corners(path,tree):
        panels=[node for node in tree.iter() if node.get('resource-id','').endswith(':id/legacy_modal_panel')]
        # API17's accessibility dump predates resource-id attributes. Locate the
        # same panel through its unique copyright footer and clickable ancestor.
        if not panels:
            parents={child:parent for parent in tree.iter() for child in parent}
            footers=[node for node in tree.iter() if node.get('text','').startswith('© ')]
            if len(footers)==1:
                panel=footers[0]
                while panel in parents and not (panel.get('class')=='android.widget.LinearLayout' and panel.get('clickable')=='true'):
                    panel=parents[panel]
                if panel.get('class')=='android.widget.LinearLayout' and panel.get('clickable')=='true':panels=[panel]
        if len(panels)!=1:raise AssertionError('Could not identify modal panel')
        window=panels[0]
        bounds=list(map(int,re.findall(r'\d+',window.get('bounds'))))
        with Image.open(path) as image:
            if bounds[2]-bounds[0]>=image.width:raise AssertionError('Could not identify modal bounds')
            for x,y in ((bounds[0]+1,bounds[1]+1),(bounds[2]-2,bounds[1]+1),
                        (bounds[0]+1,bounds[3]-2),(bounds[2]-2,bounds[3]-2)):
                if max(image.convert('RGB').getpixel((x,y)))<3:
                    raise AssertionError('Opaque pixels remain outside a rounded dialog corner')

    def rtsp(port,should_run=True):
        local=int(adb('forward','tcp:0','tcp:'+str(port)).strip());forwards.append(local)
        try:
            with socket.create_connection(('127.0.0.1',local),timeout=3) as connection:
                connection.sendall(b'GET /info RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 0\r\n\r\n')
                data=b''
                while b'\r\n\r\n' not in data:
                    chunk=connection.recv(4096)
                    if not chunk:break
                    data+=chunk
                if not should_run:
                    if data:raise AssertionError('Receiver still answered after stop')
                    return None
                header,body=data.split(b'\r\n\r\n',1)
                if not header.startswith(b'RTSP/1.0 200 OK'):raise AssertionError('RTSP did not start')
                size=int(re.search(rb'(?i)Content-Length:\s*(\d+)',header).group(1))
                if size>65536:raise AssertionError('Unexpected RTSP body size')
                while len(body)<size:
                    chunk=connection.recv(size-len(body))
                    if not chunk:raise AssertionError('Truncated RTSP body')
                    body+=chunk
                return plistlib.loads(body)
        except (ConnectionResetError,ConnectionRefusedError,BrokenPipeError):
            if should_run:raise
            return None
        finally:adb('forward','--remove','tcp:'+str(local));forwards.remove(local)

    def saved_margin():
        preferences=ET.fromstring(adb('shell','run-as',args.package,'cat','shared_prefs/settings.xml'))
        values=[int(node.get('value')) for node in preferences.findall('int') if node.get('name')=='tv_margin']
        return values[0] if values else 2

    def saved_appearance():
        preferences=ET.fromstring(adb('shell','run-as',args.package,'cat','shared_prefs/settings.xml'))
        values=[node.text for node in preferences.findall('string') if node.get('name')=='appearance_theme']
        if len(values)>1 or values and values[0] not in ('light','dark','system'):
            raise AssertionError('Invalid persisted appearance preference')
        return values[0] if values else 'dark'

    def selected_appearance(strings,mode,require_focus=False):
        deadline=time.monotonic()+20
        label=strings['appearance_theme_'+mode]
        while time.monotonic()<deadline:
            try:tree=ui()
            except UiHierarchyUnavailable:continue
            chosen=[n for n in tree.iter() if n.get('text')==label and n.get('selected')=='true']
            menu=[n for n in tree.iter() if n.get('text')==strings['tab_settings'] and n.get('selected')=='true']
            if (len(chosen)==len(menu)==1 and (not require_focus or chosen[0].get('focused')=='true')
                    and saved_appearance()==mode):
                return tree
            time.sleep(.25)
        raise AssertionError('Appearance selection, settings destination, focus or persisted key did not match '+mode)

    def appearance_cycle(strings,locale):
        print('Checking appearance '+locale,flush=True)
        original=saved_appearance()
        output={'initial':original}
        responses=[]
        def sha(path):return hashlib.sha256(path.read_bytes()).hexdigest()
        def observation(prefix,tree):
            settings=args.output/(prefix+'-settings.xml')
            preferences=args.output/(prefix+'-preferences.xml')
            settings.write_text(ET.tostring(tree,encoding='unicode'),encoding='utf-8')
            # Capture only the observed preference, not unrelated device keys
            # or identities from the complete SharedPreferences document.
            observed=ET.Element('map')
            ET.SubElement(observed,'string',name='appearance_theme').text=saved_appearance()
            preferences.write_text(ET.tostring(observed,encoding='unicode'),encoding='utf-8')
            return {p.name:sha(p) for p in (settings,preferences)}
        # Keep one real receiver TCP/RTSP connection open throughout all UI
        # theme switches. A fresh successful GET /info after each switch alone
        # could conceal a receiver restart, so OPTIONS must use this same socket.
        local=int(adb('forward','tcp:0','tcp:7000').strip());forwards.append(local)
        try:
            with socket.create_connection(('127.0.0.1',local),timeout=3) as continuous:
                sequence=0
                def options():
                    nonlocal sequence
                    sequence+=1
                    continuous.sendall(f'OPTIONS * RTSP/1.0\r\nCSeq: {sequence}\r\n\r\n'.encode())
                    header=b''
                    while b'\r\n\r\n' not in header:
                        chunk=continuous.recv(4096)
                        if not chunk or len(header)>65536:
                            raise AssertionError('Appearance switch lost the original receiver connection')
                        header+=chunk
                    if not header.startswith(b'RTSP/1.0 200 OK'):
                        raise AssertionError('Continuous RTSP OPTIONS failed during appearance switch')
                    cseq=re.findall(rb'(?im)^CSeq:[ \t]*(\d+)\r?$',header)
                    if cseq!=[str(sequence).encode()] or not header.endswith(b'\r\n\r\n'):
                        raise AssertionError('Appearance OPTIONS sequence or response framing is wrong')
                    responses.append(header)
                options()
                for mode in ('light','dark','system'):
                    tap(strings['tab_settings'])
                    tap(strings['appearance_theme_'+mode])
                    settings=selected_appearance(strings,mode,require_focus=True);options()
                    prefix=locale+'-'+mode
                    files=observation(prefix,settings)
                    tap(strings['tab_overview'])
                    home=expect(strings['buzin_ready'],strings['buzin_hero'],'Buzin Cast')
                    home_picture=args.output/(prefix+'-home.png');capture(home_picture);options()
                    tap(strings['buzin_about'])
                    tree=expect('© '+str(datetime.datetime.now().year)+' Buzin Solutions LTDA')
                    if len([n for n in tree.iter() if n.get('text')==strings['buzin_close'] and n.get('focused')=='true'])!=1:
                        raise AssertionError('About must focus Close after selecting '+mode)
                    picture=args.output/(prefix+'-about.png');capture(picture)
                    hierarchy=args.output/(prefix+'-about.xml');hierarchy.write_text(ET.tostring(tree,encoding='unicode'),encoding='utf-8')
                    selected_border(picture,home,strings['tab_overview'],theme=None if mode=='system' else mode)
                    check_modal_corners(picture,tree)
                    # System resolves from the current emulator configuration;
                    # do not change system UI mode or assume it supports night mode.
                    verify_about_logo(picture,tree,expected_light=None if mode=='system' else mode=='light')
                    tap(strings['buzin_close']);expect(strings['buzin_ready']);options()
                    files.update({p.name:sha(p) for p in (home_picture,picture,hierarchy)})
                    output[mode]={'selected':mode,'persisted':mode,'focus':'pass','logo':'pass','same_receiver_socket':'pass','files':files}
        finally:adb('forward','--remove','tcp:'+str(local));forwards.remove(local)
        transcript=args.output/(locale+'-appearance-options.rtsp');transcript.write_bytes(b''.join(responses))
        output['rtsp_options_count']=len(responses);output['rtsp_options_sha256']=sha(transcript)

        # Deliberately reopen the test app only after the continuous-socket
        # assertions. Verify a non-default saved selection and restore the
        # original theme. This lifecycle step is not counted as a live switch.
        adb('shell','am','force-stop',args.package)
        adb('shell','am','start','-n',args.package+'/io.buzincast.legacy.LegacyActivity','--es','buzin_test_locale',locale)
        expect(strings['buzin_ready'],timeout=args.startup_timeout)
        tap(strings['tab_settings'])
        wait_for_labels(ui,(strings['appearance_theme_system'],),30,
                        reveal=lambda tree:scroll_down(tree,lambda *coords:adb('shell','input','swipe',*coords)))
        relaunched=selected_appearance(strings,'system')
        if saved_appearance()!='system':raise AssertionError('System preference was not retained on relaunch')
        output['relaunch_files']=observation(locale+'-system-relaunch',relaunched)
        tap(strings['appearance_theme_'+original]);restored=selected_appearance(strings,original,require_focus=True)
        output['restored_files']=observation(locale+'-restored',restored)
        tap(strings['tab_overview']);expect(strings['buzin_ready'])
        output['relaunch']='pass';output['restored']=original;output['same_receiver_socket']='pass'
        report.setdefault('appearance',{})[locale]=output

    def calibration_corners(path,margin):
        # Independent pixel check: all four tips must move by the requested
        # percentage of the screen, not merely update the percentage label.
        with Image.open(path) as source:
            pixels=source.convert('RGB');width,height=pixels.size
            for x in (int(width*margin/100)+3,width-int(width*margin/100)-3):
                for y in (int(height*margin/100)+3,height-int(height*margin/100)-3):
                    found=False
                    for px in range(max(0,x-5),min(width,x+6)):
                        for py in range(max(0,y-5),min(height,y+6)):
                            r,g,b=pixels.getpixel((px,py))
                            found|=g>190 and g-r>60 and b-r>30
                    if not found:raise AssertionError('Calibration tip missing at '+repr((x,y,margin)))

    def calibrate(strings,locale,thorough):
        print('Checking calibration '+locale,flush=True)
        tap(strings['tab_tools']);expect(strings['tools_calibrate'])
        local=int(adb('forward','tcp:0','tcp:7000').strip());forwards.append(local)
        try:
            with socket.create_connection(('127.0.0.1',local),timeout=3) as continuous:
                def options():
                    continuous.sendall(b'OPTIONS * RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 0\r\n\r\n')
                    response=b''
                    while b'\r\n\r\n' not in response:
                        chunk=continuous.recv(4096)
                        if not chunk:raise AssertionError('Calibration restarted the active receiver connection')
                        response+=chunk
                    if not response.startswith(b'RTSP/1.0 200 OK'):raise AssertionError('Continuous RTSP OPTIONS failed')
                options()
                tap(strings['tools_calibrate']);expect(strings['calibration_save_hint'],'2%')
                options() # Same TCP connection must survive entering the overlay.
                picture=args.output/(locale+'-calibration.png');capture(picture);calibration_corners(picture,2)
                if thorough:
                    for _ in range(3):adb('shell','input','keyevent',22)
                    expect('5%');picture=args.output/'calibration-five-percent.png';capture(picture);calibration_corners(picture,5)
                    if saved_margin()!=2:raise AssertionError('Preview persisted an unconfirmed margin')
                adb('shell','input','keyevent',4);expect(strings['tools_calibrate']);options()
        finally:adb('forward','--remove','tcp:'+str(local));forwards.remove(local)
        if saved_margin()!=2:raise AssertionError('Back committed calibration')
        if not thorough:return
        tap(strings['tools_calibrate']);expect('2%');tap('+');expect('3%');tap(strings['tv_edit_save'])
        expect(strings['tools_calibrate'])
        if saved_margin()!=3:raise AssertionError('Touch Save did not persist calibration')
        tap(strings['tools_calibrate']);expect('3%')
        for _ in range(8):adb('shell','input','keyevent',21)
        expect('0%');picture=args.output/'calibration-zero-percent.png';capture(picture);calibration_corners(picture,0)
        for _ in range(14):adb('shell','input','keyevent',22)
        expect('10%');picture=args.output/'calibration-ten-percent.png';capture(picture);calibration_corners(picture,10)
        if saved_margin()!=3:raise AssertionError('Limit preview modified stored calibration')
        adb('shell','input','keyevent',4);tap(strings['tools_calibrate']);expect('3%')
        adb('shell','input','keyevent',22);expect('4%');adb('shell','input','keyevent',23)
        expect(strings['tools_calibrate'])
        if saved_margin()!=4:raise AssertionError('D-pad OK did not persist calibration')
        tap(strings['tools_calibrate']);expect('4%');tap('−');expect('3%');tap(strings['tv_edit_cancel'])
        expect(strings['tools_calibrate'])
        if saved_margin()!=4:raise AssertionError('Cancel committed calibration')
        tap(strings['tools_calibrate']);expect('4%')
        for _ in range(2):adb('shell','input','keyevent',21)
        expect('2%');tap(strings['tv_edit_save']);expect(strings['tools_calibrate'])
        if saved_margin()!=2:raise AssertionError('Could not restore default margin')
        report['calibration_touch_dpad_limits_save_cancel_continuous_receiver']='pass'

    def lifecycle(strings,locale):
        print('Checking background and boot '+locale,flush=True)
        def open_app():
            adb('shell','am','start','-n',args.package+'/io.buzincast.legacy.LegacyActivity','--es','buzin_test_locale',locale)
        def left_app():
            if any(node.get('package')==args.package for node in ui().iter()):
                raise AssertionError('Activity still visible after leaving the app')
        def receiver_resources(wanted):
            deadline=time.monotonic()+10
            while time.monotonic()<deadline:
                services=adb('shell','dumpsys','activity','services',args.package)
                power=adb('shell','dumpsys','power')
                foreground='isForeground=true' in services
                awake='buzincast:legacy-receiver' in power
                if foreground==wanted and awake==wanted:return
                time.sleep(.2)
            raise AssertionError('Receiver foreground/wake resources do not match running state: '+repr((foreground,awake,wanted)))
        def wait_receiver(wanted):
            deadline=time.monotonic()+30;last=None
            while time.monotonic()<deadline:
                try:rtsp(7000,wanted);return
                except (AssertionError,ValueError,OSError) as error:last=error;time.sleep(.3)
            raise AssertionError('Receiver availability did not become '+str(wanted)+': '+str(last))
        def app_pid():
            matches=[line.split()[1] for line in adb('shell','ps').splitlines() if line.split() and line.split()[-1]==args.package]
            if len(matches)!=1 or not matches[0].isdigit() or int(matches[0])<=1:
                raise AssertionError('Could not identify the selected preview process safely')
            return matches[0]
        def reboot_emulator():
            if adb('shell','getprop','ro.kernel.qemu').strip()!='1':raise AssertionError('Refusing to reboot a non-emulator')
            adb('reboot');deadline=time.monotonic()+120
            while time.monotonic()<deadline:
                try:
                    if adb('shell','getprop','sys.boot_completed').strip()=='1':break
                except (subprocess.SubprocessError,OSError):pass
                time.sleep(1)
            else:raise AssertionError('Emulator did not finish rebooting')
            deadline=time.monotonic()+60
            while time.monotonic()<deadline:
                state=adb('shell','dumpsys','input')
                if re.search(r'DispatchEnabled:\s*1',state) and re.search(r'DispatchFrozen:\s*0',state):break
                time.sleep(1)
            else:raise AssertionError('API17 emulator input dispatch remained frozen after boot')
            adb('shell','input','keyevent',82)
        def options(connection):
            connection.sendall(b'OPTIONS * RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 0\r\n\r\n')
            header=b''
            while not header.endswith(b'\r\n\r\n'):
                chunk=connection.recv(1)
                if not chunk:raise AssertionError('Leaving the Activity closed the active RTSP socket')
                header+=chunk
                if len(header)>16384:raise AssertionError('Oversized OPTIONS response')
            if not header.startswith(b'RTSP/1.0 200 OK\r\n'):raise AssertionError('Persistent OPTIONS failed')
        tap(strings['tab_overview']);expect(strings['buzin_ready'])
        local=int(adb('forward','tcp:0','tcp:7000').strip());forwards.append(local)
        try:
            with socket.create_connection(('127.0.0.1',local),timeout=3) as connection:
                options(connection)
                adb('shell','input','keyevent',3);left_app();options(connection);receiver_resources(True)
                open_app();expect(strings['buzin_ready']);options(connection)
                adb('shell','input','keyevent',4);left_app();options(connection)
                open_app();expect(strings['buzin_ready']);options(connection)
        finally:adb('forward','--remove','tcp:'+str(local));forwards.remove(local)
        report['same_rtsp_connection_across_home_back_new_activity']='pass'
        adb('shell','input','keyevent',3);left_app();receiver_resources(True)
        before=app_pid();adb('shell','run-as',args.package,'kill','-9',before)
        # A foreground sticky service is recreated by Android without reopening
        # its Activity. The old socket must close; a new receiver must answer.
        time.sleep(1);wait_receiver(True);receiver_resources(True);left_app()
        if app_pid()==before:raise AssertionError('Sticky recovery did not replace the killed process')
        open_app();expect(strings['buzin_ready'])
        report['sticky_receiver_recovery_after_debug_process_kill']='pass'
        tap(strings['tab_settings']);tap(strings['setting_run_in_background'],prefix=True)
        tap(strings['tab_overview']);expect(strings['buzin_ready'])
        adb('shell','input','keyevent',3);left_app();wait_receiver(False);receiver_resources(False)
        open_app();expect(strings['buzin_ready']);wait_receiver(True)
        tap(strings['tab_settings']);tap(strings['setting_run_in_background'],prefix=True)
        tap(strings['tab_overview']);expect(strings['buzin_ready']);tap(strings['btn_stop']);expect(strings['buzin_stopped'])
        adb('shell','input','keyevent',3);left_app();open_app();expect(strings['buzin_stopped']);wait_receiver(False)
        tap(strings['btn_start']);expect(strings['buzin_ready'])
        report['background_opt_out_resume_and_explicit_stop']='pass'
        report['foreground_notification_and_wake_resources_follow_receiver']='pass'
        tap(strings['tab_settings']);tap(strings['setting_boot_auto_start'],prefix=True)
        adb('shell','input','keyevent',3);left_app();reboot_emulator();left_app();wait_receiver(True)
        open_app();expect(strings['buzin_ready']);tap(strings['tab_settings']);tap(strings['setting_boot_auto_start'],prefix=True)
        adb('shell','input','keyevent',3);left_app();reboot_emulator();left_app();wait_receiver(False)
        open_app();expect(strings['buzin_ready']);wait_receiver(True)
        report['boot_opt_in_out_after_real_emulator_reboots']='pass'

    device_sdk=adb('shell','getprop','ro.build.version.sdk').strip()
    if device_sdk!=str(args.device_sdk) or adb('shell','getprop','ro.kernel.qemu').strip()!='1':
        parser.error('Use an isolated emulator matching --device-sdk.')
    report['device_sdk']=int(device_sdk)
    report['device_abi']=adb('shell','getprop','ro.product.cpu.abi').strip()
    # A physical Stick has a fixed TV display, without a phone accelerometer.
    # API17's emulator can otherwise freeze input while rotating after reboot.
    if args.lifecycle_checks or args.lifecycle_only:
        if adb('shell','getprop','ro.kernel.qemu').strip()!='1':parser.error('Lifecycle checks require the emulator.')
        adb('shell','settings','put','system','accelerometer_rotation',0)
        adb('shell','settings','put','system','user_rotation',0)
    adb('shell','input','keyevent',82) # Dismiss the fresh API17 emulator's keyguard.
    installed=False
    try:
        if args.settings_only and 'package:'+args.package in adb('shell','pm','list','packages').splitlines():
            raise AssertionError('Settings requires an empty preview installation slot')
        installation=adb('install',args.apk.resolve()) if args.settings_only else adb('install','-r',args.apk.resolve())
        if not re.search(r'(?m)^Success\s*$',installation):
            raise AssertionError('APK installation failed: '+installation.strip())
        installed=True
        if not adb('shell','pm','path',args.package).strip().startswith('package:'):
            raise AssertionError('Expected preview package is not installed')
        if adb('shell','pm','clear',args.package).strip()!='Success':
            raise AssertionError('Could not reset preview data')
        for index,locale in enumerate(wanted):
            print('Checking '+locale,flush=True); strings=labels(locale)
            adb('shell','am','force-stop',args.package)
            adb('shell','am','start','-n',args.package+'/io.buzincast.legacy.LegacyActivity','--es','buzin_test_locale',locale)
            home_tree=expect(strings['buzin_ready'],strings['buzin_hero'],'Buzin Cast',timeout=args.startup_timeout)
            if args.lifecycle_only:
                lifecycle(strings,locale);report['locales'][locale]='pass';continue
            if index==0:
                if rtsp(7000)['name']!='Buzin Cast':raise AssertionError('Native receiver name differs from UI')
                report['native_rtsp']='pass'
            if args.settings_only:
                from test_legacy_settings import exercise
                local=int(adb('forward','tcp:0','tcp:7000').strip());forwards.append(local)
                report['settings']=exercise(adb,args.package,local,expect,strings['buzin_ready'])
                report['locales'][locale]='pass'
                continue
            capture(args.output/(locale+'-home.png'))
            if args.appearance_only:
                appearance_cycle(strings,locale);report['locales'][locale]='pass';continue
            if args.tools_only:
                tap(strings['tab_tools'])
                if args.package.endswith('deat.legacy.preview'):
                    tree=expect(strings['tools_calibrate'],strings['tools_connection_diagnostics'])
                    actual_texts={n.get('text') for n in tree.iter()}
                    if any(strings[key] in actual_texts for key in ('tools_record_title','tools_record_prepare','tools_record_stop')):
                        raise AssertionError('DE/AT exposed recording controls')
                    report['recording_ui']='disabled'
                else:
                    expect(strings['tools_record_title'],strings['tools_record_prepare'])
                    tap(strings['tools_record_prepare']);expect_recording_state(strings['tools_record_stop'],strings['capture_waiting_keyframe'])
                    capture(args.output/(locale+'-tools-armed.png'))
                    tap(strings['tools_record_stop']);expect_recording_state(strings['tools_record_prepare'],strings['capture_no_keyframe'])
                    report['recording_ui']='prepare_stop_pass'
                capture(args.output/(locale+'-tools.png'))
                (args.output/(locale+'-tools.xml')).write_text(ET.tostring(ui(),encoding='unicode'),encoding='utf-8')
                report['locales'][locale]='pass';continue
            tap(strings['buzin_about']); tree=expect('© '+str(datetime.datetime.now().year)+' Buzin Solutions LTDA')
            close=[n for n in tree.iter() if n.get('text')==strings['buzin_close'] and n.get('focused')=='true']
            if len(close)!=1:raise AssertionError('About must focus Close')
            picture=args.output/(locale+'-about.png');capture(picture);selected_border(picture,home_tree,strings['tab_overview'])
            check_modal_corners(picture,tree)
            (args.output/(locale+'-about.xml')).write_text(ET.tostring(tree,encoding='unicode'),encoding='utf-8')
            verify_about_logo(picture,tree)
            if args.about_only:report['locales'][locale]='pass';continue
            adb('shell','input','keyevent','4');tap(strings['tab_settings'])
            tree=expect(strings['setting_server_name'],strings['setting_server_port'])
            nav=[n for n in tree.iter() if n.get('text')==strings['tab_settings'] and n.get('selected')=='true' and n.get('focused')=='true']
            if len(nav)!=1:raise AssertionError('Touch did not move focus to the selected destination')
            x1,_,x2,_=map(int,re.findall(r'\d+',nav[0].get('bounds')))
            with Image.open(picture) as dimensions: direction=21 if (x1+x2)/2>dimensions.width/2 else 22
            adb('shell','input','keyevent',direction)
            tree=ui()
            focused=[n for n in tree.iter() if n.get('focused')=='true' and n.get('clickable')=='true' and
                     n.get('text') not in {strings['tab_overview'],strings['tab_tools'],strings['tab_settings'],strings['tab_logs']}]
            if len(focused)!=1:raise AssertionError('D-pad did not move focus into settings content')
            capture(args.output/(locale+'-settings.png'))
            if index==0:
                tap(strings['setting_developer_options'],prefix=True);expect(strings['tab_logs'])
                tap(strings['tab_logs']);expect(strings['diag_receiver_running'],contains=True)
                tap(strings['tab_settings']);tap(strings['setting_developer_options'],prefix=True)
                if strings['tab_logs'] in {n.get('text') for n in ui().iter()}:raise AssertionError('Advanced logs remained visible')
                for field,value in [('setting_server_name','ReceiverSmoke'),('setting_server_port','17001')]:
                    tap(strings[field]);adb('shell','input','text',value);tap(strings['tv_edit_save'])
                    tap(strings['tab_overview']);expect(strings['buzin_ready'],'ReceiverSmoke')
                    tap(strings['tab_settings'])
                if rtsp(17001)['name']!='ReceiverSmoke':raise AssertionError('Settings did not reach native receiver')
                for field,value in [('setting_server_name','Buzin%sCast'),('setting_server_port','7000')]:
                    tap(strings[field]);adb('shell','input','text',value);tap(strings['tv_edit_save'])
                    tap(strings['tab_overview']);expect(strings['buzin_ready'],'Buzin Cast');tap(strings['tab_settings'])
                report['native_configuration_restart']='pass'
                for label,key,automatic,cushion,step in [
                    ('setting_profile_cinema','Cinema',True,80,4),
                    ('setting_profile_presentation','Apresentação',True,80,2),
                    ('setting_profile_games','Jogos',False,25,2),
                    ('setting_profile_default','Padrão',True,40,3)]:
                    print('Checking profile '+key,flush=True)
                    tap(strings[label]);tap(strings['tab_overview']);expect(strings['buzin_ready'])
                    display=rtsp(7000)['displays'][0]
                    if (display['width'],display['height'],display['maxFPS'])!=(1280,720,30):
                        raise AssertionError('Emulator profile invented an unsupported mode')
                    prefs=ET.fromstring(adb('shell','run-as',args.package,'cat','shared_prefs/settings.xml'))
                    values={node.get('name'):node.get('value') if node.tag!='string' else node.text for node in prefs}
                    if (values.get('experience_profile'),values.get('audio_auto_buffer'),values.get('audio_cushion_ms'),values.get('audio_adaptive_step'))!=(key,str(automatic).lower(),str(cushion),str(step)):
                        raise AssertionError('Profile media preferences were not applied atomically')
                    tap(strings['tab_settings']);tree=expect(strings[label])
                    chosen=[n for n in tree.iter() if n.get('text')==strings[label] and n.get('selected')=='true']
                    if len(chosen)!=1:raise AssertionError('Profile selection lost its persistent state')
                report['profiles_preferences_restart_native_dimensions']='pass'
            if index==0 and args.lifecycle_checks:lifecycle(strings,locale)
            calibrate(strings,locale,index==0)
            tap(strings['tab_overview']);expect(strings['buzin_ready']);tap(strings['btn_stop']);expect(strings['btn_start'],strings['buzin_stopped'])
            if index==0:rtsp(7000,False)
            report['locales'][locale]='pass'
        report['status']='pass'
    except Exception as error:
        report['status']='failed';report['error']=str(error)
        try:capture(args.output/'failure.png')
        except Exception:pass
        try:(args.output/'failure-logcat.txt').write_text(adb('logcat','-d'),encoding='utf-8')
        except Exception:pass
        raise
    finally:
        try:
            for port in forwards:adb('forward','--remove','tcp:'+str(port))
            adb('shell','rm','-f','/data/local/tmp/buzin-legacy-ui.xml')
            if installed:
                adb('shell','am','force-stop',args.package)
                if adb('uninstall',args.package).strip()!='Success':
                    raise AssertionError('APK cleanup did not succeed')
                report['cleanup']='uninstalled'
        except Exception as error:
            report['status']='failed';report['cleanup_error']=str(error);raise
        finally:(args.output/'report.json').write_text(json.dumps(report,indent=2,ensure_ascii=False),encoding='utf-8')
    print(json.dumps(report,indent=2,ensure_ascii=False))


if __name__=='__main__':main()
