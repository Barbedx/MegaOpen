// Where the logs come from. Each source: list() -> [{path, sha?, size}], read(file) -> Uint8Array.
//  - GitHub: the private megaopen-logs through the API with the user's read-only token (kept in
//    this browser's localStorage, sent only to api.github.com); blobs cached in IndexedDB by sha.
//    A token that may write is never kept: write() takes it as an argument (settingsui.js holds it
//    in a variable of the open tab).
//  - a folder: a checkout of the repository picked on this computer; nothing leaves it.
//  - dev: tools/webdiag_serve.py serving a checkout under ./logs/.

const API = "https://api.github.com";

export class GitHubSource {
    constructor(repo, token, branch = "") { this.repo = repo; this.token = token; this.branch = branch; this.kind = "github"; this.calls = 0; }
    async _get(url, accept = "application/vnd.github+json") {
        this.calls++;
        const r = await fetch(url, { headers: { Authorization: "Bearer " + this.token, Accept: accept, "X-GitHub-Api-Version": "2022-11-28" } });
        if (!r.ok) {
            const why = r.status === 401 ? "токен не прийнято" : r.status === 404 ? "репозиторій не знайдено або токен не має до нього доступу"
                : r.status === 403 ? "GitHub відмовив (ліміт запитів або права токена)" : "помилка GitHub";
            throw new Error(`${why} (HTTP ${r.status})`);
        }
        return r;
    }
    /**
     * Commits one file (the contents API): `sha` is the blob the edit started from, so a copy
     * changed meanwhile is refused, never overwritten. Returns {sha (the new blob), commit, url}.
     * `writeToken` is asked for at the commit and never stored: the token this source keeps
     * (localStorage) is the read-only one.
     */
    async write(path, text64, sha, message, writeToken) {
        if (!writeToken) throw new Error("для запису потрібен окремий токен із правом «Contents: Read and write»");
        if (!this.branch) await this.about();
        this.calls++;
        const r = await fetch(`${API}/repos/${this.repo}/contents/${path.split("/").map(encodeURIComponent).join("/")}`, {
            method: "PUT",
            headers: { Authorization: "Bearer " + writeToken, Accept: "application/vnd.github+json", "X-GitHub-Api-Version": "2022-11-28", "Content-Type": "application/json" },
            body: JSON.stringify({ message, content: text64, sha, branch: this.branch }),
        });
        if (!r.ok) {
            const why = r.status === 409 || r.status === 422 ? "файл на GitHub змінився, поки ти редагував: онови сторінку й повтори"
                : r.status === 403 || r.status === 404 ? "токен не має права запису (потрібно «Contents: Read and write» на цей репозиторій)"
                : r.status === 401 ? "токен не прийнято" : "GitHub не прийняв коміт";
            throw new Error(`${why} (HTTP ${r.status})`);
        }
        const j = await r.json();
        return { sha: j.content.sha, commit: j.commit.sha, url: j.commit.html_url };
    }
    /** {private, branch}: the page warns when the repository is public. */
    async about() {
        const j = await (await this._get(`${API}/repos/${this.repo}`)).json();
        if (!this.branch) this.branch = j.default_branch;
        return { private: !!j.private, branch: this.branch };
    }
    async _tree(sha, recursive) {
        return (await this._get(`${API}/repos/${this.repo}/git/trees/${sha}${recursive ? "?recursive=1" : ""}`)).json();
    }
    async list() {
        if (!this.branch) await this.about();
        const files = t => t.tree.filter(e => e.type === "blob").map(e => ({ path: e.path, sha: e.sha, size: e.size }));
        const all = await this._tree(this.branch, true);
        if (!all.truncated) return files(all);
        // too big for one answer: the devices' folders, then the newest boots and the head unit's runs
        const out = [];
        const root = await this._tree(this.branch, false);
        for (const dev of root.tree.filter(e => e.type === "tree" && /^(mo|hu)-/.test(e.path))) {
            if (dev.path.startsWith("hu-")) {
                for (const f of files(await this._tree(dev.sha, true))) out.push({ ...f, path: dev.path + "/" + f.path });
                continue;
            }
            const boots = (await this._tree(dev.sha, false)).tree.filter(e => e.type === "tree" && /^boot-\d+$/.test(e.path));
            boots.sort((a, b) => (a.path < b.path ? 1 : -1));
            for (const b of boots.slice(0, 40))
                for (const f of files(await this._tree(b.sha, true))) out.push({ ...f, path: `${dev.path}/${b.path}/${f.path}` });
        }
        return out;
    }
    async read(f) {
        const hit = await cacheGet(f.sha);
        if (hit) return hit;
        const r = await this._get(`${API}/repos/${this.repo}/git/blobs/${f.sha}`, "application/vnd.github.raw+json");
        const b = new Uint8Array(await r.arrayBuffer());
        cachePut(f.sha, b);
        return b;
    }
}

