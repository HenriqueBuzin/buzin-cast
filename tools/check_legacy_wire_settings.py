"""Independent parsing of native RTSP settings evidence, without trusting UI labels."""
import hashlib
import math
import plistlib
import re

ORIENTATION_NAMES = ("portrait", "landscape", "landscape-fixed", "auto-landscape", "auto-portrait", "auto-return")
ADVERTISEMENT_NAMES = ("default", "overscan")
LATENCY_NAMES = ("default", "zero", "500", "restored")


def filenames(scenario):
    if scenario == "orientation":
        return [f"orientation-{name}.plist" for name in ORIENTATION_NAMES]
    if scenario == "advertisement":
        return ([f"advertisement-{name}.plist" for name in ADVERTISEMENT_NAMES] +
                [f"advertisement-{name}.rtsp" for name in LATENCY_NAMES])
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


def evidence(folder, scenario):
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
        result = {"default": default, "overscan": overscan, "latency_samples": samples}
    return {"sha256": hashes, "measurements": result}
