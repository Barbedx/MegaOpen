import test from "node:test";
import assert from "node:assert/strict";
import { APP_SCHEMA, FILES, fieldsOf, get, set, validate, checkField, parseInput, showInput, diff, show, fieldAt,
         commitMessage, encode, base64, colorHex, colorInt, leaves } from "../js/settings.js";
import { GitHubSource } from "../js/source.js";
import { inventory } from "../js/model.js";

// a made-up file of the shape Companion writes (settings/SettingsFile.kt, version 3)
const FILE = () => ({
    v: 3, voiceOn: true, autostart: true, voiceLang: "uk", volume: 100, others: true, pre: false, notify: true, window: true,
    off: [], phrases: { drive_handbrake: "зніми ручник" }, repeat: { drive_handbrake: 15 },
    car: { paint: -1249809, finish: "PEARL", rims: -4276028, head: "WARM", position: "COLD", autoPip: false, demo: false, body: "cc",
           doorWhen: "always", doorSize: 70, doorCarOnly: true, doorOpacity: 100, pageOpacity: 70, plate: null, slotCar: true, road: "B", dev: false },
    gfx: { v: 1, preset: "auto", scene: "auto", backend: "vulkan", over: {}, small: "eco" },
    itpms: { watchPct: 0.35, lowPct: 0.7, learnKm: 5 }, overview: ["dynamics", "tyres"], future: { kept: 1 },
});
const f = path => fieldsOf(APP_SCHEMA).find(x => x.path === path);

test("the file Companion writes passes, and every key of it has a row", () => {
    assert.deepEqual(validate(FILE()), []);
    const known = new Set(fieldsOf(APP_SCHEMA).map(x => x.path));
    const paths = leaves(FILE()).map(r => r[0]).filter(p => p !== "v" && !p.startsWith("future") && p !== "gfx.v");
    for (const p of paths) assert.ok(known.has(p) || fieldAt(p), p + " has a field");
    assert.equal(new Set(fieldsOf(APP_SCHEMA).map(x => x.path)).size, fieldsOf(APP_SCHEMA).length);
    assert.deepEqual(FILES.filter(x => x.editable).map(x => x.name), ["app.json"]);
});

test("types and limits, as the app reads them: a wrong type is refused, not written", () => {
    const bad = (path, v) => { const o = FILE(); set(o, path, v); return validate(o).map(e => e.path); };
    assert.deepEqual(bad("volume", 101), ["volume"]);
    assert.deepEqual(bad("volume", -1), ["volume"]);
    assert.deepEqual(bad("volume", 50.5), ["volume"]);
    assert.deepEqual(bad("volume", "80"), ["volume"]);
    assert.deepEqual(bad("voiceOn", "true"), ["voiceOn"]);
    assert.deepEqual(bad("voiceLang", "de"), ["voiceLang"]);
    assert.deepEqual(bad("voiceLang", ""), []);                                 // the system's
    assert.deepEqual(bad("car.finish", "pearl"), ["car.finish"]);               // enum names are exact
    assert.deepEqual(bad("car.doorSize", 39), ["car.doorSize"]);
    assert.deepEqual(bad("car.doorWhen", "sometimes"), ["car.doorWhen"]);
    assert.deepEqual(bad("car.paint", 1.5), ["car.paint"]);
    assert.deepEqual(bad("car.plate", { text: "AA1234BB", country: "UA" }), []);
    assert.deepEqual(bad("car.plate", "AA1234BB"), ["car.plate"]);
    assert.deepEqual(bad("gfx.scene", "My Scene"), ["gfx.scene"]);
    assert.deepEqual(bad("repeat", { drive_handbrake: 601 }), ["repeat"]);
    assert.deepEqual(bad("repeat", { drive_handbrake: "15" }), ["repeat"]);
    assert.deepEqual(bad("phrases", { "bad key!": "x" }), ["phrases"]);
    assert.deepEqual(bad("off", ["fuel_low", "fuel_low"]), ["off"]);
    assert.deepEqual(bad("overview", ["trip", "nope"]), ["overview"]);
    assert.deepEqual(bad("itpms.learnKm", 4), ["itpms.learnKm"]);
    assert.deepEqual(bad("itpms.lowPct", 0.37), ["itpms.lowPct"]);              // under watch + 0.05
    assert.deepEqual(bad("car", "x").includes("car"), true);
    assert.deepEqual(validate([]), [{ path: "", msg: "файл має бути об'єктом JSON" }]);
    assert.equal(checkField(f("volume"), undefined), "");                       // a key left out keeps the app's value
});

