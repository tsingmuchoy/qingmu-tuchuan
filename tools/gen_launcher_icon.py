#!/usr/bin/env python3
"""Regenerate black rainbow-aperture launcher vectors and the matching SVG."""
from pathlib import Path
from math import sqrt, cos, sin, pi
from xml.sax.saxutils import quoteattr
ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "app/src/main/res"
ANDROID = "http://schemas.android.com/apk/res/android"
# The original B blade lines extend from the vertices of the center hexagon
# along tangents to the original outer circle. Color the existing sectors.
P=(54,43.6); V=(16.8,-10.4); C=54; R=26
x,y=P[0]-C,P[1]-C; a=V[0]**2+V[1]**2; b=2*(x*V[0]+y*V[1]); c=x*x+y*y-R*R
t=(-b+sqrt(b*b-4*a*c))/(2*a)
E=(P[0]+t*V[0],P[1]+t*V[1])
def rotate(p,j):
    q=j*pi/3; x,y=p[0]-C,p[1]-C
    return C+x*cos(q)-y*sin(q),C+x*sin(q)+y*cos(q)
def pt(p): return f'{p[0]:.4f} {p[1]:.4f}'
colors=['#FF5363','#FF963F','#FFE152','#4DDE83','#4AA8FF','#AF75F5']
parts=[(f'M54 54 L{pt(rotate(P,j-1))} L{pt(rotate(E,j-1))} A26 26 0 0 1 {pt(rotate(E,j))} L{pt(rotate(P,j))} Z',color) for j,color in enumerate(colors)]
open_path='M54 43 L63.5 48.5 V59.5 L54 65 L44.5 59.5 V48.5 Z'
line_path=' '.join(f'M{pt(rotate((P[0]-6,P[1]+3.7),j))} L{pt(rotate(E,j))}' for j in range(6))

def vector(mono=False):
    paths=[]
    for j,(d,color) in enumerate(parts):
        if mono:
            # Same leaves with transparent negative space, so no black path is tinted by the launcher.
            midpoint=rotate((57.1,36.6),j)
            def inner(p): return tuple(m+(q-m)*.89 for q,m in zip(p,midpoint))
            u,v=rotate(P,j-1),rotate(P,j)
            e,f=rotate(E,j-1),rotate(E,j)
            d=f'M{pt(inner(u))} L{pt(inner(e))} A23.14 23.14 0 0 1 {pt(inner(f))} L{pt(inner(v))} Z'
            color="#FFFFFF"
        paths.append(f'    <path android:fillColor="{color}" android:pathData={quoteattr(d)} />')
    if not mono:
        paths.append(f'    <path android:fillColor="#00000000" android:strokeColor="#000000" android:strokeWidth="2.8" android:pathData={quoteattr(line_path)} />')
        paths.append(f'    <path android:fillColor="#000000" android:pathData={quoteattr(open_path)} />')
    return (f'<vector xmlns:android="{ANDROID}" android:width="108dp" android:height="108dp"\n'
            '    android:viewportWidth="108" android:viewportHeight="108">\n'
            + '\n'.join(paths) + '\n</vector>\n')

def main():
    (RES / "drawable/ic_launcher_foreground.xml").write_text(vector(),encoding="utf-8")
    (RES / "drawable/ic_launcher_monochrome.xml").write_text(vector(True),encoding="utf-8")
    (RES / "values/ic_launcher_background.xml").write_text(
        '<resources><color name="ic_launcher_background">#000000</color></resources>\n',
        encoding="utf-8")
    mark='\n'.join(f'<path fill="{col}" d="{d}"/>' for d,col in parts)
    mark+=f'\n<path d="{line_path}" fill="none" stroke="#000000" stroke-width="2.8"/><path d="{open_path}" fill="#000000"/>'
    svg=(f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="18 18 72 72" role="img" aria-label="清木图传 / 六色光孔">\n'
        '<rect x="18" y="18" width="72" height="72" rx="16.5" fill="#000000"/>\n'
        + mark + '\n</svg>\n')
    (ROOT / "docs/branding/qingmu-launcher.svg").write_text(svg,encoding="utf-8")

if __name__ == "__main__":
    main()
