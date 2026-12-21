package org.reldb.datasheet.server;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import io.vertx.core.Vertx;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.reldb.datasheet.Datasheet;
import org.reldb.datasheet.config.CellConfig;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrontendLifecycleTest {

    @TempDir
    Path tempDir;

    @Test
    void trackerWaitsForFrontendAndHandlesReloadMultipleTabsTombstonesAndSocketLoss() throws Exception {
        Vertx vertx = Vertx.vertx();
        AtomicReference<Instant> clock = new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));
        AtomicInteger shutdownCalls = new AtomicInteger(0);

        try (FrontendSessionTracker tracker = new FrontendSessionTracker(
                vertx,
                Duration.ofSeconds(3),
                Duration.ofSeconds(8),
                Duration.ofSeconds(90),
                clock::get)) {
            tracker.setOnAllFrontendsClosed(shutdownCalls::incrementAndGet);

            // 1. Page loads without JS execution (e.g. curl /) or unknown close do not trigger shutdown
            tracker.notePageLoad();
            tracker.clientClosed("stale-client");
            clock.set(clock.get().plusSeconds(60));
            tracker.evaluateTimeouts();
            assertEquals(0, shutdownCalls.get());
            assertFalse(tracker.hasSeenFrontend());

            // 2. Single client opens, then reloads within grace period -> stays alive
            tracker.clientOpened("tab-1");
            tracker.socketConnected("tab-1");
            assertEquals(1, tracker.activeClientCount());

            tracker.clientClosed("tab-1");
            assertEquals(0, tracker.activeClientCount());
            tracker.notePageLoad();
            clock.set(clock.get().plusSeconds(1));
            tracker.evaluateTimeouts();
            assertEquals(0, shutdownCalls.get());

            // Late heartbeat for already-closed tab-1 is ignored due to tombstone
            tracker.clientHeartbeat("tab-1");
            assertEquals(0, tracker.activeClientCount());

            // Reloaded tab registers before grace expires
            tracker.clientOpened("tab-1-reloaded");
            tracker.socketConnected("tab-1-reloaded");
            clock.set(clock.get().plusSeconds(10));
            tracker.evaluateTimeouts();
            assertEquals(0, shutdownCalls.get());

            // 3. Second tab opens; closing first tab keeps backend alive
            tracker.clientOpened("tab-2");
            tracker.socketConnected("tab-2");
            assertEquals(2, tracker.activeClientCount());

            tracker.clientClosed("tab-1-reloaded");
            assertEquals(1, tracker.activeClientCount());
            clock.set(clock.get().plusSeconds(10));
            tracker.evaluateTimeouts();
            assertEquals(0, shutdownCalls.get());

            // 4. Pausing stream closes socket on tab-2, but HTTP heartbeat keeps tab-2 alive
            tracker.socketDisconnected("tab-2");
            clock.set(clock.get().plusSeconds(4));
            tracker.clientHeartbeat("tab-2");
            clock.set(clock.get().plusSeconds(10));
            tracker.evaluateTimeouts();
            assertEquals(0, shutdownCalls.get());
            assertEquals(1, tracker.activeClientCount());

            // 5. Closing last tab triggers shutdown once reload grace elapses
            tracker.clientClosed("tab-2");
            tracker.evaluateTimeouts();
            assertEquals(0, shutdownCalls.get());
            clock.set(clock.get().plusSeconds(2));
            tracker.evaluateTimeouts();
            assertEquals(0, shutdownCalls.get());
            clock.set(clock.get().plusSeconds(1));
            tracker.evaluateTimeouts();
            assertEquals(1, shutdownCalls.get());
            assertTrue(tracker.isShutdownTriggered());
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void trackerExpiresClientWhenSocketDisconnectsWithoutBeaconOrHeartbeat() throws Exception {
        Vertx vertx = Vertx.vertx();
        AtomicReference<Instant> clock = new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));
        AtomicInteger shutdownCalls = new AtomicInteger(0);

        try (FrontendSessionTracker tracker = new FrontendSessionTracker(
                vertx,
                Duration.ofSeconds(3),
                Duration.ofSeconds(8),
                Duration.ofSeconds(90),
                clock::get)) {
            tracker.setOnAllFrontendsClosed(shutdownCalls::incrementAndGet);

            tracker.clientOpened("tab-crash");
            tracker.socketConnected("tab-crash");
            clock.set(clock.get().plusSeconds(300));
            tracker.evaluateTimeouts();
            assertEquals(0, shutdownCalls.get(), "Active socket must keep tab alive indefinitely");

            tracker.socketDisconnected("tab-crash");
            clock.set(clock.get().plusSeconds(7));
            tracker.evaluateTimeouts();
            assertEquals(0, shutdownCalls.get());

            // Socket loss timeout (8s) + reload grace (3s)
            clock.set(clock.get().plusSeconds(1));
            tracker.evaluateTimeouts();
            assertEquals(0, shutdownCalls.get());
            clock.set(clock.get().plusSeconds(3));
            tracker.evaluateTimeouts();
            assertEquals(1, shutdownCalls.get());
        } finally {
            vertx.close().toCompletionStage().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void playwrightReloadAndMultipleTabsOnlyTriggerShutdownAfterLastTabCloses() throws Exception {
        CellConfig config = new CellConfig("fe-pw-cell", "127.0.0.1", 0, tempDir.resolve("pw"), false, null);
        CountDownLatch shutdownLatch = new CountDownLatch(1);
        try (CellEngineServer server = new CellEngineServer(config);
             Playwright playwright = Playwright.create();
             Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
             BrowserContext context = browser.newContext()) {
            server.setOnAllFrontendsClosed(shutdownLatch::countDown);
            server.start();
            String baseUrl = "http://127.0.0.1:" + server.getActualPort();

            Page tab1 = context.newPage();
            tab1.navigate(baseUrl + "/");
            assertThat(tab1.locator("#cell-badge")).containsText("fe-pw-cell");
            awaitCondition(() -> server.getFrontendSessionTracker().activeClientCount() == 1);

            // Reloading the page must not shut down the backend
            tab1.reload();
            assertThat(tab1.locator("#cell-badge")).containsText("fe-pw-cell");
            assertFalse(shutdownLatch.await(3500, TimeUnit.MILLISECONDS), "Page reload must not close backend");
            awaitCondition(() -> server.getFrontendSessionTracker().activeClientCount() == 1);

            // Open a second tab; closing the first tab must leave the backend running
            Page tab2 = context.newPage();
            tab2.navigate(baseUrl + "/");
            assertThat(tab2.locator("#cell-badge")).containsText("fe-pw-cell");
            awaitCondition(() -> server.getFrontendSessionTracker().activeClientCount() == 2);

            tab1.close(new Page.CloseOptions().setRunBeforeUnload(true));
            assertFalse(shutdownLatch.await(3500, TimeUnit.MILLISECONDS), "Closing 1 of 2 tabs must not close backend");
            awaitCondition(() -> server.getFrontendSessionTracker().activeClientCount() == 1);

            // Closing the last tab triggers backend shutdown after reload grace
            tab2.close(new Page.CloseOptions().setRunBeforeUnload(true));
            assertTrue(shutdownLatch.await(15000, TimeUnit.MILLISECONDS), "Closing last tab must close backend");
        }
    }

    @Test
    void cellEngineMainClosesOnFrontendCloseByDefaultAndStaysRunningWithDaemonFlag() throws Exception {
        // 1. Default launch (no --daemon): process exits cleanly after frontend closes
        int defaultPort = findFreePort();
        Process defaultProc = startEngineProcess(defaultPort, tempDir.resolve("proc-default"), false);
        try (HttpClient http = HttpClient.newHttpClient()) {
            awaitHealthy(http, defaultPort);

            // Open then close frontend session
            postEmpty(http, "http://127.0.0.1:" + defaultPort + "/api/v1/frontend/open?clientId=browser-1");
            postEmpty(http, "http://127.0.0.1:" + defaultPort + "/api/v1/frontend/close?clientId=browser-1");

            assertTrue(defaultProc.waitFor(12, TimeUnit.SECONDS), "Backend should exit after frontend closes");
            assertEquals(0, defaultProc.exitValue());
        } finally {
            defaultProc.destroyForcibly();
        }

        // 2. --daemon launch: process remains running after frontend closes
        int daemonPort = findFreePort();
        Process daemonProc = startEngineProcess(daemonPort, tempDir.resolve("proc-daemon"), true);
        try (HttpClient http = HttpClient.newHttpClient()) {
            awaitHealthy(http, daemonPort);

            postEmpty(http, "http://127.0.0.1:" + daemonPort + "/api/v1/frontend/open?clientId=browser-1");
            postEmpty(http, "http://127.0.0.1:" + daemonPort + "/api/v1/frontend/close?clientId=browser-1");

            assertFalse(daemonProc.waitFor(4500, TimeUnit.MILLISECONDS), "Daemon backend must stay running after frontend closes");
            assertTrue(daemonProc.isAlive());

            HttpResponse<String> health = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + daemonPort + "/api/v1/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, health.statusCode());
        } finally {
            daemonProc.destroy();
            if (!daemonProc.waitFor(5, TimeUnit.SECONDS)) {
                daemonProc.destroyForcibly();
            }
        }
    }

    private static Process startEngineProcess(int port, Path dataDir, boolean daemon) throws IOException {
        List<String> cmd = new ArrayList<>();
        cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add(Datasheet.class.getName());
        cmd.add("--host");
        cmd.add("127.0.0.1");
        cmd.add("--port");
        cmd.add(Integer.toString(port));
        cmd.add("--data-dir");
        cmd.add(dataDir.toString());
        cmd.add("--noopen");
        cmd.add("--no-bootstrap");
        if (daemon) {
            cmd.add("--daemon");
        }
        return new ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
    }

    private static void awaitHealthy(HttpClient http, int port) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        URI uri = URI.create("http://127.0.0.1:" + port + "/api/v1/health");
        while (System.nanoTime() < deadline) {
            try {
                HttpResponse<String> resp = http.send(
                        HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(1)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() == 200) {
                    return;
                }
            } catch (Exception ignored) {
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100));
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
        }
        throw new AssertionError("Engine failed to become healthy on port " + port);
    }

    private static void postEmpty(HttpClient http, String url) throws Exception {
        HttpResponse<Void> resp = http.send(
                HttpRequest.newBuilder(URI.create(url))
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.discarding());
        assertEquals(204, resp.statusCode());
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static void awaitCondition(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(5000);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(50));
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
        }
        assertTrue(condition.getAsBoolean(), "Timed out waiting for condition");
    }
}
