export function readStorage(key, fallback) {
    try {
        return window.localStorage.getItem(key) || fallback;
    } catch {
        return fallback;
    }
}

export function writeStorage(key, value) {
    try {
        window.localStorage.setItem(key, String(value));
    } catch {
        // Ignore storage errors in restricted contexts
    }
}

export function readStorageSet(key) {
    try {
        const raw = window.localStorage.getItem(key);
        if (!raw) return new Set();
        const parsed = JSON.parse(raw);
        return Array.isArray(parsed) ? new Set(parsed.map(String)) : new Set();
    } catch {
        return new Set();
    }
}

export function writeStorageSet(key, setVal) {
    try {
        window.localStorage.setItem(key, JSON.stringify(Array.from(setVal)));
    } catch {
        // Ignore storage errors in restricted contexts
    }
}

export function readStorageJson(key, fallback) {
    try {
        const raw = window.localStorage.getItem(key);
        if (!raw) return fallback;
        const parsed = JSON.parse(raw);
        return parsed === undefined ? fallback : parsed;
    } catch {
        return fallback;
    }
}

export function writeStorageJson(key, value) {
    try {
        window.localStorage.setItem(key, JSON.stringify(value));
    } catch {
        // Ignore storage errors in restricted contexts
    }
}
