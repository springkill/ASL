#!/usr/bin/env python3
"""Generates every ASL icon resource from the geometry below.

Writes the SVG sources in art/, then rasterizes them with rsvg-convert:
the adaptive launcher icons of the app and kernel-fixes modules, the rounded
in-app logo (drawable-nodpi/ic_magicdesk.png), art/asl-icon.png and the
192 px bitmap that the Linux Capsule templates use as their launcher icon.
The monochrome launcher layer and the notification icon are vector drawables.
Run from the repository root: python3 art/make-icons.py
"""
import math, subprocess, tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ART = ROOT / "art"
AX, AY, BX, BY, W = 54.0, 25.0, 33.0, 82.0, 15.0
L = math.hypot(AX - BX, BY - AY)
ANG = math.degrees(math.atan2(AX - BX, BY - AY))
H = L + 10.5                       # ribbon length: cap centre on the apex, foot cap at the base
DEFS_BG = '''
    <linearGradient id="bg" x1="0" y1="0" x2="108" y2="108" gradientUnits="userSpaceOnUse">
      <stop stop-color="#221A5C"/><stop offset="0.55" stop-color="#130F3A"/><stop offset="1" stop-color="#090720"/>
    </linearGradient>
    <radialGradient id="g1" cx="18" cy="14" r="62" gradientUnits="userSpaceOnUse">
      <stop stop-color="#6366F1" stop-opacity="0.75"/><stop offset="1" stop-color="#6366F1" stop-opacity="0"/>
    </radialGradient>
    <radialGradient id="g2" cx="98" cy="100" r="58" gradientUnits="userSpaceOnUse">
      <stop stop-color="#DB2777" stop-opacity="0.45"/><stop offset="1" stop-color="#DB2777" stop-opacity="0"/>
    </radialGradient>
    <radialGradient id="g3" cx="54" cy="62" r="34" gradientUnits="userSpaceOnUse">
      <stop stop-color="#22D3EE" stop-opacity="0.22"/><stop offset="1" stop-color="#22D3EE" stop-opacity="0"/>
    </radialGradient>
    <pattern id="dots" width="6" height="6" patternUnits="userSpaceOnUse"><circle cx="3" cy="3" r="0.55" fill="#C7D2FE"/></pattern>
    <radialGradient id="dotfade" cx="54" cy="54" r="60" gradientUnits="userSpaceOnUse">
      <stop stop-color="#fff" stop-opacity="0.10"/><stop offset="1" stop-color="#fff" stop-opacity="0"/>
    </radialGradient>
    <mask id="dotmask"><rect width="108" height="108" fill="url(#dotfade)"/></mask>'''
BG = '''
  <rect width="108" height="108" fill="url(#bg)"/>
  <rect width="108" height="108" fill="url(#g1)"/>
  <rect width="108" height="108" fill="url(#g2)"/>
  <rect width="108" height="108" fill="url(#dots)" mask="url(#dotmask)"/>
  <rect width="108" height="108" fill="url(#g3)"/>'''
DEFS_MARK = f'''
    <linearGradient id="teal" x1="0" y1="0" x2="0" y2="1">
      <stop stop-color="#A7F3D0"/><stop offset="0.45" stop-color="#2DD4BF"/><stop offset="1" stop-color="#0369A1"/>
    </linearGradient>
    <linearGradient id="coral" x1="0" y1="0" x2="0" y2="1">
      <stop stop-color="#FEF08A"/><stop offset="0.4" stop-color="#FB923C"/><stop offset="1" stop-color="#BE123C"/>
    </linearGradient>
    <linearGradient id="sheen" x1="0" y1="0" x2="1" y2="0">
      <stop stop-color="#FFFFFF" stop-opacity="0.55"/><stop offset="0.28" stop-color="#FFFFFF" stop-opacity="0.12"/>
      <stop offset="0.62" stop-color="#000000" stop-opacity="0"/><stop offset="1" stop-color="#000000" stop-opacity="0.28"/>
    </linearGradient>
    <linearGradient id="rim" x1="0" y1="0" x2="0" y2="1">
      <stop stop-color="#FFFFFF" stop-opacity="0.7"/><stop offset="0.5" stop-color="#FFFFFF" stop-opacity="0.08"/><stop offset="1" stop-color="#FFFFFF" stop-opacity="0.25"/>
    </linearGradient>
    <linearGradient id="cursor" x1="0" y1="0" x2="0" y2="1"><stop stop-color="#FFFFFF"/><stop offset="1" stop-color="#CFFAFE"/></linearGradient>
    <filter id="drop" x="-40%" y="-40%" width="180%" height="180%" color-interpolation-filters="sRGB">
      <feDropShadow dx="0" dy="4" stdDeviation="3.2" flood-color="#030014" flood-opacity="0.6"/>
    </filter>
    <filter id="fold" x="-60%" y="-60%" width="220%" height="220%"><feGaussianBlur stdDeviation="2"/></filter>
    <filter id="halo" x="-60%" y="-300%" width="220%" height="700%"><feGaussianBlur stdDeviation="3.6"/></filter>
    <clipPath id="leftclip"><g transform="translate({AX} {AY}) rotate({ANG:.3f})"><rect x="{-W/2}" y="-7.5" width="{W}" height="{H:.2f}" rx="{W/2}"/></g></clipPath>'''
