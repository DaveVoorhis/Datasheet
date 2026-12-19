package org.reldb.datasheet.cell.engine.endpoint;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.reldb.datasheet.cell.engine.util.UrlPathSupport;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Matches request paths against REST path templates supporting both {@code :param} and {@code {param}} syntax.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class PathTemplateMatcher {

    private static final int MAX_CACHE_SIZE = 1024;
    private static final Map<String, CompiledTemplate> TEMPLATE_CACHE = new ConcurrentHashMap<>();

    private record CompiledSegment(String literal, String paramName) {
    }

    private record CompiledTemplate(List<CompiledSegment> segments) {
    }

    public record MatchResult(Map<String, String> pathParams, int literalScore) {
    }

    private static CompiledTemplate compile(String pathTemplate) {
        String key = pathTemplate == null ? "" : pathTemplate.trim();
        CompiledTemplate cached = TEMPLATE_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        List<String> rawSegs = splitSegments(key);
        List<CompiledSegment> compiled = new ArrayList<>(rawSegs.size());
        for (String seg : rawSegs) {
            String param = extractParamName(seg);
            compiled.add(new CompiledSegment(param == null ? seg : null, param));
        }
        CompiledTemplate result = new CompiledTemplate(List.copyOf(compiled));
        if (TEMPLATE_CACHE.size() < MAX_CACHE_SIZE) {
            TEMPLATE_CACHE.put(key, result);
        }
        return result;
    }

    public static Optional<MatchResult> match(String pathTemplate, String actualPath) {
        List<CompiledSegment> templateSegs = compile(pathTemplate).segments();
        List<String> actualSegs = splitSegments(actualPath);
        if (templateSegs.size() != actualSegs.size()) {
            return Optional.empty();
        }
        Map<String, String> params = new LinkedHashMap<>();
        int literalScore = 0;
        for (int i = 0; i < templateSegs.size(); i++) {
            CompiledSegment tSeg = templateSegs.get(i);
            String aSeg = actualSegs.get(i);
            if (tSeg.paramName() != null) {
                params.put(tSeg.paramName(), UrlPathSupport.decodePathSegment(aSeg));
            } else if (tSeg.literal().equals(aSeg)) {
                literalScore++;
            } else {
                return Optional.empty();
            }
        }
        return Optional.of(new MatchResult(params, literalScore));
    }

    public static List<String> extractParamNames(String pathTemplate) {
        List<String> names = new ArrayList<>();
        for (String seg : splitSegments(pathTemplate)) {
            String param = extractParamName(seg);
            if (param != null) {
                names.add(param);
            }
        }
        return names;
    }

    /**
     * Converts {@code /quotes/:sku} to OpenAPI-compliant {@code /quotes/{sku}}.
     */
    public static String toOpenApiPath(String pathTemplate) {
        List<String> segs = splitSegments(pathTemplate);
        if (segs.isEmpty()) {
            return "/";
        }
        StringBuilder sb = new StringBuilder();
        for (String seg : segs) {
            sb.append('/');
            String param = extractParamName(seg);
            if (param != null) {
                sb.append('{').append(param).append('}');
            } else {
                sb.append(seg);
            }
        }
        return sb.toString();
    }

    private static String extractParamName(String segment) {
        if (segment.startsWith(":") && segment.length() > 1) {
            return segment.substring(1);
        }
        if (segment.startsWith("{") && segment.endsWith("}") && segment.length() > 2) {
            return segment.substring(1, segment.length() - 1);
        }
        return null;
    }

    private static List<String> splitSegments(String path) {
        if (path == null || path.isBlank() || "/".equals(path.trim())) {
            return List.of();
        }
        return Arrays.stream(path.trim().split("/"))
                .filter(s -> !s.isEmpty())
                .toList();
    }
}
