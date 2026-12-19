package org.reldb.datasheet.cell.engine;

import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.engine.app.SplashSupport;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.SplashScreen;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Controls the native OpenJDK {@code -splash:} popup window during JVM/engine startup.
 *
 * <p>Paints live status text and a shimmer progress bar into the bottom strip of the
 * splash image via {@link SplashScreen#createGraphics()}, closes cleanly once the browser
 * connects (or after a short safety timeout), and can surface a concise GUI error dialog
 * if packaged desktop startup fails before the browser opens.</p>
 */
@Slf4j
public final class DesktopSplashController implements AutoCloseable {

    private static final long REPAINT_INTERVAL_MS = 60L;

    private final SplashScreen splash;
    private final SplashSupport.SplashConfig branding;
    private final StartupProgress progress;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicReference<StartupProgress.Snapshot> latestSnapshot = new AtomicReference<>();
    private final Consumer<StartupProgress.Snapshot> progressListener;
    private final ScheduledExecutorService scheduler;
    private final ScheduledFuture<?> repaintTask;
    private volatile ScheduledFuture<?> dismissTask;
    private float shimmerPhase = 0.0f;

    private DesktopSplashController(
            SplashScreen splash,
            SplashSupport.SplashConfig branding,
            StartupProgress progress) {
        this.splash = splash;
        this.branding = branding;
        this.progress = progress;
        if (splash != null && branding != null && progress != null) {
            this.latestSnapshot.set(progress.snapshot());
            this.progressListener = snap -> {
                latestSnapshot.set(snap);
                repaintOnce();
            };
            this.progress.addListener(progressListener);
            this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "datasheet-splash-animator");
                t.setDaemon(true);
                return t;
            });
            repaintOnce();
            this.repaintTask = scheduler.scheduleAtFixedRate(
                    this::tickAnimation, REPAINT_INTERVAL_MS, REPAINT_INTERVAL_MS, TimeUnit.MILLISECONDS);
        } else {
            this.progressListener = null;
            this.scheduler = null;
            this.repaintTask = null;
        }
    }

    public static DesktopSplashController attach(
            SplashSupport.SplashConfig branding,
            StartupProgress progress,
            boolean enabled) {
        if (!enabled || GraphicsEnvironment.isHeadless()) {
            return new DesktopSplashController(null, branding, progress);
        }
        try {
            SplashScreen splash = SplashScreen.getSplashScreen();
            if (splash == null || !splash.isVisible()) {
                return new DesktopSplashController(null, branding, progress);
            }
            return new DesktopSplashController(splash, branding, progress);
        } catch (Throwable e) {
            log.debug("Native JVM splash screen unavailable: {}", e.toString());
            return new DesktopSplashController(null, branding, progress);
        }
    }

    public boolean isActive() {
        return splash != null && !closed.get();
    }

    /**
     * Closes the native splash screen once the browser has begun loading the UI or startup page.
     */
    public void markBrowserConnected() {
        close();
    }

    /**
     * Schedules an automatic fallback dismissal so the splash cannot linger if the browser
     * fails to open or takes longer than expected to reach the local server.
     */
    public void scheduleAutoDismiss(Duration delay) {
        if (scheduler == null || closed.get() || delay == null) {
            return;
        }
        long millis = Math.max(100L, delay.toMillis());
        try {
            ScheduledFuture<?> existing = dismissTask;
            if (existing != null) {
                existing.cancel(false);
            }
            dismissTask = scheduler.schedule(this::close, millis, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Closes the splash screen and optionally displays a concise GUI error dialog in desktop mode.
     */
    public void showStartupError(String title, String message, boolean showGuiDialog) {
        close();
        if (!showGuiDialog || GraphicsEnvironment.isHeadless()) {
            return;
        }
        String safeTitle = (title == null || title.isBlank()) ? "Startup Error" : title.trim();
        String safeMessage = (message == null || message.isBlank())
                ? "The application failed to start."
                : message.trim();
        try {
            Runnable dialog = () -> JOptionPane.showMessageDialog(
                    null, safeMessage, safeTitle, JOptionPane.ERROR_MESSAGE);
            if (SwingUtilities.isEventDispatchThread()) {
                dialog.run();
            } else {
                SwingUtilities.invokeAndWait(dialog);
            }
        } catch (Throwable e) {
            log.debug("Could not display startup error dialog: {}", e.toString());
        }
    }

    private synchronized void tickAnimation() {
        if (closed.get()) {
            return;
        }
        shimmerPhase += 0.045f;
        if (shimmerPhase >= 1.0f) {
            shimmerPhase -= 1.0f;
        }
        repaintOnce();
    }

    private synchronized void repaintOnce() {
        if (closed.get() || splash == null) {
            return;
        }
        try {
            if (!splash.isVisible()) {
                close();
                return;
            }
            Dimension size = splash.getSize();
            if (size == null || size.width <= 0 || size.height <= 0) {
                return;
            }
            Graphics2D g = splash.createGraphics();
            if (g == null) {
                return;
            }
            try {
                SplashSupport.paintStatusOverlay(
                        g, size.width, size.height, branding, latestSnapshot.get(), shimmerPhase);
            } finally {
                g.dispose();
            }
            splash.update();
        } catch (IllegalStateException ignored) {
            // Splash was dismissed concurrently.
            close();
        } catch (Throwable e) {
            log.debug("Splash overlay repaint skipped: {}", e.toString());
        }
    }

    @Override
    public synchronized void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (progress != null && progressListener != null) {
            progress.removeListener(progressListener);
        }
        if (repaintTask != null) {
            repaintTask.cancel(false);
        }
        ScheduledFuture<?> d = dismissTask;
        if (d != null) {
            d.cancel(false);
        }
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        if (splash != null) {
            try {
                if (splash.isVisible()) {
                    splash.close();
                }
            } catch (Throwable ignored) {
            }
        }
    }
}