test("typed text into values and back", () => {
    assert.deepEqual(parseInput(f("volume"), " 80 "), { value: 80 });
    assert.ok(parseInput(f("volume"), "80%").error);
    assert.ok(parseInput(f("volume"), "7,5").error);
    assert.deepEqual(parseInput(f("itpms.watchPct"), "0,4"), { value: 0.4 });
    assert.deepEqual(parseInput(f("off"), "fuel_low,  drive_no_lights ,"), { value: ["fuel_low", "drive_no_lights"] });
    assert.deepEqual(parseInput(f("off"), ""), { value: [] });
    assert.deepEqual(parseInput(f("phrases"), "a_b = перша фраза = так\n\nc =  \n"), { value: { a_b: "перша фраза = так" } });
    assert.deepEqual(parseInput(f("repeat"), "a = 15\nb=0"), { value: { a: 15, b: 0 } });
    assert.ok(parseInput(f("repeat"), "a = often").error);
    assert.ok(parseInput(f("repeat"), "no equals").error);
    assert.equal(showInput(f("repeat"), { a: 15, b: 0 }), "a = 15\nb = 0");
    assert.equal(showInput(f("off"), ["x", "y"]), "x, y");
    assert.deepEqual([colorHex(-1249809), colorInt("#ecedef"), colorInt(colorHex(-4276028))], ["#ecedef", -1249809, -4276028]);
});

