package org.reldb.datasheet.cell.sdk;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Package-private {@link ClassValue} cache of VBA-style handler methods for {@link FormCodeBehindPlugin}.
 */
final class FormCodeBehindHandlerCache {

    private static final ClassValue<Map<String, Method>> CACHE = new ClassValue<>() {
        @Override
        protected Map<String, Method> computeValue(Class<?> type) {
            Map<String, Method> map = new LinkedHashMap<>();
            for (Method m : type.getMethods()) {
                if (m.isSynthetic() || m.isBridge() || Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                if (m.getDeclaringClass() == FormCodeBehindPlugin.class) {
                    continue;
                }
                if (m.getParameterCount() != 1
                        || !FormEventRequest.class.isAssignableFrom(m.getParameterTypes()[0])
                        || !FormEventResponse.class.isAssignableFrom(m.getReturnType())) {
                    continue;
                }
                String lower = m.getName().toLowerCase(Locale.ROOT);
                if ("handleformevent".equals(lower) || "describeplugin".equals(lower) || "handletrigger".equals(lower)) {
                    continue;
                }
                map.putIfAbsent(lower, m);
            }
            return Map.copyOf(map);
        }
    };

    private FormCodeBehindHandlerCache() {
    }

    static Method find(Class<?> type, String candidateName) {
        if (candidateName == null) {
            return null;
        }
        return CACHE.get(type).get(candidateName.toLowerCase(Locale.ROOT));
    }
}
