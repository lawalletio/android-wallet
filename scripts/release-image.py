#!/usr/bin/env python3
"""Renders the release social card (2400×1350 PNG, X/Twitter 16:9):

    scripts/release-image.py 1.9.1

Reads docs/releases/v<version>.json and writes v<version>.png next to it. The look lives in
scripts/release-image/template.html; screenshots come from the repo (Roborazzi goldens in
app/src/test/screenshots, docs/ui-guide/shots, fastlane). Renders with the local Google Chrome, headless.
"""
import json, os, re, shutil, subprocess, sys
from pathlib import Path

root = Path(__file__).resolve().parent.parent
version = (sys.argv[1] if len(sys.argv) > 1 else "").removeprefix("v")
if not re.fullmatch(r"\d+\.\d+\.\d+", version):
    sys.exit("usage: scripts/release-image.py <x.y.z>")

src = root / "docs" / "releases" / f"v{version}.json"
data = json.loads(src.read_text())
if len(data.get("cards", [])) != 3:
    sys.exit("release image: the row holds exactly 3 cards")
for k, p in data["screens"].items():
    if not (root / p).is_file():
        sys.exit(f"release image: screens.{k} not found: {p}")
    data["screens"][k] = (root / p).as_uri()
data["version"] = version

chrome = os.environ.get("CHROME") or next(
    (c for c in ("/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
                 shutil.which("google-chrome"), shutil.which("chromium")) if c and Path(c).exists()), None)
if not chrome:
    sys.exit("release image: no Chrome found; set CHROME=/path/to/chrome")

tpl_dir = root / "scripts" / "release-image"
page = tpl_dir / ".render.html"  # next to the template so its relative paths (font, logo) resolve
page.write_text((tpl_dir / "template.html").read_text().replace(
    "</body>", f"<script>render({json.dumps(data, ensure_ascii=False)})</script></body>"))
out = src.with_suffix(".png")
try:
    subprocess.run([chrome, "--headless=new", "--disable-gpu", "--hide-scrollbars", "--allow-file-access-from-files",
                    "--force-device-scale-factor=2", "--window-size=1200,675", "--virtual-time-budget=4000",
                    f"--screenshot={out}", page.as_uri()], check=True, capture_output=True)
finally:
    page.unlink(missing_ok=True)
print(f"wrote {out.relative_to(root)}")
