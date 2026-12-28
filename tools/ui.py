"""Phone UI helper for testing over adb: tap a control by its text, or take a screenshot.
usage: ui.py tap "<text>" [index] | ui.py shot <name>"""
import re, subprocess, sys, os
os.environ["MSYS_NO_PATHCONV"] = "1"
def sh(*a, **k): return subprocess.run(["adb", *a], capture_output=True, **k).stdout
def nodes():
    sh("shell", "uiautomator", "dump", "/data/local/tmp/ui.xml")
    xml = sh("exec-out", "cat", "/data/local/tmp/ui.xml").decode("utf-8", "replace")
    return re.findall(r'text="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml)
cmd = sys.argv[1]
if cmd == "tap":
    want = sys.argv[2]; idx = int(sys.argv[3]) if len(sys.argv) > 3 else 0
    hits = [n for n in nodes() if n[0] == want or n[1] == want]
    if len(hits) <= idx: sys.exit(f"not on screen: {want}")
    _, _, x0, y0, x1, y1 = hits[idx]
    sh("shell", "input", "tap", str((int(x0) + int(x1)) // 2), str((int(y0) + int(y1)) // 2))
elif cmd == "texts":
    print(" | ".join(n[0] or n[1] for n in nodes() if n[0] or n[1]))
elif cmd == "shot":
    from PIL import Image
    import io
    im = Image.open(io.BytesIO(sh("exec-out", "screencap", "-p"))); im.thumbnail((540, 1200))
    im.save(f"build/shots/{sys.argv[2]}.png")
