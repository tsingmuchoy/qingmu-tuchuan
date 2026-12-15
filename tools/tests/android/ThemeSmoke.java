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
                last = next;
            }
            result.putString("stream", "\nPASS: live theme selection, paint resources, glass API path, selected tab and unsaved camera input.\n");
            resultCode = Activity.RESULT_OK;
        } catch (Throwable t) {
            result.putString("stream","\nFAIL: "+android.util.Log.getStackTraceString(t)+"\n");
        }
        finish(resultCode,result);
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
