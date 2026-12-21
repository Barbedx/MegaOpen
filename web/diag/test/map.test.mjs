import test from "node:test";
import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import fs from "node:fs";
import path from "node:path";
import { mercX, mercY, fit, tilesOf, TILE_URL } from "../js/map.js";
import { here } from "./helpers.mjs";

test("web mercator: the corners and a known tile", () => {
    assert.equal(mercX(-180), 0);
    assert.equal(mercX(180), 1);
    assert.ok(Math.abs(mercY(0) - 0.5) < 1e-12);
    assert.ok(Math.abs(mercY(85.0511287798) - 0) < 1e-9);
    // 50.4501 N 30.5234 E is in tile 12/2395/1381 (the slippy map formula, asinh(tan(lat)))
    assert.deepEqual([Math.floor(mercX(30.5234) * 4096), Math.floor(mercY(50.4501) * 4096)], [2395, 1381]);
});

test("the view that holds a track: whole-number zoom, tiles drawn at half to full size", () => {
    const x0 = mercX(30.50), x1 = mercX(30.60), y0 = mercY(50.48), y1 = mercY(50.42);
    const v = fit(x0, x1, y0, y1, 1000, 400);
    assert.ok(Number.isInteger(v.z) && v.z >= 0 && v.z <= 19);
    assert.ok(v.scale > 0.5 && v.scale <= 1);
    assert.ok(Math.abs(v.px - 256 * 2 ** v.z * v.scale) < 1e-6);
    // the bounds fit inside the margins
    assert.ok((x1 - x0) * v.px <= 1000 - 56 + 1e-6 && (y1 - y0) * v.px <= 400 - 56 + 1e-6);
    // one point: the closest zoom, never past 19
    assert.equal(fit(x0, x0, y0, y0, 800, 300).z, 19);
});

test("only the tiles of the screen, each once, none outside the world", () => {
    const v = fit(mercX(30.50), mercX(30.60), mercY(50.48), mercY(50.42), 1000, 400);
    const list = tilesOf(v, 1000, 400);
    const size = 256 * v.scale;
    assert.ok(list.length >= (1000 / size) * (400 / size) && list.length <= (1000 / size + 2) * (400 / size + 2));
    assert.equal(new Set(list.map(t => `${t.x}/${t.y}`)).size, list.length);
    for (const t of list) {
        assert.equal(t.z, v.z);
        assert.ok(t.sx > -size && t.sx < 1000 && t.sy > -size && t.sy < 400, "on screen");
        assert.ok(t.x >= 0 && t.y >= 0 && t.x < 2 ** v.z && t.y < 2 ** v.z);
    }
    const world = tilesOf({ z: 0, scale: 1, px: 256, cx: 0.5, cy: 0.5 }, 1000, 600);
    assert.deepEqual(world.map(t => [t.x, t.y]), [[0, 0]]);
});

test("the tile address is OpenStreetMap's own, and the page lets it through with a Referer", () => {
    assert.equal(TILE_URL, "https://tile.openstreetmap.org/{z}/{x}/{y}.png");
    const html = fs.readFileSync(path.join(here, "..", "index.html"), "utf8");
    assert.match(html, /img-src 'self' data: https:\/\/tile\.openstreetmap\.org;/);
    assert.match(html, /name="referrer" content="strict-origin-when-cross-origin"/);
    assert.doesNotMatch(html, /no-referrer/);
});

test("what would be deployed: the page's files only, and the check refuses the rest", t => {
    const tool = path.join(here, "..", "..", "..", "tools", "webdiag_deploy.py");
    const s = spawnSync("py", ["-3", tool, "--selftest"], { encoding: "utf8" });
    if (s.error) return t.skip("no Python launcher here");
    const out = fs.mkdtempSync(path.join(fs.realpathSync(process.env.TEMP || "/tmp"), "webdiag-stage-"));
    t.after(() => fs.rmSync(out, { recursive: true, force: true }));
    const r = spawnSync("py", ["-3", tool, "--out", out], { encoding: "utf8" });
    assert.ifError(r.error);
    assert.equal(r.status, 0, r.stdout + r.stderr);
    assert.match(r.stdout, /nothing sent/);
    const files = fs.readdirSync(out, { recursive: true }).filter(f => fs.statSync(path.join(out, f)).isFile()).map(f => f.replace(/\\/g, "/")).sort();
    assert.deepEqual(files.filter(f => !/^(js\/[a-z]+\.js|css\/app\.css|data\/(signals|ddt|health-rules)\.json|index\.html|_headers)$/.test(f)), []);
    assert.ok(files.includes("data/health-rules.json"));
    // every module the page imports is in it
    for (const f of fs.readdirSync(path.join(here, "..", "js"))) assert.ok(files.includes("js/" + f), f + " is staged");
    const headers = fs.readFileSync(path.join(out, "_headers"), "utf8");
    assert.match(headers, /Referrer-Policy: strict-origin-when-cross-origin/);
    assert.match(headers, /^\/\*\n {2}Content-Security-Policy: default-src 'self'; connect-src 'self' https:\/\/api\.github\.com; /);
    assert.match(headers, /frame-ancestors 'none'/);
    // the page's own CSP (the meta tag) allows nothing the header does not
    const meta = /http-equiv="Content-Security-Policy" content="([^"]+)"/.exec(fs.readFileSync(path.join(out, "index.html"), "utf8"))[1];
    for (const part of meta.split(";").map(x => x.trim()).filter(Boolean)) assert.ok(headers.includes(part), part);
    assert.equal(s.status, 0, s.stdout);
    assert.equal((s.stdout.match(/^ok /gm) || []).length, 11);
    assert.match(s.stdout, /js\/app\.js: loads js\/ghost\.js, which does not go/);
    assert.match(s.stdout, /index\.html: loads js\/late\.js, which does not go/);
    assert.match(s.stdout, /js\/model\.js: loads data\/extra\.json, which does not go/);
    assert.match(s.stdout, /_headers: no Content-Security-Policy/);
});
