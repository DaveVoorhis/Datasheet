package org.reldb.datasheet.cell.engine.code;

import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Platform-neutral launcher that detects installed IDEs (IntelliJ IDEA, VS Code, Eclipse) and
 * opens a datasheet's {@code code/} workspace directory or reveals it in the OS file manager.
 */
@Slf4j
public class LocalIdeLauncher {

    @FunctionalInterface
    public interface CommandRunner {
        boolean run(List<String> command) throws Exception;
    }

    record CommandResult(boolean ok, int exitCode, String errorOutput) {
    }

    @FunctionalInterface
    interface DetailedCommandRunner {
        CommandResult run(List<String> command) throws Exception;
    }

    public record IdeInfo(String id, String label, boolean available, String command) {
    }

    private static final int MAX_CAPTURED_OUTPUT_BYTES = 4096;

    private final Supplier<String> osNameSupplier;
    private final Function<String, String> pathLookup;
    private final Predicate<Path> existsCheck;
    private final DetailedCommandRunner detailedRunner;

    public LocalIdeLauncher() {
        this(
                LocalIdeLauncher::defaultRunCommandWithResult,
                () -> System.getProperty("os.name", ""),
                ToolPathResolver::findExecutable,
                Files::exists);
    }

    public LocalIdeLauncher(
            Supplier<String> osNameSupplier,
            Function<String, String> pathLookup,
            Predicate<Path> existsCheck,
            CommandRunner commandRunner) {
        this(
                cmd -> {
                    boolean ok = commandRunner.run(cmd);
                    return new CommandResult(ok, ok ? 0 : 1, ok ? "" : "Launcher command exited unsuccessfully");
                },
                osNameSupplier,
                pathLookup,
                existsCheck);
    }

    LocalIdeLauncher(
            DetailedCommandRunner detailedRunner,
            Supplier<String> osNameSupplier,
            Function<String, String> pathLookup,
            Predicate<Path> existsCheck) {
        this.osNameSupplier = osNameSupplier;
        this.pathLookup = pathLookup;
        this.existsCheck = existsCheck;
        this.detailedRunner = detailedRunner;
    }

    public static boolean isLaunchDisabled() {
        String env = System.getenv("DATASHEET_DISABLE_IDE_LAUNCH");
        String prop = System.getProperty("datasheet.disable.ide.launch");
        return "true".equalsIgnoreCase(env) || "true".equalsIgnoreCase(prop);
    }

    public List<IdeInfo> detectAvailableIdes() {
        String os = safeOs();
        List<IdeInfo> out = new ArrayList<>();
        out.add(new IdeInfo("reveal", os.contains("mac") ? "Reveal in Finder"
                : (os.contains("win") ? "Reveal in Explorer" : "Open Folder"), true, null));

        String ideaCmd = resolveIntelliJCommand(os);
        out.add(new IdeInfo("intellij", "IntelliJ IDEA", ideaCmd != null, ideaCmd));

        String vscodeCmd = resolveVsCodeCommand(os);
        out.add(new IdeInfo("vscode", "VS Code", vscodeCmd != null, vscodeCmd));

        String eclipseCmd = resolveEclipseCommand(os);
        out.add(new IdeInfo("eclipse", "Eclipse", eclipseCmd != null, eclipseCmd));

        return out;
    }

