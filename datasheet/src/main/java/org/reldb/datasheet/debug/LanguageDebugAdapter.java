package org.reldb.datasheet.debug;

import java.util.List;

/**
 * Common runtime adapter contract implemented by Java (JDI), Python ({@code sys.settrace}),
 * and JavaScript (V8 Inspector CDP).
 */
public interface LanguageDebugAdapter {

    interface DebugEventListener {
        void onPaused(DebugModels.DebugPausedState state);

        void onResumed(String runtime);

        void onConsole(DebugModels.DebugConsoleEvent event);

        void onBreakpointsChanged(String runtime, List<DebugModels.DebugBreakpoint> updated);

        void onSessionStopped(String runtime, String reason);
    }

    String runtime();

    void start() throws Exception;

    void stop();

    boolean isRunning();

    boolean isPaused();

    DebugModels.DebugPausedState currentPausedState();

    List<DebugModels.DebugBreakpoint> syncBreakpoints(List<DebugModels.DebugBreakpoint> breakpoints);

    void onWorkspaceReloaded();

    void command(String action, String threadId) throws Exception;

    List<DebugModels.DebugVariable> getVariables(String frameId, long variablesReference) throws Exception;

    DebugModels.DebugEvalResult evaluate(String frameId, String expression) throws Exception;

    default void runToCursor(String file, int line, String threadId) throws Exception {
        throw new UnsupportedOperationException("runToCursor not supported by " + runtime());
    }

    default void setBreakOnUncaughtExceptions(boolean enabled) throws Exception {
    }
}
