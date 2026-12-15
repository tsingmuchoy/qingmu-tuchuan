package com.qingmu.tuchuan;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** A transfer resume belongs to a verified camera object, not to an unqualified DSC filename. */
final class TransferFiles {
    private TransferFiles() {}

    static String key(String camera, String storage, int handle, PtpIpClient.ObjectInfo info,
                      String connectionId) throws java.security.NoSuchAlgorithmException {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        boolean dated = info.captureDate != null && info.captureDate.length() >= 8;
        boolean identified = camera != null && !camera.isEmpty() && !camera.matches("0+")
                && storage != null && !storage.isEmpty();
        for (String part : new String[]{camera, storage, Integer.toString(handle),
                Integer.toString(info.storageId), Integer.toString(info.parent),
                info.filename, Long.toString(info.size), info.captureDate, info.modDate,
                identified && dated ? "" : connectionId}) {
            if (part != null) md.update(part.getBytes(StandardCharsets.UTF_8));
            md.update((byte) 0);
        }
        StringBuilder hex = new StringBuilder(64);
        for (byte b : md.digest()) {
            hex.append(Character.forDigit((b >>> 4) & 15, 16));
            hex.append(Character.forDigit(b & 15, 16));
        }
        return hex.toString();
    }
}
