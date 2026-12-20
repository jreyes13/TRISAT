(() => {
  const langSelect = document.getElementById("langSelect");
  const themeToggle = document.getElementById("themeToggle");
  let currentLang = "es";

  function applyTheme(theme) {
    const mode = theme === "light" ? "light" : "dark";
    document.documentElement.setAttribute("data-theme", mode);
    localStorage.setItem("trisat_theme", mode);
    if (themeToggle) {
      themeToggle.textContent = mode === "light" ? "🌙" : "☀️";
      themeToggle.setAttribute("aria-pressed", mode === "light" ? "true" : "false");
    }
  }

  const savedTheme = localStorage.getItem("trisat_theme");
  const systemLight = window.matchMedia && window.matchMedia("(prefers-color-scheme: light)").matches;
  applyTheme(savedTheme || (systemLight ? "light" : "dark"));

  if (themeToggle) {
    themeToggle.addEventListener("click", () => {
      const current = document.documentElement.getAttribute("data-theme");
      applyTheme(current === "light" ? "dark" : "light");
    });
  }

  function t(key) {
    return (
      (window.PRICING_I18N[currentLang] && window.PRICING_I18N[currentLang][key]) ||
      window.PRICING_I18N.en[key] ||
      key
    );
  }

  function applyLanguage(code) {
    currentLang = window.PRICING_I18N[code] ? code : "en";
    localStorage.setItem("trisat_lang", currentLang);
    document.documentElement.lang = currentLang;
    langSelect.value = currentLang;

    document.querySelectorAll("[data-i18n]").forEach((el) => {
      el.textContent = t(el.getAttribute("data-i18n"));
    });
  }

  window.EU_LANGUAGES.forEach((lang) => {
    const opt = document.createElement("option");
    opt.value = lang.code;
    opt.textContent = `${lang.code.toUpperCase()} — ${lang.name}`;
    langSelect.appendChild(opt);
  });

  const saved = localStorage.getItem("trisat_lang");
  const browserCode = (navigator.language || "es").slice(0, 2).toLowerCase();
  applyLanguage(saved || (window.PRICING_I18N[browserCode] ? browserCode : "es"));

  langSelect.addEventListener("change", (e) => applyLanguage(e.target.value));
})();