test("was -> will be, leaf by leaf; unknown keys stay; the commit says what changed", () => {
    const a = FILE(), b = FILE();
    assert.deepEqual(diff(a, b), []);
    b.volume = 80; b.car.doorSize = 85; b.phrases.drive_no_lights = "Фари!"; delete b.repeat.drive_handbrake; b.car.paint = colorInt("#102030");
    const ch = diff(a, b);
    assert.deepEqual(ch.map(c => c.path), ["volume", "phrases.drive_no_lights", "repeat.drive_handbrake", "car.paint", "car.doorSize"]);
    assert.deepEqual(ch[1], { path: "phrases.drive_no_lights", from: undefined, to: "Фари!" });
    assert.equal(show(ch[3].to, fieldAt(ch[3].path)), "#102030");
    assert.equal(fieldAt("phrases.drive_no_lights").path, "phrases");
    const msg = commitMessage("mo-0000", "app.json", ch);
    assert.equal(msg.split("\n")[0], "mo-0000 config/app.json: 5 settings changed");
    assert.match(msg, /\nvolume: 100 -> 80\n/);
    assert.match(msg, /\nrepeat\.drive_handbrake: 15 -> \(немає\)\n/);
    assert.match(msg, /\ncar\.paint: #ecedef -> #102030\n/);
    assert.match(msg, /Edited on the diagnostic page/);
    assert.equal(commitMessage("mo-0000", "app.json", [ch[0]]).split("\n")[0], "mo-0000 config/app.json: volume: 100 -> 80");
    assert.ok(commitMessage("mo-0000", "app.json", [{ path: "phrases.x", from: "a".repeat(60), to: "b".repeat(60) }]).split("\n")[0].length <= 72);
    // the committed text: the same object back, the unknown key with it, a final newline
    const text = encode(b);
    assert.deepEqual(JSON.parse(text), b);
    assert.equal(JSON.parse(text).future.kept, 1);
    assert.ok(text.endsWith("}\n"));
    assert.equal(Buffer.from(base64(text), "base64").toString("utf8"), text);
    assert.equal(get(b, "car.doorSize"), 85);
});

test("a read-only file as rows", () => {
    assert.deepEqual(leaves({ v: 1, fw: "1.23.4", settings: { a: true, "ledR.color": "yellow" }, rows: [{ x: 1 }, { x: 2 }], list: [1, 2] }),
        [["v", "1"], ["fw", "1.23.4"], ["settings.a", "true"], ["settings.ledR.color", "yellow"], ["rows", "2 записів"], ["list", "[1,2]"]]);
});

test("the config files are found in the board's folder", () => {
    const inv = inventory(["mo-1/config/app.json", "mo-1/config/settings.json", "mo-1/config/car.json", "mo-1/config/other.json", "mo-1/boot-00001/can-000000.bin"]
        .map(path => ({ path, size: 1, sha: "s-" + path })));
    assert.deepEqual(Object.keys(inv.boards[0].config).sort(), ["app", "car", "settings"]);
    assert.equal(inv.boards[0].config.app.sha, "s-mo-1/config/app.json");
});

test("the commit: one PUT with the blob the edit started from; a changed copy is refused", async () => {
    const calls = [];
    const real = globalThis.fetch;
    let status = 200;
    globalThis.fetch = async (url, opt = {}) => {
        calls.push({ url, opt });
        if (url.endsWith("/repos/o/r")) return new Response(JSON.stringify({ private: true, default_branch: "main" }));
        return new Response(JSON.stringify(status === 200 ? { content: { sha: "newblob" }, commit: { sha: "c0ffee1234", html_url: "https://example.invalid/c" } } : { message: "no" }), { status });
    };
    try {
        const src = new GitHubSource("o/r", "tok");
        // the kept token only reads: without a write token nothing is sent
        await assert.rejects(src.write("mo-1/config/app.json", base64("{}\n"), "oldblob", "m"), /окремий токен/);
        assert.equal(calls.length, 0);
        const r = await src.write("mo-1/config/app.json", base64("{}\n"), "oldblob", "mo-1 config/app.json: volume: 100 -> 80\n", "wtok");
        assert.deepEqual(r, { sha: "newblob", commit: "c0ffee1234", url: "https://example.invalid/c" });
        const put = calls[1];
        assert.equal(put.url, "https://api.github.com/repos/o/r/contents/mo-1/config/app.json");
        assert.equal(put.opt.method, "PUT");
        assert.equal(put.opt.headers.Authorization, "Bearer wtok");
        assert.equal(calls[0].opt.headers.Authorization, "Bearer tok");          // the branch is asked with the read token
        assert.deepEqual(JSON.parse(put.opt.body), { message: "mo-1 config/app.json: volume: 100 -> 80\n", content: "e30K", sha: "oldblob", branch: "main" });
        status = 409;
        await assert.rejects(src.write("mo-1/config/app.json", "e30K", "oldblob", "m", "wtok"), /змінився/);
        status = 403;
        await assert.rejects(src.write("mo-1/config/app.json", "e30K", "oldblob", "m", "wtok"), /права запису/);
    } finally { globalThis.fetch = real; }
});

test("a token that may write is never stored: the page's code keeps only the read one", async () => {
    const fs = await import("node:fs"), path = await import("node:path"), { here } = await import("./helpers.mjs");
    const dir = path.join(here, "..", "js");
    const writes = [];
    for (const f of fs.readdirSync(dir)) {
        const text = fs.readFileSync(path.join(dir, f), "utf8");
        for (const m of text.matchAll(/(localStorage|sessionStorage)\.setItem\(([^,]+),/g)) writes.push(`${f}: ${m[1]} ${m[2].trim()}`);
        assert.doesNotMatch(text, /sessionStorage/, f);
    }
    // everything the page keeps: the repository's name, the read token, the map's background
    assert.deepEqual(writes.sort(), ['app.js: localStorage "mo-diag-repo"', 'app.js: localStorage "mo-diag-token"', "map.js: localStorage KEY"]);
    const ui = fs.readFileSync(path.join(dir, "settingsui.js"), "utf8");
    assert.doesNotMatch(ui, /localStorage/);
    assert.match(fs.readFileSync(path.join(here, "..", "index.html"), "utf8"), /id="saveToken" type="password"[^>]*autocomplete="off"/);
});
