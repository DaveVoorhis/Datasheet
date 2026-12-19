package org.reldb.datasheet.cell.engine.code;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolPathResolverTest {

    @TempDir
    Path tempDir;

    @Test
    void findsExecutableViaCachedShellProbeWhenProcessPathIsMinimal() throws Exception {
        Path shellBinDir = tempDir.resolve("shell-tools/bin");
        Files.createDirectories(shellBinDir);
        Path fakeMvn = shellBinDir.resolve("mvn");
        Files.writeString(fakeMvn, "#!/bin/sh\necho ok\n");
        assertTrue(fakeMvn.toFile().setExecutable(true));

        AtomicInteger probeCount = new AtomicInteger(0);
        ToolPathResolver resolver = new ToolPathResolver(
                () -> "Mac OS X",
                key -> "PATH".equals(key) ? "/usr/bin:/bin" : null,
                key -> "user.home".equals(key) ? tempDir.resolve("empty-home").toString() : null,
                () -> {
                    probeCount.incrementAndGet();
                    return Map.of("PATH", shellBinDir + ":/usr/bin:/bin", "JAVA_HOME", tempDir.toString());
                },
                Files::isRegularFile,
                Files::isExecutable,
                Files::isDirectory,
                dir -> List.of());

        assertEquals(fakeMvn.toAbsolutePath().normalize().toString(), resolver.resolveExecutable("mvn"));
        assertEquals(fakeMvn.toAbsolutePath().normalize().toString(), resolver.resolveMavenExecutable());
        assertEquals(1, probeCount.get(), "Shell probe result must be cached across lookups");
        String effectivePath = resolver.resolveEffectivePath();
        assertTrue(effectivePath.contains(shellBinDir.toString()), effectivePath);
        assertEquals(tempDir.toAbsolutePath().normalize().toString(), resolver.resolveJavaHome());
    }

    @Test
    void findsMavenViaExplicitMavenHomeAndFallbackDirScan() throws Exception {
        Path explicitHome = tempDir.resolve("custom-maven");
        Path explicitBin = explicitHome.resolve("bin");
        Files.createDirectories(explicitBin);
        Path explicitMvn = explicitBin.resolve("mvn");
        Files.writeString(explicitMvn, "#!/bin/sh\necho ok\n");
        assertTrue(explicitMvn.toFile().setExecutable(true));

        ToolPathResolver envResolver = new ToolPathResolver(
                () -> "Mac OS X",
                key -> switch (key) {
                    case "PATH" -> "/usr/bin:/bin";
                    case "MAVEN_HOME" -> explicitHome.toString();
                    default -> null;
                },
                key -> "user.home".equals(key) ? tempDir.resolve("empty-home").toString() : null,
                Map::of,
                Files::isRegularFile,
                Files::isExecutable,
                Files::isDirectory,
                dir -> List.of());

        assertEquals(explicitMvn.toAbsolutePath().normalize().toString(), envResolver.resolveMavenExecutable());

        Path fakeHome = tempDir.resolve("home");
        Path appsDir = fakeHome.resolve("Applications");
        Path fallbackMavenDir = appsDir.resolve("apache-maven-3.9.11");
        Path fallbackBin = fallbackMavenDir.resolve("bin");
        Files.createDirectories(fallbackBin);
        Path fallbackMvn = fallbackBin.resolve("mvn");
        Files.writeString(fallbackMvn, "#!/bin/sh\necho ok\n");
        assertTrue(fallbackMvn.toFile().setExecutable(true));

        ToolPathResolver fallbackResolver = new ToolPathResolver(
                () -> "Mac OS X",
                key -> "PATH".equals(key) ? "/usr/bin:/bin" : null,
                key -> "user.home".equals(key) ? fakeHome.toString() : null,
                Map::of,
                Files::isRegularFile,
                Files::isExecutable,
                Files::isDirectory,
                dir -> dir.equals(appsDir) ? List.of(fallbackMavenDir) : List.of());

        assertEquals(fallbackMvn.toAbsolutePath().normalize().toString(), fallbackResolver.resolveMavenExecutable());
        assertNull(fallbackResolver.resolveExecutable("definitely-nonexistent-binary-xyz"));
    }

    @Test
    void parsesShellEnvBlockIgnoringNoisyProfileOutput() {
        String raw = "Welcome to zsh!\n"
                + ToolPathResolver.SHELL_ENV_START + "\n"
                + "PATH=/opt/homebrew/bin:/Users/test/maven/bin:/usr/bin\n"
                + "JAVA_HOME=/Library/Java/jdk-21\n"
                + "MAVEN_HOME=\n"
                + ToolPathResolver.SHELL_ENV_END + "\n"
                + "trailing line\n";
        Map<String, String> parsed = ToolPathResolver.parseShellEnvOutput(raw);
        assertEquals("/opt/homebrew/bin:/Users/test/maven/bin:/usr/bin", parsed.get("PATH"));
        assertEquals("/Library/Java/jdk-21", parsed.get("JAVA_HOME"));
        assertNull(parsed.get("MAVEN_HOME"));
    }

    @Test
    void defaultProcessRunnersHandleNullStdinWithoutRedirectException() throws Exception {
        if (!System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win")) {
            LocalIdeLauncher.CommandResult ok = LocalIdeLauncher.defaultRunCommandWithResult(List.of("/usr/bin/true"));
            assertTrue(ok.ok(), () -> "Expected /usr/bin/true to succeed, got: " + ok);
            assertEquals(0, ok.exitCode());

            LocalIdeLauncher.CommandResult fail = LocalIdeLauncher.defaultRunCommandWithResult(List.of("/usr/bin/false"));
            assertFalse(fail.ok());
            assertEquals(1, fail.exitCode());
            assertTrue(fail.errorOutput() != null && !fail.errorOutput().isBlank());
        }
    }
}
