package dev.apiblock;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ApiRouterAndDirectServerTest {

    @TempDir
    Path tempDir;

    @Test
    void endToEndDirectHttpAndRateLimitingAndAdminFlow() throws Exception {
        Logger logger = Logger.getLogger("APIBlockTest");
        TpsTracker tps = new TpsTracker();
        BlockRepository repo = new BlockRepository(tempDir.toFile(), logger);
        EventHub hub = new EventHub(tps);
        RateLimiter limiter = new RateLimiter(tps, 5.0, 5.0, 20.0, 20.0, 100.0, 100.0, true, 18.5, 16.0);
        AdminSessionManager admin = new AdminSessionManager(30);

        UUID owner = UUID.randomUUID();
        ApiBlockData outBlock = new ApiBlockData(
                "out_test01", "secret_out_123", BlockMode.OUTPUT,
                "world", 10, 64, -20, owner, "Steve", "Gate Controller",
                true, new int[6], System.currentTimeMillis(), 0L, 0L
        );
        ApiBlockData inBlock = new ApiBlockData(
                "in_test01", "secret_in_456", BlockMode.INPUT,
                "world", 12, 64, -20, owner, "Steve", "Chest Sensor",
                true, new int[]{9, 0, 4, 0, 15, 0}, System.currentTimeMillis(), 0L, 0L
        );
        repo.register(outBlock);
        repo.register(inBlock);

        ApiRouter router = new ApiRouter(
                null, ServerVersion.parse("26.1-R0.1-SNAPSHOT"),
                repo, new BlockLifecycle(null, repo, limiter, null, hub, logger), null, limiter, tps, admin, hub
        );

        int freePort;
        try (ServerSocket ss = new ServerSocket(0)) {
            freePort = ss.getLocalPort();
        }

        byte[] dummyHtml = "<!doctype html><html><body>APIBlock UI</body></html>".getBytes(StandardCharsets.UTF_8);
        DirectHttpServer server = new DirectHttpServer("127.0.0.1", freePort, 4, router, hub, dummyHtml, logger);
        server.start();

        try {
            String base = "http://127.0.0.1:" + freePort;

            // 1. Clicking block URL directly serves Web UI HTML with ETag & Referrer-Policy: no-referrer
            HttpURLConnection uiConn = (HttpURLConnection) new URL(base + "/b/out_test01?token=secret_out_123").openConnection();
            uiConn.setRequestMethod("GET");
            assertEquals(200, uiConn.getResponseCode());
            assertEquals("no-referrer", uiConn.getHeaderField("Referrer-Policy"));
            String etag = uiConn.getHeaderField("ETag");
            assertNotNull(etag);
            uiConn.disconnect();

            // Conditional ETag request returns 304 Not Modified
            HttpURLConnection condConn = (HttpURLConnection) new URL(base + "/b/out_test01?token=secret_out_123").openConnection();
            condConn.setRequestProperty("If-None-Match", etag);
            assertEquals(304, condConn.getResponseCode());
            condConn.disconnect();

            // Verify piston-movable tier progression invariants
            assertFalse(BlockTier.WOOD.supportsPistonMove());
            assertFalse(BlockTier.STONE.supportsPistonMove());
            assertTrue(BlockTier.IRON.supportsPistonMove());
            assertTrue(BlockTier.DIAMOND.supportsPistonMove());
            assertTrue(BlockTier.NETHERITE.supportsPistonMove());
            assertTrue(BlockTier.ETERNAL.supportsPistonMove());

            // 2. Unauthorized API request is rejected with 401
            HttpRes unauth = http("GET", base + "/api/v1/blocks/out_test01", null, null);
            assertEquals(401, unauth.status);

            // 3. Control Output face strength (0-15)
            HttpRes setRes = http("POST", base + "/api/v1/blocks/out_test01/faces/north", "secret_out_123", "{\"power\":12}");
            assertEquals(200, setRes.status);
            JsonObject setJson = new JsonParser().parse(setRes.body).getAsJsonObject();
            assertEquals(12, setJson.getAsJsonObject("faces").get("north").getAsInt());
            assertEquals(12, outBlock.getFacePower(BlockFaceDir.NORTH));

            // 4. Read Input face via JSON and ?format=raw
            HttpRes inRaw = http("GET", base + "/api/v1/blocks/in_test01/faces/up?format=raw&token=secret_in_456", null, null);
            assertEquals(200, inRaw.status);
            assertEquals("15", inRaw.body.trim());

            // 5. Writing to Input block is rejected with 400
            HttpRes badWrite = http("POST", base + "/api/v1/blocks/in_test01/faces/north", "secret_in_456", "{\"power\":15}");
            assertEquals(400, badWrite.status);

            // 6. Admin session login link can list all blocks and toggle kill-switch
            AdminSessionManager.Session adm = admin.createSession("Console");
            HttpRes admList = http("GET", base + "/api/v1/admin/blocks", adm.token, null);
            assertEquals(200, admList.status);
            JsonObject admObj = new JsonParser().parse(admList.body).getAsJsonObject();
            assertEquals(2, admObj.getAsJsonArray("blocks").size());

            HttpRes toggleRes = http("POST", base + "/api/v1/admin/blocks/out_test01/toggle", adm.token, "{}");
            assertEquals(200, toggleRes.status);
            assertFalse(outBlock.isEnabled());

            // Disabled Output block rejects writes with 403
            HttpRes blockedWrite = http("POST", base + "/api/v1/blocks/out_test01/faces/east", "secret_out_123", "{\"power\":10}");
            assertEquals(403, blockedWrite.status);

            // 7. Rate limiter enforces tier-specific limits (WOOD burst 4 triggers 429 fast!)
            ApiBlockData woodReader = new ApiBlockData(
                    "in_wood01", "secret_wood_in", BlockMode.INPUT, BlockTier.WOOD, 100L,
                    "world", 22, 64, -20, owner, "Steve", "Wooden Sensor",
                    true, new int[6], System.currentTimeMillis(), 0L, 0L
            );
            repo.register(woodReader);
            int hit429 = 0;
            for (int i = 0; i < 15; i++) {
                HttpRes r = http("GET", base + "/api/v1/blocks/in_wood01", "secret_wood_in", null);
                if (r.status == 429) hit429++;
            }
            assertTrue(hit429 > 0, "Expected WOOD tier rate limiter to trigger 429 on rapid burst");

            // 8. Wood tier gating: only ON/OFF (0 or 15), no analog 7, durability decrements & repairs
            ApiBlockData woodBlock = new ApiBlockData(
                    "out_wood01", "secret_wood_789", BlockMode.OUTPUT, BlockTier.WOOD, 2L,
                    "world", 20, 64, -20, owner, "Steve", "Wooden Switch",
                    true, new int[6], System.currentTimeMillis(), 0L, 0L
            );
            repo.register(woodBlock);

            HttpRes woodAnalog = http("POST", base + "/api/v1/blocks/out_wood01/faces/north", "secret_wood_789", "{\"power\":7}");
            assertEquals(403, woodAnalog.status); // Wood rejects analog strength 7!

            HttpRes woodOn = http("POST", base + "/api/v1/blocks/out_wood01/faces/north", "secret_wood_789", "{\"on\":true}");
            assertEquals(200, woodOn.status);
            assertEquals(1L, woodBlock.getDurability());

            HttpRes woodOff = http("POST", base + "/api/v1/blocks/out_wood01/faces/north", "secret_wood_789", "{\"on\":false}");
            assertEquals(200, woodOff.status);
            assertTrue(woodBlock.isDepleted());

            // Depleted block returns 409 until repaired
            HttpRes woodDepleted = http("POST", base + "/api/v1/blocks/out_wood01/faces/north", "secret_wood_789", "{\"on\":true}");
            assertEquals(409, woodDepleted.status);

            // Admin repair restores full durability
            HttpRes repaired = http("POST", base + "/api/v1/admin/blocks/out_wood01/repair", adm.token, "{}");
            assertEquals(200, repaired.status);
            assertFalse(woodBlock.isDepleted());
            assertEquals(BlockTier.WOOD.getMaxDurability(), woodBlock.getDurability());

            // Eternal (Nether Star) tier has infinite durability
            ApiBlockData eternalBlock = new ApiBlockData(
                    "out_star01", "secret_star_999", BlockMode.OUTPUT, BlockTier.ETERNAL, -1L,
                    "world", 25, 64, -20, owner, "Steve", "Star Core",
                    true, new int[6], System.currentTimeMillis(), 0L, 0L
            );
            repo.register(eternalBlock);
            HttpRes starWrite = http("POST", base + "/api/v1/blocks/out_star01/faces/up", "secret_star_999", "{\"power\":11}");
            assertEquals(200, starWrite.status);
            assertTrue(eternalBlock.isInfiniteDurability());
            assertEquals(-1L, eternalBlock.getDurability());

            // 9. Piston movement atomically updates spatial indexes
            repo.moveBlock(outBlock, 11, 64, -20);
            assertNull(repo.getAt("world", 10, 64, -20));
            assertSame(outBlock, repo.getAt("world", 11, 64, -20));
            assertEquals(11, outBlock.getX());

            // 10. Persistence round-trip (preserves tier & durability & moved coords)
            repo.saveNow();
            BlockRepository reloaded = new BlockRepository(tempDir.toFile(), logger);
            reloaded.load();
            assertNotNull(reloaded.getById("out_test01"));
            assertEquals(11, reloaded.getById("out_test01").getX());
            assertEquals(12, reloaded.getById("out_test01").getFacePower(BlockFaceDir.NORTH));
            assertEquals(BlockTier.ETERNAL, reloaded.getById("out_star01").getTier());
            assertTrue(reloaded.getById("out_star01").isInfiniteDurability());
            reloaded.shutdown();
        } finally {
            server.stop();
            repo.shutdown();
        }
    }

    private static final class HttpRes {
        final int status;
        final String body;
        HttpRes(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    private static HttpRes http(String method, String urlStr, String bearer, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        if (bearer != null) {
            conn.setRequestProperty("Authorization", "Bearer " + bearer);
        }
        if (body != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int status = conn.getResponseCode();
        BufferedReader br = new BufferedReader(new InputStreamReader(
                status >= 400 ? conn.getErrorStream() : conn.getInputStream(), StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line);
        br.close();
        conn.disconnect();
        return new HttpRes(status, sb.toString());
    }
}
