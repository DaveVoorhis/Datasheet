package org.reldb.datasheet.cell.engine.endpoint;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Matches request paths against REST path templates supporting both {@code :param} and {@code {param}} syntax.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class PathTemplateMatcher {

    public record MatchResult(Map<String, String> pathParams, int literalScore) {
    }

    public static Optional<MatchResult> match(String pathTemplate, String actualPath) {
        List<String> templateSegs = splitSegments(pathTemplate);
        List<String> actualSegs = splitSegments(actualPath);
        if (templateSegs.size() != actualSegs.size()) {
            return Optional.empty();
        }
        Map<String, String> params = new LinkedHashMap<>();
        int literalScore = 0;
        for (int i = 0; i < templateSegs.size(); i++) {
            String tSeg = templateSegs.get(i);
            String aSeg = actualSegs.get(i);
            String paramName = extractParamName(tSeg);
            if (paramName != null) {
                params.put(paramName, URLDecoder.decode(aSeg, StandardCharsets.UTF_8));
            } else if (tSeg.equals(aSeg)) {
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
