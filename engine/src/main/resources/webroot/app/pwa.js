const STANDALONE_QUERIES = [
    "(display-mode: standalone)",
    "(display-mode: minimal-ui)",
    "(display-mode: fullscreen)"
];

let installGuideModalEl = null;
let installGuideAppNameEl = null;
let installGuideStepsEl = null;

/**
 * Returns true when running inside an installed standalone/PWA window.
 * @returns {boolean}
 */
export function isStandaloneDisplayMode() {
    try {
        if (typeof window.navigator !== "undefined" && window.navigator.standalone === true) {
            return true;
        }
        if (typeof window.matchMedia === "function") {
            return STANDALONE_QUERIES.some((q) => window.matchMedia(q).matches);
        }
    } catch {
        // Ignore restricted environment checks
    }
    return false;
}

function isAppleSafariBrowser() {
    if (typeof navigator === "undefined") return false;
    const ua = navigator.userAgent || "";
    const isSafariEngine = /Safari/i.test(ua)
        && !/Chrome|Chromium|CriOS|Edg|EdgiOS|EdgA|FxiOS|Firefox|OPR|Opera|Android/i.test(ua);
    if (!isSafariEngine) return false;
    const platform = navigator.platform || "";
    return /Macintosh|Mac OS X|iPhone|iPad|iPod/i.test(ua)
        || (Number(navigator.maxTouchPoints) > 1 && /MacIntel/i.test(platform));
}

function isAppleMobileBrowser() {
    if (typeof navigator === "undefined") return false;
    const ua = navigator.userAgent || "";
    const platform = navigator.platform || "";
    return /iPhone|iPad|iPod/i.test(ua)
        || (Number(navigator.maxTouchPoints) > 1 && /MacIntel/i.test(platform));
}

function escapeHtml(raw) {
    return String(raw ?? "")
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;");
}

function closeInstallGuideModal() {
    installGuideModalEl?.classList.add("hidden");
}

function openInstallGuideModal(appName) {
    const label = appName || "this app";
    if (!installGuideModalEl) {
        const modal = document.createElement("div");
        modal.id = "pwa-install-guide-modal";
        modal.className = "modal hidden";
        modal.setAttribute("role", "dialog");
        modal.setAttribute("aria-modal", "true");
        modal.setAttribute("aria-labelledby", "pwa-install-guide-title");
        modal.innerHTML = `
            <div class="modal-card modal-card-sm">
                <div class="modal-header">
                    <h3 id="pwa-install-guide-title">Install Browser App</h3>
                    <button id="pwa-install-guide-close" class="btn btn-secondary" type="button">Close</button>
                </div>
                <div class="modal-form modal-scroll">
                    <p id="pwa-install-guide-intro" class="form-hint"></p>
                    <ol id="pwa-install-guide-steps" class="pwa-install-guide-list"></ol>
                </div>
                <div class="modal-footer">
                    <span class="form-hint">Runs in its own app window once added.</span>
                    <button id="pwa-install-guide-ok" class="btn btn-primary" type="button">Got it</button>
                </div>
            </div>
        `;
        document.body.appendChild(modal);
        installGuideModalEl = modal;
        installGuideAppNameEl = modal.querySelector("#pwa-install-guide-intro");
        installGuideStepsEl = modal.querySelector("#pwa-install-guide-steps");
        modal.querySelector("#pwa-install-guide-close")?.addEventListener("click", closeInstallGuideModal);
        modal.querySelector("#pwa-install-guide-ok")?.addEventListener("click", closeInstallGuideModal);
        modal.addEventListener("click", (e) => {
            if (e.target === modal) {
                closeInstallGuideModal();
            }
        });
        window.addEventListener("keydown", (e) => {
            if (e.key === "Escape" && installGuideModalEl && !installGuideModalEl.classList.contains("hidden")) {
                closeInstallGuideModal();
            }
        });
    }

    if (installGuideAppNameEl) {
        installGuideAppNameEl.textContent = `Add ${label} to your device or Dock directly from Safari:`;
    }
    if (installGuideStepsEl) {
        const steps = isAppleMobileBrowser()
            ? [
                "Tap the Share button in Safari's toolbar.",
                "Scroll down and tap \"Add to Home Screen\".",
                `Confirm the name (${label}) and tap Add.`
            ]
            : [
                "Open Safari's File menu (or click the Share button in the address bar).",
                "Choose \"Add to Dock…\".",
                `Confirm the name (${label}) and click Add.`
            ];
        installGuideStepsEl.innerHTML = steps.map((s) => `<li>${escapeHtml(s)}</li>`).join("");
    }
    installGuideModalEl.classList.remove("hidden");
}

