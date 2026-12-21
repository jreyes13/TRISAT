(() => {
  const langSelect = document.getElementById("langSelect");
  const verifyForm = document.getElementById("verifyForm");
  const csvInput = document.getElementById("csvInput");
  const verifyResult = document.getElementById("verifyResult");
  const verifyError = document.getElementById("verifyError");
  const statusBadge = document.getElementById("statusBadge");
  const metaGrid = document.getElementById("metaGrid");
  const downloadPdfLink = document.getElementById("downloadPdfLink");
  const pdfFileInput = document.getElementById("pdfFileInput");
  const fileHashResult = document.getElementById("fileHashResult");
  const demoBtn = document.getElementById("demoBtn");
  const themeToggle = document.getElementById("themeToggle");
  const verifySkyplot = document.getElementById("verifySkyplot");
  const dropZone = document.getElementById("dropZone");
  const dropStatus = document.getElementById("dropStatus");
  const trajFileInput = document.getElementById("trajFileInput");
  const trajAlertBanner = document.getElementById("trajAlertBanner");
  const verifyProvenanceNote = document.getElementById("verifyProvenanceNote");

  let currentLang = "es";
  let currentRecord = null;
  let verifyMap = null;
  let verifyMapLayer = null;
  // Only the newest lookup may update the page: older responses are cancelled or ignored.
  let lookupSeq = 0;
  let lookupController = null;

  function esc(value) {
    return String(value ?? "")
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&#39;");
  }

  // How many green fixes had a satellite to spare for the residual test (none with four)
  function redundancyText(data) {
    const total = data.auth_fix_count;
    const unchecked = data.auth_fix_unchecked_count;
    if (total == null || unchecked == null) return "Not recorded (certificate issued before 2026-12-21)";
    return `${total - unchecked} of ${total} authenticated fixes cross-checked (5+ satellites); ${unchecked} with 4 satellites, no redundancy check`;
  }

  function tagAgeText(data) {
    if (data.auth_earlier_count == null) return "Not recorded (certificate issued before 2026-12-21)";
    const window = data.auth_window_s ?? 300;
    let text = `Green needs a tag within ${window} s for every satellite; ${data.auth_earlier_count} fix(es) used an ephemeris authenticated earlier (oldest tag ${Math.round(data.auth_earlier_max_age_s || 0)} s before), shown amber`;
    if (data.unauthenticated_count) text += `; ${data.unauthenticated_count} fix(es) used a satellite with no verified tag, shown red`;
    return text;
  }

  // Audit F13/F14: which file this record serves, when it was made and whether the stored copy still matches
  function variantText(data) {
    const v = data.pdf_variant;
    if (!v) return "-";
    const source = v.hash_source === "issued"
      ? "hash recorded when the file was made"
      : "older file: hash recorded at its first lookup after 2026-12-21";
    let text = `${(v.lang || "").toUpperCase()} · made ${v.created_at_utc} · ${source}`;
    if (v.stored_copy !== "MATCH") text += " · STORED COPY DOES NOT MATCH THE REGISTERED HASH";
    return text;
  }

  function issuedPdfText(data) {
    if (!data.issued_pdf_sha256) return "-";
    if (data.issued_pdf_stored) return "Stored on the server (one of the variants above)";
    return `Not stored on the server; a copy of the file issued on ${data.issued_at_utc} can still be checked: SHA-256 ${data.issued_pdf_sha256}`;
  }

  // Audit F11: same text as certifier._cno_floor_text
  function cnoFloorText(data) {
    if (data.cno_floors_dbhz == null) return "Not recorded (certificate issued before 2026-12-21)";
    const strong = data.strong_cno_dbhz ?? 35;
    const floors = data.cno_floors_dbhz || [];
    const parts = [`Floor ${floors.length ? floors.join("/") + " dB-Hz" : "not reported by the app"}`];
    if (data.cno_floor_per_fix_count) parts.push(`${data.weak_signal_fix_count || 0} fix(es) used signals below ${strong} dB-Hz, shown amber`);
    if (data.cno_floor_from_settings_count) {
      let t = `${data.cno_floor_from_settings_count} fix(es) from an older app: floor taken from its settings`;
      if (floors.length && Math.min(...floors) < strong) t += `; below ${strong} dB-Hz they are shown amber`;
      parts.push(t);
    }
    return parts.join("; ");
  }

  function statusText(record) {
    if (record.status === "DEMO" || record.demo) return t("status_demo");
    if (record.status !== "VALID") return t("status_revoked");
    if (record.signature && record.signature.signed === false) return t("status_unsigned");
    return t("status_valid");
  }

  function applyStatusBadge(record) {
    const isValid = record.status === "VALID" && !record.demo;
    const signed = !(record.signature && record.signature.signed === false);
    statusBadge.textContent = statusText(record);
    statusBadge.classList.toggle("revoked", record.status !== "VALID" && record.status !== "DEMO" && !record.demo);
    statusBadge.classList.toggle("demo", record.status === "DEMO" || !!record.demo || (isValid && !signed));
  }

  function applyTheme(theme) {
    const tTheme = theme === "light" ? "light" : "dark";
    document.documentElement.setAttribute("data-theme", tTheme);
    localStorage.setItem("trisat_theme", tTheme);
    if (themeToggle) {
      themeToggle.textContent = tTheme === "light" ? "🌙" : "☀️";
      themeToggle.setAttribute("aria-pressed", tTheme === "light" ? "true" : "false");
    }
  }

  const savedTheme = localStorage.getItem("trisat_theme");
  const systemLight = window.matchMedia && window.matchMedia("(prefers-color-scheme: light)").matches;
  applyTheme(savedTheme || (systemLight ? "light" : "dark"));
  if (themeToggle) {
    themeToggle.addEventListener("click", () => {
      const current = document.documentElement.getAttribute("data-theme") || "dark";
      applyTheme(current === "dark" ? "light" : "dark");
    });
  }

  function t(key) {
    return (window.I18N[currentLang] && window.I18N[currentLang][key]) || window.I18N.en[key] || key;
  }

  function applyLanguage(code) {
    currentLang = window.I18N[code] ? code : "en";
    localStorage.setItem("trisat_lang", currentLang);
    document.documentElement.lang = currentLang;
    langSelect.value = currentLang;

    document.querySelectorAll("[data-i18n]").forEach((el) => {
      el.textContent = t(el.getAttribute("data-i18n"));
    });
    document.querySelectorAll("[data-i18n-placeholder]").forEach((el) => {
      el.placeholder = t(el.getAttribute("data-i18n-placeholder"));
    });
    if (currentRecord) applyStatusBadge(currentRecord);
  }

  // Populate 24 EU languages
  window.EU_LANGUAGES.forEach((lang) => {
    const opt = document.createElement("option");
    opt.value = lang.code;
    opt.textContent = `${lang.code.toUpperCase()} — ${lang.name}`;
    langSelect.appendChild(opt);
  });

  const saved = localStorage.getItem("trisat_lang");
  const browserCode = (navigator.language || "es").slice(0, 2).toLowerCase();
  applyLanguage(saved || (window.I18N[browserCode] ? browserCode : "es"));

  function pdfLang() {
    return ["en", "es", "fr", "it", "cs"].includes(currentLang) ? currentLang : "en";
  }

  langSelect.addEventListener("change", (e) => {
    applyLanguage(e.target.value);
    if (currentRecord && currentRecord.csv_code) {
      lookupCsv(currentRecord.csv_code);
    }
  });

  async function lookupCsv(csv) {
    const seq = ++lookupSeq;
    if (lookupController) lookupController.abort();
    const controller = new AbortController();
    lookupController = controller;
    const isCurrent = () => seq === lookupSeq;

    // Nothing of the previous record may stay on screen while the new one loads.
    currentRecord = null;
    verifyError.classList.add("hidden");
    verifyResult.classList.add("hidden");
    fileHashResult.classList.add("hidden");
    pdfFileInput.value = "";
    downloadPdfLink.removeAttribute("href");

    let data;
    try {
      const res = await fetch(`/api/v1/verify/${encodeURIComponent(csv.trim())}?lang=${pdfLang()}`, {
        signal: controller.signal
      });
      if (!isCurrent()) return;
      if (!res.ok) {
        const err = await res.json().catch(() => ({ detail: "Not found" }));
        if (!isCurrent()) return;
        verifyError.textContent = err.detail || "Certificate not found";
        verifyError.classList.remove("hidden");
        return;
      }
      data = await res.json();
    } catch (e) {
      if (!isCurrent() || e.name === "AbortError") return;
      verifyError.textContent = t("lookup_network_error");
      verifyError.classList.remove("hidden");
      return;
    } finally {
      if (isCurrent()) lookupController = null;
    }
    if (!isCurrent()) return;
    // A response for another code than the one asked for is never shown.
    if (String(data.csv_code || "").toUpperCase() !== csv.trim().toUpperCase()) return;

    currentRecord = data;
    applyStatusBadge(data);
    downloadPdfLink.href = data.pdf_url;

    if (trajAlertBanner) trajAlertBanner.classList.add("hidden");
    if (verifyProvenanceNote) verifyProvenanceNote.classList.add("hidden");

    const isTrajectory = data.kind === "TRAJECTORY";
    if (isTrajectory) {
      const alerts = data.alerts || [];
      if (trajAlertBanner && (alerts.length > 0 || data.tags_failed > 0 || data.kroot_rejected > 0 || data.tesla_keys_rejected > 0)) {
        const details = alerts.slice(0, 6).map((a) => `${a.kind} ${a.prn || ""} ADKD=${a.adkd ?? "-"} @ ${a.utc} (${a.used_in_position ? "USED IN POSITION" : "not used in any position"})`).join(" · ");
        trajAlertBanner.textContent = (data.prominent_warning ? "WARNING: " : "Notice: ") + (details || `TagFailed=${data.tags_failed}, KrootRejected=${data.kroot_rejected}, TeslaKeyRejected=${data.tesla_keys_rejected}`);
        trajAlertBanner.classList.remove("hidden");
      }
      if (verifyProvenanceNote) {
        const ov = data.server_overrides > 0 ? ` Server overrode ${data.server_overrides} app fix class(es) after independent OSNMA verification.` : "";
        verifyProvenanceNote.textContent = t("note_trajectory") + ov;
        verifyProvenanceNote.classList.remove("hidden");
      }
    } else if (verifyProvenanceNote) {
      verifyProvenanceNote.textContent = data.demo || data.status === "DEMO" ? t("note_demo") : t("note_declared");
      verifyProvenanceNote.classList.remove("hidden");
    }

    const fields = isTrajectory
      ? [
          ["CSV", data.csv_code],
          ["Window (UTC)", `${data.start_utc} → ${data.end_utc} (${data.duration_s} s)`],
          ["Fix Times", `Auth ${data.auth_fix_s}s | Approx/Weak ${data.approx_fix_s}s | No fix ${data.no_fix_s}s`],
          ["First Auth Fix", data.first_auth_fix_after_s != null ? `${data.first_auth_fix_after_s}s after start` : "-"],
          ["Redundancy", redundancyText(data)],
          ["Tag Age", tagAgeText(data)],
          ["Signal Floor", cnoFloorText(data)],
          ["Galileo SVs Used", (data.authenticated_svs_used || []).join(", ") || "-"],
          ["DSM-KROOT", `Verified=${data.kroot_verified} (PKID ${data.kroot_pkid ?? "-"}; ${data.kroot_source_label || "assembled from broadcast pages"})`],
          ["OSNMA Events", `Tags OK=${data.tags_authenticated} | TagFailed=${data.tags_failed} | KrootRej=${data.kroot_rejected} | TeslaRej=${data.tesla_keys_rejected}`],
          ["App / Platform", `${data.platform || "-"} (v${data.app_version || "-"})`],
          ["Position Source", "Log coordinates; navigation data re-verified by the server"],
          ["Signature", data.signature_label || data.signature?.mode || "UNKNOWN"],
          ["PDF Variant", variantText(data)],
          ["Log SHA-256", data.log_sha256],
          ["PDF SHA-256", data.pdf_sha256],
          ["Issued PDF", issuedPdfText(data)]
        ]
      : [
          ["CSV", data.csv_code],
          ["Session ID", data.session_id],
          ["Issued At (UTC)", data.issued_at_utc],
          ["OS-NMA", `${data.osnma_status} (${data.auth_sv_count} SVs)`],
          ["Position", `${data.latitude}, ${data.longitude} (${data.altitude_m ?? "-"} m)`],
          ["GST (WN / TOW)", `${data.gst_wn} / ${data.gst_tow}`],
          ["Position Source", data.demo || data.status === "DEMO" ? "Demo sample data" : "Declared by the client (not re-verified)"],
          ["Signature", data.signature_label || data.signature?.mode || "UNKNOWN"],
          ["PDF Variant", variantText(data)],
          ["PDF SHA-256", data.pdf_sha256],
          ["Issued PDF", issuedPdfText(data)]
        ];

    metaGrid.innerHTML = fields
      .map(([k, v]) => `<div class="meta-item"><dt>${esc(k)}</dt><dd>${esc(v)}</dd></div>`)
      .join("");

    verifyResult.classList.remove("hidden");

    // Interactive Leaflet map
    if (window.L && typeof data.latitude === "number" && typeof data.longitude === "number") {
      const lat = data.latitude;
      const lon = data.longitude;
      if (!verifyMap) {
        verifyMap = L.map("verifyMap").setView([lat, lon], 16);
        L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", {
          maxZoom: 19,
          attribution: "&copy; OpenStreetMap contributors"
        }).addTo(verifyMap);
        verifyMapLayer = L.layerGroup().addTo(verifyMap);
      } else {
        verifyMapLayer.clearLayers();
      }

      if (isTrajectory) {
        const boundsPts = [];
        const rx = data.receiver_track || [];
        for (let i = 1; i < rx.length; i++) {
          if (rx[i].utc_s - rx[i - 1].utc_s <= 15) {
            L.polyline([[rx[i - 1].lat, rx[i - 1].lon], [rx[i].lat, rx[i].lon]], { color: "#3b82f6", weight: 3, opacity: 0.75 }).addTo(verifyMapLayer);
          }
        }
        const clsColor = { authenticated: "#10b981", approximate: "#f59e0b", "weak-geometry": "#f59e0b", ambiguous: "#f59e0b", "auth-earlier": "#f59e0b", inconsistent: "#ef4444", unauthenticated: "#ef4444" };
        const fixes = data.fixes || [];
        for (let i = 0; i < fixes.length; i++) {
          const f1 = fixes[i];
          boundsPts.push([f1.lat, f1.lon]);
          const col = clsColor[f1.cls] || "#94a3b8";
          if (i > 0) {
            const f0 = fixes[i - 1];
            if (f1.utc_s - f0.utc_s <= 15) {
              L.polyline([[f0.lat, f0.lon], [f1.lat, f1.lon]], { color: col, weight: 4 }).addTo(verifyMapLayer);
            } else {
              L.polyline([[f0.lat, f0.lon], [f1.lat, f1.lon]], { color: "#64748b", weight: 2, dashArray: "4 6", opacity: 0.7 }).addTo(verifyMapLayer);
            }
          }
        }
        if (fixes.length > 0) {
          L.circleMarker([fixes[0].lat, fixes[0].lon], { radius: 6, color: "#fff", fillColor: "#0f172a", fillOpacity: 1, weight: 2 }).bindPopup("Start").addTo(verifyMapLayer);
          const last = fixes[fixes.length - 1];
          L.circleMarker([last.lat, last.lon], { radius: 6, color: "#fff", fillColor: "#10b981", fillOpacity: 1, weight: 2 }).bindPopup("End").addTo(verifyMapLayer);
        }
        if (boundsPts.length > 1) verifyMap.fitBounds(boundsPts, { padding: [24, 24] });
        else verifyMap.setView([lat, lon], 16);
      } else {
        const errM = data.horizontal_error_m || Math.max(2.5, (data.hdop || 1.5) * 2.5);
        verifyMap.setView([lat, lon], 17);
        L.circle([lat, lon], {
          radius: errM,
          color: "#0284c7",
          fillColor: "#38bdf8",
          fillOpacity: 0.22,
          weight: 2
        }).addTo(verifyMapLayer);
        L.marker([lat, lon])
          .bindPopup(`<b>${esc(data.csv_code)}</b><br/>${lat.toFixed(6)}, ${lon.toFixed(6)}<br/>±${Number(errM).toFixed(1)} m (est.)`)
          .addTo(verifyMapLayer);
      }
      setTimeout(() => verifyMap.invalidateSize(), 80);
    }

    if (isTrajectory) {
      renderTrajectorySkyplot(data.sky_tracks || {}, data.authenticated_svs_used || []);
    } else {
      renderSkyplot(data.satellites || []);
    }
  }

  function renderTrajectorySkyplot(skyTracks, authSvsUsed) {
    if (!verifySkyplot) return;
    const cx = 150, cy = 150, r = 112;
    const parts = [
      `<circle cx="${cx}" cy="${cy}" r="${r}" fill="none" stroke="var(--border)" stroke-width="1.5"/>`,
      `<circle cx="${cx}" cy="${cy}" r="${(r * 2 / 3).toFixed(1)}" fill="none" stroke="var(--border)" stroke-dasharray="3 3"/>`,
      `<circle cx="${cx}" cy="${cy}" r="${(r / 3).toFixed(1)}" fill="none" stroke="var(--border)" stroke-dasharray="3 3"/>`,
      `<line x1="${cx - r}" y1="${cy}" x2="${cx + r}" y2="${cy}" stroke="var(--border)"/>`,
      `<line x1="${cx}" y1="${cy - r}" x2="${cx}" y2="${cy + r}" stroke="var(--border)"/>`,
      `<text x="${cx}" y="${cy - r - 8}" text-anchor="middle" fill="var(--muted)" font-size="11" font-weight="700">N</text>`,
      `<text x="${cx}" y="${cy + r + 16}" text-anchor="middle" fill="var(--muted)" font-size="11" font-weight="700">S</text>`,
      `<text x="${cx + r + 10}" y="${cy + 4}" text-anchor="start" fill="var(--muted)" font-size="11" font-weight="700">E</text>`,
      `<text x="${cx - r - 10}" y="${cy + 4}" text-anchor="end" fill="var(--muted)" font-size="11" font-weight="700">W</text>`,
    ];
    const usedSet = new Set(authSvsUsed);
    Object.entries(skyTracks).sort().forEach(([prn, pts]) => {
      if (!pts || pts.length === 0) return;
      const isUsed = usedSet.has(prn);
      const col = isUsed ? "var(--emerald)" : "var(--muted)";
      const coords = pts.map((pt) => {
        const el = Math.max(0, Math.min(90, Number(pt.el)));
        const az = Number(pt.az) * Math.PI / 180;
        const dist = r * (1 - el / 90);
        return [cx + dist * Math.sin(az), cy - dist * Math.cos(az)];
      });
      const dAttr = coords.map((p, i) => `${i === 0 ? "M" : "L"}${p[0].toFixed(1)},${p[1].toFixed(1)}`).join(" ");
      parts.push(`<path d="${dAttr}" fill="none" stroke="${col}" stroke-width="${isUsed ? 2.2 : 1.2}" opacity="${isUsed ? 0.95 : 0.6}"/>`);
      const last = coords[coords.length - 1];
      parts.push(`<circle cx="${last[0].toFixed(1)}" cy="${last[1].toFixed(1)}" r="${isUsed ? 5.5 : 3.5}" fill="${col}" stroke="#fff" stroke-width="1.2"/>`);
      parts.push(`<text x="${last[0].toFixed(1)}" y="${(last[1] - 8).toFixed(1)}" text-anchor="middle" fill="${isUsed ? "var(--heading)" : "var(--muted)"}" font-size="9.5" font-weight="700">${esc(prn)}</text>`);
    });
    verifySkyplot.innerHTML = parts.join("");
  }

  function renderSkyplot(satellites) {
    if (!verifySkyplot) return;
    const cx = 150, cy = 150, r = 112;
    const parts = [
      `<circle cx="${cx}" cy="${cy}" r="${r}" fill="none" stroke="var(--border)" stroke-width="1.5"/>`,
      `<circle cx="${cx}" cy="${cy}" r="${(r * 2 / 3).toFixed(1)}" fill="none" stroke="var(--border)" stroke-dasharray="3 3"/>`,
      `<circle cx="${cx}" cy="${cy}" r="${(r / 3).toFixed(1)}" fill="none" stroke="var(--border)" stroke-dasharray="3 3"/>`,
      `<line x1="${cx - r}" y1="${cy}" x2="${cx + r}" y2="${cy}" stroke="var(--border)"/>`,
      `<line x1="${cx}" y1="${cy - r}" x2="${cx}" y2="${cy + r}" stroke="var(--border)"/>`,
      `<text x="${cx}" y="${cy - r - 8}" text-anchor="middle" fill="var(--muted)" font-size="11" font-weight="700">N</text>`,
      `<text x="${cx}" y="${cy + r + 16}" text-anchor="middle" fill="var(--muted)" font-size="11" font-weight="700">S</text>`,
      `<text x="${cx + r + 10}" y="${cy + 4}" text-anchor="start" fill="var(--muted)" font-size="11" font-weight="700">E</text>`,
      `<text x="${cx - r - 10}" y="${cy + 4}" text-anchor="end" fill="var(--muted)" font-size="11" font-weight="700">W</text>`,
    ];
    const n = Math.max(1, satellites.length);
    satellites.slice(0, 12).forEach((sv, idx) => {
      const hasAngles = sv.elevation_deg != null && sv.azimuth_deg != null;
      const el = hasAngles ? Math.max(0, Math.min(90, Number(sv.elevation_deg) || 0)) : (38 + (idx % 3) * 14);
      const az = (hasAngles ? Number(sv.azimuth_deg) : (idx * (360 / n) + 25)) * Math.PI / 180;
      const dist = r * (1 - el / 90);
      const sx = cx + dist * Math.sin(az);
      const sy = cy - dist * Math.cos(az);
      const fill = sv.mac_verified ? "var(--emerald)" : "var(--muted)";
      const title = `${esc(sv.prn)}${hasAngles ? ` · El ${el.toFixed(0)}° Az ${((az * 180 / Math.PI) % 360).toFixed(0)}°` : ""}${sv.cn0_dbhz != null ? ` · ${esc(sv.cn0_dbhz)} dB-Hz` : ""}`;
      parts.push(`<g><title>${title}</title><circle cx="${sx.toFixed(1)}" cy="${sy.toFixed(1)}" r="7" fill="${fill}" stroke="#ffffff" stroke-width="1.5"/><text x="${sx.toFixed(1)}" y="${(sy - 10).toFixed(1)}" text-anchor="middle" fill="var(--heading)" font-size="10" font-weight="700">${esc(sv.prn)}</text></g>`);
    });
    verifySkyplot.innerHTML = parts.join("");
  }

  verifyForm.addEventListener("submit", (e) => {
    e.preventDefault();
    if (csvInput.value.trim()) lookupCsv(csvInput.value);
  });

  pdfFileInput.addEventListener("change", async (e) => {
    const file = e.target.files?.[0];
    if (!file || !currentRecord) return;
    const buffer = await file.arrayBuffer();
    const digest = await crypto.subtle.digest("SHA-256", buffer);
    const hex = Array.from(new Uint8Array(digest))
      .map((b) => b.toString(16).padStart(2, "0"))
      .join("");

    fileHashResult.classList.remove("hidden", "alert-ok", "alert-error");
    // Audit F14: a file in another language of the same record is recognised, not reported as altered
    const other = (currentRecord.pdf_variants || []).find((v) => v.pdf_sha256 === hex);
    if (hex === currentRecord.pdf_sha256) {
      fileHashResult.classList.add("alert-ok");
      fileHashResult.textContent = `${t("hash_match")} ${t("hash_scope")}`;
    } else if (hex === currentRecord.issued_pdf_sha256) {
      fileHashResult.classList.add("alert-ok");
      fileHashResult.textContent = `${t("hash_match_issued").replace("{date}", currentRecord.issued_at_utc)} ${t("hash_scope")}`;
    } else if (other) {
      fileHashResult.classList.add("alert-ok");
      fileHashResult.textContent = `${t("hash_match_other_lang").replace("{lang}", (other.lang || "").toUpperCase()).replace("{date}", other.created_at_utc)} ${t("hash_scope")}`;
    } else {
      fileHashResult.classList.add("alert-error");
      fileHashResult.textContent = t("hash_mismatch");
    }
  });

  async function handleDroppedFile(file) {
    if (!file) return;
    verifyError.classList.add("hidden");
    const name = (file.name || "").toLowerCase();
    if (dropStatus) dropStatus.textContent = `Processing ${file.name} (verifying OSNMA & generating certificate)...`;

    let res;
    if (name.endsWith(".json")) {
      const txt = await file.text();
      res = await fetch("/api/v1/certify", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: txt
      });
    } else {
      const fd = new FormData();
      fd.append("file", file);
      fd.append("lang", pdfLang());
      res = await fetch("/api/v1/certify-trajectory", { method: "POST", body: fd });
    }

    if (!res.ok) {
      const err = await res.json().catch(() => ({ detail: `HTTP ${res.status} (${res.status === 413 ? "File exceeds server upload limit" : res.statusText || "Error"})` }));
      verifyError.textContent = err.detail || `HTTP ${res.status}: Could not certify file`;
      verifyError.classList.remove("hidden");
      if (dropStatus) dropStatus.textContent = "Certification failed — see details below.";
      return;
    }
    const data = await res.json();
    if (dropStatus) dropStatus.textContent = `${data.status === "DEMO" ? "Demo" : "Issued"}: ${data.csv_code}`;
    csvInput.value = data.csv_code;
    await lookupCsv(data.csv_code);
  }

  if (dropZone && trajFileInput) {
    dropZone.addEventListener("click", (e) => {
      if (e.target.closest(".traj-privacy-note")) return;
      trajFileInput.click();
    });
    dropZone.addEventListener("keydown", (e) => {
      if (e.key === "Enter" || e.key === " ") {
        e.preventDefault();
        trajFileInput.click();
      }
    });
    dropZone.addEventListener("dragover", (e) => {
      e.preventDefault();
      dropZone.classList.add("drag-over");
    });
    dropZone.addEventListener("dragleave", () => dropZone.classList.remove("drag-over"));
    dropZone.addEventListener("drop", (e) => {
      e.preventDefault();
      dropZone.classList.remove("drag-over");
      const file = e.dataTransfer?.files?.[0];
      handleDroppedFile(file);
    });
    trajFileInput.addEventListener("change", (e) => handleDroppedFile(e.target.files?.[0]));
  }

  demoBtn.addEventListener("click", async () => {
    const res = await fetch("/api/v1/demo-certify", { method: "POST" });
    if (!res.ok) return;
    const data = await res.json();
    csvInput.value = data.csv_code;
    await lookupCsv(data.csv_code);
    document.getElementById("verify").scrollIntoView({ behavior: "smooth" });
  });

  // Auto-load if opened via QR URL: /verify/{csv} or ?csv=...
  const pathMatch = window.location.pathname.match(/\/verify\/([A-Za-z0-9_-]+)/);
  const queryCsv = new URLSearchParams(window.location.search).get("csv");
  const initialCsv = (pathMatch && pathMatch[1]) || queryCsv;
  if (initialCsv) {
    csvInput.value = initialCsv;
    lookupCsv(initialCsv);
  }
})();