def ribbon(fill, sign):
    t = f'translate({AX} {AY}) rotate({sign*ANG:.3f})'
    return (f'<g transform="{t}">'
            f'<rect x="{-W/2}" y="-7.5" width="{W}" height="{H:.2f}" rx="{W/2}" fill="url(#{fill})"/>'
            f'<rect x="{-W/2}" y="-7.5" width="{W}" height="{H:.2f}" rx="{W/2}" fill="url(#sheen)"/>'
            f'<rect x="{-W/2+0.6}" y="-6.9" width="{W-1.2}" height="{H-1.2:.2f}" rx="{W/2-0.6}" fill="none" stroke="url(#rim)" stroke-width="1.2"/>'
            '</g>')
MARK = f'''
    <g filter="url(#drop)">{ribbon("teal", 1)}</g>
    <g clip-path="url(#leftclip)" opacity="0.55">
      <g transform="translate({AX+1.5} {AY+2.5}) rotate({-ANG:.3f})" filter="url(#fold)">
        <rect x="{-W/2}" y="-7.5" width="{W}" height="{H:.2f}" rx="{W/2}" fill="#1A0B2E"/>
      </g>
    </g>
    <g filter="url(#drop)">{ribbon("coral", -1)}</g>
    <rect x="34" y="59" width="40" height="11" rx="3" fill="#67E8F9" opacity="0.85" filter="url(#halo)"/>
    <g filter="url(#drop)"><rect x="35.5" y="60" width="37" height="9" rx="2.6" fill="url(#cursor)"/></g>
    <rect x="36.5" y="60.6" width="35" height="2.2" rx="1.1" fill="#FFFFFF" opacity="0.9"/>'''
# The mark spans y 17.5..85.3; centre it, and fit it to the adaptive safe zone for the foreground layer.
TOP, BOTTOM = AY - W/2, AY + (L - 4.5) * (BY - AY) / L + W/2
MID = (TOP + BOTTOM) / 2
def svg(defs, body):
    return f'<svg xmlns="http://www.w3.org/2000/svg" width="108" height="108" viewBox="0 0 108 108">\n  <defs>{defs}\n  </defs>{body}\n</svg>\n'
full = svg(DEFS_BG + DEFS_MARK, BG + f'\n  <g transform="translate(0 {54-MID:.2f})">{MARK}\n  </g>')
fg = svg(DEFS_MARK, f'\n  <g transform="translate(54 54) scale(0.72) translate(-54 {-MID:.2f})">{MARK}\n  </g>')
bg = svg(DEFS_BG, BG)
(ART / 'asl-icon.svg').write_text(full)
(ART / 'asl-icon-foreground.svg').write_text(fg)
(ART / 'asl-icon-background.svg').write_text(bg)

