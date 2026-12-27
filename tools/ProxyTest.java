import com.ghx.mobile.LocalProxyServer;

/** Starts the local proxy for manual curl testing. */
public class ProxyTest {
    public static void main(String[] args) throws Exception {
        LocalProxyServer server = new LocalProxyServer();
        if (!server.start()) {
            System.out.println("START_FAILED");
            return;
        }
        System.out.println("PORT " + server.getPort());
        System.out.flush();
        Thread.sleep(120000);
        server.stop();
    }
}
