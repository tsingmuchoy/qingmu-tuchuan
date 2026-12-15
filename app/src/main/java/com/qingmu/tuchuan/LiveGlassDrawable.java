package com.qingmu.tuchuan;

import android.annotation.TargetApi;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewParent;
import android.widget.AbsListView;
import android.widget.ImageView;

/** A GPU-only, panel-sized replay of a real sibling/underlay; never a screenshot of the entire window. */
@TargetApi(33)
final class LiveGlassDrawable extends Drawable {
    // Straight alpha at the input is not assumed: Android supplies premultiplied samples.
    private static final String CODE =
            "uniform shader underlay; uniform float2 size; uniform float pad,density,radius,tint;\n" +
            "float bend(float slope,float ior) {\n" +
            "  float inc=atan(slope); return tan(inc-asin(sin(inc)/ior));\n" +
            "}\n" +
            "half4 main(float2 uv) {\n" +
            "  float2 p=uv-pad; float2 c=p-size*0.5;\n" +
            "  float2 q=abs(c)-size*0.5+radius; float2 outer=max(q,0.0);\n" +
            "  float k=length(outer); float d=k+min(max(q.x,q.y),0.0)-radius;\n" +
            "  float coverage=1.0-smoothstep(-0.75,0.75,d);\n" +
            "  if(coverage<=0.0) return half4(0.0);\n" +
            "  float bevel=min(22.0*density,min(size.x,size.y)*0.38); float inset=max(-d,0.0);\n" +
            "  float roll=1.0-smoothstep(0.0,bevel,inset);\n" +
            "  float3 scene; float highlight=0.0;\n" +
            "  if(roll>0.0) {\n" +
            "    float2 normal=sign(c)*(k>0.001?outer/max(k,0.001):(q.x>q.y?float2(1,0):float2(0,1)));\n" +
            "    float slope=roll*2.35; float depth=48.0*density*roll;\n" +
            "    float3 travel=float3(bend(slope,1.43),bend(slope,1.52),bend(slope,1.61))*depth;\n" +
            "    scene=float3(underlay.eval(uv-normal*travel.r).r,underlay.eval(uv-normal*travel.g).g,\n" +
            "                 underlay.eval(uv-normal*travel.b).b);\n" +
            "    float side=dot(normal,float2(-0.60,-0.8));\n" +
            "    float lobe=0.27+0.73*max(side,0.0)+0.30*max(-side,0.0);\n" +
            "    float crest=smoothstep(0.1*density,1.25*density,inset)\n" +
            "       *(1.0-smoothstep(1.8*density,5.4*density,inset));\n" +
            "    highlight=crest*0.34*lobe;\n" +
            "  } else { scene=underlay.eval(uv).rgb; }\n" +
            "  float luma=dot(scene,float3(0.2126,0.7152,0.0722));\n" +
            "  float protect=smoothstep(0.37,0.92,luma)*mix(0.32,0.12,roll);\n" +
            "  float3 col=mix(scene,float3(0.047,0.103,0.128),clamp(tint+protect-roll*0.17,0.04,0.86));\n" +
            "  col=mix(col,float3(0.71,0.89,0.96),highlight);\n" +
            "  return half4(half3(col*coverage),half(coverage));\n" +
            "}\n";

    private final View target, source;
    private final float density, corner, tint;
    private final Drawable fallback;
    private final RuntimeShader shader = new RuntimeShader(CODE);
    private final RenderNode node = new RenderNode("Qingmu.optical-underlay");
    private final int[] targetAt = new int[2], sourceAt = new int[2];
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int w, h, pad;
    private boolean broken;

    LiveGlassDrawable(View target, View source, float cornerDp, float tint, Drawable fallback) {
        this.target = target;
        this.source = source;
        this.density = target.getResources().getDisplayMetrics().density;
        this.corner = cornerDp * density;
        this.tint = tint;
        this.fallback = fallback;
        this.fill.setColor(0xFF152D3D);
    }

    static boolean separate(View target, View source) {
        if (target == source || source == null) return false;
        for (ViewParent p = target.getParent(); p != null; p = p.getParent()) if (p == source) return false;
        for (ViewParent p = source.getParent(); p != null; p = p.getParent()) if (p == target) return false;
        return true;
    }

    private void initGeometry(int width, int height) {
        w = width;
        h = height;
        pad = (int)Math.ceil(37f*density);
        node.setPosition(-pad, -pad, w+pad, h+pad);
        shader.setFloatUniform("size", w, h);
        shader.setFloatUniform("pad", pad);
        shader.setFloatUniform("density", density);
        shader.setFloatUniform("radius", Math.min(corner,Math.min(w,h)*0.49f));
        shader.setFloatUniform("tint", tint);
        node.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader,"underlay"));
    }

    @Override public void draw(Canvas canvas) {
        Rect b=getBounds();
        if (b.isEmpty()) return;
        if (broken || !canvas.isHardwareAccelerated() || !source.isShown() || !separate(target,source)
                || source.getWidth()<=0 || source.getHeight()<=0
                || (source instanceof ImageView && ((ImageView)source).getDrawable()==null)
                || (source instanceof AbsListView && ((AbsListView)source).getChildCount()==0)) {
            drawFallback(canvas,b);
            return;
        }
        try {
            if (w != b.width() || h != b.height()) initGeometry(b.width(),b.height());
            source.getLocationInWindow(sourceAt);
            target.getLocationInWindow(targetAt);
            Canvas rec=node.beginRecording(w+pad*2,h+pad*2);
            try {
                rec.drawColor(0xFF122632);
                rec.translate(pad+sourceAt[0]-targetAt[0]-b.left,pad+sourceAt[1]-targetAt[1]-b.top);
                rec.scale(source.getScaleX(),source.getScaleY());
                rec.clipRect(0,0,source.getWidth(),source.getHeight());
                source.draw(rec);
            } finally {
                node.endRecording();
            }
            int save=canvas.save();
            try {
                canvas.translate(b.left,b.top);
                canvas.drawRenderNode(node);
            } finally {
                canvas.restoreToCount(save);
            }
        } catch (RuntimeException e) {
            broken=true;
            node.discardDisplayList();
            drawFallback(canvas,b);
        }
    }

    private void drawFallback(Canvas canvas,Rect b) {
        if(fallback!=null){fallback.setBounds(b);fallback.draw(canvas);}
        else canvas.drawRoundRect(b.left,b.top,b.right,b.bottom,corner,corner,fill);
    }

    @Override public void setAlpha(int alpha) {
        node.setAlpha(alpha/255f);
        fill.setAlpha(alpha);
        if(fallback!=null)fallback.setAlpha(alpha);
        invalidateSelf();
    }
    @Override public void setColorFilter(ColorFilter cf) {
        if(fallback!=null)fallback.setColorFilter(cf);
        invalidateSelf();
    }
    @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