# Monochrome silhouette (union of the two ribbons and the cursor) for themed and notification icons.
def stadium(sign, s, dx, dy):
    a = math.radians(sign * ANG)
    ux, uy = -math.sin(a), math.cos(a)          # axis direction from the apex
    nx, ny = uy, -ux                            # normal
    c1 = (AX, AY); c2 = (AX + ux * (H - W), AY + uy * (H - W))
    r = W / 2
    P = lambda x, y: f'{(x - 54) * s + 54 + dx:.2f},{(y - MID) * s + 54 + dy:.2f}'
    R = r * s
    p1 = (c1[0] + nx * r, c1[1] + ny * r); p2 = (c2[0] + nx * r, c2[1] + ny * r)
    p3 = (c2[0] - nx * r, c2[1] - ny * r); p4 = (c1[0] - nx * r, c1[1] - ny * r)
    return (f'M{P(*p1)}L{P(*p2)}A{R:.2f},{R:.2f} 0 0,1 {P(*p3)}'
            f'L{P(*p4)}A{R:.2f},{R:.2f} 0 0,1 {P(*p1)}Z')
def bar(s, dx, dy):
    x0, y0, x1, y1, rr = 35.5, 60, 72.5, 69, 2.6
    P = lambda x, y: f'{(x - 54) * s + 54 + dx:.2f},{(y - MID) * s + 54 + dy:.2f}'
    R = rr * s
    return (f'M{P(x0 + rr, y0)}L{P(x1 - rr, y0)}A{R:.2f},{R:.2f} 0 0,1 {P(x1, y0 + rr)}'
            f'L{P(x1, y1 - rr)}A{R:.2f},{R:.2f} 0 0,1 {P(x1 - rr, y1)}'
            f'L{P(x0 + rr, y1)}A{R:.2f},{R:.2f} 0 0,1 {P(x0, y1 - rr)}'
            f'L{P(x0, y0 + rr)}A{R:.2f},{R:.2f} 0 0,1 {P(x0 + rr, y0)}Z')
def mono(scale):
    return [stadium(1, scale, 0, 0), stadium(-1, scale, 0, 0), bar(scale, 0, 0)]

def vector(name, size_dp, scale):
    paths = "".join(f'\n    <path android:fillColor="#FFFFFFFF" android:pathData="{d}" />' for d in mono(scale))
    return (f'<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            f'    android:width="{size_dp}dp"\n    android:height="{size_dp}dp"\n'
            f'    android:viewportWidth="108"\n    android:viewportHeight="108">{paths}\n</vector>\n')

def render(svg, size, target):
    target.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(["rsvg-convert", "-w", str(size), "-h", str(size), str(svg), "-o", str(target)], check=True)

DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
ADAPTIVE = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@mipmap/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
"""
for module in ("app", "kernel-fixes"):
    res = ROOT / module / "src/main/res"
    for bucket, k in DENSITIES.items():
        render(ART / "asl-icon-background.svg", round(108 * k), res / f"mipmap-{bucket}/ic_launcher_background.png")
        render(ART / "asl-icon-foreground.svg", round(108 * k), res / f"mipmap-{bucket}/ic_launcher_foreground.png")
    (res / "mipmap-anydpi").mkdir(exist_ok=True)
    (res / "mipmap-anydpi/ic_launcher.xml").write_text(ADAPTIVE)
    (res / "drawable").mkdir(exist_ok=True)
    (res / "drawable/ic_launcher_monochrome.xml").write_text(vector("ic_launcher_monochrome", 108, 0.66))

app = ROOT / "app/src/main/res"
(app / "drawable/ic_stat_asl.xml").write_text(vector("ic_stat_asl", 24, 1.42))
with tempfile.TemporaryDirectory() as scratch:
    rounded = Path(scratch) / "rounded.svg"
    rounded.write_text(full.replace('<defs>', '<defs><clipPath id="r"><rect width="108" height="108" rx="24"/></clipPath>', 1)
                       .replace('<rect width="108" height="108" fill="url(#bg)"/>', '<g clip-path="url(#r)"><rect width="108" height="108" fill="url(#bg)"/>', 1)
                       .replace('\n</svg>', '\n</g></svg>'))
    render(rounded, 288, app / "drawable-nodpi/ic_magicdesk.png")
render(ART / "asl-icon.svg", 1024, ART / "asl-icon.png")
# Linux Capsule templates use a single full-bleed bitmap as their own launcher icon.
render(ART / "asl-icon.svg", 192, ART / "asl-icon-192.png")