    public Map<String, Object> open(
            Path codeDir,
            String target,
            String relativeFile,
            Integer line,
            String customCommand) {
        if (codeDir == null) {
            throw new IllegalArgumentException("Code directory must not be null");
        }
        Path normDir = codeDir.toAbsolutePath().normalize();
        if (!existsCheck.test(normDir)) {
            throw new IllegalArgumentException("Code directory does not exist: " + normDir);
        }
        Path fileTarget = null;
        if (relativeFile != null && !relativeFile.isBlank()) {
            Path resolved = normDir.resolve(relativeFile.trim()).normalize();
            if (!resolved.startsWith(normDir)) {
                throw new IllegalArgumentException("Relative file path escapes code directory: " + relativeFile);
            }
            if (existsCheck.test(resolved)) {
                fileTarget = resolved;
            }
        }

        String normTarget = (target == null || target.isBlank()) ? "reveal" : target.trim().toLowerCase(Locale.ROOT);
        List<String> command = buildCommand(normDir, normTarget, fileTarget, line, customCommand);
        if (command.isEmpty()) {
            throw new IllegalArgumentException("IDE/launcher not available for target: " + target);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("target", normTarget);
        result.put("command", command);
        result.put("codeDir", normDir.toString());
        if (fileTarget != null) {
            result.put("file", fileTarget.toString());
        }

        if (isLaunchDisabled()) {
            result.put("launched", false);
            result.put("disabled", true);
            return result;
        }

        try {
            CommandResult cmdRes = detailedRunner.run(command);
            String os = safeOs();
            boolean isMacRevealFlag = isMac(os)
                    && isRevealTarget(normTarget)
                    && command.size() == 3
                    && "-R".equals(command.get(1));
            if (isMacRevealFlag) {
                String openBin = resolveMacOpenBinary();
                if (cmdRes.ok()) {
                    try {
                        detailedRunner.run(List.of(openBin, "-a", "Finder"));
                    } catch (Exception ignored) {
                        // Best-effort foreground activation
                    }
                } else {
                    Path fallbackDir = (fileTarget != null && fileTarget.getParent() != null)
                            ? fileTarget.getParent()
                            : normDir;
                    List<String> fallbackCmd = List.of(openBin, "-a", "Finder", fallbackDir.toString());
                    CommandResult fallbackRes = detailedRunner.run(fallbackCmd);
                    result.put("command", fallbackCmd);
                    cmdRes = fallbackRes;
                }
            }

            result.put("launched", cmdRes.ok());
            if (!cmdRes.ok()) {
                String errMsg = (cmdRes.errorOutput() != null && !cmdRes.errorOutput().isBlank())
                        ? cmdRes.errorOutput()
                        : "Command exited with code " + cmdRes.exitCode();
                result.put("error", errMsg);
                log.warn("IDE launch command exited unsuccessfully: {} ({})", result.get("command"), errMsg);
            }
            return result;
        } catch (Exception e) {
            log.warn("Failed launching IDE command {}: {}", command, e.getMessage());
            result.put("launched", false);
            result.put("error", e.getMessage() == null || e.getMessage().isBlank() ? e.toString() : e.getMessage());
            return result;
        }
    }

    List<String> buildCommand(
            Path normDir,
            String rawTarget,
            Path fileTarget,
            Integer line,
            String customCommand) {
        String os = safeOs();
        String target = (rawTarget == null || rawTarget.isBlank())
                ? "reveal"
                : rawTarget.trim().toLowerCase(Locale.ROOT);
        int safeLine = (line != null && line > 0) ? line : -1;

        return switch (target) {
            case "reveal", "finder", "explorer", "folder" -> {
                if (isMac(os)) {
                    String openBin = resolveMacOpenBinary();
                    if (fileTarget != null && !isHiddenFile(fileTarget)) {
                        yield List.of(openBin, "-R", fileTarget.toString());
                    }
                    Path dirToOpen = (fileTarget != null && fileTarget.getParent() != null)
                            ? fileTarget.getParent()
                            : normDir;
                    yield List.of(openBin, "-a", "Finder", dirToOpen.toString());
                }
                if (os.contains("win")) {
                    if (fileTarget != null) {
                        yield List.of("explorer", "/select," + fileTarget);
                    }
                    yield List.of("explorer", normDir.toString());
                }
                yield List.of("xdg-open", normDir.toString());
            }
            case "intellij", "idea" -> {
                String cmd = resolveIntelliJCommand(os);
                if (cmd == null) {
                    yield List.of();
                }
                if (cmd.startsWith("app:")) {
                    String appPath = cmd.substring("app:".length());
                    List<String> list = new ArrayList<>();
                    list.add(resolveMacOpenBinary());
                    list.add("-na");
                    list.add(appPath);
                    list.add("--args");
                    list.add(normDir.toString());
                    if (fileTarget != null) {
                        if (safeLine > 0) {
                            list.add("--line");
                            list.add(String.valueOf(safeLine));
                        }
                        list.add(fileTarget.toString());
                    }
                    yield list;
                }
                List<String> list = new ArrayList<>();
                list.add(cmd);
                list.add(normDir.toString());
                if (fileTarget != null) {
                    if (safeLine > 0) {
                        list.add("--line");
                        list.add(String.valueOf(safeLine));
                    }
                    list.add(fileTarget.toString());
                }
                yield list;
            }
            case "vscode", "code" -> {
                String cmd = resolveVsCodeCommand(os);
                if (cmd == null) {
                    yield List.of();
                }
                Path workspaceFile = normDir.resolve("datasheet.code-workspace");
                Path openTarget = existsCheck.test(workspaceFile) ? workspaceFile : normDir;
                if (cmd.startsWith("app:")) {
                    String appPath = cmd.substring("app:".length());
                    List<String> list = new ArrayList<>();
                    list.add(resolveMacOpenBinary());
                    list.add("-a");
                    list.add(appPath);
                    list.add(openTarget.toString());
                    if (fileTarget != null) {
                        list.add(fileTarget.toString());
                    }
                    yield list;
                }
                List<String> list = new ArrayList<>();
                list.add(cmd);
                list.add(openTarget.toString());
                if (fileTarget != null) {
                    list.add("--goto");
                    list.add(safeLine > 0 ? fileTarget + ":" + safeLine : fileTarget.toString());
                }
                yield list;
            }
            case "eclipse" -> {
                String cmd = resolveEclipseCommand(os);
                if (cmd == null) {
                    yield List.of();
                }
                Path javaDir = normDir.resolve("java");
                Path openTarget = existsCheck.test(javaDir) ? javaDir : normDir;
                if (cmd.startsWith("app:")) {
                    String appPath = cmd.substring("app:".length());
                    yield List.of(resolveMacOpenBinary(), "-a", appPath, openTarget.toString());
                }
                yield List.of(cmd, openTarget.toString());
            }
            case "custom" -> {
                if (customCommand == null || customCommand.isBlank()) {
                    throw new IllegalArgumentException("customCommand is required when target='custom'");
                }
                String exe = customCommand.trim();
                if (exe.indexOf('\0') >= 0 || exe.contains("\n") || exe.contains("\r")) {
                    throw new IllegalArgumentException("Invalid customCommand");
                }
                Path exePath = Path.of(exe);
                boolean looksValid = (exePath.isAbsolute() && existsCheck.test(exePath))
                        || pathLookup.apply(exe) != null;
                if (!looksValid) {
                    throw new IllegalArgumentException("Custom IDE executable not found: " + exe);
                }
                yield fileTarget != null
                        ? List.of(exe, normDir.toString(), fileTarget.toString())
                        : List.of(exe, normDir.toString());
            }
            default -> throw new IllegalArgumentException("Unsupported IDE target: " + rawTarget);
        };
    }

    private String resolveIntelliJCommand(String os) {
        String onPath = pathLookup.apply("idea");
        if (onPath != null) {
            return onPath;
        }
        if (isMac(os)) {
            Path app = findMacAppInStandardLocations("IntelliJ IDEA", true);
            if (app != null) {
                return "app:" + app;
            }
        }
        return null;
    }

    private String resolveVsCodeCommand(String os) {
        String onPath = pathLookup.apply("code");
        if (onPath != null) {
            return onPath;
        }
        if (isMac(os)) {
            Path app = findMacAppInStandardLocations("Visual Studio Code", false);
            if (app != null) {
                Path bundledCli = app.resolve("Contents/Resources/app/bin/code");
                return existsCheck.test(bundledCli) ? bundledCli.toString() : "app:" + app;
            }
        }
        return null;
    }

    private String resolveEclipseCommand(String os) {
        String onPath = pathLookup.apply("eclipse");
        if (onPath != null) {
            return onPath;
        }
        if (isMac(os)) {
            Path app = findMacAppInStandardLocations("Eclipse", false);
            if (app != null) {
                return "app:" + app;
            }
        }
        return null;
    }

    private Path findMacAppInStandardLocations(String prefix, boolean includeJetBrainsToolbox) {
        List<String> parents = new ArrayList<>();
        parents.add("/Applications");
        String home = System.getProperty("user.home", "");
        if (!home.isBlank()) {
            parents.add(home + "/Applications");
            if (includeJetBrainsToolbox) {
                parents.add(home + "/Applications/JetBrains Toolbox");
            }
        }
        for (String parent : parents) {
            Path app = findMacApp(parent, prefix);
            if (app != null) {
                return app;
            }
        }
        return null;
    }

    private String resolveMacOpenBinary() {
        return existsCheck.test(Path.of("/usr/bin/open")) ? "/usr/bin/open" : "open";
    }

    private static boolean isMac(String os) {
        return os.contains("mac") || os.contains("darwin");
    }

    private static boolean isRevealTarget(String normTarget) {
        return "reveal".equals(normTarget)
                || "finder".equals(normTarget)
                || "explorer".equals(normTarget)
                || "folder".equals(normTarget);
    }

    private static boolean isHiddenFile(Path path) {
        Path name = path.getFileName();
        return name != null && name.toString().startsWith(".");
    }

    private Path findMacApp(String parentDir, String prefix) {
        Path dir = Path.of(parentDir);
        if (!existsCheck.test(dir) || !Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream
                    .filter(p -> {
                        String name = p.getFileName().toString();
                        return name.startsWith(prefix) && name.endsWith(".app");
                    })
                    .sorted()
                    .findFirst()
                    .orElse(null);
        } catch (Exception ignored) {
            return null;
        }
    }

    private String safeOs() {
        String raw = osNameSupplier.get();
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }

    static CommandResult defaultRunCommandWithResult(List<String> command) throws Exception {
        boolean isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        ProcessBuilder pb = new ProcessBuilder(command)
                .redirectInput(ProcessBuilder.Redirect.from(new File(isWin ? "NUL" : "/dev/null")))
                .redirectErrorStream(true);
        String effectivePath = ToolPathResolver.buildEffectivePath();
        if (!effectivePath.isBlank()) {
            pb.environment().put("PATH", effectivePath);
        }
        Process process = pb.start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        InputStream in = process.getInputStream();
        Thread drainer = Thread.ofPlatform()
                .daemon(true)
                .name("ide-launcher-io")
                .start(() -> {
                    byte[] buf = new byte[512];
                    try {
                        int n;
                        while ((n = in.read(buf)) >= 0) {
                            int remaining = MAX_CAPTURED_OUTPUT_BYTES - output.size();
                            if (remaining > 0) {
                                output.write(buf, 0, Math.min(n, remaining));
                            }
                        }
                    } catch (IOException ignored) {
                    }
                });
        try {
            boolean exited = process.waitFor(5, TimeUnit.SECONDS);
            if (!exited) {
                return new CommandResult(true, 0, "");
            }
            drainer.join(500L);
            String errText = output.toString(StandardCharsets.UTF_8).trim();
            int exitCode = process.exitValue();
            if (exitCode == 0) {
                return new CommandResult(true, 0, "");
            }
            if (isWindowsExplorerSuccess(command, exitCode, errText)) {
                return new CommandResult(true, exitCode, "");
            }
            return new CommandResult(
                    false,
                    exitCode,
                    errText.isBlank() ? "Command exited with code " + exitCode : errText);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new CommandResult(false, -1, "Interrupted while launching command");
        }
    }

    private static boolean isWindowsExplorerSuccess(List<String> command, int exitCode, String errText) {
        if (exitCode != 1 || !errText.isBlank() || command.isEmpty()) {
            return false;
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (!os.contains("win")) {
            return false;
        }
        Path exe = Path.of(command.getFirst()).getFileName();
        if (exe == null) {
            return false;
        }
        String lower = exe.toString().toLowerCase(Locale.ROOT);
        return "explorer".equals(lower) || "explorer.exe".equals(lower);
    }
}
