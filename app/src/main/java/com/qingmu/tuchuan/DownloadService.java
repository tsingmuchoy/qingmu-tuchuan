package com.qingmu.tuchuan;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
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
        final PtpIpClient client;
        final PtpIpClient.ObjectInfo expected;
        final String storageIdentity;
        public Job(PtpIpClient client, int handle, PtpIpClient.ObjectInfo expected, String storageIdentity) {
            this.client = client;
            this.handle = handle;
            this.expected = expected;
            this.filename = expected.filename;
            this.size = expected.size;
            this.storageIdentity = storageIdentity;
        }
    }

    public interface Listener {
        void onCameraReconnected(Job job);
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
    private static final Set<TransferQueueKey> PENDING = new HashSet<>();
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    public static volatile Listener listener;
    private static final String CHANNEL = "guga_dl";
    private static final int NOTIF_ID = 42;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private int latestStartId;

    public static int enqueue(Context ctx, List<Job> jobs) {
        List<Job> added = new ArrayList<>();
        synchronized (QUEUE) {
            synchronized (PENDING) {
                for (Job job : jobs) {
                    if (PENDING.add(new TransferQueueKey(job.client, job.handle))) added.add(job);
                }
            }
            if (added.isEmpty()) return 0;
            QUEUE.addAll(added);
            try {
                Intent i = new Intent(ctx, DownloadService.class);
                ctx.startForegroundService(i);
            } catch (RuntimeException e) {
                QUEUE.removeAll(added);
                synchronized (PENDING) { for (Job job : added) PENDING.remove(new TransferQueueKey(job.client, job.handle)); }
                throw e;
            }
        }
        Diag.op("DL", "入队 " + added.size() + " 个文件");
        return added.size();
    }

    /** 该文件名是否已在下载队列/正在下载（v0.3 自动回传去重用） */
    public static boolean hasPending(PtpIpClient client, int handle) {
        synchronized (PENDING) { return client != null && PENDING.contains(new TransferQueueKey(client, handle)); }
    }

    static void cancelQueued(PtpIpClient session) {
        synchronized (QUEUE) {
            java.util.Iterator<Job> i = QUEUE.iterator();
            while (i.hasNext()) {
                Job job = i.next();
                if (job.client != session) continue;
                i.remove();
                synchronized (PENDING) { PENDING.remove(new TransferQueueKey(job.client, job.handle)); }
            }
        }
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
        latestStartId = startId;
        startWorkerOrFinish();
        return START_NOT_STICKY;
    }

    private void startWorkerOrFinish() {
        synchronized (QUEUE) {
            if (RUNNING.get()) return;
            if (QUEUE.isEmpty()) {
                if (stopSelfResult(latestStartId)) stopForeground(true);
                return;
            }
            RUNNING.set(true);
            Thread t = new Thread(this::workLoop, "qingmu-transfer");
            t.setUncaughtExceptionHandler((th, ex) -> Diag.op("DL", "下载线程异常：" + ex));
            t.start();
        }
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
                        if (job.client != null && AppState.get().client == job.client) job.client.disconnect();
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
                synchronized (PENDING) { PENDING.remove(new TransferQueueKey(job.client, job.handle)); }
                if (l != null) {
                    if (jobPubFail) l.onJobDone(job, true, err);
                    else l.onJobDone(job, jobOk, err);
                }
            }
        } finally {
            Listener l = listener;
            if (l != null) l.onQueueDone(ok, fail, pubFail);
            Diag.op("DL", "队列结束：成功 " + ok + "，失败 " + fail
                    + (pubFail > 0 ? "，已下载但存入相册失败 " + pubFail : ""));
            main.post(() -> {
                RUNNING.set(false);
                startWorkerOrFinish();
            });
        }
    }

    private void downloadOne(Job job) throws Exception {
        PtpIpClient client = job.client;
        requireCurrentCamera(job);
        if (!client.isConnected()) {
            if (!client.reconnect(AppState.get().network)) {
                throw new JobFailException(KIND_IO, "相机已断开，自动重连失败。重新连接后可再试");
            }
            reportReconnected(job);
        }
        requireCurrentCamera(job);
        PtpIpClient.ObjectInfo fresh = client.getObjectInfo(job.handle);
        if (!GallerySelection.matchesCamera(new PhotoItem(job.handle, job.expected), fresh)) {
            InfoCache.evict(job.storageIdentity, job.handle);
            throw new JobFailException(KIND_OTHER, "相机文件信息已变化，未下载。请重新读取照片后再选");
        }
        if (fresh.size <= 0) throw new JobFailException(KIND_LENGTH, "相机未报告有效文件长度，原片未写入相册");
        File external = getExternalFilesDir(null);
        File dir = new File(external != null ? external : getFilesDir(), "incoming-v2");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new JobFailException(KIND_OTHER, "无法创建下载目录");
        String key = TransferFiles.key(client.getCameraGuidHex(), job.storageIdentity, job.handle, fresh,
                client.localTransferIdentity());
        File part = new File(dir, key + ".part");
        File fin = new File(dir, key + ".ready");
        if (fin.isFile() && fin.length() == fresh.size) {
            saveVerified(job, fin, fresh.size, key);
            return;
        }
        boolean fullRetried = false;
        int ioCycles = 0;
        final long[] expect = {fresh.size};
        while (true) {
            requireCurrentCamera(job);
            long offset = part.exists() ? part.length() : 0;
            if (expect[0] > 0 && offset > expect[0]) {
                Diag.op("DL", ".part 比目标还大，删除重下：" + job.filename);
                //noinspection ResultOfMethodCallIgnored
                discardIncomplete(part); offset = 0;
            }
            if (expect[0] > 0 && offset == expect[0] && offset > 0) {
                Diag.op("DL", job.filename + " .part 已完整，直接进入发布");
                break;
            }
            Diag.op("DL", "开始下载 " + job.filename + " 总 " + PhotoItem.fmtSize(expect[0])
                    + (offset > 0 ? "，从偏移 " + offset + " 续传" : "，整文件"));
            try (FileOutputStream fos = new FileOutputStream(part, offset > 0)) {
                final long[] lastNotify = {0};
                client.downloadObject(job.handle, expect[0], offset, fos, doneBytes -> {
                    // client 回调口径统一为「文件内绝对字节数」（整传从 0 起、续传含已有偏移）
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (now - lastNotify[0] > 200 || doneBytes == expect[0]) {
                        lastNotify[0] = now;
                        Listener l = listener;
                        if (l != null) l.onProgress(job, doneBytes);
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
                        if (!rok) throw new JobFailException(KIND_IO, "自动重连失败，已保留下载进度");
                        reportReconnected(job);
                    }
                    requireCurrentCamera(job);
                    PtpIpClient.ObjectInfo again = client.getObjectInfo(job.handle);
                    if (!GallerySelection.matchesCamera(new PhotoItem(job.handle, fresh), again)) {
                        throw new JobFailException(KIND_OTHER, "重连后文件信息不一致，未继续写入");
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
                        discardIncomplete(part);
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
                        discardIncomplete(part);
                        Diag.op("DL", "已删 .part（实际已收 " + realPart + " B），降级整文件 GetObject 重下");
                    } else {
                        throw new JobFailException(KIND_PROTO_RC, "相机返回错误 rc=" + rcText(e.responseCode));
                    }
                }
            }
        }

        long got = part.exists() ? part.length() : 0;
        if (got != expect[0]) {
            throw new JobFailException(KIND_LENGTH, "长度校验失败：期望 " + expect[0] + "，实际 " + got);
        }
        if (!part.renameTo(fin)) throw new JobFailException(KIND_OTHER, "无法保存已校验的临时原片");
        saveVerified(job, fin, got, key);
    }

    private void requireCurrentCamera(Job job) throws JobFailException {
        if (job.client == null || job.client != AppState.get().client) {
            throw new JobFailException(KIND_IO, "相机已切换或断开，旧队列不会下载到新相机");
        }
    }

    private void reportReconnected(Job job) {
        Listener l = listener;
        if (l != null) l.onCameraReconnected(job);
    }

    private static void discardIncomplete(File part) throws JobFailException {
        if (part.exists() && !part.delete()) throw new JobFailException(KIND_OTHER, "无法重置未完成的传输文件");
    }

    private void saveVerified(Job job, File file, long size, String key) throws JobFailException {
        try {
            publishToGallery(file, job.filename);
        } catch (Exception e) {
            throw new JobFailException(KIND_PUBLISH,
                    "相册保存失败：" + e.getMessage() + "（已保留完整文件；再次下载只重试保存）");
        }
        DownloadRecord.add(getApplicationContext(), job.filename, job.handle, size, key);
        if (!file.delete()) Diag.op("DL", "已存入相册，临时文件待清理");
        Diag.op("DL", "完成并已存入相册：" + job.filename);
    }

    /** 响应码文案：相机真实响应码（正数）用十六进制，内部负数码用十进制原样 */
    private static String rcText(int rc) {
        return rc < 0 ? String.valueOf(rc) : "0x" + Integer.toHexString(rc);
    }

    private void publishToGallery(File src, String filename) throws Exception {
        // v0.4.2 起统一走 AlbumSaver（旧实现误用 Files 集合写 Pictures，API 29+ 必失败，同出片 bug）
        String mime = mimeOf(filename);
        String directory = mime.startsWith("video/") ? "Movies/QingmuTuchuan" : "Pictures/QingmuTuchuan";
        if (getPackageName().endsWith(".rebuild")) directory += "-Preview";
        AlbumSaver.saveToAlbum(this, src, filename, mime, directory, true);
    }

    private static String mimeOf(String filename) {
        String f = filename.toUpperCase();
        if (f.endsWith(".JPG") || f.endsWith(".JPEG")) return "image/jpeg";
        if (f.endsWith(".NEF")) return "image/x-nikon-nef";
        if (f.endsWith(".NRW")) return "image/x-nikon-nrw";
        if (f.endsWith(".MP4")) return "video/mp4";
        if (f.endsWith(".MOV")) return "video/quicktime";
        return "application/octet-stream";
    }
}
