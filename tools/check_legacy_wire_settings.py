"""Independent parsing of native RTSP settings evidence, without trusting UI labels."""
import hashlib
import math
import plistlib
import re
import struct

ORIENTATION_NAMES = ("portrait", "landscape", "landscape-fixed", "auto-landscape", "auto-portrait", "auto-return")
ADVERTISEMENT_NAMES = ("default", "overscan")
LATENCY_NAMES = ("default", "zero", "500", "restored")
PCM_FEATURE = 1 << 18
ALAC_FEATURE = 1 << 19
AAC_FEATURE = (1 << 20) | (1 << 21)
CODEC_CASES = {"aac": ("0,2,3", PCM_FEATURE | AAC_FEATURE),
               "both": ("0,1,2,3", PCM_FEATURE | ALAC_FEATURE | AAC_FEATURE),
               "alac": ("0,1", PCM_FEATURE | ALAC_FEATURE),
               "pcm": ("0", PCM_FEATURE), "restored": ("0,2,3", PCM_FEATURE | AAC_FEATURE),
               "hidden": ("", PCM_FEATURE | AAC_FEATURE)}
PCM_FRAMES = 12 * 352 + 128
MEDIA_FEATURES = (1 << 0) | (1 << 4) | (1 << 7)
AUDIO_FEATURE = 1 << 9
CODEC_FEATURES = (1 << 18) | (1 << 19) | (1 << 20) | (1 << 21)
OFFER_MASK = MEDIA_FEATURES | AUDIO_FEATURE | CODEC_FEATURES
HEVC_FEATURE = 1 << 42
HEVC_SETTINGS = ("auto", "on", "hidden", "restored", "off")


def hevc_setting_states(sdk):
    return ("unsupported_api",) if sdk < 21 else ("unsupported_mode", "manual_only", "automatic")


def filenames(scenario):
    if scenario == "orientation":
        return [f"orientation-{name}.plist" for name in ORIENTATION_NAMES]
    if scenario == "advertisement":
        return ([f"advertisement-{name}.plist" for name in ADVERTISEMENT_NAMES] +
                [f"advertisement-{name}.rtsp" for name in LATENCY_NAMES] +
                [f"advertisement-codecs-{name}.{suffix}" for name in CODEC_CASES for suffix in ("dns", "plist")] +
                [f"advertisement-hevc-{name}.{suffix}" for name in HEVC_SETTINGS for suffix in ("dns", "plist")] +
                ["advertisement-pcm.bin"])
    raise ValueError("Unknown settings evidence scenario")


def display(payload):
    if not payload.startswith(b"bplist00") or len(payload) > 262144:
        raise ValueError("Expected bounded binary RTSP /info plist")
    item = plistlib.loads(payload)
    if not isinstance(item, dict) or not isinstance(item.get("displays"), list) or len(item["displays"]) != 1:
        raise ValueError("Missing native display")
    value = item["displays"][0]
    if not isinstance(value, dict):
        raise ValueError("Invalid native display")
    width, height, fps = (value.get(key) for key in ("width", "height", "maxFPS"))
    if (type(width) is not int or type(height) is not int or type(fps) is not int or
            not 16 <= width <= 4096 or not 16 <= height <= 4096 or not 1 <= fps <= 240 or
            width != value.get("widthPixels") or height != value.get("heightPixels") or
            type(value.get("overscanned")) is not bool):
        raise ValueError("Invalid native display dimensions, FPS or overscan")
    refresh = value.get("refreshRate")
    if type(refresh) not in (int, float) or not math.isclose(refresh, 1/fps, rel_tol=1e-5, abs_tol=1e-8):
        raise ValueError("Native refresh period differs from advertised FPS")
    return {"width": width, "height": height, "fps": fps, "overscanned": value["overscanned"]}


