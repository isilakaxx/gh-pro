import com.ghx.mobile.DnsMessage;
import com.ghx.mobile.DomainRules;
import com.ghx.mobile.EndpointSelector;
import com.ghx.mobile.PacketCodec;
import com.ghx.mobile.UpstreamResolver;

import java.util.Arrays;
import java.util.List;

/** JVM smoke test for the platform-independent core. */
public class SelfTest {
    public static void main(String[] args) throws Exception {
        byte[] query = DnsMessage.buildQuery(0x1234, "github.com", DnsMessage.TYPE_A);
        DnsMessage.Question q = DnsMessage.parseQuestion(query);
        check(q != null && q.name.equals("github.com") && q.type == 1, "parse question");

        check(DomainRules.isAccelerated("api.github.com"), "rule api");
        check(DomainRules.isAccelerated("github.com"), "rule root");
        check(DomainRules.isAccelerated("foo.github.io"), "rule pages");
        check(DomainRules.isAccelerated("codeload.github.com"), "rule codeload");
        check(!DomainRules.isAccelerated("notgithub.com"), "rule negative 1");
        check(!DomainRules.isAccelerated("example.com"), "rule negative 2");

        byte[] resp = DnsMessage.buildA(query, q, Arrays.asList("1.2.3.4", "5.6.7.8"), 30);
        List<String> ips = DnsMessage.extractA(resp);
        check(ips.size() == 2 && ips.get(0).equals("1.2.3.4") && ips.get(1).equals("5.6.7.8"),
                "buildA + extractA");
        check(DnsMessage.extractA(DnsMessage.buildNodata(query, q)).isEmpty(), "nodata");
        check(DnsMessage.extractA(DnsMessage.buildServfail(query, q)).isEmpty(), "servfail");

        byte[] srcIp = new byte[]{10, 111, 111, 2};
        byte[] dstIp = new byte[]{10, 111, 111, 1};
        byte[] pkt = PacketCodec.buildIpv4Udp(srcIp, 53, dstIp, 55555, resp);
        PacketCodec.UdpRequest req = PacketCodec.parseUdp(pkt, pkt.length);
        check(req != null && req.srcPort == 53 && req.dstPort == 55555, "packet parse");
        check(Arrays.equals(req.dstIp, dstIp), "packet dst ip");
        check(Arrays.equals(req.payload, resp), "packet payload");

        int sum = 0;
        for (int i = 0; i < 20; i += 2) {
            sum += ((pkt[i] & 0xff) << 8) | (pkt[i + 1] & 0xff);
        }
        while ((sum >> 16) != 0) {
            sum = (sum & 0xffff) + (sum >> 16);
        }
        check(sum == 0xffff, "ip checksum");

        int udpSum = 0;
        for (int i = 0; i < 4; i += 2) {
            udpSum += ((srcIp[i] & 0xff) << 8) | (srcIp[i + 1] & 0xff);
            udpSum += ((dstIp[i] & 0xff) << 8) | (dstIp[i + 1] & 0xff);
        }
        udpSum += 17;
        udpSum += 8 + resp.length;
        int end = 20 + 8 + resp.length;
        for (int i = 20; i + 1 < end; i += 2) {
            udpSum += ((pkt[i] & 0xff) << 8) | (pkt[i + 1] & 0xff);
        }
        if (end - 20 > 0 && (end % 2 == 1)) {
            udpSum += (pkt[end - 1] & 0xff) << 8;
        }
        while ((udpSum >> 16) != 0) {
            udpSum = (udpSum & 0xffff) + (udpSum >> 16);
        }
        check(udpSum == 0xffff, "udp checksum");

        System.out.println("ALL UNIT TESTS OK");

        if (args.length > 0 && "--live".equals(args[0])) {
            UpstreamResolver upstream = new UpstreamResolver(null);
            byte[] live = upstream.query(query);
            check(live != null, "upstream query");
            List<String> liveIps = DnsMessage.extractA(live);
            System.out.println("github.com A from upstream: " + liveIps);
            EndpointSelector selector = new EndpointSelector(upstream, null);
            EndpointSelector.Entry entry = selector.resolve("github.com");
            System.out.println("selected: " + Arrays.toString(entry.ips)
                    + " latency=" + entry.latency);
            check(entry.ips.length > 0, "selector");
            selector.shutdown();
            upstream.shutdown();
        }
    }

    private static void check(boolean ok, String name) {
        if (!ok) {
            throw new AssertionError("FAILED: " + name);
        }
        System.out.println("ok: " + name);
    }
}
