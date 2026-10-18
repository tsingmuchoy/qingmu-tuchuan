package com.qingmu.tuchuan;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 全局诊断日志：协议层每个关键节点都打这里（连接阶段/操作码/响应码/重连/续传偏移）。
 * 上限 300 行环形缓冲，UI 诊断页订阅 Listener 实时刷新；一键复制全部靠 getAllText()。
 * 真机联调的灵魂——没有相机在手时，代码正确性全靠这份日志回溯。
 *
 * v0.6.4 落盘：每行经单线程后台队列追加写入 filesDir/diag_log.txt（滚动上限约 200KB，
 * 超限在写线程内截断保留尾部约 160KB）；init() 在启动时把盘上尾部载入内存缓冲接续显示，
 * 诊断页复制到的内容与盘上一致。起因实锤：Z fc 本人 v0.6.3 下载 9 张全部失败，但旧版
 * 纯内存缓冲随 App 重开即丢、现场证据灭失——落盘后失败现场可跨重启保留。
 * 全部落盘操作 try/catch 兜底：写盘失败绝不影响主流程（日志调用点含协议热路径）。
 */
public final class Diag {
    public static final int MAX_LINES = 300;

    /** 落盘滚动上限：文件超过约 200KB 时截断保留尾部约 160KB */
    private static final long FILE_MAX_BYTES = 200 * 1024;
    private static final long FILE_KEEP_BYTES = 160 * 1024;
    private static final String FILE_NAME = "diag_log.txt";

    public interface Listener { void onNewLine(); }

    private static final List<String> LINES = new ArrayList<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static volatile Listener listener;

    private static volatile File logFile;
    private static volatile boolean fileLoaded = false;
    /** 落盘单线程队列：保证追加顺序与 log() 调用顺序一致，协议线程只做非阻塞入队 */
    private static final ExecutorService persistExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "diag-persist");
        t.setDaemon(true);
        return t;
    });

    private Diag() {}

    public static void setListener(Listener l) { listener = l; }

    /**
     * 启动时调用一次：定位落盘文件并把上次运行留下的尾部日志载入内存缓冲，
     * 使诊断页一打开就接续显示上次现场（尤其下载失败行）。重复调用无副作用。
     */
    public static synchronized void init(Context ctx) {
        if (logFile != null) return;
        try {
            logFile = new File(ctx.getApplicationContext().getFilesDir(), FILE_NAME);
            if (!fileLoaded && logFile.exists()) {
                fileLoaded = true;
                BufferedReader br = new BufferedReader(new FileReader(logFile));
                String line;
                List<String> disk = new ArrayList<>();
                while ((line = br.readLine()) != null) disk.add(line);
                br.close();
                int from = Math.max(0, disk.size() - MAX_LINES);
                for (int i = from; i < disk.size(); i++) LINES.add(disk.get(i));
                if (!disk.isEmpty()) {
                    LINES.add(FMT.format(new Date()) + "  [DIAG] 已从落盘载入上次日志尾部 "
                            + (disk.size() - from) + " 行（文件共 " + disk.size() + " 行，跨重启保留）");
                }
            }
        } catch (Exception ignore) {
            // 载入失败不许挡住启动；内存缓冲照常工作
            logFile = null;
        }
    }

    public static synchronized void log(String msg) {
        String line = FMT.format(new Date()) + "  " + msg;
        LINES.add(line);
        while (LINES.size() > MAX_LINES) LINES.remove(0);
        persistAppend(line);
        Listener l = listener;
        if (l != null) l.onNewLine();
    }

    /** 带标签的协议日志：op 名 + 结果，格式统一方便联调时 grep */
    public static void op(String op, String detail) { log("[" + op + "] " + detail); }

    public static synchronized String getAllText() {
        StringBuilder sb = new StringBuilder();
        for (String s : LINES) sb.append(s).append('\n');
        return sb.toString();
    }

    public static synchronized List<String> snapshot() { return new ArrayList<>(LINES); }

    /** 清内存缓冲并同步截断落盘文件（诊断页「清空」按钮口径：屏上与盘上一致清掉） */
    public static synchronized void clear() {
        LINES.clear();
        final File f = logFile;
        if (f != null) {
            try {
                persistExec.execute(() -> {
                    try {
                        FileWriter fw = new FileWriter(f, false);
                        fw.write("");
                        fw.close();
                    } catch (Exception ignore) {}
                });
            } catch (Exception ignore) {}
        }
    }

    /** 异步追加一行到落盘文件；队列拒绝/文件未就绪时静默放弃，绝不抛回调用方 */
    private static void persistAppend(final String line) {
        final File f = logFile;
        if (f == null) return;
        try {
            persistExec.execute(() -> {
                try {
                    FileWriter fw = new FileWriter(f, true);
                    fw.write(line);
                    fw.write('\n');
                    fw.close();
                    if (f.length() > FILE_MAX_BYTES) trimToTail(f);
                } catch (Exception ignore) {
                    // 落盘失败不许影响主流程
                }
            });
        } catch (Exception ignore) {}
    }

    /** 滚动截断：只保留尾部约 FILE_KEEP_BYTES（对齐到行首），头部加一行截断标记 */
    private static void trimToTail(File f) {
        try {
            long len = f.length();
            if (len <= FILE_MAX_BYTES) return;
            byte[] all = new byte[(int) len];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int off = 0, r;
            while (off < all.length && (r = in.read(all, off, all.length - off)) > 0) off += r;
            in.close();
            int start = (int) Math.max(0, len - FILE_KEEP_BYTES);
            while (start < all.length && all[start] != '\n') start++; // 对齐到下一行行首
            if (start < all.length && all[start] == '\n') start++;
            FileWriter fw = new FileWriter(f, false);
            fw.write("……（旧日志已滚动截断，仅保留尾部）\n");
            fw.write(new String(all, start, all.length - start, "UTF-8"));
            fw.close();
        } catch (Exception ignore) {}
    }
}
