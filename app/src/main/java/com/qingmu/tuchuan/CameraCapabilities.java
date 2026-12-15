package com.qingmu.tuchuan;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

import static com.qingmu.tuchuan.PtpIpClient.*;

/** Split standard PTP operations from Nikon-specific operations; unsupported controls stay hidden/disabled. */
final class CameraCapabilities {
    private final List<Integer> ops;
    final boolean nikon, files, watch, focus, shutter, movie, props, writeProps;

    CameraCapabilities(PtpIpClient.DeviceInfo info, CameraProfile profile) {
        ops = info.operationsSupported != null ? info.operationsSupported : Collections.emptyList();
        String brand = (info.manufacturer == null ? "" : info.manufacturer).toUpperCase(Locale.ROOT);
        String model = (info.model == null ? "" : info.model).toUpperCase(Locale.ROOT);
        nikon = brand.contains("NIKON") || (brand.isEmpty() && model.startsWith("NIKON"));
        boolean knownNikon = nikon && profile != null && profile.remote == CameraProfile.RemoteLevel.FULL;
        // Known Nikon profiles can have incomplete vendor-op lists. Other devices get only advertised operations.
        files = ops.isEmpty() || (has(OP_GET_OBJECT_HANDLES)
                && has(OP_GET_OBJECT_INFO) && has(OP_GET_OBJECT));
        props = ops.isEmpty() || has(OP_GET_DEVICE_PROP_DESC);
        writeProps = props && (has(OP_SET_DEVICE_PROP_VALUE) || (nikon && ops.isEmpty()));
        watch = nikon && (knownNikon || (has(NK_START_LIVE_VIEW) && has(NK_GET_LIVE_VIEW_IMG) && has(NK_END_LIVE_VIEW)));
        focus = watch && (knownNikon || (has(NK_CHANGE_AF_AREA) && has(NK_AF_DRIVE)));
        shutter = has(OP_INITIATE_CAPTURE) || (nikon && (has(NK_CAPTURE_TO_MEDIA) || knownNikon));
        movie = nikon && (knownNikon || (has(NK_START_MOVIE_REC) && has(NK_END_MOVIE_REC)));
    }

    private boolean has(int op) { return ops.contains(op); }

    static String label(boolean supported) { return supported ? "可尝试" : "未开放"; }
}
