#!/usr/bin/env python3
"""Run production optical code over a high-frequency, moveable test texture with Skia."""
from pathlib import Path
import json, re
import skia
import numpy as np

app=Path(__file__).resolve().parents[2]/"app/src/main/java/com/qingmu/tuchuan"
s=(app/"LiveGlassDrawable.java").read_text().split("String CODE =",1)[1].split("private final View",1)[0]
code=''.join(json.loads(i) for i in re.findall(r'"(?:[^"\\]|\\.)*"',s))
def draw(src,phase):
    effect=skia.RuntimeEffect.MakeForShader(src)
    child_code='half4 main(float2 p) {float v=step(7.0,mod(p.x+'+str(float(phase))+',16.0)); return half4(mix(float3(0.12,0.18,0.24),float3(0.32,0.36,0.35),v),1.0);}'
    child=skia.RuntimeShaderBuilder(skia.RuntimeEffect.MakeForShader(child_code)).makeShader()
    sh=skia.RuntimeShaderBuilder(effect)
    sh.setChild("underlay",child)
    for k,v in {"size":[222.,122.],"pad":37.,"density":1.,"radius":16.,"tint":0.}.items():
        sh.setUniform(k,v)
    surf=skia.Surface(296,196); surf.getCanvas().clear(skia.ColorTRANSPARENT)
    surf.getCanvas().drawRect(skia.Rect.MakeWH(296,196),skia.Paint(Shader=sh.makeShader()))
    return surf.makeImageSnapshot().toarray().astype(int)
real=draw(code,0)
no_refraction=draw(code.replace('48.0*density*roll','0.0*density*roll'),0)
no_dispersion=draw(code.replace('1.43','1.52').replace('1.61','1.52'),0)
shifted=draw(code,5)
assert real[37,37,3]<3 and real[100,100,3]==255
assert np.array_equal(real[70:130,75:200],no_refraction[70:130,75:200]),'center stays aligned'
assert np.count_nonzero(real-no_refraction)>1500,'refraction visibly shifts actual underlay samples'
assert np.count_nonzero(real-no_dispersion)>500,'color channels diverge on texture edges'
assert np.count_nonzero(real[39:54]-shifted[39:54])>350,'moving background changes refracted band'
print("PASS: exact live SkSL, true underlay sampling, RGB dispersion, steady center and moving refraction.")
