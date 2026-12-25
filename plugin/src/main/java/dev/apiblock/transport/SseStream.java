package dev.apiblock.transport;

import com.sun.net.httpserver.HttpExchange;
import dev.apiblock.api.EventHub;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * One Server-Sent Events client.
 *
 * Events are published from the Minecraft main thread, so publishing only ever enqueues. All socket
 * writes happen on this stream's own thread; a client that stops reading is dropped, never waited for.
 */
final class SseStream implements EventHub.Listener, Runnable {

    private static final int MAX_QUEUED_FRAMES = 64;
    private static final int KEEPALIVE_SECONDS = 15;
    private static final byte[] KEEPALIVE = ": keepalive\n\n".getBytes(StandardCharsets.UTF_8);

    private final HttpExchange exchange;
    private final BooleanSupplier stillAuthorized;
    private final boolean closeWithBlock;
    private final Runnable onClose;
    private final BlockingQueue<byte[]> frames = new ArrayBlockingQueue<>(MAX_QUEUED_FRAMES);

    private volatile boolean closing;
    private volatile Thread writer;

    /**
     * @param closeWithBlock  end the stream when its block is deleted or its key is rotated
     * @param stillAuthorized re-checked on every keepalive so expired sessions do not keep streaming
     */
    SseStream(HttpExchange exchange, boolean closeWithBlock, BooleanSupplier stillAuthorized, Runnable onClose) {
        this.exchange = exchange;
        this.closeWithBlock = closeWithBlock;
        this.stillAuthorized = stillAuthorized;
        this.onClose = onClose;
    }

    void sendComment(String text) {
        enqueue(": " + text + "\n\n");
    }

    @Override
    public void onBlockEvent(String eventType, String blockId, String jsonPayload) {
        String frame = "event: " + eventType + "\ndata: " + jsonPayload + "\n\n";
        if (closeWithBlock && !EventHub.STATE.equals(eventType)) {
            closing = true; // the writer sends this last frame, then ends the stream
            frames.offer(frame.getBytes(StandardCharsets.UTF_8));
        } else {
            enqueue(frame);
        }
    }

    private void enqueue(String frame) {
        if (closing) return;
        if (!frames.offer(frame.getBytes(StandardCharsets.UTF_8))) {
            abort();
        }
    }

    /** Interrupting a thread blocked in a channel write closes that channel, which is exactly what we want. */
    void abort() {
        closing = true;
        Thread t = writer;
        if (t != null) t.interrupt();
    }

    @Override
    public void run() {
        writer = Thread.currentThread();
        try {
            OutputStream out = exchange.getResponseBody();
            while (true) {
                byte[] frame = frames.poll(closing ? 0 : KEEPALIVE_SECONDS, TimeUnit.SECONDS);
                if (frame == null) {
                    if (closing || !stillAuthorized.getAsBoolean()) return;
                    frame = KEEPALIVE;
                }
                out.write(frame);
                if (frames.isEmpty()) out.flush();
                if (closing && frames.isEmpty()) return;
            }
        } catch (IOException | InterruptedException e) {
            // Client went away, or fell too far behind
        } finally {
            writer = null;
            Thread.interrupted();
            onClose.run();
            exchange.close();
        }
    }
}
