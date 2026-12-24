import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import field_report as fr

HEAD = "# TRISAT Android session log · started 2026-01-01 01:00:00 local (+01:00) · session 0 · format 2\n"


def session(body, closed=True):
    with tempfile.TemporaryDirectory() as d:
        p = Path(d) / "x.log"
        p.write_text("\ufeff" + HEAD + body + ("# session closed\n" if closed else ""), encoding="utf-8")
        return fr.Session(p, "Phone")


def line(sec, text):
    return f"2026-01-01T00:{sec // 60:02d}:{sec % 60:02d}.000Z {text}\n"


FIX = "[AUTH-PVT] FIX 10.1234567,20.1234567,99.00 · WN 1 · TOW 1s · 4 SVs E01,E02,E03,E04 · vs receiver: 5.0 m horizontal, +1.0 m vertical"


class FieldReportTest(unittest.TestCase):
    def test_page_subframes_are_counted_once_per_slot(self):
        s = session("".join(line(12 + 2 * i, f"[INAV] E05 GAL_E1 WT1 CRC OK {'00' * 29}") for i in range(15)))
        self.assertEqual(s.page_count, 15)
        self.assertEqual(sum(s.subframes.values()), 15)
        self.assertEqual(s.complete, 1)

    def test_gap_failed_tag_and_open_log_are_reported(self):
        s = session(line(0, "[OSNMA] TagFailed: x") + line(300, "[OSNMA] TagAuthenticated: y"), closed=False)
        text = " ".join(t for _, t in s.findings("en"))
        self.assertEqual(s.findings("en")[0][0], "critical")
        self.assertIn("5 min", text)
        self.assertIn("no closing line", text)
        self.assertNotIn("none failed", text)

    def test_report_has_no_coordinates(self):
        s = session(line(0, "[RAWX] PHONE WN 2400 TOW 1.0 · E01 sig 0 1.0 m 40.0 dB-Hz sigma 1.0 m") + line(1, FIX))
        page = fr.render("t", [s], fr.NOTES["en"], "en")
        self.assertNotIn("10.12", page)
        self.assertNotIn("20.12", page)
        self.assertEqual(s.figures("en")["diff_p50_m"], 5.0)

    def test_notes_are_not_overwritten(self):
        with tempfile.TemporaryDirectory() as d:
            log = Path(d) / "a.log"
            log.write_text(HEAD + line(0, FIX), encoding="utf-8")
            args = ["--name", "t", "--out", d, f"A={log}"]
            fr.main(args)
            notes = Path(d) / "t" / "notes.md"
            notes.write_text("- mine <b>", encoding="utf-8")
            fr.main(args)
            self.assertEqual(notes.read_text(encoding="utf-8"), "- mine <b>")
            self.assertIn("mine &lt;b&gt;", (Path(d) / "t" / "report.html").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
