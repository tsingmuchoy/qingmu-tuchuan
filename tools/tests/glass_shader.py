#!/usr/bin/env python3
"""Optional desktop Skia smoke test (pip install skia-python); not an Android driver test."""
import json
import re
from pathlib import Path
import skia
import numpy as np

root = Path(__file__).resolve().parents[2]
text = (root / "app/src/main/java/com/qingmu/tuchuan/GlassVisuals.java").read_text()
strings = text.split("String CODE =", 1)[1].split("private final android.graphics.RuntimeShader", 1)[0]
code = "".join(json.loads(q) for q in re.findall(r'"(?:[^"\\]|\\.)*"', strings))
def render(src, lens=1.0, x=28.0, y=200.0):
    shader = skia.RuntimeEffect.MakeForShader(src)
    builder = skia.RuntimeShaderBuilder(shader)
    for name, value in {"pageSize":[360.,780.], "origin":[x,y], "size":[302.,144.],
                        "scale":1., "corner":14., "lens":lens}.items():
        builder.setUniform(name, value)
    surface = skia.Surface(302,144)
    surface.getCanvas().clear(skia.ColorTRANSPARENT)
    surface.getCanvas().drawRect(skia.Rect.MakeWH(302,144),skia.Paint(Shader=builder.makeShader()))
    return surface.makeImageSnapshot().toarray().astype(int)

glass = render(code)
flat = render(code.replace("34.0 * scale * edge","0.0 * scale * edge"))
no_dispersion = render(code.replace("1.49","1.52").replace("1.55","1.52"))
moved = render(code, x=20., y=280.)
assert glass[0,0,3] < 4 and glass[60,120,3] == 255, "corners clip correctly"
assert np.array_equal(glass[40:104,40:260],flat[40:104,40:260]), "center must stay undistorted"
assert np.count_nonzero(glass-flat) > 200, "lens must displace actual samples, not just tint"
assert np.count_nonzero(glass-no_dispersion) > 60, "RGB channels must sample separately"
assert np.count_nonzero(glass-moved) > 4000, "re-sample as panel moves over the background"
print("PASS: exact SkSL compiled; center, rounded clip, refraction, independent RGB and position-dependent sampling.")
