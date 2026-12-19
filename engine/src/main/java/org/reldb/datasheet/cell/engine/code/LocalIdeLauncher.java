package org.reldb.datasheet.cell.engine.code;

import lombok.extern.slf4j.Slf4j;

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

    public record IdeInfo(String id, String label, boolean available, String command) {
    }

    private final Supplier<String> osNameSupplier;
    private final Function<String, String> pathLookup;
    private final Predicate<Path> existsCheck;
    private final CommandRunner commandRunner;

    public LocalIdeLauncher() {
        this(
                () -> System.getProperty("os.name", ""),
                LocalIdeLauncher::findOnPath,
                Files::exists,
                LocalIdeLauncher::defaultRunCommand);
    }

    public LocalIdeLauncher(
            Supplier<String> osNameSupplier,
            Function<String, String> pathLookup,
            Predicate<Path> existsCheck,
            CommandRunner commandRunner) {
        this.osNameSupplier = osNameSupplier;
        this.pathLookup = pathLookup;
        this.existsCheck = existsCheck;
        this.commandRunner = commandRunner;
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

        List<String> command = buildCommand(normDir, target, fileTarget, line, customCommand);
        if (command.isEmpty()) {
            throw new IllegalArgumentException("IDE/launcher not available for target: " + target);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("target", target == null || target.isBlank() ? "reveal" : target.trim().toLowerCase(Locale.ROOT));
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
            boolean ok = commandRunner.run(command);
            result.put("launched", ok);
            if (!ok) {
                log.warn("IDE launch command exited unsuccessfully: {}", command);
            }
            return result;
        } catch (Exception e) {
            log.warn("Failed launching IDE command {}: {}", command, e.getMessage());
            result.put("launched", false);
            result.put("error", e.getMessage());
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
                if (os.contains("mac") || os.contains("darwin")) {
                    if (fileTarget != null) {
                        yield List.of("open", "-R", fileTarget.toString());
                    }
                    yield List.of("open", normDir.toString());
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
                    list.add("open");
                    list.add("-a");
                    list.add(appPath);
                    list.add(normDir.toString());
                    if (fileTarget != null) {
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
                    list.add("open");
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
                    yield List.of("open", "-a", appPath, openTarget.toString());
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
        if (os.contains("mac") || os.contains("darwin")) {
            Path app = findMacApp("/Applications", "IntelliJ IDEA");
            if (app == null) {
                String home = System.getProperty("user.home", "");
                if (!home.isBlank()) {
                    app = findMacApp(home + "/Applications", "IntelliJ IDEA");
                }
            }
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
        if (os.contains("mac") || os.contains("darwin")) {
            Path app = findMacApp("/Applications", "Visual Studio Code");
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
        if (os.contains("mac") || os.contains("darwin")) {
            Path app = findMacApp("/Applications", "Eclipse");
            if (app != null) {
                return "app:" + app;
            }
        }
        return null;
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

    private static String findOnPath(String executable) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null || pathEnv.isBlank()) {
            return null;
        }
        boolean isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        String[] exts = isWin ? new String[]{".exe", ".cmd", ".bat", ""} : new String[]{""};
        for (String dir : pathEnv.split(java.io.File.pathSeparator)) {
            if (dir.isBlank()) {
                continue;
            }
            for (String ext : exts) {
                Path candidate = Path.of(dir.trim()).resolve(executable + ext);
                if (Files.isRegularFile(candidate) && (isWin || Files.isExecutable(candidate))) {
                    return candidate.toAbsolutePath().normalize().toString();
                }
            }
        }
        return null;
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