def latency(payload):
    if len(payload) > 16384 or not payload.startswith(b"RTSP/1.0 200 OK\r\n") or not payload.endswith(b"\r\n\r\n"):
        raise ValueError("Missing successful RTSP RECORD response")
    samples = re.findall(rb"(?im)^Audio-Latency:[ \t]*([0-9]+)\r$", payload)
    if len(samples) != 1:
        raise ValueError("Missing or duplicate Audio-Latency")
    return int(samples[0])


def dns_name(packet, start):
    """Read a bounded DNS name, including RFC-style suffix compression."""
    labels, visited, offset, end = [], set(), start, None
    total = 1
    while True:
        if offset >= len(packet) or offset in visited or len(visited) >= 128:
            raise ValueError("Invalid or cyclic DNS name")
        visited.add(offset)
        size = packet[offset]
        if size & 0xc0 == 0xc0:
            if offset + 1 >= len(packet):
                raise ValueError("Truncated DNS pointer")
            pointer = ((size & 0x3f) << 8) | packet[offset + 1]
            if pointer >= offset:
                raise ValueError("DNS compression pointer must refer backward")
            if end is None:
                end = offset + 2
            offset = pointer
        elif size == 0:
            return tuple(labels), offset + 1 if end is None else end
        else:
            if size > 63 or offset + 1 + size > len(packet) or total + size + 1 > 255:
                raise ValueError("Invalid DNS label")
            labels.append(packet[offset + 1:offset + 1 + size].lower())
            total += size + 1
            offset += size + 1


def dns_txt(payload):
    result, pos = {}, 0
    while pos < len(payload):
        length = payload[pos]
        pos += 1
        if not length or pos + length > len(payload):
            raise ValueError("Truncated DNS TXT entry")
        entry = payload[pos:pos + length]
        pos += length
        key, separator, value = entry.partition(b"=")
        if not key or not separator or key.lower() in result:
            raise ValueError("Malformed or duplicate DNS TXT field")
        result[key.lower()] = value
    return result


def feature_bits(value, mask=OFFER_MASK):
    if not isinstance(value, bytes) or not re.fullmatch(rb"0x[0-9a-fA-F]{1,8},0x[0-9a-fA-F]{1,8}", value):
        raise ValueError("Malformed DNS feature flags")
    low, high = (int(word, 16) for word in value.split(b","))
    return (low | high << 32) & mask


def codec_dns(packet, cn, expected, *, hevc_setting=False):
    # A discovery response can be split across packets. The audio cases save
    # the packet containing RAOP, while H.265 controls save the AirPlay TXT.
    mask = OFFER_MASK | HEVC_FEATURE if hevc_setting else OFFER_MASK
    if not 12 <= len(packet) <= 9000:
        raise ValueError("Invalid DNS evidence size")
    identifier, flags, qd, an, ns, ar = struct.unpack_from("!HHHHHH", packet)
    if identifier != 0xB018 or not flags & 0x8000 or flags & 0x0200 or qd + an + ns + ar > 128:
        raise ValueError("Expected bounded complete discovery response")
    offset = 12
    for _ in range(qd):
        _, offset = dns_name(packet, offset)
        offset += 4
        if offset > len(packet):
            raise ValueError("Truncated DNS question")
    airplay, raop = False, False
    for _ in range(an + ns + ar):
        name, offset = dns_name(packet, offset)
        if offset + 10 > len(packet):
            raise ValueError("Truncated DNS resource header")
        kind, rrclass, _, size = struct.unpack_from("!HHIH", packet, offset)
        offset += 10
        end = offset + size
        if end > len(packet):
            raise ValueError("Truncated DNS resource")
        if name[-3:] == (b"_raop", b"_tcp", b"local"):
            if not cn and kind in (12, 16, 33):
                raise ValueError("RAOP still present while audio advertisement disabled")
            if kind == 16:
                record = dns_txt(packet[offset:end])
                if (rrclass & 0x7fff != 1 or record.get(b"cn") != cn.encode("ascii") or
                        record.get(b"md") != b"0,1,2" or record.get(b"sr") != b"44100" or
                        record.get(b"ss") != b"16" or record.get(b"ch") != b"2" or
                        feature_bits(record.get(b"ft"), mask) != expected):
                    raise ValueError("Wrong RAOP codec, metadata or feature flags on wire")
                raop = True
        elif name[-3:] == (b"_airplay", b"_tcp", b"local") and kind == 16:
            record = dns_txt(packet[offset:end])
            if rrclass & 0x7fff != 1 or feature_bits(record.get(b"features"), mask) != expected:
                raise ValueError("Wrong AirPlay codec feature flags on wire")
            airplay = True
        offset = end
    if offset != len(packet) or not (airplay if hevc_setting or not cn else raop):
        raise ValueError("Missing complete codec TXT response")
    return {"cn": cn if raop else "", "raop_txt": raop, "airplay_txt": airplay}


