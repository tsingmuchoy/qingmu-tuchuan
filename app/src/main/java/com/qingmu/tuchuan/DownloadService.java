package com.qingmu.tuchuan;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 下载前台 Service：队列顺序下载，通知栏显示进度，WakeLock 保活。
 *
 * 续传/降级链（全程记诊断）：
 *  0) v0.6.2 起客户端 downloadObject 本身是断点续传型：GetObject 整流被相机提前收尾时，
 *     同会话内自动转 GetPartialObject 从已收偏移续拉（短读接受、分块自适应缩小、[DL] 全程记录），
 *     本 Service 的 .part 机制降为跨会话/跨重连的外层安全网
 *  1) .part 存在 → GetPartialObject 从 .part 长度续传（profile 禁用 Partial 时直接走 3）
 *  2) Partial 相机报错（响应码非 OK）→ 删 .part，整文件 GetObject 重下一次
 *  3) IO 断裂 → PtpIpClient.reconnect() 指数退避重连+重建会话，成功则从 .part 继续（最多 4 轮）
 * 成品先落在 App 专属目录，校验长度后经 MediaStore 发布到 Pictures/QingmuTuchuan 并登记防重复。
 *
 * v0.6.4 全链审计加固（Z fc 本人实测 v0.6.3 下载 9/9 全灭、列表正常而起）：
 *  A)【实锤】旧降级判定用的是 try 之前定格的陈旧 offset：整流已写入 .part 大量字节、
 *     续拉被拒时 catch 里 offset 仍为 0 →「offset>0 才整传重试」永不成立，文件直接判死。
 *     改为不看 offset、首次相机拒绝一律删 .part 整传重试一次（日志打 .part 实际长度）；
 *     Partial 被拒走客户端专用码 RC_PARTIAL_REJECTED，同路重试。
 *  B)【加固】队列会话自愈：每 Job 前会话已断先重连；连续 2 个 Job 被相机以协议错误
 *     拒绝时，下一 Job 前强制断开+重建会话（整队至多 2 次），不再整队在坏会话上陪葬。
 *  C)【实锤】发布（存入相册）失败旧实现与传输失败不分：文件明明已完整落盘仍报
 *     「下载失败」。改为发布单独成败：成品保留在 incoming、登记已下载，队列汇总单列
 *     「已下载但存入相册失败」计数；再次点下载时只重试发布、不重下整文件。
 *  D) 本地写盘失败（RC_LOCAL_WRITE_FAIL，多为手机存储满）直接如实失败，不怪相机不重连。
 */
public class DownloadService extends Service {

    public static class Job {
        public final int handle; public final String filename; public final long size;
        /** v0.6.3：size 来自 ObjectInfo 跨会话缓存（未向相机核实）——长度校验与缓存大小冲突时走淘汰+重取 */
        public final boolean sizeFromCache;
        public Job(int handle, String filename, long size) { this(handle, filename, size, false); }
        public Job(int handle, String filename, long size, boolean sizeFromCache) {
            this.handle = handle; this.filename = filename; this.size = size;
            this.sizeFromCache = sizeFromCache;
        }
    }

    public interface Listener {
        void onJobStart(int index, int total, Job job);
        void onProgress(Job job, long fileDone);
        /** ok=false 为下载失败（error 带该文件具体原因）；ok=true 且 error 非空表示文件已下载、
         *  但存入相册失败（v0.6.4 发布与传输分开成败），error 为单独提示 */
        void onJobDone(Job job, boolean ok, String error);
        /** v0.6.4：publishFailCount 单列「已下载但存入相册失败」的文件数，不并入 failCount */
        void onQueueDone(int okCount, int failCount, int publishFailCount);
    }

    /** v0.6.4 下载失败分类：队列自愈与汇总分列都按它走，不再只看一句异常文案 */
    static final int KIND_OTHER = 0, KIND_PROTO_RC = 1, KIND_IO = 2,
            KIND_RESUME = 3, KIND_LENGTH = 4, KIND_PUBLISH = 5;

    static class JobFailException extends Exception {
        final int kind;
        JobFailException(int kind, String msg) { super(msg); this.kind = kind; }
    }

