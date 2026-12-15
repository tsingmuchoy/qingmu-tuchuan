package com.qingmu.tuchuan;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.View;

/** Shared screen-space ambient scene. Glass surfaces sample this scene, never camera frames. */
final class GlassVisuals {
    private GlassVisuals() {}
    private static final java.util.WeakHashMap<View, java.util.List<java.lang.ref.WeakReference<View>>> PANELS =
            new java.util.WeakHashMap<>();

    static void backdrop(View root) {
        if (Build.VERSION.SDK_INT >= 33) attach(root, root, 0, false);
        else root.setBackgroundResource(R.drawable.bg_glass_backdrop);
    }

    static void panel(View target, View root, float radiusDp) {
        if (Build.VERSION.SDK_INT >= 33 && root != null) {
            attach(target, root, radiusDp, true);
            PANELS.computeIfAbsent(root, unused -> new java.util.ArrayList<>())
                    .add(new java.lang.ref.WeakReference<>(target));
        }
    }

    static void sceneMoved(View root) {
        java.util.List<java.lang.ref.WeakReference<View>> views = PANELS.get(root);
        if (views == null) return;
        java.util.Iterator<java.lang.ref.WeakReference<View>> i = views.iterator();
        while (i.hasNext()) {
            View v = i.next().get();
            if (v == null) i.remove();
            else if (v.isShown()) v.postInvalidateOnAnimation();
        }
    }

    private static void attach(View target, View root, float radiusDp, boolean lens) {
        try {
            target.setBackground(new GlassDrawable(target, root, radiusDp, lens));
        } catch (RuntimeException e) {
            // Keep the legible themed gradient if this device cannot construct an AGSL shader.
            if (!lens) target.setBackgroundResource(R.drawable.bg_glass_backdrop);
        }
    }

    @android.annotation.TargetApi(33)
    private static final class GlassDrawable extends Drawable {
        private static final String CODE =
                "uniform float2 pageSize; uniform float2 origin; uniform float2 size;\n" +
                "uniform float scale; uniform float corner; uniform float lens;\n" +
                "float3 scene(float2 px) {\n" +
                "  float2 p = px / max(pageSize, float2(1.0));\n" +
                "  float a = exp(-5.5 * dot(p-float2(0.12,0.25),p-float2(0.12,0.25)));\n" +
                "  float b = exp(-6.0 * dot(p-float2(0.91,0.70),p-float2(0.91,0.70)));\n" +
                "  float y = p.y + 0.13 * sin(4.0*p.x+0.6);\n" +
                "  float seam = exp(-13.0*abs(y-0.47)) + 0.52*exp(-22.0*abs(y-0.73));\n" +
                "  return float3(0.025,0.064,0.102) + a*float3(0.025,0.16,0.16)\n" +
                "      + b*float3(0.048,0.063,0.15) + seam*float3(0.02,0.056,0.066);\n" +
                "}\n" +
                "float sdf(float2 p) {\n" +
                "  float r=min(corner,min(size.x,size.y)*0.48);\n" +
                "  float2 q=abs(p-size*0.5)-(size*0.5-r);\n" +
                "  return length(max(q,0.0))+min(max(q.x,q.y),0.0)-r;\n" +
                "}\n" +
                "float delta(float slope,float ior) {\n" +
                "  float inc=atan(slope); return tan(inc-asin(sin(inc)/ior));\n" +
                "}\n" +
                "half4 main(float2 p) {\n" +
                "  float2 base=origin+p;\n" +
                "  if(lens<0.5) return half4(half3(scene(base)),1.0);\n" +
                "  float d=sdf(p);\n" +
                "  float aa=0.92*scale; float mask=1.0-smoothstep(-aa,aa,d);\n" +
                "  float edge=1.0-smoothstep(0.0,17.0*scale,max(0.0,-d));\n" +
                "  float2 grad=float2(sdf(p+float2(0.7,0.0))-sdf(p-float2(0.7,0.0)),\n" +
                "                     sdf(p+float2(0.0,0.7))-sdf(p-float2(0.0,0.7)));\n" +
                "  float2 normal=grad/max(length(grad),0.001);\n" +
                "  float power = 34.0 * scale * edge; float slope = edge * 2.2;\n" +
                "  float3 red=scene(base-normal*power*delta(slope,1.49));\n" +
                "  float3 green=scene(base-normal*power*delta(slope,1.52));\n" +
                "  float3 blue=scene(base-normal*power*delta(slope,1.55));\n" +
                "  float3 transmitted=float3(red.r,green.g,blue.b);\n" +
                "  float spec=(1.0-smoothstep(0.0,2.7*scale,abs(d+1.05*scale)))\n" +
                "     * (0.27+0.73*max(0.0,dot(normal,float2(-0.55,-0.83))));\n" +
                "  float3 color=mix(transmitted,float3(0.087,0.171,0.222),0.25)\n" +
                "      + spec*float3(0.17,0.24,0.26);\n" +
                "  return half4(half3(color*mask),half(mask));\n" +
                "}\n";
        private final android.graphics.RuntimeShader shader = new android.graphics.RuntimeShader(CODE);
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final View target, root;
        private final boolean lens;
        private final float scale, radius;
        private final int[] screen = new int[2], parent = new int[2];

        GlassDrawable(View target, View root, float radiusDp, boolean lens) {
            this.target = target; this.root = root; this.lens = lens;
            scale = target.getResources().getDisplayMetrics().density;
            radius = radiusDp * scale;
            paint.setShader(shader);
        }

        @Override public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            if (!canvas.isHardwareAccelerated()) {
                Paint solid = new Paint(Paint.ANTI_ALIAS_FLAG);
                solid.setColor(lens ? 0xDD224250 : 0xFF0D2635);
                canvas.drawRoundRect(b.left,b.top,b.right,b.bottom,radius,radius,solid);
                return;
            }
            target.getLocationInWindow(screen);
            root.getLocationInWindow(parent);
            shader.setFloatUniform("pageSize", Math.max(1,root.getWidth()), Math.max(1,root.getHeight()));
            shader.setFloatUniform("origin", screen[0]-parent[0], screen[1]-parent[1]);
            shader.setFloatUniform("size", b.width(), b.height());
            shader.setFloatUniform("scale", scale);
            shader.setFloatUniform("corner", radius);
            shader.setFloatUniform("lens", lens ? 1f : 0f);
            canvas.save();
            canvas.translate(b.left,b.top);
            canvas.drawRect(0,0,b.width(),b.height(),paint);
            canvas.restore();
        }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); invalidateSelf(); }
        @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
        @Override public int getOpacity() { return lens ? PixelFormat.TRANSLUCENT : PixelFormat.OPAQUE; }
    }
}