def codec_plist(payload, expected, mask=OFFER_MASK):
    if not payload.startswith(b"bplist00") or len(payload) > 262144:
        raise ValueError("Missing native binary codec plist")
    value = plistlib.loads(payload)
    features = value.get("features") if isinstance(value, dict) else None
    if type(features) is not int or not 0 <= features < 1 << 64 or features & mask != expected:
        raise ValueError("Native /info codec feature flags differ")
    return features & mask


def pcm_capture(payload):
    """Reconstruct stereo sample and PTS expectations independently of device code."""
    if not 13 < len(payload) <= 65536 or payload[:5] != b"BPCM1":
        raise ValueError("Missing bounded native PCM capture")
    base, = struct.unpack_from(">q", payload, 5)
    if not 0 < base < (1 << 63) - 1000000000:
        raise ValueError("Invalid PCM timeline anchor")
    pos, frame, blocks = 13, 0, 0
    while pos < len(payload):
        if pos + 12 > len(payload):
            raise ValueError("Truncated PCM record header")
        pts, count = struct.unpack_from(">qI", payload, pos)
        pos += 12
        if not 0 < count <= 441 or frame + count > PCM_FRAMES or pos + count * 4 > len(payload):
            raise ValueError("Invalid PCM frame count")
        if abs(pts - (base + frame * 1000000000 // 44100)) > 2:
            raise ValueError("PCM timestamps differ from the sender clock")
        for index, (left, right) in enumerate(struct.iter_unpack("<hh", payload[pos:pos + count * 4]), frame):
            if (left, right) != (((index * 257 + 0x1234) & 0xffff) - 32768,
                                 ((index * 911 + 0xabcd) & 0xffff) - 32768):
                raise ValueError("PCM sample/channel mismatch at frame " + str(index))
        frame += count
        blocks += 1
        pos += count * 4
    if frame != PCM_FRAMES:
        raise ValueError("Incomplete PCM callback capture")
    return {"frames": frame, "sample_rate": 44100, "channels": 2, "blocks": blocks}


def hevc_advertisements(data, default, state):
    if state not in ("unsupported_api", "unsupported_mode", "manual_only", "automatic"):
        raise ValueError("Missing or invalid H.265 setting state")
    cn, codecs = CODEC_CASES["aac"]
    cases = {}
    for name in HEVC_SETTINGS:
        expected = MEDIA_FEATURES | AUDIO_FEATURE | codecs
        if name == "hidden":
            expected &= ~(1 << 7)
        if ((name == "auto" and state == "automatic") or
                (name in ("on", "restored") and state in ("manual_only", "automatic"))):
            expected |= HEVC_FEATURE
        stem = f"advertisement-hevc-{name}"
        payload = data[stem + ".plist"]
        if display(payload) != default:
            raise ValueError(f"H.265 setting changed the advertised display: {name}")
        cases[name] = codec_dns(data[stem + ".dns"], cn, expected, hevc_setting=True)
        cases[name]["native_features"] = codec_plist(payload, expected, OFFER_MASK | HEVC_FEATURE)
    return {"state": state, "cases": cases}


def evidence(folder, scenario, hevc_setting=None):
    data = {name: (folder / name).read_bytes() for name in filenames(scenario)}
    hashes = {name: hashlib.sha256(payload).hexdigest() for name, payload in data.items()}
    if scenario == "orientation":
        result = {name: display(data[f"orientation-{name}.plist"]) for name in ORIENTATION_NAMES}
        portrait, landscape = result["portrait"], result["landscape"]
        if (portrait["width"] >= portrait["height"] or landscape["width"] <= landscape["height"] or
                any(value["fps"] != 24 or value["overscanned"] for value in result.values()) or
                result["landscape-fixed"] != landscape or result["auto-landscape"] != landscape or
                result["auto-portrait"] != portrait or result["auto-return"] != landscape):
            raise ValueError("Native orientation, fixed-mode or FPS policy differs from expected")
    else:
        default = display(data["advertisement-default.plist"])
        overscan = display(data["advertisement-overscan.plist"])
        if default["overscanned"] or not overscan["overscanned"] or dict(default, overscanned=True) != overscan:
            raise ValueError("Native overscan did not change independently")
        samples = {name: latency(data[f"advertisement-{name}.rtsp"]) for name in LATENCY_NAMES}
        # UxPlay's pinned default is 250 ms. RECORD reports 44.1 kHz samples.
        if samples != {"default": 11025, "zero": 0, "500": 22050, "restored": 11025}:
            raise ValueError("Native Audio-Latency differs from override/default")
        codecs = {}
        for name, (cn, bits) in CODEC_CASES.items():
            expected = MEDIA_FEATURES | (AUDIO_FEATURE if cn else 0) | bits
            stem = f"advertisement-codecs-{name}"
            codecs[name] = codec_dns(data[stem + ".dns"], cn, expected)
            codecs[name]["native_features"] = codec_plist(data[stem + ".plist"], expected)
        result = {"default": default, "overscan": overscan, "latency_samples": samples, "codecs": codecs,
                  "hevc": hevc_advertisements(data, default, hevc_setting),
                  "pcm_capture": pcm_capture(data["advertisement-pcm.bin"])}
    return {"sha256": hashes, "measurements": result}


NATIVE_HEVC_CASES = ("off", "hidden", "requested")
NATIVE_HEVC_MASK = (1 << 7) | HEVC_FEATURE


def native_hevc_filenames():
    return [f"hevc-native-{case}.{suffix}" for case in NATIVE_HEVC_CASES for suffix in ("plist", "txt")]


def native_hevc_evidence(folder, state):
    """Compare the actual native /info and generated TXT, including upper-word bit 42."""
    if state not in ("unsupported_api", "unsupported_mode", "decoded_native_main"):
        raise ValueError("Missing native HEVC capability result")
    result = {}
    for case in NATIVE_HEVC_CASES:
        payload = (folder / f"hevc-native-{case}.plist").read_bytes()
        txt = (folder / f"hevc-native-{case}.txt").read_bytes()
        expected = (0 if case == "hidden" else 1 << 7) | (1 << 42 if case == "requested" and state == "decoded_native_main" else 0)
        if not payload.startswith(b"bplist00") or len(payload) > 262144:
            raise ValueError("Missing native HEVC /info plist")
        value = plistlib.loads(payload)
        features = value.get("features") if isinstance(value, dict) else None
        if type(features) is not int or not 0 <= features < 1 << 64 or features & NATIVE_HEVC_MASK != expected:
            raise ValueError(f"Native HEVC /info feature flags differ: {case}")
        if feature_bits(txt, NATIVE_HEVC_MASK) != expected:
            raise ValueError(f"Native HEVC TXT feature flags differ: {case}")
        if case != "hidden" and display(payload) != {"width": 336, "height": 256, "fps": 30, "overscanned": False}:
            raise ValueError("Native HEVC advertised mode differs")
        result[case] = {"features": expected, "plist_sha256": hashlib.sha256(payload).hexdigest(),
                        "txt_sha256": hashlib.sha256(txt).hexdigest()}
    return result