    private static final List<Job> QUEUE = new ArrayList<>();
    private static final Set<String> PENDING = new HashSet<>();
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    public static volatile Listener listener;
    private static final String CHANNEL = "guga_dl";
    private static final int NOTIF_ID = 42;

    public static void enqueue(Context ctx, List<Job> jobs) {
        synchronized (QUEUE) { QUEUE.addAll(jobs); }
        synchronized (PENDING) { for (Job j : jobs) PENDING.add(j.filename); }
        Intent i = new Intent(ctx, DownloadService.class);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i); else ctx.startService(i);
        Diag.op("DL", "入队 " + jobs.size() + " 个文件，队列共 " + QUEUE.size());
    }

    /** 该文件名是否已在下载队列/正在下载（v0.3 自动回传去重用） */
    public static boolean hasPending(String filename) {
        synchronized (PENDING) { return filename != null && PENDING.contains(filename); }
    }

    public static boolean isRunning() { return RUNNING.get(); }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "图传下载", NotificationManager.IMPORTANCE_LOW));
        }
        startForeground(NOTIF_ID, buildNotif("清木图传", "准备下载…", -1));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (RUNNING.compareAndSet(false, true)) {
            Thread t = new Thread(this::workLoop, "guga-dl");
            // v0.6.2：下载线程未捕获异常只记 [GUARD]，不许直达系统默认处理器杀进程
            t.setUncaughtExceptionHandler((th, ex) ->
                    Diag.op("GUARD", "下载线程未捕获异常（已拦截，App 未退出）：" + ex));
            t.start();
        }
        return START_STICKY;
    }

    private Notification buildNotif(String title, String text, int percent) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_download)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true);
        if (percent >= 0) b.setProgress(100, percent, false); else b.setProgress(0, 0, true);
        return b.build();
    }

    private void notifyProgress(String text, int percent) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(NOTIF_ID, buildNotif("清木图传 · 下载中", text, percent));
    }

    private void workLoop() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        PowerManager.WakeLock wl = pm != null ? pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "guga:dl") : null;
        int ok = 0, fail = 0, pubFail = 0, index = 0;
        int consecProtoFails = 0, forcedRebuilds = 0; // v0.6.4 队列会话自愈计数
        try {
            while (true) {
                Job job;
                int total;
                synchronized (QUEUE) {
                    if (QUEUE.isEmpty()) break;
                    job = QUEUE.remove(0);
                    total = QUEUE.size() + index + 1;
                }
                index++;
                // v0.6.4 队列会话自愈：连续 2 个 Job 被相机以协议错误拒绝 → 疑似会话已坏，
                // 下一 Job 前强制断开（downloadOne 开头会走重连重建会话），整队至多强制重建 2 次
                if (consecProtoFails >= 2 && forcedRebuilds < 2) {
                    forcedRebuilds++;
                    consecProtoFails = 0;
                    Diag.op("DL", "连续多个文件被相机以协议错误拒绝，疑似会话已坏：强制断开并重建会话后继续队列（第 "
                            + forcedRebuilds + "/2 次）");
                    try {
                        PtpIpClient c = AppState.get().client;
                        if (c != null) c.disconnect();
                    } catch (Exception ignore) {}
                }
                if (wl != null) wl.acquire(10 * 60 * 1000L);
                Listener l = listener;
                if (l != null) l.onJobStart(index, total, job);
                String err = null;
                boolean jobOk = false, jobPubFail = false;
                try {
                    downloadOne(job);
                    ok++;
                    jobOk = true;
                    consecProtoFails = 0;
                } catch (JobFailException e) {
                    err = e.getMessage();
                    if (e.kind == KIND_PUBLISH) {
                        // 文件已完整落盘：单列计数，不算下载失败（onJobDone 以 ok=true+提示回调）
                        pubFail++;
                        jobPubFail = true;
                        consecProtoFails = 0;
                        Diag.op("DL", "文件已下载但存入相册失败 " + job.filename + "：" + err);
                    } else {
                        fail++;
                        consecProtoFails = e.kind == KIND_PROTO_RC ? consecProtoFails + 1 : 0;
                        Diag.op("DL", "文件失败 " + job.filename + "：" + err);
                    }
                } catch (Exception e) {
                    err = e.getMessage();
                    fail++;
                    consecProtoFails = 0;
                    Diag.op("DL", "文件失败 " + job.filename + "：" + err);
                } finally {
                    if (wl != null && wl.isHeld()) wl.release();
                }
                if (l != null) {
                    if (jobPubFail) l.onJobDone(job, true, err);
                    else l.onJobDone(job, jobOk, err);
                }
                synchronized (PENDING) { PENDING.remove(job.filename); }
            }
        } finally {
            RUNNING.set(false);
            Listener l = listener;
            if (l != null) l.onQueueDone(ok, fail, pubFail);
            Diag.op("DL", "队列结束：成功 " + ok + "，失败 " + fail
                    + (pubFail > 0 ? "，已下载但存入相册失败 " + pubFail : ""));
            stopForeground(true);
            stopSelf();
        }
    }

    private void downloadOne(Job job) throws Exception {
        PtpIpClient client = AppState.get().client;
        if (client == null) throw new JobFailException(KIND_OTHER, "PTP 客户端不存在（未连接）");
        SharedPreferences prefs = getSharedPreferences("guga_tuchuan", MODE_PRIVATE);
        Set<String> done = new HashSet<>(prefs.getStringSet("done_files", new HashSet<>()));
        File dir = new File(getExternalFilesDir(null), "incoming");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File part = new File(dir, job.filename + ".part");
        File fin = new File(dir, job.filename);

        // v0.6.4：上次已完整下载、但存入相册失败（或发布前进程退出）的成品还躺在 incoming——
        // 长度与任务一致就只重试发布、不重下整文件；长度对不上视为残件，删除后走正常下载
        if (fin.exists()) {
            if (job.size > 0 && fin.length() == job.size) {
                Diag.op("DL", job.filename + " 已有完整成品在 App 目录（上次存入相册未完成），只重试存入相册");
                try {
                    publishToGallery(fin, job.filename);
                } catch (Exception pe) {
                    throw new JobFailException(KIND_PUBLISH, "已下载，但存入相册失败：" + pe.getMessage());
                }
                //noinspection ResultOfMethodCallIgnored
                fin.delete();
                done.add(job.filename);
                prefs.edit().putStringSet("done_files", done).apply();
                DownloadRecord.add(getApplicationContext(), job.filename, job.handle, job.size);
                Diag.op("DL", "完成并已存入相册 Pictures/QingmuTuchuan/" + job.filename + "（发布重试，未重新下载）");
                return;
            }
            Diag.op("DL", job.filename + " 在 App 目录的旧成品长度与任务不符（" + fin.length()
                    + " vs " + job.size + "），删除后重新下载");
            //noinspection ResultOfMethodCallIgnored
            fin.delete();
        }
        if (done.contains(job.filename)) {
            Diag.op("DL", job.filename + " 已在相册记录中，跳过");
            return;
        }
        // v0.6.4 队列会话自愈（单 Job 侧）：会话已断开（含队列层强制断开的情形）先重连重建再开下
        if (!client.isConnected()) {
            Diag.op("DL", job.filename + "：会话已断开，先自动重连再下载");
            if (!client.reconnect(AppState.get().network)) {
                throw new JobFailException(KIND_IO, "会话已断开且自动重连失败");
            }
        }

        boolean fullRetried = false;
        int ioCycles = 0;
        final long[] expect = { job.size }; // 期望大小：默认任务值；v0.6.3 缓存冲突重取 Info 后可被修正
        boolean cacheRefreshed = false;
        downloadAttempt:
        while (true) {
          while (true) {
            long offset = part.exists() ? part.length() : 0;
            if (expect[0] > 0 && offset > expect[0]) {
                Diag.op("DL", ".part 比目标还大，删除重下：" + job.filename);
                //noinspection ResultOfMethodCallIgnored
                part.delete(); offset = 0;
            }
            if (expect[0] > 0 && offset == expect[0] && offset > 0) {
                Diag.op("DL", job.filename + " .part 已完整，直接进入发布");
                break;
            }
            Diag.op("DL", "开始下载 " + job.filename + " 总 " + PhotoItem.fmtSize(expect[0])
                    + (offset > 0 ? "，从偏移 " + offset + " 续传" : "，整文件"));
            try (FileOutputStream fos = new FileOutputStream(part, offset > 0)) {
                final long off0 = offset;
                final long[] lastNotify = {0};
                client.downloadObject(job.handle, expect[0], offset, fos, doneBytes -> {
                    // client 回调口径统一为「文件内绝对字节数」（整传从 0 起、续传含已有偏移）
                    Listener l = listener;
                    if (l != null) l.onProgress(job, doneBytes);
                    long now = System.currentTimeMillis();
                    if (now - lastNotify[0] > 400) {
                        lastNotify[0] = now;
                        int pct = expect[0] > 0 ? (int) (doneBytes * 100 / expect[0]) : -1;
                        notifyProgress(job.filename + "  " + PhotoItem.fmtSize(doneBytes) + "/" + PhotoItem.fmtSize(expect[0]), pct);
                    }
                });
                break; // 下载成功
            } catch (PtpIpClient.PtpException e) {
                if (e.responseCode == PtpIpClient.RC_RESUME_EXHAUSTED) {
                    // v0.6.2：客户端内续拉已达上限——.part 里的已收字节有效，保留待下次继续，不删不重下
                    throw new JobFailException(KIND_RESUME, "下载多次中断未完成（已收部分已保留为断点，下次点下载会继续）：" + e.getMessage());
                } else if (e.responseCode == PtpIpClient.RC_LOCAL_WRITE_FAIL) {
                    // v0.6.4：本地写盘失败（多为手机存储空间不足）——与相机无关，不重连、不降级，如实失败
                    throw new JobFailException(KIND_OTHER, "手机本地写入失败（请检查存储空间）：" + e.getMessage());
                } else if (e.responseCode == -1) {
                    // IO 断裂 → 重连后从 .part 续
                    ioCycles++;
                    Diag.op("DL", "IO 断裂（第 " + ioCycles + " 轮）：" + e.getMessage());
                    if (ioCycles > 4) throw new JobFailException(KIND_IO, "多次断线重连失败");
                    if (!client.isConnected()) {
                        boolean rok = client.reconnect(AppState.get().network);
                        if (!rok) throw new JobFailException(KIND_IO, "自动重连失败");
                    }
                } else if (e.responseCode == PtpIpClient.RC_PARTIAL_REJECTED) {
                    // v0.6.4：续拉被相机以响应码拒绝（整流提前收尾 + Partial 不给的组合）——
                    // 删 .part 整传重试一次。旧实现被 try 前定格的陈旧 offset 卡死（整流已写入
                    // .part 大量字节、catch 里 offset 仍为 0 → 重试永不触发、文件直接判死，
                    // 且整队每个文件都走同一死路）——本版判定不看 offset（类头 A 项）
                    Diag.op("DL", "分块续拉被相机拒绝：" + e.getMessage());
                    if (!fullRetried) {
                        fullRetried = true;
                        long realPart = part.exists() ? part.length() : 0;
                        //noinspection ResultOfMethodCallIgnored
                        part.delete();
                        Diag.op("DL", "已删 .part（实际已收 " + realPart + " B），降级整文件 GetObject 重下");
                    } else {
                        throw new JobFailException(KIND_PROTO_RC, "相机拒绝分块下载、整文件重下亦失败：" + e.getMessage());
                    }
                } else {
                    // 相机层拒绝（整流被拒/profile 禁用/偏移超限等）→ 删 .part 整传一次（同上，不再看陈旧 offset）
                    Diag.op("DL", "相机拒绝 rc=" + rcText(e.responseCode) + "：" + e.getMessage());
                    if (!fullRetried) {
                        fullRetried = true;
                        long realPart = part.exists() ? part.length() : 0;
                        //noinspection ResultOfMethodCallIgnored
                        part.delete();
                        Diag.op("DL", "已删 .part（实际已收 " + realPart + " B），降级整文件 GetObject 重下");
                    } else {
                        throw new JobFailException(KIND_PROTO_RC, "相机返回错误 rc=" + rcText(e.responseCode));
                    }
                }
            }
        }

            long got = part.exists() ? part.length() : 0;
            if (expect[0] > 0 && got != expect[0]) {
                // v0.6.3 缓存错位保护：期望大小来自跨会话缓存且与实收冲突——句柄可能已被复用/缓存错位：
                // 淘汰该条缓存，向相机重取 Info 一次；相机现报不同就以相机为准写回缓存并整轮重下，
                // 现报相同/无效则不纠缠，按真实的长度校验失败收场
                if (job.sizeFromCache && !cacheRefreshed) {
                    cacheRefreshed = true;
                    String skey = AppState.get().storageIdentity;
                    InfoCache.evict(skey, job.handle);
                    try {
                        PtpIpClient.ObjectInfo fresh = client.getObjectInfo(job.handle);
                        if (fresh != null && fresh.size > 0 && fresh.size != expect[0]) {
                            Diag.op("CACHE", "下载长度与缓存大小不符（缓存 " + expect[0] + " B，相机现报 " + fresh.size
                                    + " B）：" + job.filename + "——已淘汰缓存并写回现报值，按现报大小重下");
                            expect[0] = fresh.size;
                            InfoCache.put(skey, fresh, job.handle);
                            if (part.exists() && part.length() > expect[0]) {
                                //noinspection ResultOfMethodCallIgnored
                                part.delete();
                            }
                            continue downloadAttempt;
                        }
                        Diag.op("CACHE", "下载长度与缓存大小不符，重取 Info 后相机现报 "
                                + (fresh != null ? fresh.size : -1) + " B（与缓存一致或无效）："
                                + job.filename + "——按真实传输失败处理");
                    } catch (Exception ce) {
                        Diag.op("CACHE", "缓存冲突后重取 Info 失败：" + ce.getMessage());
                    }
                }
                throw new JobFailException(KIND_LENGTH, "长度校验失败：期望 " + expect[0] + " 实际 " + got);
            }
            break;
        }
        //noinspection ResultOfMethodCallIgnored
        if (fin.exists()) fin.delete();
        if (!part.renameTo(fin)) throw new JobFailException(KIND_OTHER, ".part 改名失败");
        // v0.6.4：发布（存入相册）与传输分开成败——文件已完整落盘，发布失败不再算「下载失败」：
        // 成品保留在 incoming、登记已下载，队列汇总单列；下次点下载只重试发布（见 downloadOne 头部）
        try {
            publishToGallery(fin, job.filename);
        } catch (Exception pe) {
            done.add(job.filename);
            prefs.edit().putStringSet("done_files", done).apply();
            DownloadRecord.add(getApplicationContext(), job.filename, job.handle, job.size);
            throw new JobFailException(KIND_PUBLISH,
                    "已下载，但存入相册失败：" + pe.getMessage() + "（成品保留在 App 目录，再次点下载将只重试存入）");
        }
        //noinspection ResultOfMethodCallIgnored
        fin.delete();
        done.add(job.filename);
        prefs.edit().putStringSet("done_files", done).apply();
        // v0.3：同步登记到已下载记录（图库角标/未下载筛选/自动回传去重的统一数据源）
        DownloadRecord.add(getApplicationContext(), job.filename, job.handle, job.size);
        Diag.op("DL", "完成并已存入相册 Pictures/QingmuTuchuan/" + job.filename);
    }

    /** 响应码文案：相机真实响应码（正数）用十六进制，内部负数码用十进制原样 */
    private static String rcText(int rc) {
        return rc < 0 ? String.valueOf(rc) : "0x" + Integer.toHexString(rc);
    }

    private void publishToGallery(File src, String filename) throws Exception {
        // v0.4.2 起统一走 AlbumSaver（旧实现误用 Files 集合写 Pictures，API 29+ 必失败，同出片 bug）
        AlbumSaver.saveToAlbum(this, src, filename, mimeOf(filename), "Pictures/QingmuTuchuan", false);
    }

    private static String mimeOf(String filename) {
        String f = filename.toUpperCase();
        if (f.endsWith(".JPG") || f.endsWith(".JPEG")) return "image/jpeg";
        if (f.endsWith(".NEF")) return "image/x-nikon-nef";
        if (f.endsWith(".MP4")) return "video/mp4";
        if (f.endsWith(".MOV")) return "video/quicktime";
        return "application/octet-stream";
    }
}
