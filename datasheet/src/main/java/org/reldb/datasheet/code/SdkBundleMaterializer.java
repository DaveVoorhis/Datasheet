package org.reldb.datasheet.code;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import lombok.extern.slf4j.Slf4j;
import org.reldb.datasheet.server.EngineVersion;
import org.reldb.datasheet.util.FileTreeSupport;
import org.reldb.datasheet.sdk.SitePlugin;
import org.reldb.datasheet.sdk.SdkVersion;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

/**
 * Materializes the offline, version-matched Datasheet SDK bundle inside {@code <codeDir>/.sdk/}
 * so Java (Maven), Python, and Node.js subprojects open cleanly with autocomplete, sources, and
 * unit test support in IntelliJ IDEA, VS Code, and Eclipse — even offline.
 */
@Slf4j
public class SdkBundleMaterializer {

    private static final String BUNDLE_PREFIX = "META-INF/datasheet-sdk-bundle/";
    private static final String SDK_GROUP_PATH = "org/reldb/datasheet/datasheet-sdk";
    private static final String POM_TEMPLATE_RESOURCE = "code-sdk/datasheet-sdk.pom.template";
    private static final String DEFAULT_JACKSON_VERSION = "2.21.10";

    private static final String PYTHON_TYPES_PY = """
            \"""TypedDict contracts matching the Datasheet SDK HTTP worker payloads.\"""

            from typing import Any, Dict, List, Optional, TypedDict


            class TriggerEvent(TypedDict, total=False):
                eventType: str
                datasourceId: str
                tableName: str
                columnName: Optional[str]
                oldValue: Any
                newValue: Any
                row: Dict[str, Any]
                transactionId: Optional[str]


            class ActionResponse(TypedDict, total=False):
                status: str
                reason: Optional[str]
                modifiedValue: Any
                metadata: Dict[str, Any]


            class FormEventRequest(TypedDict, total=False):
                eventType: str
                formId: str
                datasourceId: Optional[str]
                tableName: Optional[str]
                widgetId: Optional[str]
                fieldName: Optional[str]
                handlerName: Optional[str]
                oldValue: Any
                newValue: Any
                values: Dict[str, Any]
                originalValues: Dict[str, Any]
                viewParams: Dict[str, Any]
                subforms: Dict[str, List[Dict[str, Any]]]
                isNewRecord: bool
                dirty: bool
                recordIndex: int
                recordCount: int
                primaryKey: Optional[str]
                config: Dict[str, Any]
                payload: Dict[str, Any]
                transactionId: Optional[str]


            class FormEventResponse(TypedDict, total=False):
                statusCode: int
                cancel: bool
                message: Optional[str]
                messageLevel: Optional[str]
                error: Optional[str]
                setValues: Dict[str, Any]
                setViewParams: Dict[str, Any]
                fieldErrors: Dict[str, str]
                clearFieldErrors: List[str]
                widgetStates: Dict[str, Dict[str, Any]]
                focusTarget: Optional[str]
                output: Any
                commands: List[Dict[str, Any]]


            class ReportEventRequest(TypedDict, total=False):
                eventType: str
                reportId: str
                reportTitle: Optional[str]
                reportGroup: Optional[str]
                datasourceId: Optional[str]
                tableName: Optional[str]
                outputFormat: Optional[str]
                viewParams: Dict[str, str]
                runtimeFilter: Optional[str]
                rows: List[Dict[str, Any]]
                summary: Dict[str, Any]
                config: Dict[str, Any]
                payload: Dict[str, Any]
                transactionId: Optional[str]


            class ReportEventResponse(TypedDict, total=False):
                statusCode: int
                cancel: bool
                error: Optional[str]
                message: Optional[str]
                messageLevel: Optional[str]
                setViewParams: Dict[str, str]
                overrideFilter: Optional[str]
                titleOverride: Optional[str]
                subtitleOverride: Optional[str]
                rows: Optional[List[Dict[str, Any]]]
                headerOverrides: Dict[str, str]
                footerOverrides: Dict[str, str]
                summaryBarLabelOverride: Optional[str]
                sectionOverrides: Dict[str, Dict[str, str]]
                extraVariables: Dict[str, Any]
                output: Any


            class EndpointRequest(TypedDict, total=False):
                method: str
                path: str
                datasourceId: Optional[str]
                pathParams: Dict[str, str]
                queryParams: Dict[str, str]
                headers: Dict[str, str]
                body: Any
                transactionId: Optional[str]


            class EndpointResponse(TypedDict, total=False):
                statusCode: int
                headers: Dict[str, str]
                body: Any


            class DatasourceRequest(TypedDict, total=False):
                operation: str
                datasourceId: Optional[str]
                tableName: Optional[str]
                primaryKey: Optional[str]
                row: Dict[str, Any]
                query: Optional[str]
                params: List[Any]
                config: Dict[str, Any]
                transactionId: Optional[str]


            class DatasourceResponse(TypedDict, total=False):
                statusCode: int
                error: Optional[str]
                readOnly: Optional[bool]
                supportsQuery: Optional[bool]
                tables: List[str]
                tableMetadata: Dict[str, Any]
                queryResult: Dict[str, Any]
                row: Dict[str, Any]
                affected: Optional[int]


            class DatasheetTypeRequest(TypedDict, total=False):
                operation: str
                typeName: Optional[str]
                value: Any
                config: Dict[str, Any]


            class DatasheetTypeResponse(TypedDict, total=False):
                statusCode: int
                valid: bool
                error: Optional[str]
                normalizedValue: Any
                formattedValue: Any
                definition: Dict[str, Any]
                definitions: List[Dict[str, Any]]
            """;

