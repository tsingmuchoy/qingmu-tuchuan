package com.qingmu.tuchuan;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/** Batch actions use the same scope as the wall, never hidden or unidentified files. */
final class GallerySelection {
    private GallerySelection() {}

    static boolean actionable(PhotoItem item) {
        return !item.infoPending && !item.infoFailed && item.info != null
                && item.info.format != 0x3001 && item.info.filename != null
                && !item.info.filename.isEmpty();
    }

    static void selectVisible(Iterable<PhotoItem> items, Predicate<PhotoItem> visible) {
        for (PhotoItem item : items) item.selected = actionable(item) && visible.test(item);
    }

    static void prune(Iterable<PhotoItem> items, Predicate<PhotoItem> visible) {
        for (PhotoItem item : items) {
            if (item.selected && (!actionable(item) || !visible.test(item))) item.selected = false;
        }
    }

    static List<PhotoItem> selected(Iterable<PhotoItem> items, Predicate<PhotoItem> visible) {
        List<PhotoItem> result = new ArrayList<>();
        for (PhotoItem item : items) {
            if (item.selected && actionable(item) && visible.test(item)) result.add(item);
        }
        return result;
    }

    static String pairKey(PhotoItem p) {
        if (!actionable(p) || p.info.captureDate == null || p.info.captureDate.length() < 15) return null;
        return p.info.storageId + "/" + p.info.parent + "/" + p.info.captureDate + "/" + p.baseName();
    }

    static boolean matchesCamera(PhotoItem item, PtpIpClient.ObjectInfo fresh) {
        if (!actionable(item) || fresh == null || fresh.format == 0x3001) return false;
        PtpIpClient.ObjectInfo expected = item.info;
        return expected.format == fresh.format && expected.size == fresh.size
                && Objects.equals(expected.filename, fresh.filename)
                && Objects.equals(expected.captureDate, fresh.captureDate)
                && (expected.storageId == 0 || expected.storageId == fresh.storageId)
                && (expected.parent == 0 || expected.parent == fresh.parent);
    }
}
