package org.reldb.datasheet.app;

import com.fasterxml.jackson.databind.JsonNode;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.server.StartupProgress;
import org.reldb.datasheet.api.JsonSupport;
import org.reldb.datasheet.config.CellConfig;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * Resolves splash branding metadata and renders headless pure-Java splash PNG images
 * ({@code splash.png} / {@code splash@2x.png}) plus live progress strip overlays for both
 * The Datasheet and standalone or hosted applications built with it.
 */
public final class SplashSupport {

    public static final String PROP_SPLASH_ENABLED = "splashEnabled";
    public static final String PROP_SPLASH_MESSAGE = "splashMessage";
    public static final String PROP_SPLASH_BACKGROUND_COLOR = "splashBackgroundColor";
    public static final String PROP_SPLASH_ACCENT_COLOR = "splashAccentColor";

    public static final int DEFAULT_WIDTH = 520;
    public static final int DEFAULT_HEIGHT = 300;
    public static final int RETINA_WIDTH = DEFAULT_WIDTH * 2;
    public static final int RETINA_HEIGHT = DEFAULT_HEIGHT * 2;

    public static final String DEFAULT_BACKGROUND_COLOR = "#0f172a";
    public static final String DEFAULT_ACCENT_COLOR = "#38bdf8";
    private static final int MAX_MESSAGE_LENGTH = 120;
    private static final int MAX_SPLASH_WIDTH = 2560;
    private static final int MAX_SPLASH_HEIGHT = 1600;
    private static volatile byte[] cachedDefaultIconBytes;

    // Shared layout ratios relative to width/height so renderSplashPng and paintStatusOverlay align exactly.
    public static final double MARGIN_RATIO = 14.0 / DEFAULT_WIDTH;
    public static final double CORNER_RADIUS_RATIO = 18.0 / DEFAULT_HEIGHT;
    public static final double STATUS_BAND_Y_RATIO = 216.0 / DEFAULT_HEIGHT;

    private SplashSupport() {
    }

    public record SplashConfig(
            boolean enabled,
            String title,
            String subtitle,
            String version,
            String message,
            String backgroundColor,
            String accentColor,
            String iconDataUri,
            byte[] iconPngBytes,
            boolean standaloneApp,
            boolean customBackgroundColor,
            boolean customAccentColor) {
    }

    public static SplashConfig resolveForDatasheet() {
        byte[] iconBytes = defaultDatasheetIconBytes();
        return new SplashConfig(
                true,
                "The Datasheet",
                "Live Data Workbench",
                EngineVersion.versionString(),
                "Starting The Datasheet…",
                DEFAULT_BACKGROUND_COLOR,
                DEFAULT_ACCENT_COLOR,
                "/logo.svg",
                iconBytes,
                false,
                false,
                false);
    }

    public static SplashConfig resolveForApplication(ApplicationDefinition app) {
        return resolveForApplication("default", app);
    }

    public static SplashConfig resolveForApplication(String datasheetId, ApplicationDefinition app) {
        if (app == null) {
            return resolveForDatasheet();
        }
        Map<String, Object> props = app.properties() != null ? app.properties() : Map.of();
        PwaSupport.PwaAppSettings pwa = PwaSupport.resolveAppSettings(app);

        boolean enabled = parseSplashEnabled(props.get(PROP_SPLASH_ENABLED));
        String rawMessage = stringProp(props.get(PROP_SPLASH_MESSAGE));
        String message = truncate(rawMessage != null ? rawMessage : ("Loading " + app.name() + "…"), MAX_MESSAGE_LENGTH);

        String rawBg = stringProp(props.get(PROP_SPLASH_BACKGROUND_COLOR));
        boolean customSplashBg = ApplicationIconSupport.isValidHexColor(rawBg);
        boolean customPwaBg = ApplicationIconSupport.isValidHexColor(stringProp(props.get(PwaSupport.PROP_BACKGROUND_COLOR)));
        String bg = customSplashBg
                ? normalizeHex(rawBg)
                : pwa.backgroundColor();
        boolean customBg = customSplashBg || customPwaBg;

        String rawAccent = stringProp(props.get(PROP_SPLASH_ACCENT_COLOR));
        boolean customSplashAccent = ApplicationIconSupport.isValidHexColor(rawAccent);
        String accent = customSplashAccent
                ? normalizeHex(rawAccent)
                : (pwa.customThemeColor() ? pwa.themeColor() : DEFAULT_ACCENT_COLOR);
        boolean customAccent = customSplashAccent || pwa.customThemeColor();

        String subtitle = (app.description() != null && !app.description().isBlank())
                ? truncate(app.description().trim(), 84)
                : "Datasheet Application";

        byte[] iconPng = ApplicationIconSupport.rasterizeAppIconForPwa(
                app, 256, false, defaultDatasheetIconBytes());
        String iconUri = resolvePublicAppIconPath(datasheetId, app);

        return new SplashConfig(
                enabled,
                app.name(),
                subtitle,
                app.version(),
                message,
                bg,
                accent,
                iconUri,
                iconPng,
                true,
                customBg,
                customAccent);
    }