    private static final String PYTHON_INIT_PY = """
            \"""Datasheet Python SDK (auto-provisioned locally in code/.sdk/python).\"""

            from .site_context import RestCellContext, RestSiteContext
            from .types import (
                ActionResponse,
                DatasheetTypeRequest,
                DatasheetTypeResponse,
                DatasourceRequest,
                DatasourceResponse,
                EndpointRequest,
                EndpointResponse,
                FormEventRequest,
                FormEventResponse,
                ReportEventRequest,
                ReportEventResponse,
                TriggerEvent,
            )

            __all__ = [
                "RestSiteContext",
                "RestCellContext",
                "TriggerEvent",
                "ActionResponse",
                "FormEventRequest",
                "FormEventResponse",
                "ReportEventRequest",
                "ReportEventResponse",
                "EndpointRequest",
                "EndpointResponse",
                "DatasourceRequest",
                "DatasourceResponse",
                "DatasheetTypeRequest",
                "DatasheetTypeResponse",
            ]
            """;

    private static final String JS_INDEX_JS = """
            "use strict";

            const { RestSiteContext, RestCellContext } = require("./site-context");

            module.exports = { RestSiteContext, RestCellContext };
            """;

    private static final String JS_INDEX_DTS = """
            export interface TriggerEvent {
                eventType?: "INSERT" | "UPDATE" | "DELETE" | string;
                datasourceId?: string;
                tableName?: string;
                columnName?: string | null;
                oldValue?: unknown;
                newValue?: unknown;
                row?: Record<string, unknown>;
                transactionId?: string | null;
            }

            export interface ActionResponse {
                status?: "APPROVED" | "REJECTED" | "MODIFIED";
                reason?: string;
                modifiedValue?: unknown;
                metadata?: Record<string, unknown>;
            }

            export interface FormEventRequest {
                eventType?: string;
                formId?: string;
                datasourceId?: string | null;
                tableName?: string | null;
                widgetId?: string | null;
                fieldName?: string | null;
                handlerName?: string | null;
                oldValue?: unknown;
                newValue?: unknown;
                values?: Record<string, unknown>;
                originalValues?: Record<string, unknown>;
                viewParams?: Record<string, unknown>;
                subforms?: Record<string, Array<Record<string, unknown>>>;
                isNewRecord?: boolean;
                dirty?: boolean;
                recordIndex?: number;
                recordCount?: number;
                primaryKey?: string | null;
                config?: Record<string, unknown>;
                payload?: Record<string, unknown>;
                transactionId?: string | null;
            }

            export interface WidgetStatePatch {
                label?: string;
                visible?: boolean;
                readOnly?: boolean;
                enabled?: boolean;
                style?: Record<string, string>;
            }

            export interface FormCommand {
                type: string;
                args?: Record<string, unknown>;
            }

            export interface FormEventResponse {
                statusCode?: number;
                cancel?: boolean;
                message?: string;
                messageLevel?: "info" | "ok" | "warn" | "error";
                error?: string;
                setValues?: Record<string, unknown>;
                setViewParams?: Record<string, unknown>;
                fieldErrors?: Record<string, string>;
                clearFieldErrors?: string[];
                widgetStates?: Record<string, WidgetStatePatch>;
                focusTarget?: string;
                output?: unknown;
                commands?: FormCommand[];
            }

            export interface ReportEventRequest {
                eventType?: "DESCRIBE" | "BEFORE_EXECUTE" | "TRANSFORM_ROWS" | "AFTER_EVALUATE" | "CUSTOM" | string;
                reportId?: string;
                reportTitle?: string | null;
                reportGroup?: string | null;
                datasourceId?: string | null;
                tableName?: string | null;
                outputFormat?: string | null;
                viewParams?: Record<string, string>;
                runtimeFilter?: string | null;
                rows?: Array<Record<string, unknown>>;
                summary?: Record<string, unknown>;
                config?: Record<string, unknown>;
                payload?: Record<string, unknown>;
                transactionId?: string | null;
            }

            export interface ReportEventResponse {
                statusCode?: number;
                cancel?: boolean;
                error?: string;
                message?: string;
                messageLevel?: "info" | "ok" | "warn" | "error";
                setViewParams?: Record<string, string>;
                overrideFilter?: string | null;
                titleOverride?: string | null;
                subtitleOverride?: string | null;
                rows?: Array<Record<string, unknown>>;
                headerOverrides?: Record<string, string>;
                footerOverrides?: Record<string, string>;
                summaryBarLabelOverride?: string | null;
                sectionOverrides?: Record<string, Record<string, string>>;
                extraVariables?: Record<string, unknown>;
                output?: unknown;
            }

            export interface EndpointRequest {
                method?: string;
                path?: string;
                datasourceId?: string | null;
                pathParams?: Record<string, string>;
                queryParams?: Record<string, string>;
                headers?: Record<string, string>;
                body?: unknown;
                transactionId?: string | null;
            }

            export interface EndpointResponse {
                statusCode?: number;
                headers?: Record<string, string>;
                body?: unknown;
            }

            export interface DatasourceRequest {
                operation?: string;
                datasourceId?: string | null;
                tableName?: string | null;
                primaryKey?: string | null;
                row?: Record<string, unknown>;
                query?: string | null;
                params?: unknown[];
                config?: Record<string, unknown>;
                transactionId?: string | null;
            }

            export interface DatasourceResponse {
                statusCode?: number;
                error?: string;
                readOnly?: boolean;
                supportsQuery?: boolean;
                tables?: string[];
                tableMetadata?: Record<string, unknown>;
                queryResult?: { columns: string[]; rows: Array<Record<string, unknown>> };
                row?: Record<string, unknown>;
                affected?: number;
            }

            export interface DatasheetTypeRequest {
                operation?: string;
                typeName?: string | null;
                value?: unknown;
                config?: Record<string, unknown>;
            }

            export interface DatasheetTypeResponse {
                statusCode?: number;
                valid?: boolean;
                error?: string;
                normalizedValue?: unknown;
                formattedValue?: unknown;
                definition?: Record<string, unknown>;
                definitions?: Array<Record<string, unknown>>;
            }

            export declare class RestSiteContext {
                constructor(siteId: string, siteApiBaseUrl: string, defaultDatasourceId?: string | null, authToken?: string | null);
                getSiteId(): string;
                /** @deprecated Use getSiteId() */
                getCellId(): string;
                joinTransaction(txId: string | null): void;
                getActiveTransactionId(): string | null;
                executeQuery(sql: string, params?: unknown[], datasourceId?: string | null): Promise<{ columns: string[]; rows: Array<Record<string, unknown>> }>;
                getTableMetadata(tableName: string, datasourceId?: string | null): Promise<Record<string, unknown>>;
                insertRow(tableName: string, values: Record<string, unknown>, datasourceId?: string | null): Promise<ActionResponse>;
                updateRow(tableName: string, rowKey: string, updates: Record<string, unknown>, datasourceId?: string | null): Promise<ActionResponse>;
                deleteRow(tableName: string, rowKey: string, datasourceId?: string | null): Promise<ActionResponse>;
                callRemoteSite(siteUri: string, fn: string, payload?: unknown): Promise<Record<string, unknown>>;
                /** @deprecated Use callRemoteSite() */
                callRemoteCell(cellUri: string, fn: string, payload?: unknown): Promise<Record<string, unknown>>;
            }
            /** @deprecated Use RestSiteContext */
            export declare const RestCellContext: typeof RestSiteContext;
            """;

