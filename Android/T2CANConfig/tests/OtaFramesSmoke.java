package ai.bekey.t2canconfig;

import java.util.Arrays;

public final class OtaFramesSmoke {
    public static void main(String[] args) {
        byte[] image = new byte[64 * 1024];
        image[0] = (byte) 0xE9;
        image[12] = 0x12; // ESP32-P4
        if (!T2CanOtaFrames.validImage(image) ||
                T2CanOtaFrames.validImage(new byte[32])) throw new AssertionError("image bounds");
        image[12] = 0x0D; // ESP32-C6
        if (!T2CanOtaFrames.validImage(image)) throw new AssertionError("C6 image");
        image[12] = 0x09; // ESP32-S3
        if (T2CanOtaFrames.validImage(image)) throw new AssertionError("wrong chip");
        image[12] = 0x12;
        byte[] begin = T2CanOtaFrames.begin(0x12345678, image.length);
        byte[] expectedBegin = {(byte) 0xA5, 1, 1, 2, 0x78, 0x56, 0x34, 0x12,
                0, 0, 1, 0};
        if (!Arrays.equals(begin, expectedBegin)) throw new AssertionError("begin frame");
        if (T2CanOtaFrames.chunkSize(23) != 12 ||
                T2CanOtaFrames.chunkSize(185) != 172) throw new AssertionError("ATT size");
        byte[] first = T2CanOtaFrames.data(0x12345678, image, 0, 12);
        if (first.length != 20 || first[2] != 0 || first[3] != 2 ||
                (first[8] & 0xFF) != 0xE9) throw new AssertionError("data frame");
        byte[] last = T2CanOtaFrames.data(0x12345678, image, image.length - 1, 1);
        if (last.length != 9 || last[2] != 2) throw new AssertionError("last frame");
    }
}
