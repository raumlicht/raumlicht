#!/usr/bin/env python3
"""Writes feature.svg (Play feature graphic, 1024x500): a wavy LED strip with rainbow LEDs
glowing on a dark wall, as in the launcher icon, and the app name. Render with
`resvg --use-font-file InterVariable.ttf -w 1024 -h 500 feature.svg feature.png`."""
import colorsys, math

W, H = 1024, 500
# the strip: a smooth wave across the right part, a bezier like the icon's, sampled
def wave(t):
    x = 560 + t * 380
    y = 262 - 120 * math.sin(t * math.pi * 1.75 - 0.35)
    return x, y

N = 18
pts = [wave(i / 200) for i in range(201)]
leds = [wave(0.02 + i / (N - 1) * 0.96) for i in range(N)]
def hue(i):
    r, g, b = colorsys.hsv_to_rgb((i / (N - 1)) * 0.62, 0.72, 1.0)  # red -> blue, as the icon
    return "#%02X%02X%02X" % (int(r * 255), int(g * 255), int(b * 255))

path = "M" + " L".join(f"{x:.1f},{y:.1f}" for x, y in pts)
out = [f'''<svg xmlns="http://www.w3.org/2000/svg" width="{W}" height="{H}" viewBox="0 0 {W} {H}">
<defs>
  <radialGradient id="bg" cx="0.68" cy="0.5" r="0.75">
    <stop offset="0" stop-color="#25254A"/>
    <stop offset="1" stop-color="#121224"/>
  </radialGradient>
  <filter id="glow" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="22"/></filter>
  <filter id="halo" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="6"/></filter>
</defs>
<rect width="{W}" height="{H}" fill="url(#bg)"/>''']
# light thrown on the wall
out.append('<g filter="url(#glow)" opacity="0.55">')
for i, (x, y) in enumerate(leds):
    out.append(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="34" fill="{hue(i)}"/>')
out.append('</g>')
out.append(f'<path d="{path}" fill="none" stroke="#5A5A7A" stroke-width="16" stroke-linecap="round" stroke-linejoin="round"/>')
out.append('<g filter="url(#halo)" opacity="0.9">')
for i, (x, y) in enumerate(leds):
    out.append(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="13" fill="{hue(i)}"/>')
out.append('</g>')
for i, (x, y) in enumerate(leds):
    out.append(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="9" fill="{hue(i)}"/>')
    out.append(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="4" fill="#FFFFFF" opacity="0.7"/>')
out.append('''<text x="72" y="250" font-family="Inter" font-weight="700" font-size="84" fill="#FFFFFF" letter-spacing="-1">Raumlicht</text>
<text x="75" y="304" font-family="Inter" font-weight="500" font-size="29" fill="#B8B8D8">LED-Streifen im Raum · für WLED</text>
</svg>''')
open("feature.svg", "w").write("\n".join(out) + "\n")
