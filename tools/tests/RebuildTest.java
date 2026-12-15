package com.qingmu.tuchuan;

import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.file.Files;
import java.util.*;
import javax.imageio.ImageIO;

import static com.qingmu.tuchuan.PtpIpClient.*;

/** A normal local camera peer exercising the production PTP client, independent of Android sockets/UI. */
public final class RebuildTest {
    private static void check(boolean pass, String subject) {
        if (!pass) throw new AssertionError(subject);
    }
    private static ByteBuffer le(int n) { return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN); }
    private static ByteBuffer le(byte[] b) { return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN); }
    private static final class Camera implements AutoCloseable {
        final InetAddress address = InetAddress.getLoopbackAddress();
        final ServerSocket listener = new ServerSocket(0, 5, address);
        final List<Socket> sockets = new ArrayList<>();
        final byte[] original = new byte[1024 * 1024];
        boolean cutOnce = true;
        volatile Throwable failure;
        int iso = 100;
        int frame;
        byte[] frameJpeg;
        Camera() throws Exception {
            new Random(19).nextBytes(original);
            Thread peer = new Thread(this::run, "test-camera");
            peer.setDaemon(true);
            peer.start();
        }
        private void run() {
            try {
                boolean first = true;
                while (!listener.isClosed()) {
                    try (Socket command = listener.accept()) {
                        command.setSoTimeout(5000);
                        synchronized (sockets) { sockets.add(command); }
                        InputStream in = command.getInputStream();
                        OutputStream out = command.getOutputStream();
                        check(read(in).getInt() == PKT_INIT_CMD_REQ, "command handshake");
                        byte[] guid = new byte[16];
                        guid[0] = 1;
                        send(out, PKT_INIT_CMD_ACK, le(22).putInt(1).put(guid).putShort((short) 0).array());
                        try (Socket event = listener.accept()) {
                            synchronized (sockets) { sockets.add(event); }
                            check(read(event.getInputStream()).getInt() == PKT_INIT_EVT_REQ, "event handshake");
                            send(event.getOutputStream(), PKT_INIT_EVT_ACK, new byte[0]);
                            if (first) event.close(); // independent event connection loss; camera keeps serving commands
                            first = false;
                            serve(in, out);
                        }
                    } catch (EOFException ignored) {}
                }
            } catch (Throwable e) {
                if (!listener.isClosed()) failure = e;
            }
        }
        private void serve(InputStream in, OutputStream out) throws Exception {
            while (true) {
                ByteBuffer p = read(in);
                check(p.getInt() == PKT_OP_REQUEST, "next operation");
                p.getInt(); // incoming data phase type
                int op = p.getShort() & 0xffff, tid = p.getInt();
                if (op == OP_GET_OBJECT) {
                    if (cutOnce) {
                        cutOnce = false;
                        send(out, PKT_START_DATA, le(12).putInt(tid).putLong(original.length).array());
                        send(out, PKT_DATA, withTid(tid, Arrays.copyOfRange(original, 0, 8192)));
                        return; // ordinary command socket disconnect after a real prefix
                    }
                    data(out, tid, original);
                } else if (op == OP_GET_PARTIAL_OBJECT) {
                    p.getInt();
                    int offset = p.getInt(), len = p.getInt();
                    data(out, tid, Arrays.copyOfRange(original, offset, Math.min(original.length, offset + len)));
                } else if (op == NK_GET_LIVE_VIEW_IMG) {
                    BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
                    int color = (++frame % 2 == 0) ? 0x00abcd : 0xff0088;
                    for (int y=0; y<8; y++) for (int x=0; x<8; x++) img.setRGB(x, y, color);
                    ByteArrayOutputStream jpg = new ByteArrayOutputStream();
                    ImageIO.write(img, "jpeg", jpg);
                    frameJpeg = jpg.toByteArray();
                    byte[] framed = new byte[16 + frameJpeg.length];
                    System.arraycopy(frameJpeg, 0, framed, 16, frameJpeg.length);
                    data(out, tid, framed);
                } else if (op == OP_GET_DEVICE_PROP_DESC) {
                    short code = p.getShort();
                    data(out, tid, le(16).putShort(code).putShort((short)DTC_UINT16)
                            .put((byte)1).putShort((short)100).putShort((short)iso)
                            .put((byte)2).putShort((short)2).putShort((short)100).putShort((short)400).array());
                } else if (op == OP_SET_DEVICE_PROP_VALUE) {
                    ByteBuffer start = read(in), end = read(in);
                    check(start.getInt() == PKT_START_DATA && end.getInt() == PKT_END_DATA, "property data phase");
                    check(end.getInt() == tid, "property transaction");
                    iso = end.getShort() & 0xffff;
                }
                send(out, PKT_OP_RESPONSE, le(6).putShort((short)RC_OK).putInt(tid).array());
                if (op == OP_CLOSE_SESSION) return;
            }
        }
        public void close() throws Exception {
            listener.close();
            synchronized(sockets) { for (Socket s : sockets) s.close(); }
        }
    }

    private static ByteBuffer read(InputStream in) throws IOException {
        DataInputStream data = new DataInputStream(in);
        int len = Integer.reverseBytes(data.readInt());
        byte[] b = new byte[len-4];
        data.readFully(b);
        return le(b);
    }
    private static void send(OutputStream out, int type, byte[] data) throws IOException {
        out.write(le(8).putInt(data.length+8).putInt(type).array());
        out.write(data);
        out.flush();
    }
    private static byte[] withTid(int tid, byte[] bytes) {
        return le(4+bytes.length).putInt(tid).put(bytes).array();
    }
    private static void data(OutputStream out, int tid, byte[] bytes) throws IOException {
        send(out, PKT_START_DATA, le(12).putInt(tid).putLong(bytes.length).array());
        send(out, PKT_END_DATA, withTid(tid, bytes));
    }

    private static ObjectInfo file(String name, String time) {
        ObjectInfo i = new ObjectInfo();
        i.filename=name; i.storageId=1; i.parent=100; i.captureDate=time; i.size=123; i.format=0x3801;
        return i;
    }
    public static void main(String[] args) throws Exception {
        CameraFlow flow = new CameraFlow();
        long first = flow.start();
        check(first != 0 && flow.start() == 0 && flow.claim(first) && !flow.claim(first),
                "double-tap and duplicate Wi-Fi callbacks produce exactly one handshake");
        flow.cancel();
        long second = flow.start();
        flow.finish(first);
        check(flow.busy() && !flow.current(first) && flow.claim(second),
                "cancelled task cannot finish a newer connection");
        flow.finish(second);
        check(!flow.busy(), "active attempt releases buttons");

        Object cameraA = new Object(), cameraB = new Object();
        check(new TransferQueueKey(cameraA, 10).equals(new TransferQueueKey(cameraA, 10)), "duplicate object blocked");
        check(!new TransferQueueKey(cameraA, 10).equals(new TransferQueueKey(cameraA, 11)), "same name on different handles unstuck");
        check(!new TransferQueueKey(cameraA, 10).equals(new TransferQueueKey(cameraB, 10)), "stale queue does not block new camera");

        DeviceInfo zfc = new DeviceInfo();
        zfc.manufacturer = "Nikon";
        zfc.model = "Z fc";
        zfc.operationsSupported.addAll(Arrays.asList(OP_GET_OBJECT_HANDLES, OP_GET_OBJECT_INFO,
                OP_GET_OBJECT, OP_GET_DEVICE_PROP_DESC, OP_SET_DEVICE_PROP_VALUE));
        CameraCapabilities z = new CameraCapabilities(zfc, CameraProfile.Z_FC);
        check(z.files && z.props && z.watch && z.writeProps, "known Nikon tolerates incomplete vendor list");
        DeviceInfo coolpix = new DeviceInfo();
        coolpix.manufacturer = "NIKON";
        coolpix.model = "COOLPIX";
        coolpix.operationsSupported.addAll(Arrays.asList(OP_GET_OBJECT_HANDLES, OP_GET_OBJECT_INFO, OP_GET_OBJECT));
        CameraCapabilities cp = new CameraCapabilities(coolpix, CameraProfile.COOLPIX_WIFI);
        check(cp.files && !cp.watch && !cp.writeProps, "import-only camera not offered unsupported controls");
        DeviceInfo generic = new DeviceInfo();
        generic.manufacturer = "Other Brand";
        generic.operationsSupported.addAll(Arrays.asList(OP_GET_OBJECT_HANDLES, OP_GET_OBJECT_INFO, OP_GET_OBJECT,
                NK_START_LIVE_VIEW, NK_GET_LIVE_VIEW_IMG, NK_END_LIVE_VIEW, OP_INITIATE_CAPTURE));
        CameraCapabilities normal = new CameraCapabilities(generic, CameraProfile.DEFAULT);
        check(normal.files && normal.shutter && !normal.watch && !normal.focus,
                "unknown camera uses standard PTP only even on overlapping vendor codes");
        PhotoItem jpg = new PhotoItem(1, file("DSC_0001.JPG", "20261214T120000"));
        PhotoItem raw = new PhotoItem(2, file("DSC_0001.NEF", "20261214T120000"));
        PhotoItem pending = new PhotoItem(3, file("DSC_0002.JPG", "20261214T120001"));
        pending.infoPending = true;
        List<PhotoItem> items = Arrays.asList(jpg, raw, pending);
        GallerySelection.selectVisible(items, p -> p.kind() == PhotoItem.Kind.JPG);
        check(jpg.selected && !raw.selected && !pending.selected, "filtered select-all");
        GallerySelection.prune(items, p -> p.kind() == PhotoItem.Kind.NEF);
        check(GallerySelection.selected(items, p -> true).isEmpty(), "hidden selection cannot enter batch");
        ObjectInfo replacement = file(jpg.filename(), "20261215T120000");
        check(GallerySelection.pairKey(jpg).equals(GallerySelection.pairKey(raw)), "paired photo shares timestamp and folder");
        check(!GallerySelection.pairKey(jpg).equals(GallerySelection.pairKey(new PhotoItem(6, replacement))),
                "same name on another day never paired");
        check(!GallerySelection.matchesCamera(jpg, replacement), "reused handle cannot target prior item");
        String same = TransferFiles.key("aa", "card A", 1, jpg.info, "link 1");
        check(same.equals(TransferFiles.key("aa", "card A", 1, jpg.info, "link 2")), "reconnect resume identity");
        check(!same.equals(TransferFiles.key("aa", "card A", 1, replacement, "link 1")),
                "same-name equal-size newer photo does not resume old bytes");
        check(!ThumbCache.diskKey("card A", jpg).equals(ThumbCache.diskKey("card B", jpg)), "thumbnail storage identity");
        jpg.infoFromCache = true;
        check(ThumbCache.diskKey("card A", jpg) == null, "unverified identity cannot read persistent thumbnails");
        ExportSettings old = new ExportSettings(0, 2, 100, 97);
        check(old.matches(new ExportSettings(0, 2, 100, 97)), "unchanged settings can share cached result");
        check(!old.matches(new ExportSettings(0, 2, 40, 97)), "mid-export filter change requires new export");
        check(!old.matches(new ExportSettings(0, 2, 100, 88)), "export quality is part of snapshot");
        File folder = Files.createTempDirectory("qm-original-test").toFile();
        File original = new File(folder, "DSC.NEF");
        try {
            Files.write(original.toPath(), new byte[]{42});
            File copy = AlbumSaver.uniqueFile(folder, "DSC.NEF");
            check("DSC_2.NEF".equals(copy.getName()) && Files.readAllBytes(original.toPath())[0] == 42,
                    "legacy save preserves original and extension");
        } finally { for (File f : folder.listFiles()) f.delete(); folder.delete(); }
        try (Camera camera = new Camera()) {
            PtpIpClient client = new PtpIpClient(new byte[16], "test");
            client.connect(null, camera.address.getHostAddress(), camera.listener.getLocalPort());
            client.openSession();
            for (int i=0; i<50 && client.isEventChannelOk(); i++) Thread.sleep(20);
            check(client.isConnected() && !client.isEventChannelOk(), "event loss preserves command socket");
            check(client.nikonStartLiveView() == RC_OK, "start monitor");
            LiveViewFrame one = client.nikonGetLiveViewImage(), two = client.nikonGetLiveViewImage();
            check(one.jpegOff == 16 && two.jpegOff == 16 && !Arrays.equals(one.data, two.data), "moving preview");
            check(ImageIO.read(new ByteArrayInputStream(two.data, two.jpegOff, two.jpegLen)) != null, "JPEG decodes");
            DevicePropDesc before = client.getDevicePropDesc(PROP_EXPOSURE_INDEX);
            check(before.writable() && before.curVal.num == 100 && before.enumValues.size() == 2, "ISO choices read");
            check(client.setDevicePropValue(PROP_EXPOSURE_INDEX, before.enumValues.get(1)) == RC_OK, "ISO write");
            check(client.getDevicePropDesc(PROP_EXPOSURE_INDEX).curVal.num == 400, "ISO readback");
            check(client.nikonEndLiveView() == RC_OK, "stop monitor");
            ByteArrayOutputStream received = new ByteArrayOutputStream();
            try {
                client.downloadObject(1, camera.original.length, 0, received, null);
                throw new AssertionError("must interrupt first attempt");
            } catch (PtpException expected) {
                check(expected.responseCode == -1 && received.size() == 8192, "interrupted prefix retained");
            }
            check(client.reconnect(null), "command reconnect");
            client.downloadObject(1, camera.original.length, received.size(), received, null);
            check(Arrays.equals(received.toByteArray(), camera.original), "resumed file byte-for-byte exact");
            client.disconnect();
            check(camera.failure == null, "test camera healthy");
        }
        System.out.println("PASS: duplicate/cancel lifecycle, camera capabilities, queue identity, event-only loss, continuous JPEG frames, ISO write/readback, command reconnect + byte-exact resume, selection, cache, export and collision handling.");
    }
}
