package org.reldb.datasheet.sdk;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Package-private {@link ClassValue} cache of VBA-style handler methods for {@link ReportCodeBehindPlugin}.
 */
final class ReportCodeBehindHandlerCache {

    private static final ClassValue<Map<String, Method>> CACHE = new ClassValue<>() {
        @Override
        protected Map<String, Method> computeValue(Class<?> type) {
            Map<String, Method> map = new LinkedHashMap<>();
            for (Method m : type.getMethods()) {
                if (m.isSynthetic() || m.isBridge() || Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if (m.getDeclaringClass() == ReportCodeBehindPlugin.class) {
                    continue;
                }
                if (m.getParameterCount() != 1
                        || !ReportEventRequest.class.isAssignableFrom(m.getParameterTypes()[0])
                        || !ReportEventResponse.class.isAssignableFrom(m.getReturnType())) {
                    continue;
                }
                String lower = m.getName().toLowerCase(Locale.ROOT);
                if ("handlereportevent".equals(lower) || "describeplugin".equals(lower) || "handletrigger".equals(lower)) {
                    continue;
                }
                map.putIfAbsent(lower, m);
            }
            return Map.copyOf(map);
        }
    };

    private ReportCodeBehindHandlerCache() {
    }

    static Method find(Class<?> type, String candidateName) {
        if (candidateName == null) {
            return null;
        }
        return CACHE.get(type).get(candidateName.toLowerCase(Locale.ROOT));
    }
}
