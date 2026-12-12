package org.reldb.datasheet.cell.worker;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.cell.sdk.CellPlugin;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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

    public static Map<String, CellPlugin> loadFromDirectory(Path pluginDir) throws IOException {
        Map<String, CellPlugin> plugins = new LinkedHashMap<>();

        // Also discover any plugins already present on the worker classpath
        for (CellPlugin plugin : ServiceLoader.load(CellPlugin.class)) {
            plugins.put(plugin.getName(), plugin);
            log.info("Loaded classpath CellPlugin: {} ({})", plugin.getName(), plugin.getClass().getName());
        }

        if (pluginDir == null || !Files.isDirectory(pluginDir)) {
            return plugins;
        }

        List<URL> jarUrls = new ArrayList<>();
        try (Stream<Path> stream = Files.list(pluginDir)) {
            for (Path path : stream.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".jar")).toList()) {
                jarUrls.add(path.toUri().toURL());
                log.info("Found plugin JAR: {}", path.getFileName());
            }
        }

        if (!jarUrls.isEmpty()) {
            URLClassLoader classLoader = new URLClassLoader(
                    jarUrls.toArray(URL[]::new),
                    PluginJarLoader.class.getClassLoader());
            for (CellPlugin plugin : ServiceLoader.load(CellPlugin.class, classLoader)) {
                plugins.put(plugin.getName(), plugin);
                log.info("Loaded JAR CellPlugin: {} ({})", plugin.getName(), plugin.getClass().getName());
            }
        }

        return plugins;
    }

    /**
     * Loads all {@link CellPlugin} implementations from one or more JAR files belonging
     * to a specific Git-pinned artifact into an isolated {@link URLClassLoader}.
     */
    public static Map<String, CellPlugin> loadFromJarPaths(List<Path> jarPaths) throws IOException {
        Map<String, CellPlugin> plugins = new LinkedHashMap<>();
        if (jarPaths == null || jarPaths.isEmpty()) {
            return plugins;
        }
        List<URL> urls = new ArrayList<>();
        for (Path jarPath : jarPaths) {
            if (jarPath != null && Files.isRegularFile(jarPath) && jarPath.toString().endsWith(".jar")) {
                urls.add(jarPath.toUri().toURL());
            }
        }
        if (urls.isEmpty()) {
            return plugins;
        }
        URLClassLoader classLoader = new URLClassLoader(
                urls.toArray(URL[]::new),
                PluginJarLoader.class.getClassLoader());
        for (CellPlugin plugin : ServiceLoader.load(CellPlugin.class, classLoader)) {
            plugins.put(plugin.getName(), plugin);
            log.info("Loaded artifact JAR CellPlugin: {} ({})", plugin.getName(), plugin.getClass().getName());
        }
        return plugins;
    }
}
