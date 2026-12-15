package com.qingmu.tuchuan.test;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import java.util.concurrent.atomic.AtomicReference;

/** Real Android smoke: use the actual chooser, inspect actual view resources, never restart the process. */
public final class ThemeSmoke extends Instrumentation {
    private final AtomicReference<Activity> foreground = new AtomicReference<>();
    private static final String[] LABELS = {"松林绿", "液态玻璃", "夜幕蓝", "经典黑黄"};
    private static final int[] BACKDROPS = {0xFF0C1714, 0xFF061521, 0xFF111522, 0xFF000000};
    private static final int[] BUTTONS = {0xFFA5F0C2, 0xFF9EEADB, 0xFFB5C4FF, 0xFFFFDE00};

    @Override public void onCreate(Bundle arguments) { super.onCreate(arguments); start(); }

    @Override public void onStart() {
        Bundle result = new Bundle();
        int resultCode = Activity.RESULT_CANCELED;
        try {
            Application app = (Application) getTargetContext().getApplicationContext();
            Context ctx = getTargetContext();
            ctx.getSharedPreferences("guga_tuchuan", 0).edit().putString("ui_theme", "classic").commit();
            app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityResumed(Activity a) {
                    if (a.getClass().getSimpleName().equals("MainActivity")) foreground.set(a);
                }
                @Override public void onActivityCreated(Activity a, Bundle b) {}
                @Override public void onActivityStarted(Activity a) {}
                @Override public void onActivityPaused(Activity a) {}
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
                @Override public void onActivityDestroyed(Activity a) {}
            });
            String pkg = ctx.getPackageName();
            Intent launch = new Intent(Intent.ACTION_MAIN)
                    .setClassName(pkg, "com.qingmu.tuchuan.MainActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivitySync(launch);
            Activity initial = awaitActivity(null);
            int pid = Process.myPid();
            runOnMainSync(() -> {
                EditText ssid = edit(initial.getWindow().getDecorView(), "SSID");
                check(ssid != null,"SSID input present");
                ssid.setText("not-saved-camera-settings");
                TextView gallery = named(initial.getWindow().getDecorView(),"照片");
                check(gallery != null,"gallery tab present");
                gallery.performClick();
            });
            Activity last = initial;
            for (int i = 0; i < LABELS.length; i++) {
                final Activity active = last;
                choose(active, LABELS[i]);
                final Activity next = awaitActivity(last);
                final int index = i;
                runOnMainSync(() -> {
                    int attr=next.getResources().getIdentifier("qmBg","attr",pkg);
                    android.content.res.TypedArray ta=next.obtainStyledAttributes(new int[]{attr});
                    try { check(ta.getColor(0,0)==BACKDROPS[index],"new theme resource resolved"); }
                    finally { ta.recycle(); }
                    ViewGroup root=(ViewGroup)((ViewGroup)next.findViewById(android.R.id.content)).getChildAt(0);
                    if (index == 1) {
                        String bgName = root.getBackground().getClass().getName();
                        check(Build.VERSION.SDK_INT >= 33 ? bgName.endsWith("GlassDrawable")
                                : (root.getBackground() instanceof GradientDrawable), "glass runtime shader or legacy fallback");
                    } else {
                        check(root.getBackground() instanceof ColorDrawable
                                && ((ColorDrawable)root.getBackground()).getColor()==BACKDROPS[index],"background actually shown");
                    }
                    TextView gallery=named(root,"照片");
                    int accentAttr=next.getResources().getIdentifier("qmAccent","attr",pkg);
                    android.content.res.TypedArray colors=next.obtainStyledAttributes(new int[]{accentAttr});
                    try {
                        check(colors.getColor(0,0)==BUTTONS[index] && gallery.getCurrentTextColor()==BUTTONS[index],
                                "palette and selected tab restored");
                    } finally { colors.recycle(); }
                    EditText ssid=edit(root,"SSID");
                    check(ssid!=null && "not-saved-camera-settings".contentEquals(ssid.getText()),"unsaved camera input survives");
                    check(pid==Process.myPid(),"process not restarted");
                });
                if (index == 1 && Build.VERSION.SDK_INT >= 33) checkOptics(next);
                last = next;
            }
            result.putString("stream", "\nPASS: theme selection, glass API path, preserved UI state and API 33 live refraction checks.\n");
            resultCode = Activity.RESULT_OK;
        } catch (Throwable t) {
            result.putString("stream","\nFAIL: "+android.util.Log.getStackTraceString(t)+"\n");
        }
        finish(resultCode,result);
    }

    private void checkOptics(Activity host) {
        AtomicReference<View> old = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        android.widget.FrameLayout fixture = new android.widget.FrameLayout(host);
        final int[] phase = {0};
        android.graphics.Paint stripes = new android.graphics.Paint();
        View under = new View(host) {
            @Override protected void onDraw(android.graphics.Canvas c) {
                // Checker edges cross both axes so top/bottom refraction is observable
                // even at mdpi, where a vertical-only test chart misses that displacement.
                c.drawColor(0xff5b1714);
                stripes.setColor(0xff185b92);
                for (int y=0;y<getHeight();y+=17) {
                    for (int x=-phase[0]-16;x<getWidth();x+=16) {
                        c.drawRect(x,y,x+7,y+6,stripes);
                        c.drawRect(x+7,y+6,x+16,y+17,stripes);
                    }
                }
            }
        };
        View pane = new View(host);
        runOnMainSync(() -> {
            ViewGroup content=(ViewGroup)host.findViewById(android.R.id.content);
            old.set(content.getChildAt(0));
            fixture.setBackgroundColor(0xff101820);
            fixture.addView(under,new android.widget.FrameLayout.LayoutParams(-1,-1));
            android.widget.FrameLayout.LayoutParams lp=new android.widget.FrameLayout.LayoutParams(222,122);
            lp.leftMargin=29; lp.topMargin=80;
            fixture.addView(pane,lp);
            host.setContentView(fixture);
        });
        int[] at=new int[2];
        waitForIdleSync(); SystemClock.sleep(300);
        runOnMainSync(() -> pane.getLocationInWindow(at));
        android.graphics.Bitmap flat=screenshot();
        runOnMainSync(() -> {
            try {
                Class<?> glass=Class.forName("com.qingmu.tuchuan.GlassVisuals");
                java.lang.reflect.Method live=glass.getDeclaredMethod("livePanel", View.class,View.class,float.class,float.class);
                live.setAccessible(true);
                check(Boolean.TRUE.equals(live.invoke(null,pane,under,16f,0f)),"hardware glass attaches");
            } catch (Throwable t) { error.set(t); }
        });
        if(error.get()!=null)throw new AssertionError("attach sampled glass",error.get());
        android.graphics.Bitmap bent=screenshot();
        try {
            int edge=0, fringes=0, middle=0;
            for(int x=14;x<205;x++){
                for(int y=4;y<19;y++){
                    int a=flat.getPixel(at[0]+x,at[1]+y), b=bent.getPixel(at[0]+x,at[1]+y);
                    if(dist(a,b)>22) edge++;
                    int shiftedG=android.graphics.Color.green(b)-android.graphics.Color.green(a);
                    int shiftedR=android.graphics.Color.red(b)-android.graphics.Color.red(a);
                    if(Math.abs(shiftedG-shiftedR)>12)fringes++;
                }
                if(dist(flat.getPixel(at[0]+x,at[1]+60),bent.getPixel(at[0]+x,at[1]+60))<26)middle++;
            }
            check(edge>75 && fringes>18 && middle>130,"edge="+edge+", fringes="+fringes+", middle="+middle);
            runOnMainSync(() -> { phase[0]=5; under.invalidate(); pane.invalidate(); });
            android.graphics.Bitmap shifted=screenshot();
            int moved=0;
            for(int x=14;x<205;x++) if(dist(shifted.getPixel(at[0]+x,at[1]+10),bent.getPixel(at[0]+x,at[1]+10))>24)moved++;
            shifted.recycle();
            check(moved>30,"moving real underlay changes the refracted pixels");
        } finally {
            flat.recycle(); bent.recycle();
            runOnMainSync(() -> host.setContentView(old.get()));
        }
    }

    private android.graphics.Bitmap screenshot() {
        waitForIdleSync();
        SystemClock.sleep(350);
        android.graphics.Bitmap bmp=getUiAutomation().takeScreenshot();
        check(bmp!=null,"hardware-rendered screenshot available");
        return bmp;
    }

    private static int dist(int a,int b) {
        return Math.abs(android.graphics.Color.red(a)-android.graphics.Color.red(b))
                + Math.abs(android.graphics.Color.green(a)-android.graphics.Color.green(b))
                + Math.abs(android.graphics.Color.blue(a)-android.graphics.Color.blue(b));
    }

    private Activity awaitActivity(Activity previous) {
        long until=SystemClock.uptimeMillis()+10000;
        while (SystemClock.uptimeMillis()<until) {
            waitForIdleSync();
            Activity a=foreground.get();
            if (a!=null && a!=previous && !a.isDestroyed()) return a;
            SystemClock.sleep(100);
        }
        throw new AssertionError("screen did not refresh after choosing theme");
    }

    private void choose(Activity activity, String label) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        runOnMainSync(() -> {
            try {
                TextView theme = named(activity.getWindow().getDecorView(),"主题");
                check(theme != null && theme.performClick(),"open actual theme picker");
                java.lang.reflect.Field f=activity.getClass().getDeclaredField("themeChooser");
                f.setAccessible(true);
                android.app.AlertDialog dialog=(android.app.AlertDialog)f.get(activity);
                check(dialog != null && dialog.isShowing(),"actual dialog is showing");
                android.widget.ListView choices=dialog.getListView();
                for(int i=0;i<choices.getAdapter().getCount();i++){
                    if (label.equals(String.valueOf(choices.getAdapter().getItem(i)))) {
                        View row=choices.getAdapter().getView(i,null,choices);
                        check(choices.performItemClick(row,i,choices.getAdapter().getItemId(i)),"select actual dialog item");
                        return;
                    }
                }
                throw new AssertionError("theme not found: "+label);
            } catch(Throwable problem) { failure.set(problem); }
        });
        if(failure.get()!=null) throw new AssertionError("theme chooser interaction",failure.get());
    }
    private static void check(boolean condition,String name){if(!condition)throw new AssertionError(name);}
    private static TextView named(View v,String label){
        if(v instanceof TextView && label.contentEquals(((TextView)v).getText()))return (TextView)v;
        if(v instanceof ViewGroup){ ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++){TextView child=named(g.getChildAt(i),label);if(child!=null)return child;}
        } return null;
    }
    private static EditText edit(View v,String hint){
        if(v instanceof EditText){
            CharSequence value=((EditText)v).getHint();
            if(value!=null&&value.toString().contains(hint))return (EditText)v;
        }
        if(v instanceof ViewGroup){ ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++){EditText child=edit(g.getChildAt(i),hint);if(child!=null)return child;}
        } return null;
    }
}
