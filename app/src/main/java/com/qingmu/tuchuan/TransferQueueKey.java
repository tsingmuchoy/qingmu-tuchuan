package com.qingmu.tuchuan;

/** Queue de-duplication is per camera session and object handle, never filename. */
final class TransferQueueKey {
    private final Object session;
    private final int handle;
    TransferQueueKey(Object session, int handle) { this.session = session; this.handle = handle; }
    @Override public int hashCode() { return 31 * System.identityHashCode(session) + handle; }
    @Override public boolean equals(Object other) {
        if (!(other instanceof TransferQueueKey)) return false;
        TransferQueueKey key = (TransferQueueKey) other;
        return session == key.session && handle == key.handle;
    }
}
