export const THEME_STORAGE_KEY = "datasheet.theme";

function normalizeThemeMode(mode) {
    return mode === "light" || mode === "dark" ? mode : "system";
}

/**
 * Reads the current browser color-scheme preference.
 * @returns {"light" | "dark"}
 */
export function getSystemTheme() {
    if (typeof window.matchMedia === "function"
            && window.matchMedia("(prefers-color-scheme: light)").matches) {
        return "light";
    }
    return "dark";
}

/**
 * Reads the stored theme override from localStorage.
 * Returns "system" when no manual override is stored.
 * @returns {"system" | "light" | "dark"}
 */
export function readStoredThemeMode() {
    try {
        const stored = window.localStorage.getItem(THEME_STORAGE_KEY);
        return stored === "light" || stored === "dark" ? stored : "system";
    } catch {
        return "system";
    }
}

function writeStoredThemeMode(mode) {
    const normalized = normalizeThemeMode(mode);
    try {
        if (normalized === "system") {
            window.localStorage.removeItem(THEME_STORAGE_KEY);
        } else {
            window.localStorage.setItem(THEME_STORAGE_KEY, normalized);
        }
    } catch {
        // Ignore storage errors in restricted contexts
    }
}

/**
 * Resolves a preference mode ("system" | "light" | "dark") into an effective theme.
 * @param {string} mode
 * @returns {"light" | "dark"}
 */
export function resolveTheme(mode) {
    const normalized = normalizeThemeMode(mode);
    return normalized === "system" ? getSystemTheme() : normalized;
}

/**
 * Applies the preference mode and resolved theme attributes onto `<html>`.
 * @param {string} mode
 * @returns {{ mode: "system" | "light" | "dark", resolved: "light" | "dark", system: "light" | "dark" }}
 */
export function applyTheme(mode) {
    const normalized = normalizeThemeMode(mode);
    const system = getSystemTheme();
    const resolved = normalized === "system" ? system : normalized;
    const root = document.documentElement;
    if (root) {
        root.dataset.themeMode = normalized;
        root.dataset.theme = resolved;
    }
    const metaTheme = document.querySelector('meta[name="theme-color"]');
    if (metaTheme && metaTheme.dataset?.themeColorAuto === "true" && !metaTheme.dataset?.themeColorCustom) {
        metaTheme.setAttribute("content", resolved === "light" ? "#f8fafc" : "#0f172a");
    }
    return { mode: normalized, resolved, system };
}

/**
 * Initializes the theme toggle control, live browser prefers-color-scheme tracking,
 * and cross-tab localStorage synchronization.
 * @param {HTMLElement | null} [containerEl]
 */
export function initThemeController(containerEl = document.getElementById("theme-toggle")) {
    let mode = readStoredThemeMode();
    let lastApplied = { mode, resolved: resolveTheme(mode), system: getSystemTheme() };

    function syncUi() {
        lastApplied = applyTheme(mode);
        if (!containerEl) {
            return lastApplied;
        }
        containerEl.dataset.themeMode = lastApplied.mode;
        containerEl.dataset.resolvedTheme = lastApplied.resolved;

        const systemLabel = lastApplied.system === "light" ? "Light" : "Dark";
        const buttons = containerEl.querySelectorAll("[data-theme-choice]");
        buttons.forEach((btn) => {
            const choice = btn.dataset.themeChoice;
            const active = choice === lastApplied.mode;
            btn.classList.toggle("active", active);
            btn.setAttribute("aria-pressed", active ? "true" : "false");
            if (choice === "system") {
                const label = `Follow browser theme (currently ${systemLabel})`;
                btn.title = label;
                btn.setAttribute("aria-label", label);
            } else if (choice === "light") {
                btn.title = active
                    ? "Light mode override active (click Auto to follow browser)"
                    : "Switch to Light mode";
            } else if (choice === "dark") {
                btn.title = active
                    ? "Dark mode override active (click Auto to follow browser)"
                    : "Switch to Dark mode";
            }
        });
        return lastApplied;
    }

    function setMode(nextMode) {
        mode = normalizeThemeMode(nextMode);
        writeStoredThemeMode(mode);
        return syncUi();
    }

    if (containerEl) {
        containerEl.querySelectorAll("[data-theme-choice]").forEach((btn) => {
            btn.addEventListener("click", () => {
                setMode(btn.dataset.themeChoice || "system");
            });
        });
    }

    if (typeof window.matchMedia === "function") {
        const handleMediaChange = () => {
            syncUi();
        };
        for (const query of ["(prefers-color-scheme: light)", "(prefers-color-scheme: dark)"]) {
            const mql = window.matchMedia(query);
            if (typeof mql.addEventListener === "function") {
                mql.addEventListener("change", handleMediaChange);
            } else if (typeof mql.addListener === "function") {
                mql.addListener(handleMediaChange);
            }
        }
    }

    window.addEventListener("storage", (e) => {
        if (e.key === THEME_STORAGE_KEY || e.key === null) {
            mode = readStoredThemeMode();
            syncUi();
        }
    });

    syncUi();

    return {
        getMode: () => mode,
        getResolvedTheme: () => lastApplied.resolved,
        setMode,
        syncUi
    };
}
