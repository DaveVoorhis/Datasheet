package org.reldb.datasheet.cell.engine;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BrowserLauncherTest {

    @Test
    void usesDesktopBrowseWhenSupportedAndNotHeadless() {
        AtomicReference<URI> browsed = new AtomicReference<>();
        AtomicBoolean commandInvoked = new AtomicBoolean(false);

        BrowserLauncher launcher = new BrowserLauncher(
                () -> false,
                () -> "Linux",
                uri -> {
                    browsed.set(uri);
                    return true;
                },
                cmd -> {
                    commandInvoked.set(true);
                    return true;
                });

        assertTrue(launcher.open("http://localhost:8080"));
        assertEquals(URI.create("http://localhost:8080"), browsed.get());
        assertFalse(commandInvoked.get());
    }

    @Test
    void fallsBackToOsCommandWhenHeadless() {
        AtomicBoolean desktopInvoked = new AtomicBoolean(false);
        AtomicReference<List<String>> launchedCommand = new AtomicReference<>();

        BrowserLauncher launcher = new BrowserLauncher(
                () -> true,
                () -> "Mac OS X",
                uri -> {
                    desktopInvoked.set(true);
                    return true;
                },
                cmd -> {
                    launchedCommand.set(cmd);
                    return true;
                });

        assertTrue(launcher.open("http://localhost:8080"));
        assertFalse(desktopInvoked.get());
        assertEquals(List.of("open", "http://localhost:8080"), launchedCommand.get());
    }

    @Test
    void fallsBackToOsCommandWhenDesktopThrowsOrReturnsFalse() {
        AtomicReference<List<String>> launchedCommand = new AtomicReference<>();

        BrowserLauncher throwingDesktop = new BrowserLauncher(
                () -> false,
                () -> "Windows 11",
                uri -> {
                    throw new UnsupportedOperationException("BROWSE not supported");
                },
                cmd -> {
                    launchedCommand.set(cmd);
                    return true;
                });

        assertTrue(throwingDesktop.open("https://localhost:8443"));
        assertEquals(
                List.of("rundll32", "url.dll,FileProtocolHandler", "https://localhost:8443"),
                launchedCommand.get());

        launchedCommand.set(null);
        BrowserLauncher unsupportedDesktop = new BrowserLauncher(
                () -> false,
                () -> "Linux",
                uri -> false,
                cmd -> {
                    launchedCommand.set(cmd);
                    return true;
                });

        assertTrue(unsupportedDesktop.open("http://127.0.0.1:9000"));
        assertEquals(List.of("xdg-open", "http://127.0.0.1:9000"), launchedCommand.get());
    }

    @Test
    void rejectsNonHttpUrlsWithoutLaunching() {
        AtomicBoolean invoked = new AtomicBoolean(false);
        BrowserLauncher launcher = new BrowserLauncher(
                () -> false,
                () -> "Mac OS X",
                uri -> {
                    invoked.set(true);
                    return true;
                },
                cmd -> {
                    invoked.set(true);
                    return true;
                });

        assertFalse(launcher.open(null));
        assertFalse(launcher.open("   "));
        assertFalse(launcher.open("file:///etc/passwd"));
        assertFalse(launcher.open("javascript:alert(1)"));
        assertFalse(launcher.open("http:///missing-host"));
        assertFalse(invoked.get());
    }

    @Test
    void returnsFalseWhenDesktopAndFallbackBothFail() {
        BrowserLauncher launcher = new BrowserLauncher(
                () -> false,
                () -> "Linux",
                uri -> false,
                cmd -> false);

        assertFalse(launcher.open("http://localhost:8080"));

        BrowserLauncher unknownOs = new BrowserLauncher(
                () -> true,
                () -> "",
                uri -> false,
                cmd -> true);

        assertFalse(unknownOs.open("http://localhost:8080"));
    }

    @Test
    void buildsPlatformCommandsForMacWindowsAndUnix() {
        URI uri = URI.create("http://localhost:8080");
        assertEquals(List.of("open", "http://localhost:8080"), BrowserLauncher.buildOpenCommand("Mac OS X", uri));
        assertEquals(List.of("open", "http://localhost:8080"), BrowserLauncher.buildOpenCommand("Darwin", uri));
        assertEquals(
                List.of("rundll32", "url.dll,FileProtocolHandler", "http://localhost:8080"),
                BrowserLauncher.buildOpenCommand("Windows 10", uri));
        assertEquals(List.of("xdg-open", "http://localhost:8080"), BrowserLauncher.buildOpenCommand("Linux", uri));
        assertEquals(List.of("xdg-open", "http://localhost:8080"), BrowserLauncher.buildOpenCommand("FreeBSD", uri));
        assertTrue(BrowserLauncher.buildOpenCommand("", uri).isEmpty());
        assertNull(uri.getRawQuery());
    }

    @Test
    void cellEngineMainParsesOpenBrowserFlagsAndEnv() {
        // Default launches browser unless --noopen, DATASHEET_OPEN_BROWSER=false, or --mcp-stdio is set
        assertTrue(CellEngineMain.shouldOpenBrowser(new String[0], Map.of()));
        assertFalse(CellEngineMain.shouldOpenBrowser(new String[]{"--noopen"}, Map.of()));
        assertFalse(CellEngineMain.shouldOpenBrowser(new String[]{"--NOOPEN"}, Map.of()));
        assertFalse(CellEngineMain.shouldOpenBrowser(new String[]{"--no-open"}, Map.of()));
        assertFalse(CellEngineMain.shouldOpenBrowser(new String[0], Map.of("DATASHEET_OPEN_BROWSER", "false")));
        assertTrue(CellEngineMain.shouldOpenBrowser(new String[0], Map.of("DATASHEET_OPEN_BROWSER", "true")));
        assertFalse(CellEngineMain.shouldOpenBrowser(
                new String[]{"--noopen"}, Map.of("DATASHEET_OPEN_BROWSER", "true")));

        // MCP stdio mode never opens a browser automatically
        assertFalse(CellEngineMain.shouldOpenBrowser(new String[]{"--mcp-stdio"}, Map.of()));
        assertFalse(CellEngineMain.shouldOpenBrowser(
                new String[0], Map.of("DATASHEET_MCP_STDIO", "true", "DATASHEET_OPEN_BROWSER", "true")));
    }

    @Test
    void defaultRunCommandHandlesNullStdinWithoutRedirectException() throws Exception {
        boolean isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> succeed = isWin ? List.of("cmd", "/c", "exit", "0") : List.of("/bin/sh", "-c", "exit 0");
        List<String> fail = isWin ? List.of("cmd", "/c", "exit", "1") : List.of("/bin/sh", "-c", "exit 1");

        assertTrue(BrowserLauncher.defaultRunCommand(succeed));
        assertFalse(BrowserLauncher.defaultRunCommand(fail));
    }
}
