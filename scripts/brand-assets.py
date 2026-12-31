#!/usr/bin/env python3
"""Regenerate the app's logo drawables from the LaWallet brand kit (github.com/lawalletio/branding).

  scripts/brand-assets.py <path to the kit's logo/svg> [splash logo width in dp, default 186]

Writes res/drawable/ic_isotype, ic_logotype, ic_splash and the adaptive icon's three layers. Standard library only.
The system masks the launch icon to a 192dp circle, so a splash logo wider than about 188dp loses its ends.
"""
import re, sys
from pathlib import Path

kit = Path(sys.argv[1])
res = Path(__file__).resolve().parent.parent / "app/src/main/res"

def paths(svg):
    """[(fill, d)] in document order; a fill on the parent <g> applies to its paths."""
    s = (kit / svg).read_text()
    group_fill = re.search(r'<g[^>]*fill="(#[0-9A-Fa-f]{6})"', s)
    out = []
    for m in re.finditer(r'<path([^>]*)/>', s):
        a = m.group(1)
        f = re.search(r'fill="(#[0-9A-Fa-f]{6})"', a)
        d = re.search(r'\sd="([^"]*)"', a).group(1)
        out.append(((f or group_fill).group(1).upper(), d))
    return out

ISO_W, ISO_H = 63.49, 132.14          # isotype viewBox
ISO_T = (-981.4, -0.97)               # its own translate
iso = paths("lawallet-isotype-color.svg")
mono = paths("lawallet-isotype-mono-white.svg")
logo = paths("lawallet-logo-on-dark.svg")   # wordmark first, then the isotype's three shapes
assert len(iso) == 3 and len(mono) == 3 and len(logo) == 4, (len(iso), len(mono), len(logo))
assert [f for f, _ in iso] == ["#4C8DFF", "#009393", "#F7931A"], iso

def p(fill, d, indent):
    return f'{indent}<path android:fillColor="#FF{fill[1:]}" android:pathData="{d}" />'

def iso_group(shapes, indent, white=False):
    rows = [p("#FFFFFF" if white else f, d, indent + "    ") for f, d in shapes]
    return (f'{indent}<group android:translateX="{ISO_T[0]}" android:translateY="{ISO_T[1]}">\n' + "\n".join(rows) + f"\n{indent}</group>")

HEAD = '<?xml version="1.0" encoding="utf-8"?>\n'
NOTE = "Generated from the brand kit (github.com/lawalletio/branding, logo/svg). Never redraw or recolour: regenerate."

def vector(w, h, vw, vh, body, comment):
    aapt = '    xmlns:aapt="http://schemas.android.com/aapt"\n' if "aapt:" in body else ""
    return (f'{HEAD}<!-- {comment} {NOTE} -->\n<vector xmlns:android="http://schemas.android.com/apk/res/android"\n{aapt}'
            f'    android:width="{w}dp" android:height="{h}dp"\n    android:viewportWidth="{vw}" android:viewportHeight="{vh}">\n{body}\n</vector>\n')

def placed(shapes, x, y, s, white=False):
    return (f'    <group android:translateX="{x:.3f}" android:translateY="{y:.3f}" android:scaleX="{s:.5f}" android:scaleY="{s:.5f}">\n'
            + iso_group(shapes, "        ", white) + "\n    </group>")

# The isotype alone, three colours.
(res / "drawable/ic_isotype.xml").write_text(vector(48, 100, ISO_W, ISO_H, iso_group(iso, "    "), "LaWallet isotype: lower ring Lightning, upper ring dollars, bar Bitcoin."))

# The logo (wordmark + isotype) for dark backgrounds. The size comes from the kit: its round letters go below the baseline.
LW, LH = map(float, re.search(r'viewBox="0 0 ([\d.]+) ([\d.]+)"', (kit / "lawallet-logo-on-dark.svg").read_text()).groups())
wordmark, lockup = logo[0], logo[1:]
logo_body = (p(wordmark[0], wordmark[1], "    ") + "\n"
             + '    <group android:translateX="504.187" android:scaleX="0.75677" android:scaleY="0.75677">\n'
             + iso_group(lockup, "        ") + "\n    </group>")
(res / "drawable/ic_logotype.xml").write_text(vector(round(24 * LW / LH, 1), 24, LW, LH, logo_body, "LaWallet logo on dark: outlined wordmark with the isotype."))

# Adaptive icon. The visible tile is the middle 72 of 108; the kit puts the isotype at 60% of the tile's height.
tile = 72.0
s = 0.60 * tile / ISO_H
x, y = (108 - ISO_W * s) / 2, (108 - ISO_H * s) / 2
(res / "drawable/ic_launcher_foreground.xml").write_text(vector(108, 108, 108, 108, placed(iso, x, y, s), "Adaptive-icon foreground: the isotype at 60% of the visible tile."))
(res / "drawable/ic_launcher_monochrome.xml").write_text(vector(108, 108, 108, 108, placed(mono, x, y, s, white=True), "Themed (Android 13+) icon layer: the one-colour isotype."))
# Background: Night lit in blue from the top of the tile (the kit's radial gradient: centre top, radius 1.2 x the tile).
bg = ('    <path android:pathData="M0,0h108v108h-108z">\n        <aapt:attr name="android:fillColor">\n'
      f'            <gradient android:type="radial" android:centerX="54" android:centerY="{(108 - tile) / 2:g}" android:gradientRadius="{1.2 * tile:g}">\n'
      '                <item android:offset="0" android:color="#FF284579" />\n                <item android:offset="0.75" android:color="#FF0A0A0A" />\n'
      '                <item android:offset="1" android:color="#FF0A0A0A" />\n'
      '            </gradient>\n        </aapt:attr>\n    </path>')
(res / "drawable/ic_launcher_background.xml").write_text(vector(108, 108, 108, 108, bg, "Adaptive-icon background: Night lit in Lightning blue from the top."))

# Launch screen: the logo centred on Night. An icon without a background is shown on a 288dp canvas.
SC = 288
sw = float(sys.argv[2]) if len(sys.argv) > 2 else 186.0
ss = sw / LW
sx, sy = (SC - sw) / 2, (SC - LH * ss) / 2
splash = (f'    <group android:translateX="{sx:.3f}" android:translateY="{sy:.3f}" android:scaleX="{ss:.5f}" android:scaleY="{ss:.5f}">\n'
          + p(wordmark[0], wordmark[1], "        ") + "\n"
          + '        <group android:translateX="504.187" android:scaleX="0.75677" android:scaleY="0.75677">\n'
          + iso_group(lockup, "            ") + "\n        </group>\n    </group>")
(res / "drawable/ic_splash.xml").write_text(vector(SC, SC, SC, SC, splash, f"Launch splash: the logo, {sw:g}dp wide, centred on the {SC}dp canvas the system shows an icon without a background on."))
print("ok")
