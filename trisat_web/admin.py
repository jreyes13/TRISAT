"""Operator commands for the TRISAT certifier. Run them on the server, in this folder, with its TRISAT_DATA_DIR.

    python admin.py show CODE
    python admin.py revoke CODE --reason "Issued for the wrong session"
    python admin.py link CODE            access link (what the QR carries) for a certificate, also an older one

There is no HTTP endpoint for any of this on purpose: revoking needs access to the server. A revocation is final, is
shown with its date and reason on /verify, and stops the PDF downloads (audit F14).
"""

from __future__ import annotations

import argparse
import json
import secrets
import sys

import server


def _row(code: str):
    with server.get_db() as conn:
        row = conn.execute("SELECT * FROM certificates WHERE csv_code = ?", (code.strip().upper(),)).fetchone()
    if row is None:
        raise SystemExit(f"No certificate with code {code}.")
    return row


def show(code: str) -> str:
    row = _row(code)
    lines = [f"{row['csv_code']}  status {row['status']}  issued {row['issued_at_utc']}"]
    if row["status"] == "REVOKED":
        lines.append(f"revoked {row['revoked_at_utc'] or 'on an unrecorded date'}: {row['revocation_reason'] or '-'}")
    lines.append("access link: " + ("yes" if row["access_token"] else "none (issued before 2026-12-21)"))
    return "\n".join(lines)


def revoke(code: str, reason: str) -> str:
    row = _row(code)
    reason = " ".join(reason.split())
    if not reason:
        raise SystemExit("A reason is required; it is shown on /verify.")
    if server._is_demo(json.loads(row["evidence_json"]), row["session_id"]):
        raise SystemExit("A demo certifies nothing, so there is nothing to revoke.")
    with server.get_db() as conn:
        done = conn.execute(
            "UPDATE certificates SET status = 'REVOKED', revoked_at_utc = ?, revocation_reason = ? "
            "WHERE csv_code = ? AND status != 'REVOKED'",
            (server._utc_now(), reason, row["csv_code"]),
        ).rowcount
    if not done:
        raise SystemExit("Already revoked; the recorded date and reason are kept.\n" + show(code))
    return show(code)


def link(code: str) -> str:
    row = _row(code)
    with server.get_db() as conn:
        conn.execute(
            "UPDATE certificates SET access_token = ? WHERE csv_code = ? AND access_token IS NULL",
            (secrets.token_urlsafe(16), row["csv_code"]),
        )
    row = _row(code)
    root = (json.loads(row["evidence_json"]).get("verify_base_url") or "https://trisat.jreyes13.net/verify").rstrip("/")
    return server._access_url(f"{root}/{row['csv_code']}", row["access_token"])


def main(argv: list[str] | None = None) -> None:
    parser = argparse.ArgumentParser(description="TRISAT certifier operator commands")
    sub = parser.add_subparsers(dest="command", required=True)
    for name in ("show", "revoke", "link"):
        p = sub.add_parser(name)
        p.add_argument("code")
        if name == "revoke":
            p.add_argument("--reason", required=True)
    args = parser.parse_args(argv)
    print(revoke(args.code, args.reason) if args.command == "revoke" else globals()[args.command](args.code))


if __name__ == "__main__":
    main(sys.argv[1:])