    /**
     * Ensures {@code <codeDir>/.sdk/} contains a complete, version-matched offline SDK bundle.
     */
    public void materialize(Path codeDir) throws IOException {
        Path sdkRoot = codeDir.toAbsolutePath().normalize().resolve(".sdk");
        String sdkVersion = SdkVersion.versionString();
        String expectedMarker = "sdk=" + sdkVersion + "\nengine=" + EngineVersion.versionString() + "\n";

        Path markerFile = sdkRoot.resolve("version.txt");
        Path mavenArtifactDir = sdkRoot.resolve("maven-repo").resolve(SDK_GROUP_PATH).resolve(sdkVersion);
        Path sdkJarPath = mavenArtifactDir.resolve("datasheet-sdk-" + sdkVersion + ".jar");
        Path sdkPomPath = mavenArtifactDir.resolve("datasheet-sdk-" + sdkVersion + ".pom");
        Path libDir = sdkRoot.resolve("lib");
        Path pyPkgDir = sdkRoot.resolve("python").resolve("datasheet_sdk");
        Path jsPkgDir = sdkRoot.resolve("js").resolve("datasheet-sdk");

        if (Files.isRegularFile(markerFile)
                && Files.isRegularFile(sdkJarPath)
                && Files.isRegularFile(sdkPomPath)
                && Files.isRegularFile(pyPkgDir.resolve("site_context.py"))
                && Files.isRegularFile(jsPkgDir.resolve("site-context.js"))
                && Files.isRegularFile(jsPkgDir.resolve("index.d.ts"))
                && Files.isRegularFile(libDir.resolve(sdkJarPath.getFileName().toString()))) {
            String current = Files.readString(markerFile, StandardCharsets.UTF_8);
            if (expectedMarker.equals(current)) {
                return;
            }
        }

        Files.createDirectories(mavenArtifactDir);
        Files.createDirectories(libDir);
        Files.createDirectories(pyPkgDir);
        Files.createDirectories(jsPkgDir);

        // 1. Standalone parent-free Maven POM
        String pomContent = loadStandaloneSdkPom(sdkVersion);
        FileTreeSupport.writeStringAtomically(sdkPomPath, pomContent);

        // 2. SDK JAR
        materializeSdkJar(sdkVersion, sdkJarPath);

        // 3. SDK Sources JAR (for IDE jump-to-source and Javadocs)
        Path sdkSourcesPath = mavenArtifactDir.resolve("datasheet-sdk-" + sdkVersion + "-sources.jar");
        materializeSdkSourcesJar(sdkVersion, sdkSourcesPath);

        // 4. Clean SDK-only javac lib/ directory (SDK JAR + Jackson runtime JARs only)
        clearStaleJars(libDir);
        Files.copy(sdkJarPath, libDir.resolve(sdkJarPath.getFileName().toString()),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        materializeJacksonJars(libDir);

        // 5. Python SDK
        String pyContext = loadBundledOrRepoFile(
                BUNDLE_PREFIX + "workers/python/site_context.py",
                "worker-python/site_context.py");
        FileTreeSupport.writeStringAtomically(pyPkgDir.resolve("__init__.py"), PYTHON_INIT_PY);
        FileTreeSupport.writeStringAtomically(pyPkgDir.resolve("site_context.py"), pyContext);
        FileTreeSupport.writeStringAtomically(pyPkgDir.resolve("types.py"), PYTHON_TYPES_PY);

        // 6. JS SDK
        String jsContext = loadBundledOrRepoFile(
                BUNDLE_PREFIX + "workers/js/site-context.js",
                "worker-js/site-context.js");
        String jsPkgJson = """
                {
                  "name": "datasheet-sdk",
                  "version": "%s",
                  "description": "Datasheet SDK for Node.js plugins (provisioned locally)",
                  "main": "index.js",
                  "types": "index.d.ts"
                }
                """.formatted(sdkVersion);
        FileTreeSupport.writeStringAtomically(jsPkgDir.resolve("package.json"), jsPkgJson);
        FileTreeSupport.writeStringAtomically(jsPkgDir.resolve("index.js"), JS_INDEX_JS);
        FileTreeSupport.writeStringAtomically(jsPkgDir.resolve("site-context.js"), jsContext);
        FileTreeSupport.writeStringAtomically(jsPkgDir.resolve("index.d.ts"), JS_INDEX_DTS);

        FileTreeSupport.writeStringAtomically(markerFile, expectedMarker);
        log.info("Materialized Datasheet SDK v{} bundle in {}", sdkVersion, sdkRoot);
    }

    /**
     * Returns the strict SDK-only JARs for built-in {@code javac} compilation (no engine internals leaked).
     */
    public List<Path> getJavacClasspathJars(Path codeDir) {
        Path libDir = codeDir.toAbsolutePath().normalize().resolve(".sdk").resolve("lib");
        if (!Files.isDirectory(libDir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(libDir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        } catch (IOException e) {
            log.warn("Failed listing SDK lib JARs in {}: {}", libDir, e.getMessage());
            return List.of();
        }
    }

    /**
     * Generates lightweight auto-complete schema/form constant stubs in Java, Python, and TS declarations.
     * Only rewrites files whose content actually changed so {@link CodeWorkspaceWatcher} never loops.
     */
    public void writeWorkspaceSchemaStubs(
            Path codeDir,
            Map<String, List<String>> datasourceTables,
            Map<String, List<String>> formFields) {
        Path normCode = codeDir.toAbsolutePath().normalize();
        Map<String, List<String>> safeDs = datasourceTables == null ? Map.of() : datasourceTables;
        Map<String, List<String>> safeForms = formFields == null ? Map.of() : formFields;

        try {
            Path javaOut = normCode.resolve("java/src/main/java/org/reldb/datasheet/workspace/generated/WorkspaceSchema.java");
            writeIfChanged(javaOut, renderJavaSchemaStub(safeDs, safeForms));

            Path pyOut = normCode.resolve(".sdk/python/datasheet_sdk/workspace_schema.py");
            if (Files.isDirectory(pyOut.getParent())) {
                writeIfChanged(pyOut, renderPythonSchemaStub(safeDs, safeForms));
            }

            Path jsOut = normCode.resolve(".sdk/js/datasheet-sdk/workspace-schema.d.ts");
            if (Files.isDirectory(jsOut.getParent())) {
                writeIfChanged(jsOut, renderJsSchemaDts(safeDs, safeForms));
            }
        } catch (IOException e) {
            log.debug("Failed writing workspace schema stubs in {}: {}", codeDir, e.getMessage());
        }
    }

    public static String loadBundledOrRepoFile(String classpathResource, String repoRelativePath) throws IOException {
        try (InputStream in = openClasspathResource(classpathResource)) {
            if (in != null) {
                return new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        Path candidate = findRepoFile(repoRelativePath);
        if (candidate != null) {
            return Files.readString(candidate, StandardCharsets.UTF_8);
        }
        throw new IOException("Bundled SDK resource not found: " + classpathResource + " (fallback: " + repoRelativePath + ")");
    }

    public static Path findRepoFile(String repoRelativePath) {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        for (Path base : List.of(cwd, cwd.getParent() != null ? cwd.getParent() : cwd)) {
            Path candidate = base.resolve(repoRelativePath).normalize();
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private String loadStandaloneSdkPom(String sdkVersion) {
        try (InputStream in = openClasspathResource(POM_TEMPLATE_RESOURCE)) {
            if (in != null) {
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                if (!text.contains("${project.version}") && !text.contains("${jackson.version}")) {
                    return text;
                }
                return text
                        .replace("${project.version}", sdkVersion)
                        .replace("${jackson.version}", DEFAULT_JACKSON_VERSION);
            }
        } catch (IOException ignored) {
        }
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <project xmlns="http://maven.apache.org/POM/4.0.0"
                         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 http://maven.apache.org/xsd/maven-4.0.0.xsd">
                    <modelVersion>4.0.0</modelVersion>
                    <groupId>org.reldb.datasheet</groupId>
                    <artifactId>datasheet-sdk</artifactId>
                    <version>%s</version>
                    <packaging>jar</packaging>
                    <dependencies>
                        <dependency>
                            <groupId>com.fasterxml.jackson.core</groupId>
                            <artifactId>jackson-databind</artifactId>
                            <version>%s</version>
                        </dependency>
                        <dependency>
                            <groupId>com.fasterxml.jackson.datatype</groupId>
                            <artifactId>jackson-datatype-jsr310</artifactId>
                            <version>%s</version>
                        </dependency>
                    </dependencies>
                </project>
                """.formatted(sdkVersion, DEFAULT_JACKSON_VERSION, DEFAULT_JACKSON_VERSION);
    }

    private void materializeSdkJar(String sdkVersion, Path destJar) throws IOException {
        String resource = BUNDLE_PREFIX + "maven/" + SDK_GROUP_PATH + "/" + sdkVersion
                + "/datasheet-sdk-" + sdkVersion + ".jar";
        if (copyClasspathResourceIfPresent(resource, destJar)) {
            return;
        }
        Path codeSourcePath = resolveCodeSourcePath(SitePlugin.class);
        if (codeSourcePath != null && Files.isRegularFile(codeSourcePath)
                && codeSourcePath.getFileName().toString().startsWith("datasheet-sdk-")) {
            Files.copy(codeSourcePath, destJar, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return;
        }
        if (codeSourcePath != null && Files.isDirectory(codeSourcePath)) {
            packageDirectoryAsJar(codeSourcePath, destJar, null);
            return;
        }
        // Last resort (e.g., shaded JAR without embedded maven/ entry): extract org/reldb/datasheet/sdk/ classes
        if (codeSourcePath != null && Files.isRegularFile(codeSourcePath)
                && codeSourcePath.getFileName().toString().endsWith(".jar")) {
            extractSdkSubpackageFromJar(codeSourcePath, destJar);
            return;
        }
        throw new IOException("Unable to locate datasheet-sdk classes to materialize " + destJar);
    }

    private void materializeSdkSourcesJar(String sdkVersion, Path destSourcesJar) throws IOException {
        String resource = BUNDLE_PREFIX + "maven/" + SDK_GROUP_PATH + "/" + sdkVersion
                + "/datasheet-sdk-" + sdkVersion + "-sources.jar";
        if (copyClasspathResourceIfPresent(resource, destSourcesJar)) {
            return;
        }
        Path srcDir = findRepoSdkSourceDir();
        if (srcDir != null) {
            packageDirectoryAsJar(srcDir, destSourcesJar, ".java");
        }
    }

    private void materializeJacksonJars(Path libDir) throws IOException {
        Set<String> copiedNames = new LinkedHashSet<>();

        // 1. Copy from bundled resources when running from a packaged JAR
        String libPrefix = BUNDLE_PREFIX + "lib/";
        Path engineSource = resolveCodeSourcePath(SdkBundleMaterializer.class);
        if (engineSource != null && Files.isRegularFile(engineSource)
                && engineSource.getFileName().toString().endsWith(".jar")) {
            try (JarFile jf = new JarFile(engineSource.toFile())) {
                Enumeration<JarEntry> entries = jf.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (!entry.isDirectory() && name.startsWith(libPrefix) && name.endsWith(".jar")) {
                        String base = Path.of(name).getFileName().toString();
                        try (InputStream in = jf.getInputStream(entry)) {
                            FileTreeSupport.writeBytesAtomically(libDir.resolve(base), in.readAllBytes());
                            copiedNames.add(base);
                        }
                    }
                }
            }
        } else if (engineSource != null && Files.isDirectory(engineSource)) {
            Path bundledLibDir = engineSource.resolve(libPrefix);
            if (Files.isDirectory(bundledLibDir)) {
                try (Stream<Path> stream = Files.list(bundledLibDir)) {
                    for (Path jar : stream.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(".jar")).toList()) {
                        String base = jar.getFileName().toString();
                        Files.copy(jar, libDir.resolve(base), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        copiedNames.add(base);
                    }
                }
            }
        }

        // 2. Fallback: copy direct Jackson dependency JARs from CodeSource (works in mvn test / IntelliJ Run)
        for (Class<?> anchor : List.of(JsonNode.class, JsonParser.class, JsonProperty.class, JavaTimeModule.class)) {
            Path jarPath = resolveCodeSourcePath(anchor);
            if (jarPath == null || !Files.isRegularFile(jarPath)) {
                continue;
            }
            String fileName = jarPath.getFileName().toString();
            if (fileName.startsWith("jackson-") && fileName.endsWith(".jar") && copiedNames.add(fileName)) {
                Files.copy(jarPath, libDir.resolve(fileName), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static void clearStaleJars(Path libDir) throws IOException {
        if (!Files.isDirectory(libDir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(libDir)) {
            for (Path p : stream.filter(Files::isRegularFile).filter(f -> f.toString().endsWith(".jar")).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static Path findRepoSdkSourceDir() {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        for (Path base : List.of(cwd, cwd.getParent() != null ? cwd.getParent() : cwd)) {
            Path candidate = base.resolve("sdk/src/main/java").normalize();
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static Path resolveCodeSourcePath(Class<?> cls) {
        try {
            CodeSource cs = cls.getProtectionDomain().getCodeSource();
            if (cs == null || cs.getLocation() == null) {
                return null;
            }
            URI uri = cs.getLocation().toURI();
            return Path.of(uri).toAbsolutePath().normalize();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static InputStream openClasspathResource(String resourcePath) {
        ClassLoader cl = SdkBundleMaterializer.class.getClassLoader();
        InputStream in = cl.getResourceAsStream(resourcePath);
        if (in != null) {
            return in;
        }
        URL url = Thread.currentThread().getContextClassLoader() != null
                ? Thread.currentThread().getContextClassLoader().getResource(resourcePath)
                : null;
        if (url != null) {
            try {
                return url.openStream();
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    private static boolean copyClasspathResourceIfPresent(String resourcePath, Path targetFile) throws IOException {
        try (InputStream in = openClasspathResource(resourcePath)) {
            if (in == null) {
                return false;
            }
            FileTreeSupport.writeBytesAtomically(targetFile, in.readAllBytes());
            return true;
        }
    }

    private static void packageDirectoryAsJar(Path rootDir, Path jarOut, String extensionFilter) throws IOException {
        Path parent = jarOut.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = parent != null ? parent.resolve("." + jarOut.getFileName() + ".tmp") : Files.createTempFile("sdk-", ".jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(temp));
             Stream<Path> walk = Files.walk(rootDir)) {
            List<Path> files = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> extensionFilter == null || p.getFileName().toString().endsWith(extensionFilter))
                    .sorted()
                    .toList();
            for (Path file : files) {
                String entryName = rootDir.relativize(file).toString().replace('\\', '/');
                jos.putNextEntry(new JarEntry(entryName));
                jos.write(Files.readAllBytes(file));
                jos.closeEntry();
            }
        }
        FileTreeSupport.moveAtomically(temp, jarOut);
    }

    private static void extractSdkSubpackageFromJar(Path sourceJar, Path jarOut) throws IOException {
        Path parent = jarOut.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = parent != null ? parent.resolve("." + jarOut.getFileName() + ".tmp") : Files.createTempFile("sdk-", ".jar");
        try (JarFile jf = new JarFile(sourceJar.toFile());
             JarOutputStream jos = new JarOutputStream(Files.newOutputStream(temp))) {
            Enumeration<JarEntry> entries = jf.entries();
            while (entries.hasMoreElements()) {
                JarEntry je = entries.nextElement();
                String name = je.getName();
                if (!je.isDirectory() && (name.startsWith("org/reldb/datasheet/sdk/")
                        || "META-INF/datasheet-sdk-version.properties".equals(name))) {
                    jos.putNextEntry(new JarEntry(name));
                    try (InputStream in = jf.getInputStream(je)) {
                        in.transferTo(jos);
                    }
                    jos.closeEntry();
                }
            }
        }
        FileTreeSupport.moveAtomically(temp, jarOut);
    }

    private static void writeIfChanged(Path target, String content) throws IOException {
        if (Files.isRegularFile(target)) {
            String existing = Files.readString(target, StandardCharsets.UTF_8);
            if (existing.equals(content)) {
                return;
            }
        }
        FileTreeSupport.writeStringAtomically(target, content);
    }

    private static String renderJavaSchemaStub(
            Map<String, List<String>> datasourceTables,
            Map<String, List<String>> formFields) {
        StringBuilder sb = new StringBuilder();
        sb.append("// AUTO-GENERATED by The Datasheet — do not edit manually.\n");
        sb.append("package org.reldb.datasheet.workspace.generated;\n\n");
        sb.append("/**\n");
        sb.append(" * Workspace identifier constants for datasources, tables, and forms.\n");
        sb.append(" */\n");
        sb.append("public final class WorkspaceSchema {\n\n");
        sb.append("    private WorkspaceSchema() {}\n\n");
        sb.append("    public static final class Datasources {\n");
        sb.append("        private Datasources() {}\n");
        Map<String, String> usedDsConst = new LinkedHashMap<>();
        for (String dsId : sortedKeys(datasourceTables)) {
            String constName = uniqueConst(usedDsConst, dsId);
            sb.append("        public static final String ").append(constName)
                    .append(" = \"").append(escapeJava(dsId)).append("\";\n");
        }
        sb.append("    }\n\n");

        sb.append("    public static final class Tables {\n");
        sb.append("        private Tables() {}\n");
        Map<String, String> usedTblConst = new LinkedHashMap<>();
        for (String dsId : sortedKeys(datasourceTables)) {
            List<String> tables = datasourceTables.getOrDefault(dsId, List.of());
            for (String table : tables) {
                String constName = uniqueConst(usedTblConst, dsId + "_" + table);
                sb.append("        public static final String ").append(constName)
                        .append(" = \"").append(escapeJava(table)).append("\";\n");
            }
        }
        sb.append("    }\n\n");

        sb.append("    public static final class Forms {\n");
        sb.append("        private Forms() {}\n");
        Map<String, String> usedFormConst = new LinkedHashMap<>();
        for (String formId : sortedKeys(formFields)) {
            String constName = uniqueConst(usedFormConst, formId);
            sb.append("        public static final String ").append(constName)
                    .append(" = \"").append(escapeJava(formId)).append("\";\n");
        }
        sb.append("    }\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String renderPythonSchemaStub(
            Map<String, List<String>> datasourceTables,
            Map<String, List<String>> formFields) {
        StringBuilder sb = new StringBuilder();
        sb.append("\"\"\"AUTO-GENERATED by The Datasheet — workspace identifier constants.\"\"\"\n\n");
        sb.append("DATASOURCES = {\n");
        for (String dsId : sortedKeys(datasourceTables)) {
            sb.append("    \"").append(escapeJava(dsId)).append("\": [");
            List<String> tables = datasourceTables.getOrDefault(dsId, List.of());
            for (int i = 0; i < tables.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append("\"").append(escapeJava(tables.get(i))).append("\"");
            }
            sb.append("],\n");
        }
        sb.append("}\n\n");
        sb.append("FORMS = {\n");
        for (String formId : sortedKeys(formFields)) {
            sb.append("    \"").append(escapeJava(formId)).append("\": [");
            List<String> fields = formFields.getOrDefault(formId, List.of());
            for (int i = 0; i < fields.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append("\"").append(escapeJava(fields.get(i))).append("\"");
            }
            sb.append("],\n");
        }
        sb.append("}\n");
        return sb.toString();
    }

    private static String renderJsSchemaDts(
            Map<String, List<String>> datasourceTables,
            Map<String, List<String>> formFields) {
        StringBuilder sb = new StringBuilder();
        sb.append("// AUTO-GENERATED by The Datasheet — workspace identifier types.\n");
        sb.append("export type WorkspaceDatasourceId = ");
        List<String> dsIds = sortedKeys(datasourceTables);
        sb.append(dsIds.isEmpty() ? "string" : String.join(" | ", dsIds.stream().map(id -> "\"" + escapeJava(id) + "\"").toList()));
        sb.append(";\n");
        sb.append("export type WorkspaceFormId = ");
        List<String> formIds = sortedKeys(formFields);
        sb.append(formIds.isEmpty() ? "string" : String.join(" | ", formIds.stream().map(id -> "\"" + escapeJava(id) + "\"").toList()));
        sb.append(";\n");
        return sb.toString();
    }

    private static List<String> sortedKeys(Map<String, ?> map) {
        List<String> keys = new ArrayList<>(map.keySet());
        keys.sort(String::compareToIgnoreCase);
        return keys;
    }

    private static String uniqueConst(Map<String, String> used, String raw) {
        String base = raw.replaceAll("[^A-Za-z0-9]+", "_")
                .replaceAll("^_+|_+$", "")
                .toUpperCase(Locale.ROOT);
        if (base.isEmpty() || !Character.isJavaIdentifierStart(base.charAt(0))) {
            base = "ID_" + base;
        }
        String candidate = base;
        int n = 2;
        while (used.containsKey(candidate)) {
            candidate = base + "_" + n++;
        }
        used.put(candidate, raw);
        return candidate;
    }

    private static String escapeJava(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }
}
