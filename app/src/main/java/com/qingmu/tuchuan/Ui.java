package com.qingmu.tuchuan;

import android.graphics.Color;

/** Activity-local presentation palette. Immutable classic constants remain for photo exports and badges. */
public final class Ui {
    private Ui() {}

    static final String[] THEME_IDS = {"classic", "forest", "midnight", "glass"};
    static final String[] THEME_NAMES = {"经典黑黄", "松林绿", "夜幕蓝", "液态玻璃"};
    static int themeIndex(String id) {
        for (int i=0; i<THEME_IDS.length; i++) if (THEME_IDS[i].equals(id)) return i;
        return 0;
    }
    static int themeResource(String id) {
        return new int[]{R.style.AppTheme, R.style.AppThemeForest, R.style.AppThemeMidnight, R.style.AppThemeGlass}[themeIndex(id)];
    }
    static String chosen(android.content.Context context) {
        return context.getSharedPreferences("guga_tuchuan", 0).getString("ui_theme", "classic");
    }
    static final class Palette {
        final int BG, PANEL, PANEL_ALT, STROKE, TEXT, TEXT_DIM, ACCENT, ACCENT_TX;
        final int OK = Ui.OK, ERR = Ui.ERR, BADGE_JPG = Ui.BADGE_JPG, BADGE_NEF = Ui.BADGE_NEF, BADGE_MP4 = Ui.BADGE_MP4;
        Palette(android.content.Context c) {
            int[] attrs = {R.attr.qmBg,R.attr.qmPanel,R.attr.qmPanelAlt,R.attr.qmStroke,
                    R.attr.qmText,R.attr.qmMuted,R.attr.qmAccent,R.attr.qmInk};
            android.content.res.TypedArray a=c.obtainStyledAttributes(attrs);
            try {
                BG=a.getColor(0,Ui.BG); PANEL=a.getColor(1,Ui.PANEL); PANEL_ALT=a.getColor(2,Ui.PANEL_ALT);
                STROKE=a.getColor(3,Ui.STROKE); TEXT=a.getColor(4,Ui.TEXT); TEXT_DIM=a.getColor(5,Ui.TEXT_DIM);
                ACCENT=a.getColor(6,Ui.ACCENT); ACCENT_TX=a.getColor(7,Ui.ACCENT_TX);
            } finally { a.recycle(); }
        }
    }

    public static final int BG        = Color.rgb(0x00, 0x00, 0x00); // 纯黑底
    public static final int PANEL     = Color.rgb(0x0A, 0x0A, 0x0A); // 近黑卡片
    public static final int PANEL_ALT = Color.rgb(0x16, 0x16, 0x16); // 次级面板/按下态
    public static final int STROKE    = Color.rgb(0x2A, 0x2A, 0x2A); // 卡片描边（黑底上分层）
    public static final int TEXT      = Color.rgb(0xFF, 0xFF, 0xFF); // 正文白
    public static final int TEXT_DIM  = Color.rgb(0x9E, 0x9E, 0x9E); // 次级灰
    public static final int ACCENT    = Color.rgb(0xFF, 0xDE, 0x00); // 尼康黄
    public static final int ACCENT_TX = Color.rgb(0x00, 0x00, 0x00); // 黄底上的黑字
    public static final int OK        = Color.rgb(0x4C, 0xC3, 0x7A); // 成功绿
    public static final int ERR       = Color.rgb(0xE5, 0x5B, 0x4C); // 失败红
    // 格式徽标底色（徽标图形本体是 VectorDrawable，这三个仅作色块底衬）
    public static final int BADGE_JPG = Color.rgb(0xFF, 0xDE, 0x00);
    public static final int BADGE_NEF = Color.rgb(0x8A, 0x5C, 0xB8);
    public static final int BADGE_MP4 = Color.rgb(0xE5, 0x5B, 0x4C);
}
