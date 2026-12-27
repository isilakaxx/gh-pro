package com.ghx.mobile;

import java.net.DatagramSocket;
import java.net.Socket;

/** Wraps VpnService.protect() so the core stays JVM-testable. */
public interface Protector {
    void protect(Socket socket);

    void protect(DatagramSocket socket);
}
