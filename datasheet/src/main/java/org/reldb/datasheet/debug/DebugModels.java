package org.reldb.datasheet.debug;

import java.util.List;
import java.util.Map;

/**
 * Unified language-agnostic debugger data transfer models shared across
 * Java (JDI), Python ({@code sys.settrace}), and JavaScript (V8 Inspector CDP).
 */
public final class DebugModels {

    private DebugModels() {
    }

    public record DebugBreakpoint(
            String id,
            String file,
            int line,
            boolean enabled,
            String condition,
            String logMessage,
            boolean verified) {

        public static String normalizeFile(String raw) {
            if (raw == null) {
                return "";
            }
            String s = raw.replace('\\', '/').trim();
            while (s.startsWith("/")) {
                s = s.substring(1);
            }
            return s;
        }

        public static String inferLanguage(String file) {
            String norm = normalizeFile(file).toLowerCase(java.util.Locale.ROOT);
            if (norm.startsWith("java/") || norm.endsWith(".java")) {
                return "java";
            }
            if (norm.startsWith("python/") || norm.endsWith(".py")) {
                return "python";
            }
            if (norm.startsWith("js/") || norm.endsWith(".js") || norm.endsWith(".cjs") || norm.endsWith(".mjs")) {
                return "js";
            }
            return null;
        }

        public DebugBreakpoint withVerified(boolean nextVerified) {
            return new DebugBreakpoint(id, file, line, enabled, condition, logMessage, nextVerified);
        }
    }

    public record DebugStackFrame(
            String frameId,
            String name,
            String file,
            int line,
            int column,
            boolean inWorkspace) {
    }

    public record DebugVariable(
            String name,
            String type,
            String value,
            long variablesReference) {
    }

    public record DebugPausedState(
            String runtime,
            String reason,
            String threadId,
            String hitBreakpointId,
            String file,
            int line,
            int column,
            List<DebugStackFrame> frames,
            List<DebugVariable> variables) {
    }

    public record DebugEvalResult(
            boolean ok,
            String value,
            String type,
            long variablesReference,
            String error) {

        public static DebugEvalResult success(String value, String type, long variablesReference) {
            return new DebugEvalResult(true, value, type, variablesReference, null);
        }

        public static DebugEvalResult failure(String error) {
            return new DebugEvalResult(false, null, null, 0L, error);
        }
    }

    public record DebugConsoleEvent(
            String runtime,
            String level,
            String message,
            String file,
            Integer line,
            long timestampMs) {
    }

    public record DebugSessionStatus(
            boolean supported,
            String unsupportedReason,
            boolean active,
            List<String> activeRuntimes,
            boolean paused,
            DebugPausedState pausedState,
            List<DebugBreakpoint> breakpoints,
            Map<String, String> runtimeErrors,
            boolean breakpointsMuted,
            boolean breakOnUncaughtExceptions) {
    }
}