    /**
     * Fast pre-startup metadata lookup with no ZIP extraction. Checks active datasheet
     * {@code manifest.json}, uncompressed {@code seedDir/application.json}, {@code datasheet.app.name},
     * and finally falls back to Datasheet defaults.
     */
    public static SplashConfig resolvePreStartup(CellConfig config, Path seedDir, Properties sysProps) {
        String standaloneAppId = config != null ? config.standaloneAppId() : null;
        if (standaloneAppId != null && !standaloneAppId.isBlank()) {
            String standaloneDsId = config.standaloneDatasheetId();
            ApplicationDefinition fromData = findAppInDataDir(config.dataDir(), standaloneAppId);
            if (fromData != null) {
                return resolveForApplication(standaloneDsId, fromData);
            }
            if (seedDir != null && Files.isDirectory(seedDir)) {
                ApplicationDefinition fromSeed = findAppInSeedDir(seedDir, standaloneAppId);
                if (fromSeed != null) {
                    return resolveForApplication(standaloneDsId, fromSeed);
                }
            }
        }

        String propAppName = sysProps != null ? stringProp(sysProps.getProperty("datasheet.app.name")) : null;
        if (propAppName != null && !"Datasheet".equalsIgnoreCase(propAppName)) {
            byte[] iconBytes = readSeedIconBytes(seedDir);
            if (iconBytes == null) {
                ApplicationIconSupport.GeneratedIcon generated = ApplicationIconSupport.generateIcon(
                        propAppName.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9._-]+", "-"),
                        propAppName,
                        null,
                        null);
                iconBytes = ApplicationIconSupport.rasterizeToPng(generated.dataUri(), 256, false)
                        .orElseGet(SplashSupport::defaultDatasheetIconBytes);
            }
            return new SplashConfig(
                    true,
                    propAppName,
                    "Datasheet Application",
                    EngineVersion.versionString(),
                    "Starting " + propAppName + "…",
                    DEFAULT_BACKGROUND_COLOR,
                    DEFAULT_ACCENT_COLOR,
                    null,
                    iconBytes,
                    true,
                    false,
                    false);
        }

