(function () {
    var mode = "system";
    try {
        var stored = window.localStorage.getItem("datasheet.theme");
        if (stored === "light" || stored === "dark") {
            mode = stored;
        }
    } catch (_err) {
        // Ignore storage errors in restricted contexts
    }
    var resolved = mode;
    if (mode === "system") {
        var prefersLight = typeof window.matchMedia === "function"
            && window.matchMedia("(prefers-color-scheme: light)").matches;
        resolved = prefersLight ? "light" : "dark";
    }
    var root = document.documentElement;
    if (root) {
        root.dataset.themeMode = mode;
        root.dataset.theme = resolved;
    }
})();
