package dev.apiblock;

import dev.apiblock.api.AdminSessionManager;
import dev.apiblock.api.ApiRouter;
import dev.apiblock.api.EventHub;
import dev.apiblock.compat.ServerVersion;
import dev.apiblock.lifecycle.BlockLifecycle;
import dev.apiblock.model.ApiBlockData;
import dev.apiblock.model.BlockFaceDir;
import dev.apiblock.model.BlockMode;
import dev.apiblock.model.BlockTier;
import dev.apiblock.ratelimit.RateLimiter;
import dev.apiblock.ratelimit.TpsTracker;
import dev.apiblock.storage.BlockRepository;
import dev.apiblock.transport.DirectHttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/** One test per defect that once shipped. */
@Timeout(20)
class RegressionTest {

    private static final Logger LOGGER = Logger.getLogger("APIBlockTest");
    private static final UUID OWNER = UUID.randomUUID();

    @TempDir
    Path dir;

    private BlockRepository repo;
    private EventHub hub;
    private RateLimiter limiter;
    private BlockLifecycle lifecycle;
    private ApiRouter router;
    private DirectHttpServer server;
    private int port;

    @BeforeEach
    void setUp() throws Exception {
        TpsTracker tps = new TpsTracker();
        repo = new BlockRepository(dir.toFile(), LOGGER);
        hub = new EventHub(tps);
        limiter = new RateLimiter(tps, 5, 5, 40, 40, 60, 60, true, 18.5, 16.0);
        lifecycle = new BlockLifecycle(null, repo, limiter, null, hub, LOGGER);
        router = new ApiRouter(null, ServerVersion.parse("1.21.4"), repo, lifecycle, null, limiter, tps,
                new AdminSessionManager(30), hub);
        try (ServerSocket ss = new ServerSocket(0)) {
            port = ss.getLocalPort();
        }
        server = new DirectHttpServer("127.0.0.1", port, 4, router, hub, "<html></html>".getBytes(StandardCharsets.UTF_8), LOGGER);
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop();
        repo.shutdown();
    }

    private ApiBlockData block(String id, BlockTier tier, int x) {
        ApiBlockData b = new ApiBlockData(id, "key", BlockMode.OUTPUT, tier, tier.getMaxDurability(),
                "world", x, 64, 0, OWNER, "Steve", id, true, new int[6], 0L, 0L, 0L);
        repo.register(b);
        return b;
    }

    private ApiRouter.HttpResponse call(String method, String path, String body) {
        return router.handle(new ApiRouter.HttpRequest(method, "/api/v1/blocks/" + path, "token=key", null, body, "test"));
    }