/** A folder picked with <input webkitdirectory> (FileList) — a megaopen-logs checkout or one device's folder. */
export class FilesSource {
    constructor(fileList) {
        this.kind = "folder";
        this.files = new Map();
        const all = [...fileList].map(f => ({ f, p: (f.webkitRelativePath || f.name).replace(/\\/g, "/") }))
            .filter(x => !/(^|\/)\.git\//.test(x.p));
        // the picked folder's own name is the first part: drop it unless it is a device's folder itself
        for (const x of all) {
            const parts = x.p.split("/");
            const p = /^(mo|hu)-/.test(parts[0]) ? x.p : parts.slice(1).join("/");
            this.files.set(p, x.f);
        }
    }
    async list() { return [...this.files].map(([path, f]) => ({ path, size: f.size })); }
    async read(f) { return new Uint8Array(await this.files.get(f.path).arrayBuffer()); }
}

/** tools/webdiag_serve.py: ./logs/_tree.json and the files under ./logs/. */
export class DevSource {
    constructor(base = "logs/") { this.base = base; this.kind = "dev"; }
    static async probe(base = "logs/") {
        try {
            const r = await fetch(base + "_tree.json", { cache: "no-store" });
            if (!r.ok || !(r.headers.get("content-type") || "").includes("json")) return null;
            const s = new DevSource(base);
            s._list = await r.json();
            return s;
        } catch (e) { return null; }
    }
    async list() { return this._list; }
    async read(f) {
        const r = await fetch(this.base + f.path.split("/").map(encodeURIComponent).join("/"));
        if (!r.ok) throw new Error(`${f.path}: HTTP ${r.status}`);
        return new Uint8Array(await r.arrayBuffer());
    }
}

// ---- the blob cache (IndexedDB): a blob's sha never changes, so it is read from GitHub once ----

let dbp = null;
function db() {
    if (dbp) return dbp;
    dbp = new Promise(res => {
        if (typeof indexedDB === "undefined") return res(null);
        const q = indexedDB.open("mo-diag", 1);
        q.onupgradeneeded = () => q.result.createObjectStore("blobs");
        q.onsuccess = () => res(q.result);
        q.onerror = () => res(null);
    });
    return dbp;
}
async function cacheGet(sha) {
    const d = await db();
    if (!d || !sha) return null;
    return new Promise(res => {
        const q = d.transaction("blobs").objectStore("blobs").get(sha);
        q.onsuccess = () => res(q.result ? new Uint8Array(q.result) : null);
        q.onerror = () => res(null);
    });
}
async function cachePut(sha, bytes) {
    const d = await db();
    if (!d || !sha) return;
    try { d.transaction("blobs", "readwrite").objectStore("blobs").put(bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength), sha); } catch (e) { /* full: read again next time */ }
}
/** Forgets everything this page keeps in the browser: the cached logs and the token. */
export async function forgetAll() {
    localStorage.removeItem("mo-diag-token");
    const d = await db();
    if (d) d.transaction("blobs", "readwrite").objectStore("blobs").clear();
}
