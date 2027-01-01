package dev.apiblock.transport;

import dev.apiblock.api.EventHub;
import dev.apiblock.compat.ServerVersion;
import dev.apiblock.ratelimit.TpsTracker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** The tunnel must come back on its own, whatever state the peer leaves a connection in. */
@Timeout(30)
class WorkerTunnelClientTest {

    private static final long CONNECT_TIMEOUT_MS = 1_000;

    private final List<Socket> accepted = new CopyOnWriteArrayList<>();
    private final List<String> logs = new CopyOnWriteArrayList<>();
    private volatile boolean answer;
    private ServerSocket peer;
    private WorkerTunnelClient client;

    @BeforeEach
    void startPeer() throws Exception {
        peer = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try {
                while (true) {
                    Socket s = peer.accept();
                    accepted.add(s);
                    if (answer) upgrade(s);
                }
            } catch (Exception closed) {
                // test finished
            }
        });
        t.setDaemon(true);
        t.start();
    }

    @AfterEach
    void stopAll() throws IOException {
        if (client != null) client.stop();
        peer.close();
        for (Socket s : accepted) s.close();
    }

    private static void upgrade(Socket s) throws Exception {
        BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.US_ASCII));
        String key = "";
        for (String line = in.readLine(); line != null && !line.isEmpty(); line = in.readLine()) {
            if (line.toLowerCase().startsWith("sec-websocket-key:")) key = line.substring(line.indexOf(':') + 1).trim();
        }
        byte[] sha = MessageDigest.getInstance("SHA-1")
                .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII));
        s.getOutputStream().write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + Base64.getEncoder().encodeToString(sha) + "\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        s.getOutputStream().flush();
    }

    private void startClient(String scheme) {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord r) { logs.add(r.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        });
        TpsTracker tps = new TpsTracker();
        client = new WorkerTunnelClient(scheme + "://127.0.0.1:" + peer.getLocalPort() + "/_mc/tunnel", "secret", 1, 1,
                null, new EventHub(tps), ServerVersion.parse("1.21.4"), "test", tps, logger, CONNECT_TIMEOUT_MS);
        client.start();
    }

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 12_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) fail("Timed out waiting: " + what);
            Thread.sleep(20);
        }
    }

    private static boolean peerSeesClose(Socket s) {
        try {
            s.setSoTimeout(3_000);
            byte[] buf = new byte[1024];
            while (s.getInputStream().read(buf) != -1) { /* drain the client's handshake */ }
            return true;
        } catch (java.net.SocketTimeoutException e) {
            return false;
        } catch (IOException reset) {
            return true;
        }
    }

    @Test
    void silentPeerDuringUpgradeIsRetriedUntilItAnswers() throws Exception {
        startClient("ws");
        await("second attempt", () -> accepted.size() >= 2);
        assertTrue(logs.stream().anyMatch(l -> l.contains("no handshake response")), logs.toString());
        assertTrue(peerSeesClose(accepted.get(0)), "abandoned attempt must release its socket");

        answer = true;
        await("connected", client::isConnected);
    }

    @Test
    void silentPeerDuringTlsIsRetriedAndReleased() throws Exception {
        startClient("wss");
        await("third attempt", () -> accepted.size() >= 3);
        accepted.get(0).setSoTimeout(3_000);
        assertEquals(0x16, accepted.get(0).getInputStream().read(),
                "wss must open with a TLS handshake record, never with the plaintext secret");
        assertTrue(peerSeesClose(accepted.get(0)), "abandoned attempt must release its socket");
        assertFalse(client.isConnected());
    }

    @Test
    void droppedTunnelReconnectsOnce() throws Exception {
        answer = true;
        startClient("ws");
        await("connected", client::isConnected);
        accepted.get(0).close();
        await("reconnected", () -> accepted.size() == 2 && client.isConnected());
        Thread.sleep(2_500);
        assertEquals(2, accepted.size(), "one drop must cause exactly one reconnect");
    }

    @Test
    void stopDuringStuckHandshakeEndsAttempts() throws Exception {
        startClient("ws");
        await("first attempt", () -> accepted.size() == 1);
        client.stop();
        assertTrue(peerSeesClose(accepted.get(0)));
        Thread.sleep(2_500);
        assertEquals(1, accepted.size());
    }
}