    private HttpURLConnection open(String path) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(5000);
        return c;
    }

    private BufferedReader stream(String id) throws Exception {
        HttpURLConnection c = open("/api/v1/blocks/" + id + "/stream?token=key");
        assertEquals(200, c.getResponseCode());
        return new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8));
    }

    @Test
    void openStreamsDoNotStarveOrdinaryRequests() throws Exception {
        block("out_a", BlockTier.IRON, 0);
        List<BufferedReader> open = new ArrayList<>();
        for (int i = 0; i < 12; i++) open.add(stream("out_a")); // three times the request pool
        assertEquals(12, hub.countActiveStreams());
        assertEquals(200, open("/api/v1/health").getResponseCode());
    }

    @Test
    void publishingNeverWaitsForAClientThatStoppedReading() throws Exception {
        ApiBlockData b = block("out_a", BlockTier.IRON, 0);
        try (Socket stalled = new Socket()) {
            stalled.setReceiveBufferSize(1024);
            stalled.connect(new java.net.InetSocketAddress("127.0.0.1", port));
            stalled.getOutputStream().write("GET /api/v1/blocks/out_a/stream?token=key HTTP/1.1\r\nHost: x\r\n\r\n".getBytes(StandardCharsets.UTF_8));
            while (hub.countActiveStreams() == 0) Thread.sleep(5);

            long slowest = 0;
            for (int i = 0; i < 20_000; i++) {
                long t0 = System.nanoTime();
                hub.publishState(b);
                slowest = Math.max(slowest, System.nanoTime() - t0);
            }
            assertTrue(slowest < 500_000_000L, "publish blocked for " + slowest / 1_000_000 + " ms");
            while (hub.countActiveStreams() > 0) Thread.sleep(5); // and the client gets dropped
        }
    }

    @Test
    void rotatingTheKeyEndsStreamsOpenedWithTheOldOne() throws Exception {
        ApiBlockData b = block("out_a", BlockTier.IRON, 0);
        BufferedReader reader = stream("out_a");
        lifecycle.rotateToken(b);
        StringBuilder all = new StringBuilder();
        for (String line; (line = reader.readLine()) != null; ) all.append(line).append('\n');
        assertTrue(all.toString().contains("event: revoked"));
        assertFalse(all.toString().contains(b.getToken()), "the new key must not leak into the old stream");
        assertEquals(401, open("/api/v1/blocks/out_a?token=key").getResponseCode());
    }

    @Test
    void malformedInputIsAClientError() {
        block("out_a", BlockTier.ETERNAL, 0);
        assertEquals(400, call("POST", "out_a/faces/north", "{\"power\":\"abc\"}").status);
        assertEquals(400, call("POST", "out_a/faces/north", "{\"power\":[1]}").status);
        assertEquals(400, call("POST", "out_a/faces/north", "{\"power\":1,\"durationMs\":{}}").status);
        assertEquals(400, call("PATCH", "out_a", "{\"label\":{}}").status);
        assertEquals(400, call("GET", "%zz", null).status);
        assertEquals(405, call("DELETE", "out_a", null).status);
        assertEquals(200, call("POST", "out_a/faces/north", "{\"power\":99999999999}").status); // clamped
    }

    @Test
    void batchWritesApplyCompletelyOrNotAtAll() {
        ApiBlockData b = block("out_a", BlockTier.IRON, 0);
        assertEquals(400, call("POST", "out_a/faces", "{\"faces\":{\"north\":15,\"east\":\"oops\"}}").status);
        assertEquals(400, call("POST", "out_a/faces", "{\"faces\":{\"north\":15,\"nroth\":3}}").status);
        assertEquals(0, b.getFacePower(BlockFaceDir.NORTH));
        assertEquals(BlockTier.IRON.getMaxDurability(), b.getDurability());

        int[] events = {0};
        hub.addBlockListener("out_a", (type, id, json) -> events[0]++);
        assertEquals(200, call("POST", "out_a/faces", "{\"faces\":{\"north\":15,\"east\":4,\"up\":true}}").status);
        assertEquals(1, events[0]);
    }

    @Test
    void oneSpammedBlockDoesNotLockOutTheRest() {
        block("out_spam", BlockTier.WOOD, 0);
        block("out_calm", BlockTier.IRON, 5);
        for (int i = 0; i < 500; i++) call("GET", "out_spam", null);
        assertEquals(200, call("GET", "out_calm", null).status);
    }

    @Test
    void rowOfBlocksPushedTogetherStaysIndexed() {
        ApiBlockData a = block("out_a", BlockTier.IRON, 0);
        ApiBlockData b = block("out_b", BlockTier.IRON, 1);
        repo.moveBlock(a, 1, 64, 0); // a now occupies the spot b has yet to leave
        repo.moveBlock(b, 2, 64, 0);
        assertSame(a, repo.getAt("world", 1, 64, 0));
        assertSame(b, repo.getAt("world", 2, 64, 0));
    }

    @Test
    void damagedStorageKeepsReadableBlocksAndABackup() throws Exception {
        block("out_a", BlockTier.IRON, 0);
        repo.saveNow();
        Path file = dir.resolve("blocks.json");
        String good = new String(Files.readAllBytes(file), StandardCharsets.UTF_8).trim();
        String damaged = "[{\"id\":\"out_broken\"}," + good.substring(1);
        Files.write(file, damaged.getBytes(StandardCharsets.UTF_8));

        BlockRepository reloaded = new BlockRepository(dir.toFile(), LOGGER);
        reloaded.load();
        reloaded.shutdown();
        assertNotNull(reloaded.getById("out_a"));
        File[] backups = dir.toFile().listFiles((d, name) -> name.startsWith("blocks.damaged-"));
        assertNotNull(backups);
        assertEquals(1, backups.length);
        assertEquals(damaged, new String(Files.readAllBytes(backups[0].toPath()), StandardCharsets.UTF_8));
    }

    @Test
    void labelsCannotForgeChatOutput() {
        assertEquals("Gate Server: free ops", ApiBlockData.sanitizeLabel("\u00a7cGate\n\u00a7lServer: free ops ", "id"));
        assertEquals("id", ApiBlockData.sanitizeLabel(" \n\u00a7a ", "id"));
    }

    @Test
    void oversizedBodyGetsAnAnswer() throws Exception {
        block("out_a", BlockTier.IRON, 0);
        HttpURLConnection c = open("/api/v1/blocks/out_a/faces/north?token=key");
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.getOutputStream().write(new byte[70_000]);
        assertEquals(413, c.getResponseCode());
    }
}