/**
 * Coordinates Service Worker registration, installability prompt handling, and
 * standalone display-mode detection for a Datasheet SPA shell.
 */
export function initPwaController({
    swUrl = null,
    swScope = "/",
    installBtn = null,
    appName = "Datasheet",
    onInstalled = null,
    onStatus = null
} = {}) {
    let currentAppName = appName;
    let registration = null;
    let deferredPrompt = null;
    let installedInSession = false;
    let installed = isStandaloneDisplayMode();
    let registeredKey = "";
    const safariManual = isAppleSafariBrowser();

    function syncDisplayMode() {
        const standalone = isStandaloneDisplayMode();
        installed = installedInSession || standalone;
        const root = document.documentElement;
        if (root) {
            root.dataset.displayMode = standalone ? "standalone" : "browser";
            root.classList.toggle("is-pwa-standalone", standalone);
        }
        syncInstallButton();
    }

    function syncInstallButton() {
        if (!installBtn) return;
        if (installed) {
            installBtn.classList.add("hidden");
            delete installBtn.dataset.pwaInstallMode;
            return;
        }
        if (deferredPrompt) {
            installBtn.classList.remove("hidden");
            installBtn.dataset.pwaInstallMode = "prompt";
            installBtn.title = `Install ${currentAppName} as a standalone browser app`;
            return;
        }
        if (safariManual) {
            installBtn.classList.remove("hidden");
            installBtn.dataset.pwaInstallMode = "manual";
            installBtn.title = `Add ${currentAppName} to your Dock or Home Screen`;
            return;
        }
        installBtn.classList.add("hidden");
        delete installBtn.dataset.pwaInstallMode;
    }

    async function registerServiceWorker(targetSwUrl, targetSwScope = "/") {
        if (!targetSwUrl || typeof navigator === "undefined" || !("serviceWorker" in navigator) || !window.isSecureContext) {
            return null;
        }
        const key = `${targetSwUrl}::${targetSwScope || "/"}`;
        if (registration && registeredKey === key) {
            return registration;
        }
        try {
            const reg = await navigator.serviceWorker.register(targetSwUrl, {
                scope: targetSwScope || "/"
            });
            registration = reg;
            registeredKey = key;
            return reg;
        } catch {
            // Silently ignore SW registration errors in restricted or unsupported contexts
            return null;
        }
    }

    async function promptInstall() {
        if (deferredPrompt && typeof deferredPrompt.prompt === "function") {
            const promptEvent = deferredPrompt;
            let outcome = "dismissed";
            try {
                const promptResult = await promptEvent.prompt();
                const choice = promptEvent.userChoice ? await promptEvent.userChoice : promptResult;
                if (choice && typeof choice.outcome === "string") {
                    outcome = choice.outcome;
                }
            } finally {
                deferredPrompt = null;
                syncInstallButton();
            }
            if (typeof onStatus === "function") {
                onStatus(outcome, currentAppName);
            }
            return { outcome };
        }
        if (safariManual) {
            openInstallGuideModal(currentAppName);
            return { outcome: "manual" };
        }
        return { outcome: "unavailable" };
    }

    window.addEventListener("beforeinstallprompt", (event) => {
        if (typeof event.preventDefault === "function") {
            event.preventDefault();
        }
        deferredPrompt = event;
        syncInstallButton();
    });

    window.addEventListener("appinstalled", () => {
        deferredPrompt = null;
        installedInSession = true;
        installed = true;
        closeInstallGuideModal();
        syncDisplayMode();
        if (typeof onInstalled === "function") {
            onInstalled(currentAppName);
        }
    });

    if (typeof window.matchMedia === "function") {
        for (const query of STANDALONE_QUERIES) {
            const mql = window.matchMedia(query);
            if (typeof mql.addEventListener === "function") {
                mql.addEventListener("change", syncDisplayMode);
            } else if (typeof mql.addListener === "function") {
                mql.addListener(syncDisplayMode);
            }
        }
    }

    installBtn?.addEventListener("click", () => {
        void promptInstall();
    });

    syncDisplayMode();
    if (swUrl) {
        void registerServiceWorker(swUrl, swScope);
    }

    return {
        getRegistration: () => registration,
        isInstalled: () => installed,
        canPromptInstall: () => Boolean(deferredPrompt),
        promptInstall,
        registerServiceWorker,
        setAppName: (nextName) => {
            if (nextName && String(nextName).trim()) {
                currentAppName = String(nextName).trim();
                syncInstallButton();
            }
        }
    };
}
