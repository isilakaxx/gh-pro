package com.ghx.mobile;

import java.util.Arrays;

/** Builds and parses raw IPv4/UDP packets read from and written to the TUN device. */
public final class PacketCodec {
    public static final class UdpRequest {
        public final byte[] srcIp;
        public final byte[] dstIp;
        public final int srcPort;
        public final int dstPort;
        public final byte[] payload;

        UdpRequest(byte[] srcIp, byte[] dstIp, int srcPort, int dstPort, byte[] payload) {
            this.srcIp = srcIp;
            this.dstIp = dstIp;
            this.srcPort = srcPort;
            this.dstPort = dstPort;
            this.payload = payload;
        }
    }

    private PacketCodec() {
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xff) << 8) | (b[off + 1] & 0xff);
    }

    private static void putU16(byte[] b, int off, int v) {
        b[off] = (byte) ((v >> 8) & 0xff);
        b[off + 1] = (byte) (v & 0xff);
    }

    public static UdpRequest parseUdp(byte[] pkt, int len) {
        if (pkt == null || len < 28) {
            return null;
        }
        if (((pkt[0] & 0xff) >>> 4) != 4) {
            return null;
        }
        int ihl = (pkt[0] & 0x0f) * 4;
        if (ihl < 20 || len < ihl + 8) {
            return null;
        }
        if ((pkt[9] & 0xff) != 17) {
            return null;
        }
        int udpLen = u16(pkt, ihl + 4);
        if (udpLen < 8) {
            return null;
        }
        int payloadOff = ihl + 8;
        int payloadLen = udpLen - 8;
        if (payloadOff + payloadLen > len) {
            payloadLen = len - payloadOff;
        }
        if (payloadLen < 0) {
            return null;
        }
        return new UdpRequest(
                Arrays.copyOfRange(pkt, 12, 16),
                Arrays.copyOfRange(pkt, 16, 20),
                u16(pkt, ihl),
                u16(pkt, ihl + 2),
                Arrays.copyOfRange(pkt, payloadOff, payloadOff + payloadLen));
    }

    public static byte[] buildIpv4Udp(byte[] srcIp, int srcPort, byte[] dstIp, int dstPort, byte[] payload) {
        int total = 20 + 8 + payload.length;
        byte[] p = new byte[total];
        p[0] = 0x45;
        p[1] = 0;
        putU16(p, 2, total);
        putU16(p, 4, 0);
        putU16(p, 6, 0x4000); // DF
        p[8] = 64;
        p[9] = 17;
        putU16(p, 10, 0);
        System.arraycopy(srcIp, 0, p, 12, 4);
        System.arraycopy(dstIp, 0, p, 16, 4);
        putU16(p, 10, checksum(p, 0, 20));

        putU16(p, 20, srcPort);
        putU16(p, 22, dstPort);
        putU16(p, 24, 8 + payload.length);
        System.arraycopy(payload, 0, p, 28, payload.length);

        int sum = pseudoHeaderSum(srcIp, dstIp, 17, 8 + payload.length);
        sum += sumWords(p, 20, 8 + payload.length);
        int c = (~fold(sum)) & 0xffff;
        if (c == 0) {
            c = 0xffff;
        }
        putU16(p, 26, c);
        return p;
    }

    private static int sumWords(byte[] data, int off, int len) {
        int sum = 0;
        int i = off;
        int end = off + len;
        while (i + 1 < end) {
            sum += ((data[i] & 0xff) << 8) | (data[i + 1] & 0xff);
            i += 2;
        }
        if (i < end) {
            sum += (data[i] & 0xff) << 8;
        }
        return sum;
    }

    private static int fold(int sum) {
        while ((sum >> 16) != 0) {
            sum = (sum & 0xffff) + (sum >> 16);
        }
        return sum;
    }

    private static int checksum(byte[] data, int off, int len) {
        return (~fold(sumWords(data, off, len))) & 0xffff;
    }

    private static int pseudoHeaderSum(byte[] src, byte[] dst, int proto, int udpLen) {
        int s = 0;
        s += ((src[0] & 0xff) << 8) | (src[1] & 0xff);
        s += ((src[2] & 0xff) << 8) | (src[3] & 0xff);
        s += ((dst[0] & 0xff) << 8) | (dst[1] & 0xff);
        s += ((dst[2] & 0xff) << 8) | (dst[3] & 0xff);
        s += proto;
        s += udpLen;
        return s;
    }
}
