package com.aqualight.app;

import java.io.ByteArrayOutputStream;
import java.util.Calendar;
import java.util.Locale;

/**
 * AquaLight protocol, reverse engineered from the 万物亿联 mini program
 * and verified against an LBY003 lamp.
 *
 * Frame: FE 01 | LEN(2B, big endian) | CMD(2B) | DATA
 * LEN counts CMD + DATA.
 */
public final class LampProtocol {

    public static final String DEVICE_NAME = "LBY003";

    public static final String[] SCENE_NAMES = {
            "金龙", "绿皮", "锦鲤", "红龙", "金鱼", "鹦鹉",
            "雷龙", "水草", "海水", "日落", "溪流"
    };

    /** RGB reported by 3202 for scene 1..11. Some firmware scenes intentionally share a color. */
    public static final int[] SCENE_RGB = {
            0xC6C634, 0xC8C872, 0xC8A0A0,
            0xC88C46, 0xC8B043, 0xC88C46,
            0xB4C872, 0xA0C8A0, 0x508CC8,
            0x96461E, 0xC8B043
    };

    private LampProtocol() {
    }

    public static byte[] queryInfo() {
        return frame(0x50, 0x11);
    }

    public static byte[] queryState() {
        return frame(0x30, 0x04);
    }

    /** 5001 takes the local Gregorian date and time as 14 ASCII digits (yyyyMMddHHmmss). */
    static byte[] syncClock(Calendar localTime) {
        String digits = String.format(Locale.ROOT, "%04d%02d%02d%02d%02d%02d",
                localTime.get(Calendar.YEAR), localTime.get(Calendar.MONTH) + 1,
                localTime.get(Calendar.DAY_OF_MONTH), localTime.get(Calendar.HOUR_OF_DAY),
                localTime.get(Calendar.MINUTE), localTime.get(Calendar.SECOND));
        int[] ascii = new int[digits.length()];
        for (int i = 0; i < digits.length(); i++) ascii[i] = digits.charAt(i);
        return frame(0x50, 0x01, ascii);
    }

    public static byte[] power(boolean on) {
        return frame(0x32, 0x03, 0xA1, on ? 0x01 : 0x00);
    }

    public static byte[] scene(int index) {
        return frame(0x32, 0x03, 0xC1, clamp(index, 1, 11));
    }

    public static byte[] brightness(int value) {
        return frame(0x32, 0x03, 0xD1, clamp(value, 1, 10));
    }

    public static byte[] rgb(int r, int g, int b) {
        return frame(0x32, 0x03, 0xD6, clamp(r, 0, 255), clamp(g, 0, 255), clamp(b, 0, 255));
    }

    public static byte[] timer(int onHour, int onMinute, int offHour, int offMinute) {
        return frame(0x32, 0x03, 0xD2,
                clamp(onHour, 0, 23), clamp(onMinute, 0, 59),
                clamp(offHour, 0, 23), clamp(offMinute, 0, 59));
    }

    public static byte[] timerOff() {
        return timer(0, 0, 0, 0);
    }

    private static byte[] frame(int cmd1, int cmd2, int... data) {
        int len = 2 + data.length;
        ByteArrayOutputStream out = new ByteArrayOutputStream(4 + len);
        out.write(0xFE);
        out.write(0x01);
        out.write((len >> 8) & 0xFF);
        out.write(len & 0xFF);
        out.write(cmd1 & 0xFF);
        out.write(cmd2 & 0xFF);
        for (int value : data) out.write(value & 0xFF);
        return out.toByteArray();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public static String hex(byte[] data) {
        if (data == null) return "";
        StringBuilder sb = new StringBuilder(data.length * 3);
        for (byte b : data) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(String.format(Locale.ROOT, "%02X", b & 0xFF));
        }
        return sb.toString();
    }

    public static byte[] parseHex(String text) {
        if (text == null) return null;
        String cleaned = text.toLowerCase(Locale.ROOT)
                .replace("0x", "")
                .replaceAll("[^0-9a-f]", "");
        if (cleaned.length() < 8 || (cleaned.length() & 1) != 0) return null;
        byte[] out = new byte[cleaned.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int value = Integer.parseInt(cleaned.substring(i * 2, i * 2 + 2), 16);
            out[i] = (byte) value;
        }
        return out;
    }

    public static String timeString(int hour, int minute) {
        return String.format(Locale.ROOT, "%02d:%02d", hour, minute);
    }

    public static final class State {
        public final boolean power;
        public final int scene;
        public final int brightness;
        public final int onHour;
        public final int onMinute;
        public final int offHour;
        public final int offMinute;
        public final int red;
        public final int green;
        public final int blue;

        State(boolean power, int scene, int brightness,
              int onHour, int onMinute, int offHour, int offMinute,
              int red, int green, int blue) {
            this.power = power;
            this.scene = scene;
            this.brightness = brightness;
            this.onHour = onHour;
            this.onMinute = onMinute;
            this.offHour = offHour;
            this.offMinute = offMinute;
            this.red = red;
            this.green = green;
            this.blue = blue;
        }

        public boolean hasTimer() {
            return onHour != 0 || onMinute != 0 || offHour != 0 || offMinute != 0;
        }
    }

    /**
     * 3202 payload:
     * [0] power [1] reserved [2] scene [3] brightness
     * [4] onHour [5] onMinute [6] offHour [7] offMinute
     * [8] R [9] G [10] B
     */
    public static State parseState(byte[] payload) {
        if (payload == null || payload.length < 11 || (payload[0] & 0xFF) > 1) return null;
        return new State(
                (payload[0] & 0xFF) == 1,
                payload[2] & 0xFF,
                payload[3] & 0xFF,
                payload[4] & 0xFF,
                payload[5] & 0xFF,
                payload[6] & 0xFF,
                payload[7] & 0xFF,
                payload[8] & 0xFF,
                payload[9] & 0xFF,
                payload[10] & 0xFF
        );
    }
}
