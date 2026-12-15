package com.qingmu.tuchuan;

/** Tracks one UI operation. Older Wi-Fi and gallery callbacks cannot finish a newer request. */
final class CameraFlow {
    private long generation;
    private boolean active;
    private boolean claimed;
    synchronized long start() {
        if (active) return 0;
        active = true;
        claimed = false;
        return ++generation;
    }
    synchronized boolean claim(long stamp) {
        if (!active || claimed || stamp != generation || stamp == 0) return false;
        claimed = true;
        return true;
    }
    synchronized boolean current(long stamp) { return stamp != 0 && generation == stamp; }
    synchronized boolean busy() { return active; }
    synchronized void finish(long stamp) { if (current(stamp)) active = false; }
    synchronized void cancel() { generation++; active = false; claimed = false; }
}
