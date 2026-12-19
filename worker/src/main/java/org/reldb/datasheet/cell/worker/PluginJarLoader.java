package org.reldb.datasheet.cell.worker;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.sdk.CellPlugin;

import java.io.Closeable;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.stream.Stream;

/**
 * Loads {@link CellPlugin} implementations from JAR files mounted into the worker's
 * plugin directory (including versioned Git artifact directories) via {@link URLClassLoader}
 * and {@link ServiceLoader}.
 */
@Slf4j
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class PluginJarLoader {

    public record LoadedBundle(Map<String, CellPlugin> plugins, URLClassLoader classLoader) implements Closeable {
        @Override
        public void close() {
            for (CellPlugin plugin : plugins.values()) {
                try {
                    plugin.onDetach();
                } catch (Throwable t) {
                    log.warn("Error detaching plugin {}: {}", plugin.getName(), t.getMessage());
                }
            }
            if (classLoader != null) {
                try {
                    classLoader.close();
                } catch (IOException e) {
                    log.warn("Error closing plugin URLClassLoader: {}", e.getMessage());
                }
            }
        }
    }

    public static LoadedBundle loadBundleFromDirectory(Path pluginDir) throws IOException {
        Map<String, CellPlugin> plugins = new LinkedHashMap<>();

        // Also discover any plugins already present on the worker classpath
        for (CellPlugin plugin : ServiceLoader.load(CellPlugin.class)) {
            plugins.put(plugin.getName(), plugin);
            log.info("Loaded classpath CellPlugin: {} ({})", plugin.getName(), plugin.getClass().getName());
        }

        if (pluginDir == null || !Files.isDirectory(pluginDir)) {
            return new LoadedBundle(Collections.unmodifiableMap(plugins), null);
        }

        List<URL> jarUrls = new ArrayList<>();
        try (Stream<Path> stream = Files.list(pluginDir)) {
            for (Path path : stream.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".jar")).toList()) {
                if (Files.isSymbolicLink(path)) {
                    log.warn("Skipping symlinked plugin JAR: {}", path.getFileName());
                    continue;
                }
                jarUrls.add(path.toUri().toURL());
                log.info("Found plugin JAR: {}", path.getFileName());
            }
        }

        URLClassLoader classLoader = null;
        if (!jarUrls.isEmpty()) {
            classLoader = new URLClassLoader(
                    jarUrls.toArray(URL[]::new),
                    PluginJarLoader.class.getClassLoader());
            for (CellPlugin plugin : ServiceLoader.load(CellPlugin.class, classLoader)) {
                plugins.put(plugin.getName(), plugin);
                log.info("Loaded JAR CellPlugin: {} ({})", plugin.getName(), plugin.getClass().getName());
            }
        }

        return new LoadedBundle(Collections.unmodifiableMap(plugins), classLoader);
    }

    /**
     * Loads all {@link CellPlugin} implementations from one or more JAR files belonging
     * to a specific Git-pinned artifact into an isolated {@link URLClassLoader}.
     */
    public static LoadedBundle loadBundleFromJarPaths(List<Path> jarPaths) throws IOException {
        Map<String, CellPlugin> plugins = new LinkedHashMap<>();
        if (jarPaths == null || jarPaths.isEmpty()) {
            return new LoadedBundle(Map.of(), null);
        }
        List<URL> urls = new ArrayList<>();
        for (Path jarPath : jarPaths) {
            if (jarPath != null
                    && !Files.isSymbolicLink(jarPath)
                    && Files.isRegularFile(jarPath)
                    && jarPath.toString().endsWith(".jar")) {
                urls.add(jarPath.toUri().toURL());
            }
        }
        if (urls.isEmpty()) {
            return new LoadedBundle(Map.of(), null);
        }
        URLClassLoader classLoader = new URLClassLoader(
                urls.toArray(URL[]::new),
                PluginJarLoader.class.getClassLoader());
        try {
            for (CellPlugin plugin : ServiceLoader.load(CellPlugin.class, classLoader)) {
                plugins.put(plugin.getName(), plugin);
                log.info("Loaded artifact JAR CellPlugin: {} ({})", plugin.getName(), plugin.getClass().getName());
            }
        } catch (Throwable t) {
            try {
                classLoader.close();
            } catch (IOException ignored) {
            }
            throw t;
        }
        return new LoadedBundle(Collections.unmodifiableMap(plugins), classLoader);
    }
}
