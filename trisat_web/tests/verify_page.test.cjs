// Runs the real static/app.js and i18n.js with a stub DOM and a fetch whose answers the test releases one by one.
// node --test trisat_web/tests/verify_page.test.cjs
"use strict";
const test = require("node:test");
const assert = require("node:assert");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");

const STATIC = path.join(__dirname, "..", "static");
const tick = () => new Promise((r) => setTimeout(r, 5));

function openPage({ pathname = "/verify", hash = "" } = {}) {
  const els = {};
  const pending = [];
  const make = (id) => {
    const classes = new Set(["hidden"]);
    return {
      id, listeners: {}, value: "", textContent: "", innerHTML: "", href: "", style: {}, children: [], clicked: 0,
      classList: {
        add: (...a) => a.forEach((x) => classes.add(x)),
        remove: (...a) => a.forEach((x) => classes.delete(x)),
        contains: (x) => classes.has(x),
        toggle: (x, on) => ((on === undefined ? !classes.has(x) : on) ? classes.add(x) : classes.delete(x))
      },
      addEventListener(type, f) { (this.listeners[type] = this.listeners[type] || []).push(f); },
      removeAttribute(a) { if (a === "href") this.href = ""; },
      setAttribute() {}, getAttribute: () => null, scrollIntoView() {}, closest: () => null,
      appendChild(c) { this.children.push(c); },
      click() { this.clicked += 1; }
    };
  };
  const el = (id) => (els[id] = els[id] || make(id));
  const created = [];
  const ctx = {
    console, clearTimeout,
    setTimeout: (f, ms) => { const timer = setTimeout(f, ms); timer.unref(); return timer; }, // never keep the test alive
    AbortController, URLSearchParams, Blob, crypto: globalThis.crypto,
    URL: { createObjectURL: () => "blob:test", revokeObjectURL() {} },
    FormData: class { append() {} },
    localStorage: { getItem: () => "en", setItem() {} },
    navigator: { language: "en" },
    location: { pathname, search: "", hash },
    matchMedia: () => ({ matches: false }),
    document: {
      getElementById: el,
      createElement: (tag) => { const e = make(tag); created.push(e); return e; },
      querySelectorAll: () => [],
      documentElement: { setAttribute() {}, getAttribute: () => "dark" }
    },
    // Ignores the abort signal on purpose: the worst case is a cancelled request that still answers
    fetch: (url, options = {}) => new Promise((resolve, reject) => pending.push({ url, options, resolve, reject }))
  };
  ctx.window = ctx;
  vm.createContext(ctx);
  for (const file of ["i18n.js", "app.js"]) vm.runInContext(fs.readFileSync(path.join(STATIC, file), "utf8"), ctx);
  const visible = (id) => !el(id).classList.contains("hidden");
  return {
    el, pending, created, visible,
    ask(code) { el("csvInput").value = code; el("verifyForm").listeners.submit[0]({ preventDefault() {} }); },
    edit(code) { el("csvInput").value = code; (el("csvInput").listeners.input || []).forEach((f) => f({})); },
    language(code) { el("langSelect").listeners.change[0]({ target: { value: code } }); },
    clickPdf() { let stopped = false; const p = el("downloadPdfLink").listeners.click[0]({ preventDefault() { stopped = true; } }); return p.then(() => stopped); }
  };
}

const answer = (body, status = 200) => ({ ok: status < 400, status, json: async () => body, blob: async () => new Blob(["%PDF"]) });
const record = (code, status, extra = {}) => ({
  csv_code: code, status, pdf_url: `/api/v1/certificates/${code}/pdf?lang=en`, latitude: 50.09, longitude: 14.42,
  kind: "SINGLE_POSITION", signature: { signed: true }, document_state: "issued", satellites: [], pdf_access: true, ...extra
});

function assertShowsB(page) {
  assert.match(page.el("metaGrid").innerHTML, /LAB-B/);
  assert.doesNotMatch(page.el("metaGrid").innerHTML, /LAB-A/);
  assert.match(page.el("statusBadge").textContent, /REVOKED/);
  assert.ok(page.visible("verifyResult"));
  assert.ok(!page.visible("downloadPdfLink"), "a revoked certificate offers no download");
  assert.ok(!page.visible("verifyError"));
}

test("F01: a late answer for A never replaces B, whatever it is", async () => {
  const late = {
    ok: (p) => p.resolve(answer(record("LAB-A", "VALID"))),
    notFound: (p) => p.resolve(answer({ detail: "not found" }, 404)),
    network: (p) => p.reject(new TypeError("network"))
  };
  for (const release of Object.values(late)) {
    const page = openPage();
    page.ask("LAB-A");
    page.ask("LAB-B");
    page.pending[1].resolve(answer(record("LAB-B", "REVOKED", { revoked_at_utc: "2026-12-21T10:00:00Z", revocation_reason: "test" })));
    await tick();
    assertShowsB(page);
    release(page.pending[0]);
    await tick();
    assertShowsB(page);
  }
});

