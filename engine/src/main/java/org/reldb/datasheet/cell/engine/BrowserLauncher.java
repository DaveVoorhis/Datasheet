package org.reldb.datasheet.cell.engine;

import lombok.extern.slf4j.Slf4j;

import java.awt.Desktop;
import java.awt.GraphicsEnvironment;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Platform-neutral launcher that opens a Cell UI URL in the user's default browser.
 *
 * <p>Tries {@link Desktop#browse(URI)} first when a desktop environment is available,
 * and falls back to the OS native URL launcher ({@code open} on macOS,
 * {@code rundll32} on Windows, {@code xdg-open} on Linux/Unix).
 */
@Slf4j
public final class BrowserLauncher {

    @FunctionalInterface
    interface DesktopBrowser {
        boolean browse(URI uri) throws Exception;
    }

    @FunctionalInterface
    interface CommandRunner {
        boolean run(List<String> command) throws Exception;
    }

    private final BooleanSupplier headlessCheck;
    private final Supplier<String> osNameSupplier;
    private final DesktopBrowser desktopBrowser;
    private final CommandRunner commandRunner;

    BrowserLauncher(
            BooleanSupplier headlessCheck,
            Supplier<String> osNameSupplier,
            DesktopBrowser desktopBrowser,
            CommandRunner commandRunner) {
        this.headlessCheck = Objects.requireNonNull(headlessCheck, "headlessCheck");
        this.osNameSupplier = Objects.requireNonNull(osNameSupplier, "osNameSupplier");
        this.desktopBrowser = Objects.requireNonNull(desktopBrowser, "desktopBrowser");
        this.commandRunner = Objects.requireNonNull(commandRunner, "commandRunner");
    }

    public BrowserLauncher() {
        this(
                GraphicsEnvironment::isHeadless,
                () -> System.getProperty("os.name", ""),
                BrowserLauncher::defaultDesktopBrowse,
                BrowserLauncher::defaultRunCommand);
    }

    /**
     * Launches the default browser asynchronously on a daemon thread so engine startup
     * and shutdown are never blocked.
     */
    public static void openAsync(String url) {
        Thread.ofPlatform()
                .daemon(true)
                .name("cell-browser-launcher")
                .start(() -> new BrowserLauncher().open(url));
    }

    /**
     * Attempts to open {@code url} in the user's default browser.
     *
     * @return {@code true} if a browser launch was initiated successfully, {@code false} otherwise
     */
    public boolean open(String url) {
        URI uri;
        try {
            uri = parseHttpUri(url);
        } catch (IllegalArgumentException e) {
            log.warn("Cannot open browser for invalid URL '{}': {}", url, e.getMessage());
            return false;
        }

        if (!headlessCheck.getAsBoolean()) {
            try {
                if (desktopBrowser.browse(uri)) {
                    log.info("Opened browser at {}", uri);
                    return true;
                }
            } catch (Throwable e) {
                log.debug("Desktop.browse unavailable for {}; falling back to OS launcher: {}", uri, e.toString());
            }
        }

        List<String> command = buildOpenCommand(osNameSupplier.get(), uri);
        if (command.isEmpty()) {
            log.warn("Could not open browser for {}: unsupported OS '{}'", uri, osNameSupplier.get());
            return false;
        }

        try {
            if (commandRunner.run(command)) {
                log.info("Opened browser at {} via {}", uri, command.getFirst());
                return true;
            }
        } catch (Throwable e) {
            log.warn("Failed to open browser at {} via {}: {}", uri, command.getFirst(), e.getMessage());
            return false;
        }

        log.warn("Could not automatically open browser at {} (open it manually in your browser)", uri);
        return false;
    }

    static URI parseHttpUri(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("URL must not be blank");
        }
        URI uri = URI.create(url.trim());
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("Unsupported URI scheme: " + scheme);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("URI must include a host");
        }
        return uri;
    }

    static List<String> buildOpenCommand(String osName, URI uri) {
        String os = osName == null ? "" : osName.trim().toLowerCase(Locale.ROOT);
        if (os.isEmpty()) {
            return List.of();
        }
        String target = uri.toString();
        if (os.contains("mac") || os.contains("darwin")) {
            return List.of("open", target);
        }
        if (os.contains("win")) {
            return List.of("rundll32", "url.dll,FileProtocolHandler", target);
        }
        return List.of("xdg-open", target);
    }

    private static boolean defaultDesktopBrowse(URI uri) throws Exception {
        // Prevent macOS AWT initialization from adding a Dock icon for this HTTP server process.
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if ((os.contains("mac") || os.contains("darwin")) && System.getProperty("apple.awt.UIElement") == null) {
            System.setProperty("apple.awt.UIElement", "true");
        }
        if (!Desktop.isDesktopSupported()) {
            return false;
        }
        Desktop desktop = Desktop.getDesktop();
        if (!desktop.isSupported(Desktop.Action.BROWSE)) {
            return false;
        }
        desktop.browse(uri);
        return true;
    }

    private static boolean defaultRunCommand(List<String> command) throws Exception {
        Process process = new ProcessBuilder(command)
                .redirectInput(ProcessBuilder.Redirect.DISCARD)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start();
        try {
            boolean exited = process.waitFor(5, TimeUnit.SECONDS);
            return !exited || process.exitValue() == 0;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
