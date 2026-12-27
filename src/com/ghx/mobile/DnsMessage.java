package com.ghx.mobile;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Minimal DNS wire-format helpers (queries, responses, A records). */
public final class DnsMessage {
    public static final int TYPE_A = 1;
    public static final int TYPE_AAAA = 28;
    public static final int TYPE_HTTPS = 65;

    private DnsMessage() {
    }

    public static final class Question {
        public final String name;
        public final int type;
        public final int cls;
        public final int endOffset;

        Question(String name, int type, int cls, int endOffset) {
            this.name = name;
            this.type = type;
            this.cls = cls;
            this.endOffset = endOffset;
        }
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xff) << 8) | (b[off + 1] & 0xff);
    }

    private static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xff) << 24)
                | ((long) (b[off + 1] & 0xff) << 16)
                | ((long) (b[off + 2] & 0xff) << 8)
                | (long) (b[off + 3] & 0xff);
    }

    private static void writeU16(ByteArrayOutputStream out, int v) {
        out.write((v >> 8) & 0xff);
        out.write(v & 0xff);
    }

    private static void writeU32(ByteArrayOutputStream out, long v) {
        out.write((int) ((v >> 24) & 0xff));
        out.write((int) ((v >> 16) & 0xff));
        out.write((int) ((v >> 8) & 0xff));
        out.write((int) (v & 0xff));
    }

    public static int id(byte[] msg) {
        return u16(msg, 0);
    }

    public static Question parseQuestion(byte[] msg) {
        if (msg == null || msg.length < 12) {
            return null;
        }
        int qd = u16(msg, 4);
        if (qd < 1) {
            return null;
        }
        int[] pos = new int[]{12};
        String name = readName(msg, pos);
        if (name == null) {
            return null;
        }
        int p = pos[0];
        if (p + 4 > msg.length) {
            return null;
        }
        int type = u16(msg, p);
        int cls = u16(msg, p + 2);
        return new Question(name, type, cls, p + 4);
    }

    private static String readName(byte[] msg, int[] pos) {
        StringBuilder sb = new StringBuilder();
        int p = pos[0];
        int jumped = -1;
        int guard = 0;
        while (guard++ < 128) {
            if (p >= msg.length) {
                return null;
            }
            int len = msg[p] & 0xff;
            if (len == 0) {
                p++;
                break;
            }
            if ((len & 0xC0) == 0xC0) {
                if (p + 1 >= msg.length) {
                    return null;
                }
                int ptr = ((len & 0x3F) << 8) | (msg[p + 1] & 0xff);
                if (jumped < 0) {
                    jumped = p + 2;
                }
                if (ptr >= msg.length) {
                    return null;
                }
                p = ptr;
                continue;
            }
            if (len > 63 || p + 1 + len > msg.length) {
                return null;
            }
            if (sb.length() > 0) {
                sb.append('.');
            }
            for (int i = 0; i < len; i++) {
                sb.append((char) (msg[p + 1 + i] & 0xff));
            }
            p += 1 + len;
        }
        pos[0] = jumped >= 0 ? jumped : p;
        return sb.toString().toLowerCase();
    }

    private static int skipName(byte[] msg, int p) {
        int guard = 0;
        while (guard++ < 128) {
            if (p >= msg.length) {
                return -1;
            }
            int len = msg[p] & 0xff;
            if (len == 0) {
                return p + 1;
            }
            if ((len & 0xC0) == 0xC0) {
                return p + 2;
            }
            if (len > 63 || p + 1 + len > msg.length) {
                return -1;
            }
            p += 1 + len;
        }
        return -1;
    }

    /** Returns IPv4 addresses from the answer section. */
    public static List<String> extractA(byte[] msg) {
        List<String> out = new ArrayList<>();
        if (msg == null || msg.length < 12) {
            return out;
        }
        int qd = u16(msg, 4);
        int an = u16(msg, 6);
        int p = 12;
        for (int i = 0; i < qd; i++) {
            p = skipName(msg, p);
            if (p < 0 || p + 4 > msg.length) {
                return out;
            }
            p += 4;
        }
        for (int i = 0; i < an; i++) {
            p = skipName(msg, p);
            if (p < 0 || p + 10 > msg.length) {
                return out;
            }
            int type = u16(msg, p);
            int cls = u16(msg, p + 2);
            int rdlen = u16(msg, p + 8);
            p += 10;
            if (p + rdlen > msg.length) {
                return out;
            }
            if (type == TYPE_A && cls == 1 && rdlen == 4) {
                out.add((msg[p] & 0xff) + "." + (msg[p + 1] & 0xff) + "."
                        + (msg[p + 2] & 0xff) + "." + (msg[p + 3] & 0xff));
            }
            p += rdlen;
        }
        return out;
    }

    public static byte[] buildQuery(int id, String name, int type) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeU16(out, id & 0xffff);
        writeU16(out, 0x0100); // RD
        writeU16(out, 1);
        writeU16(out, 0);
        writeU16(out, 0);
        writeU16(out, 0);
        for (String label : name.split("\\.")) {
            if (label.isEmpty()) {
                continue;
            }
            byte[] b = label.getBytes(StandardCharsets.US_ASCII);
            out.write(b.length & 0x3f);
            out.write(b, 0, b.length);
        }
        out.write(0);
        writeU16(out, type);
        writeU16(out, 1);
        return out.toByteArray();
    }

    private static void writeHeader(ByteArrayOutputStream out, int id, int flags,
                                    int qd, int an, int ns, int ar) {
        writeU16(out, id);
        writeU16(out, flags);
        writeU16(out, qd);
        writeU16(out, an);
        writeU16(out, ns);
        writeU16(out, ar);
    }

    public static byte[] buildA(byte[] query, Question q, List<String> ips, int ttl) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeHeader(out, id(query), 0x8180, 1, ips.size(), 0, 0);
        out.write(query, 12, q.endOffset - 12);
        for (String ip : ips) {
            out.write(0xC0);
            out.write(0x0C);
            writeU16(out, TYPE_A);
            writeU16(out, 1);
            writeU32(out, ttl);
            writeU16(out, 4);
            for (String part : ip.split("\\.")) {
                out.write(Integer.parseInt(part) & 0xff);
            }
        }
        return out.toByteArray();
    }

    public static byte[] buildNodata(byte[] query, Question q) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeHeader(out, id(query), 0x8180, 1, 0, 0, 0);
        out.write(query, 12, q.endOffset - 12);
        return out.toByteArray();
    }

    public static byte[] buildServfail(byte[] query, Question q) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeHeader(out, id(query), 0x8182, 1, 0, 0, 0);
        out.write(query, 12, q.endOffset - 12);
        return out.toByteArray();
    }
}