test("F01: A answering first is not shown while B is the one asked for", async () => {
  const page = openPage();
  page.ask("LAB-A");
  page.ask("LAB-B");
  page.pending[0].resolve(answer(record("LAB-A", "VALID")));
  await tick();
  assert.ok(!page.visible("verifyResult"));
  assert.equal(page.el("downloadPdfLink").href, "");
  page.pending[1].resolve(answer(record("LAB-B", "REVOKED")));
  await tick();
  assertShowsB(page);
});

test("F01: a language change asks again for the current code and drops the older answer", async () => {
  const page = openPage();
  page.ask("LAB-A");
  page.pending[0].resolve(answer(record("LAB-A", "VALID")));
  await tick();
  page.language("es");
  assert.match(page.pending[1].url, /LAB-A\?lang=es/);
  page.ask("LAB-B");
  page.pending[2].resolve(answer(record("LAB-B", "REVOKED")));
  await tick();
  page.pending[1].resolve(answer(record("LAB-A", "VALID")));
  await tick();
  assert.match(page.el("metaGrid").innerHTML, /LAB-B/);
  assert.match(page.el("statusBadge").textContent, /REVOCADO/);
});

test("F01: editing the code clears the record that is no longer the one in the field", async () => {
  const page = openPage();
  page.ask("LAB-A");
  page.pending[0].resolve(answer(record("LAB-A", "VALID")));
  await tick();
  page.edit("lab-a ");
  assert.ok(page.visible("verifyResult"), "the same code keeps its record");
  page.edit("LAB-AB");
  assert.ok(!page.visible("verifyResult"));
  assert.equal(page.el("downloadPdfLink").href, "");
});

test("F03/F14: draft, demo and revoked are named, with the date and reason of a revocation", async () => {
  const page = openPage();
  const show = async (r) => {
    page.ask(r.csv_code);
    page.pending[page.pending.length - 1].resolve(answer(r));
    await tick();
    return page.el("statusBadge").textContent;
  };
  assert.match(await show(record("LAB-A", "VALID", { document_state: "draft", signature: { signed: false } })), /DRAFT.*NOT SIGNED/);
  assert.match(await show(record("LAB-A", "VALID")), /VALID/);
  assert.match(await show(record("LAB-A", "DEMO", { demo: true })), /DEMO/);
  await show(record("LAB-A", "REVOKED", { revoked_at_utc: "2026-12-21T10:00:00Z", revocation_reason: "Wrong session" }));
  assert.ok(page.visible("revocationNote"));
  assert.match(page.el("revocationNote").textContent, /2026-12-21T10:00:00Z.*Wrong session/);
});

test("F16: the QR token travels in a header, never in an address, and downloads the PDF", async () => {
  const page = openPage({ pathname: "/verify/LAB-A", hash: "#k=secret-token" });
  assert.equal(page.pending[0].options.headers["X-TRISAT-Access"], "secret-token");
  page.pending[0].resolve(answer(record("LAB-A", "VALID", { location_detail: "full", latitude: 50.087654, longitude: 14.421234 })));
  await tick();
  assert.match(page.el("metaGrid").innerHTML, /50\.087654, 14\.421234/);
  const done = page.clickPdf();
  await tick();
  const pdf = page.pending[1];
  assert.equal(pdf.options.headers["X-TRISAT-Access"], "secret-token");
  pdf.resolve(answer({}));
  assert.equal(await done, true);
  assert.equal(page.created.filter((e) => e.id === "a" && e.clicked === 1 && /LAB-A/.test(e.download)).length, 1);
  assert.ok(page.pending.every((p) => !p.url.includes("secret-token")));
  // Another code does not get this token
  page.ask("LAB-B");
  assert.equal(page.pending[2].options.headers["X-TRISAT-Access"], undefined);
});

test("F16: with the code alone the page says it is a reduced view and offers no download", async () => {
  const page = openPage({ pathname: "/verify/LAB-A" });
  page.pending[0].resolve(answer(record("LAB-A", "VALID", { pdf_access: false, location_detail: "reduced", access_token_rejected: false })));
  await tick();
  assert.ok(!page.visible("downloadPdfLink"));
  assert.ok(page.visible("accessNote"));
  assert.match(page.el("accessNote").textContent, /code only/);
});

test("F07: the stricter 300 s rule is on the page before anything is sent", () => {
  assert.match(fs.readFileSync(path.join(STATIC, "index.html"), "utf8"), /data-i18n="upload_rules"/);
  const ctx = {};
  ctx.window = ctx;
  vm.createContext(ctx);
  vm.runInContext(fs.readFileSync(path.join(STATIC, "i18n.js"), "utf8"), ctx);
  for (const lang of ["en", "es"]) assert.match(ctx.I18N[lang].upload_rules, /300 s/);
});
