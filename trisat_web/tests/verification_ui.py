"""Run directly with Python and Playwright. No live requests or issued certificates."""

import hashlib
import os
from pathlib import Path
import unittest
from urllib.parse import urlsplit

from playwright.sync_api import expect, sync_playwright


STATIC = Path(__file__).resolve().parents[1] / "static"
# Hold requests even after cancellation to exercise stale response guards.
HARNESS = """
window.nativeFetch = window.fetch;
window.requests = [];
window.fetch = (url, opts = {}) => new Promise((resolve, reject) => {
  requests.push({url, opts, resolve, reject});
});
window.reply = (index, data, status) => requests[index].resolve(
  new Response(JSON.stringify(data), {status})
);
"""


def route_local(route):
    url = urlsplit(route.request.url)
    if url.hostname == "test.invalid":
        if url.path.startswith("/verify/assets/"):
            return route.fulfill(path=STATIC / Path(url.path).name)
        if url.path.startswith("/verify"):
            return route.fulfill(path=STATIC / "index.html")
    route.abort()


def record(code, status="VALID", lang="es"):
    return dict(csv_code=code, status=status, kind="SINGLE_POSITION",
                session_id="lab", latitude=30, longitude=40,
                pdf_url=f"/api/v1/certificates/{code}/pdf?lang={lang}",
                pdf_sha256=hashlib.sha256(b"ok").hexdigest())