        return resolveForDatasheet();
    }

    public static byte[] renderSplashPng(SplashConfig cfg, int width, int height) {
        SplashConfig resolved = cfg != null ? cfg : resolveForDatasheet();
        int w = Math.clamp(width, 200, MAX_SPLASH_WIDTH);
        int h = Math.clamp(height, 120, MAX_SPLASH_HEIGHT);
        double scale = Math.min((double) w / DEFAULT_WIDTH, (double) h / DEFAULT_HEIGHT);

        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            applyQualityHints(g);
            Color baseBg = decodeColor(resolved.backgroundColor(), DEFAULT_BACKGROUND_COLOR);
            Color accent = decodeColor(resolved.accentColor(), DEFAULT_ACCENT_COLOR);
            Color cardBottom = shiftColor(baseBg, isLightColor(baseBg) ? -0.04 : 0.04);

            double margin = Math.max(2.0, MARGIN_RATIO * w);
            double cardW = w - margin * 2.0;
            double cardH = h - margin * 2.0;
            double arc = CORNER_RADIUS_RATIO * h * 2.0;

            // Soft layered shadow around the rounded card
            for (int i = 4; i >= 1; i--) {
                double spread = i * 2.2 * scale;
                int alpha = Math.max(8, 30 - i * 5);
                g.setColor(new Color(2, 6, 23, alpha));
                g.fill(new RoundRectangle2D.Double(
                        margin - spread * 0.45,
                        margin - spread * 0.2 + 2.5 * scale,
                        cardW + spread * 0.9,
                        cardH + spread * 0.7,
                        arc + spread * 0.4,
                        arc + spread * 0.4));
            }

            Shape card = new RoundRectangle2D.Double(margin, margin, cardW, cardH, arc, arc);
            g.setPaint(new GradientPaint(
                    (float) margin, (float) margin, baseBg,
                    (float) margin, (float) (margin + cardH), cardBottom));
            g.fill(card);

            Shape prevClip = g.getClip();
            g.setClip(card);

            // Subtle radial-style glow in top-right corner
            Color glow = new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), isLightColor(baseBg) ? 28 : 38);
            g.setPaint(new GradientPaint(
                    (float) (margin + cardW * 0.6), (float) margin, glow,
                    (float) (margin + cardW * 0.2), (float) (margin + cardH * 0.7), new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), 0)));
            g.fillRect((int) Math.floor(margin), (int) Math.floor(margin), (int) Math.ceil(cardW), (int) Math.ceil(cardH));

            // Top accent hairline
            g.setPaint(new GradientPaint(
                    (float) margin, (float) margin, new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), 0),
                    (float) (margin + cardW * 0.5), (float) margin, accent,
                    true));
            g.fillRect((int) Math.floor(margin), (int) Math.floor(margin), (int) Math.ceil(cardW), Math.max(2, (int) Math.round(3.0 * scale)));

            // App icon
            int iconSize = Math.max(36, (int) Math.round(78.0 * scale));
            int iconX = (int) Math.round(margin + 34.0 * scale);
            int iconY = (int) Math.round(margin + 52.0 * scale);
            BufferedImage iconImg = readBufferedImage(resolved.iconPngBytes());
            if (iconImg != null) {
                Shape iconClip = new RoundRectangle2D.Double(iconX, iconY, iconSize, iconSize, 18.0 * scale, 18.0 * scale);
                Shape beforeIconClip = g.getClip();
                g.setClip(iconClip);
                g.drawImage(iconImg, iconX, iconY, iconSize, iconSize, null);
                g.setClip(beforeIconClip);
                g.setColor(new Color(255, 255, 255, isLightColor(baseBg) ? 80 : 42));
                g.setStroke(new BasicStroke((float) Math.max(1.0, 1.5 * scale)));
                g.draw(iconClip);
            } else {
                g.setColor(accent);
                g.fill(new RoundRectangle2D.Double(iconX, iconY, iconSize, iconSize, 18.0 * scale, 18.0 * scale));
            }

            // Text block
            boolean light = isLightColor(baseBg);
            Color titleColor = light ? new Color(0x0F, 0x17, 0x2A) : new Color(0xF8, 0xFA, 0xFC);
            Color mutedColor = light ? new Color(0x47, 0x55, 0x69) : new Color(0x94, 0xA3, 0xB8);

            int textX = iconX + iconSize + (int) Math.round(22.0 * scale);
            int maxTextW = (int) Math.round(margin + cardW - 30.0 * scale) - textX;

            Font titleFont = new Font(Font.SANS_SERIF, Font.BOLD, Math.max(14, (int) Math.round(24.0 * scale)));
            g.setFont(titleFont);
            g.setColor(titleColor);
            String title = fitText(resolved.title(), g.getFontMetrics(), maxTextW);
            int titleBaseline = iconY + (int) Math.round(28.0 * scale);
            g.drawString(title, textX, titleBaseline);

            // Version pill
            int nextY = titleBaseline + (int) Math.round(14.0 * scale);
            if (resolved.version() != null && !resolved.version().isBlank()) {
                Font verFont = new Font(Font.SANS_SERIF, Font.BOLD, Math.max(9, (int) Math.round(10.5 * scale)));
                g.setFont(verFont);
                String verLabel = "v" + resolved.version().replaceFirst("^[vV]", "");
                FontMetrics vfm = g.getFontMetrics();
                int pillPadX = (int) Math.round(8.0 * scale);
                int pillH = (int) Math.round(18.0 * scale);
                int pillW = Math.min(maxTextW, vfm.stringWidth(verLabel) + pillPadX * 2);
                int pillY = nextY - (int) Math.round(2.0 * scale);
                g.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), light ? 30 : 38));
                g.fill(new RoundRectangle2D.Double(textX, pillY, pillW, pillH, pillH, pillH));
                g.setColor(new Color(accent.getRed(), accent.getGreen(), accent.getBlue(), light ? 120 : 95));
                g.setStroke(new BasicStroke((float) Math.max(1.0, scale)));
                g.draw(new RoundRectangle2D.Double(textX, pillY, pillW, pillH, pillH, pillH));
                g.setColor(light ? shiftColor(accent, -0.35) : new Color(0xBA, 0xE6, 0xFD));
                g.drawString(
                        fitText(verLabel, vfm, Math.max(10, pillW - pillPadX * 2)),
                        textX + pillPadX,
                        pillY + (pillH - vfm.getHeight()) / 2 + vfm.getAscent());
                nextY = pillY + pillH + (int) Math.round(16.0 * scale);
            } else {
                nextY += (int) Math.round(10.0 * scale);
            }

            if (resolved.subtitle() != null && !resolved.subtitle().isBlank()) {
                Font subFont = new Font(Font.SANS_SERIF, Font.PLAIN, Math.max(10, (int) Math.round(12.5 * scale)));
                g.setFont(subFont);
                g.setColor(mutedColor);
                drawWrappedLines(g, resolved.subtitle(), textX, nextY + (int) Math.round(6.0 * scale), maxTextW, (int) Math.round(17.0 * scale));
            }

            // Initial status band painted into the base PNG (overwritten cleanly by paintStatusOverlay).
            paintStatusOverlay(g, w, h, resolved, null, 0.0f);

            g.setClip(prevClip);

            // Outer card border
            g.setColor(light ? new Color(15, 23, 42, 34) : new Color(148, 163, 184, 58));
            g.setStroke(new BasicStroke((float) Math.max(1.0, 1.2 * scale)));
            g.draw(card);
        } finally {
            g.dispose();
        }

        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(24576);
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("Failed encoding splash screen PNG", e);
        }
    }

    /**
     * Paints the bottom progress bar and status message band using opaque rounded-card fill so
     * repeated calls on {@link java.awt.SplashScreen#createGraphics()} never accumulate alpha artifacts.
     */
    public static void paintStatusOverlay(
            Graphics2D g,
            int width,
            int height,
            SplashConfig cfg,
            StartupProgress.Snapshot snap,
            float shimmerPhase) {
        SplashConfig resolved = cfg != null ? cfg : resolveForDatasheet();
        double scale = Math.min((double) width / DEFAULT_WIDTH, (double) height / DEFAULT_HEIGHT);
        double margin = Math.max(2.0, MARGIN_RATIO * width);
        double cardW = width - margin * 2.0;
        double cardH = height - margin * 2.0;
        double arc = CORNER_RADIUS_RATIO * height * 2.0;

        Color baseBg = decodeColor(resolved.backgroundColor(), DEFAULT_BACKGROUND_COLOR);
        Color accent = decodeColor(resolved.accentColor(), DEFAULT_ACCENT_COLOR);
        boolean light = isLightColor(baseBg);
        Color stripBg = shiftColor(baseBg, light ? -0.04 : 0.035);
        Color dividerColor = light ? new Color(15, 23, 42, 24) : new Color(148, 163, 184, 34);
        Color trackColor = light ? new Color(15, 23, 42, 26) : new Color(255, 255, 255, 28);
        Color statusColor = light ? new Color(0x33, 0x41, 0x55) : new Color(0xCB, 0xD5, 0xE1);
        Color pctColor = light ? new Color(0x64, 0x74, 0x8B) : new Color(0x94, 0xA3, 0xB8);

        int bandY = (int) Math.round(STATUS_BAND_Y_RATIO * height);
        int bandH = Math.max(10, (int) Math.floor(margin + cardH) - bandY);

        applyQualityHints(g);
        Shape prevClip = g.getClip();
        Shape card = new RoundRectangle2D.Double(margin, margin, cardW, cardH, arc, arc);
        g.setClip(card);
        g.clipRect((int) Math.floor(margin), bandY, (int) Math.ceil(cardW), bandH + 2);

        // Repaint the reserved status band opaquely to erase any previous frame's text/bar cleanly.
        g.setComposite(AlphaComposite.SrcOver);
        g.setColor(stripBg);
        g.fillRect((int) Math.floor(margin), bandY, (int) Math.ceil(cardW), bandH + 2);

        g.setColor(dividerColor);
        g.fillRect((int) Math.floor(margin), bandY, (int) Math.ceil(cardW), Math.max(1, (int) Math.round(scale)));

        int padX = (int) Math.round(34.0 * scale);
        int innerX = (int) Math.round(margin) + padX;
        int innerW = Math.max(60, (int) Math.round(cardW) - padX * 2);

        String message = snap != null ? snap.message() : resolved.message();
        int pct = snap != null ? Math.clamp(snap.progressPercent(), 0, 100) : 8;
        boolean failed = snap != null && snap.failed();
        String pctText = failed ? "Error" : (pct + "%");

        Font statusFont = new Font(Font.SANS_SERIF, Font.PLAIN, Math.max(10, (int) Math.round(11.5 * scale)));
        g.setFont(statusFont);
        FontMetrics sfm = g.getFontMetrics();
        int pctW = sfm.stringWidth(pctText) + (int) Math.round(12.0 * scale);
        int labelBaseline = bandY + (int) Math.round(24.0 * scale);

        g.setColor(failed ? new Color(0xEF, 0x44, 0x44) : statusColor);
        g.drawString(fitText(message, sfm, Math.max(40, innerW - pctW)), innerX, labelBaseline);

        g.setColor(failed ? new Color(0xEF, 0x44, 0x44) : pctColor);
        g.drawString(pctText, innerX + innerW - sfm.stringWidth(pctText), labelBaseline);

        // Progress track & fill
        int barH = Math.max(4, (int) Math.round(6.0 * scale));
        int barY = bandY + (int) Math.round(36.0 * scale);
        Shape trackShape = new RoundRectangle2D.Double(innerX, barY, innerW, barH, barH, barH);
        g.setColor(trackColor);
        g.fill(trackShape);

        if (failed) {
            g.setColor(new Color(0xEF, 0x44, 0x44));
            g.fill(trackShape);
        } else {
            double fillFraction = Math.max(0.08, pct / 100.0);
            int fillW = Math.max(barH, (int) Math.round(innerW * fillFraction));
            Shape prevBarClip = g.getClip();
            g.setClip(trackShape);
            g.setColor(accent);
            g.fill(new RoundRectangle2D.Double(innerX, barY, fillW, barH, barH, barH));

            // Animated shimmer sweep
            if (pct < 100) {
                float safePhase = Float.isFinite(shimmerPhase) ? shimmerPhase : 0.0f;
                float wrapped = safePhase - (float) Math.floor(safePhase);
                int shimmerW = Math.max(24, (int) Math.round(innerW * 0.24));
                float shimmerX = innerX - shimmerW + (fillW + shimmerW * 1.4f) * wrapped;
                g.setPaint(new GradientPaint(
                        shimmerX, barY, new Color(255, 255, 255, 0),
                        shimmerX + shimmerW * 0.5f, barY, new Color(255, 255, 255, 130),
                        true));
                g.fillRect((int) Math.floor(shimmerX), barY, shimmerW, barH);
            }
            g.setClip(prevBarClip);
        }

        // Re-stroke card bottom border segment cleanly
        g.setColor(light ? new Color(15, 23, 42, 34) : new Color(148, 163, 184, 58));
        g.setStroke(new BasicStroke((float) Math.max(1.0, 1.2 * scale)));
        g.draw(card);

        g.setClip(prevClip);
    }

    static String resolvePublicAppIconPath(String datasheetId, ApplicationDefinition app) {
        if (app == null || !app.hasIcon()) {
            return "/logo.svg";
        }
        String encodedDs = java.net.URLEncoder.encode(
                (datasheetId == null || datasheetId.isBlank()) ? "default" : datasheetId.trim(),
                StandardCharsets.UTF_8).replace("+", "%20");
        String encodedId = java.net.URLEncoder.encode(app.id(), StandardCharsets.UTF_8).replace("+", "%20");
        String version = java.net.URLEncoder.encode(PwaSupport.iconVersionToken(app), StandardCharsets.UTF_8);
        try {
            ApplicationIconSupport.ParsedIcon parsed = ApplicationIconSupport.parseDataUri(app.icon());
            if (ApplicationIconSupport.MIME_SVG.equalsIgnoreCase(parsed.mimeType())) {
                return "/datasheets/" + encodedDs + "/apps/" + encodedId + "/icon.svg?v=" + version;
            }
        } catch (IllegalArgumentException ignored) {
            // Fall through to raster PNG endpoint
        }
        return "/datasheets/" + encodedDs + "/apps/" + encodedId + "/icons/icon-192.png?v=" + version;
    }

    static byte[] defaultDatasheetIconBytes() {
        byte[] existing = cachedDefaultIconBytes;
        if (existing != null) {
            return existing;
        }
        synchronized (SplashSupport.class) {
            if (cachedDefaultIconBytes != null) {
                return cachedDefaultIconBytes;
            }
            try (InputStream in = SplashSupport.class.getClassLoader()
                    .getResourceAsStream("webroot/icons/datasheet-icon-512.png")) {
                if (in != null) {
                    cachedDefaultIconBytes = in.readAllBytes();
                    return cachedDefaultIconBytes;
                }
            } catch (IOException ignored) {
            }
            ApplicationIconSupport.GeneratedIcon fallback = ApplicationIconSupport.generateIcon(
                    "datasheet", "The Datasheet", "Live Data Workbench", null);
            cachedDefaultIconBytes = ApplicationIconSupport.rasterizeToPng(fallback.dataUri(), 256, false).orElse(new byte[0]);
            return cachedDefaultIconBytes;
        }
    }

    /**
     * CLI used by {@code deploy/buildProduct.sh} to generate {@code splash.png} and
     * {@code splash@2x.png} directly from the shaded engine JAR without external image tools.
     */
    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        Map<String, String> opts = parseCliArgs(args);
        String outDirRaw = opts.get("out-dir");
        if (outDirRaw == null || outDirRaw.isBlank()) {
            throw new IllegalArgumentException(
                    "Usage: SplashSupport --out-dir <dir> [--seed-dir <dir>] [--app-id <id>] [--app-name <name>] [--version <ver>]");
        }
        Path outDir = Path.of(outDirRaw.trim());
        Files.createDirectories(outDir);

        Path seedDir = opts.containsKey("seed-dir") && !opts.get("seed-dir").isBlank()
                ? Path.of(opts.get("seed-dir").trim())
                : null;
        String appId = stringProp(opts.get("app-id"));
        String appName = stringProp(opts.get("app-name"));
        String version = stringProp(opts.get("version"));

        Properties props = new Properties();
        if (appName != null) {
            props.setProperty("datasheet.app.name", appName);
        }
        CellConfig fakeConfig = new CellConfig(
                "splash-gen", "127.0.0.1", 0, outDir.resolve(".nonexistent-data"), false, null)
                .withStandaloneApp(appId);
        SplashConfig cfg = resolvePreStartup(fakeConfig, seedDir, props);
        if (appName != null && !appName.isBlank() && !"Datasheet".equalsIgnoreCase(appName)
                && !appName.equals(cfg.title())) {
            cfg = new SplashConfig(
                    cfg.enabled(), appName, cfg.subtitle(), cfg.version(),
                    "Loading " + appName + "…",
                    cfg.backgroundColor(), cfg.accentColor(), cfg.iconDataUri(), cfg.iconPngBytes(),
                    true, cfg.customBackgroundColor(), cfg.customAccentColor());
        }
        if (version != null && !version.isBlank()) {
            cfg = new SplashConfig(
                    cfg.enabled(), cfg.title(), cfg.subtitle(), version,
                    cfg.message(), cfg.backgroundColor(), cfg.accentColor(), cfg.iconDataUri(), cfg.iconPngBytes(),
                    cfg.standaloneApp(), cfg.customBackgroundColor(), cfg.customAccentColor());
        }

        byte[] png1x = renderSplashPng(cfg, DEFAULT_WIDTH, DEFAULT_HEIGHT);
        byte[] png2x = renderSplashPng(cfg, RETINA_WIDTH, RETINA_HEIGHT);
        Files.write(outDir.resolve("splash.png"), png1x);
        Files.write(outDir.resolve("splash@2x.png"), png2x);
    }

    private static ApplicationDefinition findAppInDataDir(Path dataDir, String appId) {
        if (dataDir == null || !Files.isDirectory(dataDir)) {
            return null;
        }
        Path datasheetsRoot = dataDir.resolve("datasheets");
        String targetId = "default";
        for (String ptrName : List.of("default.txt", "active.txt")) {
            Path ptrFile = datasheetsRoot.resolve(ptrName);
            if (Files.isRegularFile(ptrFile)) {
                try {
                    String raw = Files.readString(ptrFile, StandardCharsets.UTF_8).trim();
                    if (!raw.isEmpty()) {
                        targetId = raw;
                        break;
                    }
                } catch (IOException ignored) {
                }
            }
        }
        Path manifestFile = datasheetsRoot.resolve(targetId).resolve("manifest.json");
        if (!Files.isRegularFile(manifestFile)) {
            manifestFile = datasheetsRoot.resolve("default").resolve("manifest.json");
        }
        return findAppInManifest(manifestFile, appId);
    }

    private static ApplicationDefinition findAppInSeedDir(Path seedDir, String appId) {
        Path appJson = seedDir.resolve("application.json");
        if (Files.isRegularFile(appJson)) {
            try {
                ApplicationDefinition app = ApplicationPackageService.readApplicationFromManifestFile(appJson);
                if (app != null && app.id().equalsIgnoreCase(appId)) {
                    return app;
                }
            } catch (Exception ignored) {
            }
        }
        ApplicationDefinition nested = findAppInManifest(seedDir.resolve("datasheet").resolve("manifest.json"), appId);
        if (nested != null) {
            return nested;
        }
        ApplicationDefinition root = findAppInManifest(seedDir.resolve("manifest.json"), appId);
        if (root != null) {
            return root;
        }
        return findAppInDataDir(seedDir, appId);
    }

    private static ApplicationDefinition findAppInManifest(Path manifestFile, String appId) {
        if (manifestFile == null || !Files.isRegularFile(manifestFile)) {
            return null;
        }
        try {
            JsonNode root = JsonSupport.MAPPER.readTree(manifestFile.toFile());
            JsonNode appsNode = root.path("applications");
            if (!appsNode.isArray()) {
                return null;
            }
            for (JsonNode node : appsNode) {
                String candidateId = node.path("id").asText("").trim();
                if (candidateId.equalsIgnoreCase(appId)) {
                    return JsonSupport.MAPPER.treeToValue(node, ApplicationDefinition.class);
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static byte[] readSeedIconBytes(Path seedDir) {
        if (seedDir == null || !Files.isDirectory(seedDir)) {
            return null;
        }
        Path png = seedDir.resolve("icon.png");
        if (Files.isRegularFile(png)) {
            try {
                return Files.readAllBytes(png);
            } catch (IOException ignored) {
            }
        }
        Path svg = seedDir.resolve("icon.svg");
        if (Files.isRegularFile(svg)) {
            try {
                byte[] svgBytes = Files.readAllBytes(svg);
                String dataUri = "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(svgBytes);
                return ApplicationIconSupport.rasterizeToPng(dataUri, 256, false).orElse(null);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static void applyQualityHints(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
    }

    private static BufferedImage readBufferedImage(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            return ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (IOException ignored) {
            return null;
        }
    }

    private static void drawWrappedLines(
            Graphics2D g, String text, int x, int baselineY, int maxWidth, int lineHeight) {
        final int maxLines = 2;
        FontMetrics fm = g.getFontMetrics();
        String[] words = text.trim().split("\\s+");
        StringBuilder line = new StringBuilder();
        int linesDrawn = 0;
        for (String word : words) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (fm.stringWidth(candidate) <= maxWidth) {
                line.setLength(0);
                line.append(candidate);
            } else {
                if (linesDrawn == maxLines - 1) {
                    g.drawString(fitText(candidate, fm, maxWidth), x, baselineY + linesDrawn * lineHeight);
                    return;
                }
                if (!line.isEmpty()) {
                    g.drawString(fitText(line.toString(), fm, maxWidth), x, baselineY + linesDrawn * lineHeight);
                    linesDrawn++;
                    line.setLength(0);
                }
                line.append(word);
            }
        }
        if (!line.isEmpty() && linesDrawn < maxLines) {
            g.drawString(fitText(line.toString(), fm, maxWidth), x, baselineY + linesDrawn * lineHeight);
        }
    }

    private static String fitText(String text, FontMetrics fm, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 12) {
            return "";
        }
        if (fm.stringWidth(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "…";
        int end = text.length();
        while (end > 0 && fm.stringWidth(text.substring(0, end) + ellipsis) > maxWidth) {
            end--;
        }
        return end == 0 ? ellipsis : text.substring(0, end).trim() + ellipsis;
    }

    private static Color decodeColor(String hex, String fallback) {
        try {
            return Color.decode(ApplicationIconSupport.isValidHexColor(hex) ? hex.trim() : fallback);
        } catch (NumberFormatException ignored) {
            return Color.decode(fallback);
        }
    }

    private static boolean isLightColor(Color c) {
        double lum = (0.299 * c.getRed() + 0.587 * c.getGreen() + 0.114 * c.getBlue()) / 255.0;
        return lum > 0.62;
    }

    private static Color shiftColor(Color c, double delta) {
        int r = Math.clamp((int) Math.round(c.getRed() + 255.0 * delta), 0, 255);
        int g = Math.clamp((int) Math.round(c.getGreen() + 255.0 * delta), 0, 255);
        int b = Math.clamp((int) Math.round(c.getBlue() + 255.0 * delta), 0, 255);
        return new Color(r, g, b, c.getAlpha());
    }

    private static boolean parseSplashEnabled(Object value) {
        if (value == null) {
            return true;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        String raw = String.valueOf(value).trim();
        if (raw.isEmpty()) {
            return true;
        }
        return !"false".equalsIgnoreCase(raw) && !"0".equals(raw) && !"no".equalsIgnoreCase(raw);
    }

    private static String stringProp(Object value) {
        if (value == null) {
            return null;
        }
        String str = String.valueOf(value).trim();
        return str.isEmpty() ? null : str;
    }

    private static String normalizeHex(String raw) {
        return raw.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static String truncate(String s, int maxLen) {
        if (s == null || s.length() <= maxLen) {
            return s;
        }
        return s.substring(0, maxLen - 1).trim() + "…";
    }

    private static Map<String, String> parseCliArgs(String[] args) {
        Map<String, String> opts = new LinkedHashMap<>();
        if (args == null) {
            return opts;
        }
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg == null || !arg.startsWith("--")) {
                continue;
            }
            String body = arg.substring(2);
            int eq = body.indexOf('=');
            if (eq > 0) {
                opts.put(body.substring(0, eq).toLowerCase(java.util.Locale.ROOT), body.substring(eq + 1));
            } else if (i + 1 < args.length) {
                opts.put(body.toLowerCase(java.util.Locale.ROOT), args[++i]);
            }
        }
        return opts;
    }
}
