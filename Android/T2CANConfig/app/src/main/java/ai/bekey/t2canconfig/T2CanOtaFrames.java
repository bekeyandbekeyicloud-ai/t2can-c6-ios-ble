package ai.bekey.t2canconfig;

final class T2CanOtaFrames {
    private static final int HEADER = 8;
    private T2CanOtaFrames() {}

    static boolean validImage(byte[] image) {
        return image != null && image.length >= 64 * 1024 &&
                image.length <= 3 * 1024 * 1024 && (image[0] & 0xFF) == 0xE9 &&
                image[13] == 0 && ((image[12] & 0xFF) == 0x12 ||
                (image[12] & 0xFF) == 0x0D);
    }

    static int chunkSize(int mtu) {
        return Math.max(1, Math.min(180, mtu - 3) - HEADER);
    }

    static byte[] begin(int id, int size) {
        byte[] frame = new byte[12];
        frame[0] = (byte) 0xA5; frame[1] = 1; frame[2] = 1; frame[3] = 2;
        putInt(frame, 4, id);
        putInt(frame, 8, size);
        return frame;
    }

    static byte[] data(int id, byte[] image, int offset, int count) {
        if (image == null || count <= 0 || offset < 0 ||
                count > image.length - offset) throw new IllegalArgumentException("invalid OTA chunk");
        byte[] frame = new byte[HEADER + count];
        frame[0] = (byte) 0xA5; frame[1] = 1;
        frame[2] = (byte) (offset + count == image.length ? 2 : 0);
        frame[3] = 2;
        putInt(frame, 4, id);
        System.arraycopy(image, offset, frame, HEADER, count);
        return frame;
    }

    private static void putInt(byte[] value, int offset, int number) {
        for (int i = 0; i < 4; i++) value[offset + i] = (byte) (number >> (8 * i));
    }
}
