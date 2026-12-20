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
  let activeLookup = null;
  let revision = 0;
  let fileCheck = 0;
  let issuing = false;
  let verifyMap = null;
  let verifyMapLayer = null;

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
    if (issuing) dropStatus.textContent = t("issuing");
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

  // A lookup is replaceable. A submitted issuance may already have reached the server.
  function resetVerification() {
    revision++;
    activeLookup?.abort();
    activeLookup = null;
    currentRecord = null;
    verifyForm.removeAttribute("aria-busy");
    verifyResult.classList.add("hidden");
    verifyError.classList.add("hidden");
    downloadPdfLink.removeAttribute("href");
    statusBadge.textContent = "";
    metaGrid.replaceChildren();
    fileHashResult.classList.add("hidden");
    pdfFileInput.value = "";
    verifyMapLayer?.clearLayers();
    verifySkyplot?.replaceChildren();
  }

  csvInput.addEventListener("input", resetVerification);
  langSelect.addEventListener("change", (e) => {
    applyLanguage(e.target.value);
    if (activeLookup || currentRecord) lookupCsv(csvInput.value);
  });

  async function requestJson(url, options, controller, timeout) {
    const timer = setTimeout(() => controller.abort(), timeout);
    try {
      const res = await fetch(url, { ...options, signal: controller.signal });
      if (!res.ok) {
        const error = await res.json().catch(() => null);
        const detail = typeof error?.detail === "string" ? error.detail : "";
        throw Object.assign(new Error(detail), { status: res.status });
      }
      return await res.json();
    } finally {
      clearTimeout(timer);
    }
  }

  function httpDetail(error) {
    return error.status ? ` (HTTP ${error.status}) ${error.message}` : "";
  }

  async function lookupCsv(csv) {
    resetVerification();
    const code = csv.trim().toUpperCase();
    if (!code) return;
    const controller = new AbortController();
    activeLookup = controller;
    verifyForm.setAttribute("aria-busy", "true");
    try {
      const url = `/api/v1/verify/${encodeURIComponent(code)}?lang=${pdfLang()}`;
      const data = await requestJson(url, {}, controller, 30000);
      // A response can finish parsing after cancellation, even for the same CSV.
      if (activeLookup !== controller) return;
      if (controller.signal.aborted || data?.csv_code !== code || !data.pdf_url || !data.status) {
        throw new Error("Invalid verification response");
      }
      showRecord(data);
    } catch (error) {
      if (activeLookup !== controller) return;
      resetVerification();
      verifyError.textContent = t("verify_failed") + httpDetail(error);
      verifyError.classList.remove("hidden");
    } finally {
      if (activeLookup === controller) {
        activeLookup = null;
        verifyForm.removeAttribute("aria-busy");
      }
    }
  }

  function showRecord(data) {
    currentRecord = data;
    statusBadge.textContent = data.status === "VALID" ? t("status_valid") : t("status_revoked");
    statusBadge.classList.toggle("revoked", data.status !== "VALID");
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
        verifyProvenanceNote.textContent = "Position computed only from Galileo satellites whose navigation data was authenticated by OSNMA. Pseudoranges are not cryptographically protected. Server re-verified OSNMA from [INAV] pages with local EUSPA Public Key & Merkle root." + ov;
        verifyProvenanceNote.classList.remove("hidden");
      }
    }

    const fields = isTrajectory
      ? [
          ["CSV", data.csv_code],
          ["Window (UTC)", `${data.start_utc} → ${data.end_utc} (${data.duration_s} s)`],
          ["Fix Times", `Auth ${data.auth_fix_s}s | Approx/Weak ${data.approx_fix_s}s | No fix ${data.no_fix_s}s`],
          ["First Auth Fix", data.first_auth_fix_after_s != null ? `${data.first_auth_fix_after_s}s after start` : "-"],
          ["Galileo SVs Used", (data.authenticated_svs_used || []).join(", ") || "-"],
          ["DSM-KROOT", `Verified=${data.kroot_verified} (ECDSA P-256, PKID ${data.kroot_pkid ?? "-"})`],
          ["OSNMA Events", `Tags OK=${data.tags_authenticated} | TagFailed=${data.tags_failed} | KrootRej=${data.kroot_rejected} | TeslaRej=${data.tesla_keys_rejected}`],
          ["App / Platform", `${data.platform || "-"} (v${data.app_version || "-"})`],
          ["Log SHA-256", data.log_sha256],
          ["PDF SHA-256", data.pdf_sha256]
        ]
      : [
          ["CSV", data.csv_code],
          ["Session ID", data.session_id],
          ["Issued At (UTC)", data.issued_at_utc],
          ["OS-NMA", `${data.osnma_status} (${data.auth_sv_count} SVs)`],
          ["Position", `${data.latitude}, ${data.longitude} (${data.altitude_m ?? "-"} m)`],
          ["GST (WN / TOW)", `${data.gst_wn} / ${data.gst_tow}`],
          ["Signature Mode", data.signature?.mode || "UNKNOWN"],
          ["PDF SHA-256", data.pdf_sha256]
        ];

    metaGrid.innerHTML = fields
      .map(([k, v]) => `<div class="meta-item"><dt>${k}</dt><dd>${v}</dd></div>`)
      .join("");

    verifyResult.classList.remove("hidden");

    // Interactive Leaflet map
    const hasMap = !!window.L && Number.isFinite(data.latitude) && Number.isFinite(data.longitude);
    document.getElementById("verifyMap").classList.toggle("hidden", !hasMap);
    if (hasMap) {
      const lat = data.latitude;
      const lon = data.longitude;
      if (!verifyMap) {
        verifyMap = L.map("verifyMap").setView([lat, lon], 16);
        L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", {
          maxZoom: 19,
          attribution: "&copy; OpenStreetMap contributors"
        }).addTo(verifyMap);
        verifyMapLayer = L.layerGroup().addTo(verifyMap);
      }

      if (isTrajectory) {
        const boundsPts = [];
        const rx = data.receiver_track || [];
        for (let i = 1; i < rx.length; i++) {
          if (rx[i].utc_s - rx[i - 1].utc_s <= 15) {
            L.polyline([[rx[i - 1].lat, rx[i - 1].lon], [rx[i].lat, rx[i].lon]], { color: "#3b82f6", weight: 3, opacity: 0.75 }).addTo(verifyMapLayer);
          }
        }
        const clsColor = { authenticated: "#10b981", approximate: "#f59e0b", "weak-geometry": "#f59e0b", inconsistent: "#ef4444" };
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
          .bindPopup(`<b>${data.csv_code}</b><br/>${lat.toFixed(6)}, ${lon.toFixed(6)}<br/>±${errM.toFixed(1)} m (est.)`)
          .addTo(verifyMapLayer);
      }
      setTimeout(() => {
        if (currentRecord === data) verifyMap.invalidateSize();
      }, 80);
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
      parts.push(`<text x="${last[0].toFixed(1)}" y="${(last[1] - 8).toFixed(1)}" text-anchor="middle" fill="${isUsed ? "var(--heading)" : "var(--muted)"}" font-size="9.5" font-weight="700">${prn}</text>`);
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
      const el = hasAngles ? Math.max(0, Math.min(90, Number(sv.elevation_deg))) : (38 + (idx % 3) * 14);
      const az = (hasAngles ? Number(sv.azimuth_deg) : (idx * (360 / n) + 25)) * Math.PI / 180;
      const dist = r * (1 - el / 90);
      const sx = cx + dist * Math.sin(az);
      const sy = cy - dist * Math.cos(az);
      const fill = sv.mac_verified ? "var(--emerald)" : "var(--muted)";
      const title = `${sv.prn}${hasAngles ? ` · El ${el.toFixed(0)}° Az ${((az * 180 / Math.PI) % 360).toFixed(0)}°` : ""}${sv.cn0_dbhz != null ? ` · ${sv.cn0_dbhz} dB-Hz` : ""}`;
      parts.push(`<g><title>${title}</title><circle cx="${sx.toFixed(1)}" cy="${sy.toFixed(1)}" r="7" fill="${fill}" stroke="#ffffff" stroke-width="1.5"/><text x="${sx.toFixed(1)}" y="${(sy - 10).toFixed(1)}" text-anchor="middle" fill="var(--heading)" font-size="10" font-weight="700">${sv.prn}</text></g>`);
    });
    verifySkyplot.innerHTML = parts.join("");
  }

  verifyForm.addEventListener("submit", (e) => {
    e.preventDefault();
    lookupCsv(csvInput.value);
  });

  pdfFileInput.addEventListener("change", async (e) => {
    const check = ++fileCheck;
    const record = currentRecord;
    const file = e.target.files?.[0];
    fileHashResult.classList.add("hidden");
    if (!file || !record) return;
    let message;
    try {
      const digest = await crypto.subtle.digest("SHA-256", await file.arrayBuffer());
      const hex = Array.from(new Uint8Array(digest))
        .map((b) => b.toString(16).padStart(2, "0"))
        .join("");
      message = hex === record.pdf_sha256 ? "hash_match" : "hash_mismatch";
    } catch {
      message = "file_error";
    }
    if (record !== currentRecord || check !== fileCheck) return;
    fileHashResult.classList.remove("hidden", "alert-ok", "alert-error");
    fileHashResult.classList.add(message === "hash_match" ? "alert-ok" : "alert-error");
    fileHashResult.textContent = t(message);
  });

  async function issueCertificate(file) {
    if (issuing) return;
    issuing = true;
    demoBtn.disabled = true;
    trajFileInput.disabled = true;
    dropZone.setAttribute("aria-disabled", "true");
    dropStatus.textContent = t("issuing");
    resetVerification();
    const startedAt = revision;
    let submitted = false;
    try {
      let url = "/api/v1/demo-certify";
      const options = { method: "POST" };
      if (file?.name.toLowerCase().endsWith(".json")) {
        url = "/api/v1/certify";
        options.headers = { "Content-Type": "application/json" };
        options.body = await file.text();
      } else if (file) {
        url = "/api/v1/certify-trajectory";
        options.body = new FormData();
        options.body.append("file", file);
        options.body.append("lang", pdfLang());
      }
      submitted = true;
      const data = await requestJson(url, options, new AbortController(), 120000);
      const code = data?.csv_code?.trim();
      if (!code) throw new Error("Missing CSV");
      // Keep the receipt even if the user moved on to another lookup.
      dropStatus.textContent = `CSV · ${code}`;
      if (startedAt === revision) {
        csvInput.value = code;
        lookupCsv(code);
      }
    } catch (error) {
      const rejected = error.status >= 400 && error.status < 500 && error.status !== 408;
      const key = !submitted ? "file_error" : rejected ? "issue_failed" : "issue_unknown";
      dropStatus.textContent = t(key) + httpDetail(error);
    } finally {
      issuing = false;
      demoBtn.disabled = false;
      trajFileInput.disabled = false;
      dropZone.removeAttribute("aria-disabled");
    }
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
      if (file) issueCertificate(file);
    });
    trajFileInput.addEventListener("change", () => {
      const file = trajFileInput.files?.[0];
      trajFileInput.value = "";
      if (file) issueCertificate(file);
    });
  }

  demoBtn.addEventListener("click", () => {
    issueCertificate();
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