class VerificationUI(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        engine = sync_playwright().start()
        cls.addClassCleanup(engine.stop)
        cls.browser = engine.chromium.launch(channel=os.getenv("BROWSER_CHANNEL"))
        cls.addClassCleanup(cls.browser.close)

    def setUp(self):
        self.page = p = self.browser.new_page(locale="es-ES")
        self.addCleanup(p.close)
        self.errors = []
        p.on("pageerror", lambda e: self.errors.append(str(e)))
        p.route("**/*", route_local)
        p.add_init_script(HARNESS)
        p.goto("https://test.invalid/verify")
        self.csv = p.locator("#csvInput")
        self.result = p.locator("#verifyResult")
        self.error = p.locator("#verifyError")
        self.status = p.locator("#dropStatus")
        self.link = p.locator("#downloadPdfLink")
        self.file = p.locator("#trajFileInput")

    def tearDown(self):
        self.assertEqual(self.errors, [])

    def lookup(self, code):
        self.csv.fill(code)
        self.csv.press("Enter")

    def reply(self, index, data, status=200):
        self.page.wait_for_function("i => requests.length > i", arg=index, timeout=3000)
        self.page.evaluate("args => reply(...args)", [index, data, status])

    def upload(self, name):
        self.file.set_input_files(dict(name=name, mimeType="text/plain", buffer=b"{}"))
        self.page.wait_for_function("requests.length > 0", timeout=3000)

    def assert_revoked(self):
        expect(self.result).to_be_visible()
        expect(self.csv).to_have_value("B")
        expect(self.page.locator("#statusBadge")).to_have_text("REVOCADO")
        expect(self.page.locator("#metaGrid dd").first).to_have_text("B")
        expect(self.link).to_have_attribute("href", record("B")["pdf_url"])
        expect(self.error).to_be_hidden()

    def test_reverse_success_and_late_error(self):
        self.lookup("A")
        self.lookup("C")
        self.lookup("B")
        self.reply(2, record("B", "REVOKED"))
        self.assert_revoked()
        self.reply(0, record("A"))
        self.reply(1, {"detail": "old"}, 404)
        self.assert_revoked()
        self.assertTrue(self.page.evaluate("requests[0].opts.signal.aborted"))

    def test_qr_language_and_edit(self):
        self.page.goto("https://test.invalid/verify/AA")
        self.page.select_option("#langSelect", "en")
        self.reply(1, record("AA", lang="en"))
        self.reply(0, record("AA"))
        expect(self.link).to_have_attribute("href", record("AA", lang="en")["pdf_url"])
        self.assertTrue(self.page.evaluate("requests[1].url.endsWith('?lang=en')"))
        self.csv.fill("different")
        expect(self.result).to_be_hidden()
        self.assertIsNone(self.link.get_attribute("href"))
        self.page.select_option("#langSelect", "fr")
        self.assertEqual(self.page.evaluate("requests.length"), 2)

    def test_edit_pending_and_mismatched_response(self):
        self.lookup("A")
        self.csv.fill("B")
        self.reply(0, record("A"))
        expect(self.result).to_be_hidden()
        self.lookup("B")
        self.reply(1, record("A"))
        expect(self.error).to_be_visible()
        expect(self.result).to_be_hidden()

    def test_network_http_and_retry(self):
        self.lookup("A")
        self.page.evaluate("requests[0].reject(new TypeError('offline'))")
        expect(self.error).to_contain_text("conexión")
        expect(self.result).to_be_hidden()
        self.lookup("A")
        self.reply(1, {"detail": "missing"}, 404)
        expect(self.error).to_contain_text("missing")
        self.lookup("B")
        self.reply(2, record("B", "REVOKED"))
        self.assert_revoked()

    def test_post_stays_separate_from_lookup(self):
        self.upload("sample.log")
        expect(self.page.locator("#demoBtn")).to_be_disabled()
        self.lookup("B")
        self.reply(1, record("B", "REVOKED"))
        self.reply(0, {"csv_code": "A"})
        expect(self.status).to_contain_text("CSV · A")
        self.assert_revoked()
        self.assertEqual(self.page.evaluate("requests.length"), 2)

    def test_upload_error_and_same_file_retry(self):
        self.upload("sample.json")
        self.page.evaluate("requests[0].reject(new TypeError('offline'))")
        expect(self.status).to_contain_text("antes de repetir")
        expect(self.file).to_be_enabled()
        self.assertEqual(self.page.evaluate("requests.length"), 1)
        self.upload("sample.json")
        self.reply(1, {"detail": "bad file"}, 422)
        expect(self.status).to_contain_text("bad file")
        self.assertTrue(self.page.evaluate("requests.every(r => r.url === '/api/v1/certify')"))

    def test_demo_receipt_and_failed_lookup(self):
        self.page.click("#demoBtn")
        self.reply(0, {"csv_code": "A"})
        self.reply(1, {}, 503)
        expect(self.csv).to_have_value("A")
        expect(self.error).to_contain_text("503")
        expect(self.status).to_contain_text("CSV · A")
        expect(self.page.locator("#demoBtn")).to_be_enabled()

    def test_pdf_read_cannot_cross_certificates(self):
        self.lookup("A")
        self.reply(0, record("A"))
        self.page.evaluate("""() => {
          const read = File.prototype.arrayBuffer;
          File.prototype.arrayBuffer = function () {
            return new Promise(resolve => window.finishRead = () => resolve(read.call(this)));
          };
        }""")
        pdf = self.page.locator("#pdfFileInput")
        pdf.set_input_files(dict(name="a.pdf", mimeType="application/pdf", buffer=b"ok"))
        self.lookup("B")
        self.reply(1, record("B", "REVOKED"))
        self.page.evaluate("finishRead()")
        self.assert_revoked()
        pdf.set_input_files(dict(name="b.pdf", mimeType="application/pdf", buffer=b"wrong"))
        self.page.evaluate("finishRead()")
        expect(self.page.locator("#fileHashResult")).to_have_class("alert alert-error")

    def test_browser_network_errors_and_trajectory_retry(self):
        p = self.page
        p.evaluate("() => { window.fetch = window.nativeFetch }")
        self.lookup("B")
        expect(self.error).to_contain_text("conexión")
        log = dict(name="retry.log", mimeType="text/plain", buffer=b"# test")
        self.file.set_input_files(log)
        expect(self.status).to_contain_text("antes de repetir")
        p.route("**/api/v1/certify-trajectory", lambda r: r.fulfill(json={"csv_code": "B"}))
        p.route("**/api/v1/verify/B?*", lambda r: r.fulfill(json=record("B", "REVOKED")))
        self.file.set_input_files(log)
        self.assert_revoked()
        expect(self.status).to_have_text("CSV · B")

    def test_marker_and_hash_do_not_survive_edit(self):
        p = self.page
        p.evaluate("""() => {
          window.markers = [];
          const layer = {addTo: () => layer, clearLayers: () => markers.length = 0};
          const map = {setView: () => map, invalidateSize: () => {}};
          window.L = {
            map: () => map, layerGroup: () => layer, tileLayer: () => layer, circle: () => layer,
            marker: point => ({bindPopup: () => ({addTo: () => markers.push(point)})})
          };
        }""")
        self.lookup("A")
        self.reply(0, record("A"))
        expect(self.result).to_be_visible()
        self.assertEqual(p.evaluate("markers"), [[30, 40]])
        p.locator("#pdfFileInput").set_input_files(dict(name="a.pdf", mimeType="application/pdf", buffer=b"ok"))
        expect(p.locator("#fileHashResult")).to_have_class("alert alert-ok")
        self.csv.fill("B")
        self.assertEqual(p.evaluate("markers"), [])
        self.assertEqual(p.locator("#pdfFileInput").input_value(), "")
        self.lookup("B")
        self.reply(1, dict(record("B", "REVOKED"), latitude=None))
        self.assert_revoked()
        expect(p.locator("#verifyMap")).to_be_hidden()
        expect(p.locator("#fileHashResult")).to_be_hidden()

    def test_malformed_demo_response_does_not_repeat_post(self):
        self.page.click("#demoBtn")
        self.page.evaluate("requests[0].resolve(new Response('invalid json'))")
        expect(self.status).to_contain_text("antes de repetir")
        expect(self.page.locator("#demoBtn")).to_be_enabled()
        self.assertEqual(self.page.evaluate("requests.length"), 1)

    def test_timeout_and_recovery(self):
        self.page.clock.install()
        self.page.evaluate("""() => {
          const hold = window.fetch;
          window.fetch = (url, opts) => {
            const response = hold(url, opts);
            const request = requests.at(-1);
            opts.signal.addEventListener("abort", () => request.reject(opts.signal.reason));
            return response;
          };
        }""")
        self.lookup("A")
        self.page.clock.fast_forward(31000)
        expect(self.error).to_be_visible()
        self.upload("sample.log")
        self.page.clock.fast_forward(121000)
        expect(self.status).to_contain_text("antes de repetir")
        expect(self.file).to_be_enabled()
        self.lookup("B")
        self.reply(2, record("B", "REVOKED"))
        self.assert_revoked()


if __name__ == "__main__":
    unittest.main()
