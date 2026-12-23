/*
 * Renderer grafik (Chart.js) & diagram (Mermaid) untuk KAI Taz.
 * Dipakai bersama oleh app Android (WebView) dan versi web (iPhone).
 *
 * Format grafik sederhana (blok ```chart):
 * {"type":"bar|line|area|pie|doughnut|scatter|radar|horizontalBar","title":"...",
 *  "labels":["A","B"],"datasets":[{"label":"Seri","data":[1,2]}],
 *  "xLabel":"...","yLabel":"...","stacked":false}
 * Konfigurasi Chart.js lengkap ({"type":..,"data":{..},"options":{..}}) juga diterima (hanya JSON, tanpa fungsi).
 */
(function (g) {
  "use strict";
  var PALETTE = ["#2B5FD9", "#E8833A", "#2E9E6B", "#C2410C", "#7C3AED", "#0891B2", "#DB2777", "#65A30D"];

  function colors(dark) {
    return { fg: dark ? "#E3E4E8" : "#1A1C1E", grid: dark ? "#33363C" : "#E4E4DF", bg: dark ? "#1B1D21" : "#FFFFFF" };
  }

  function toChartConfig(spec, dark) {
    if (!spec || typeof spec !== "object") throw new Error("Data grafik harus berupa objek JSON");
    var c = colors(dark);
    // Konfigurasi Chart.js lengkap
    if (spec.data && Array.isArray(spec.data.datasets)) {
      var cfg = JSON.parse(JSON.stringify(spec));
      cfg.options = cfg.options || {};
      cfg.options.responsive = true;
      cfg.options.maintainAspectRatio = false;
      cfg.options.animation = false;
      cfg.data.datasets.forEach(function (d, i) {
        if (!d.backgroundColor) d.backgroundColor = PALETTE[i % PALETTE.length];
        if (!d.borderColor) d.borderColor = PALETTE[i % PALETTE.length];
      });
      return cfg;
    }
    var type = spec.type || "bar", indexAxis, fill = false;
    if (type === "horizontalBar") { type = "bar"; indexAxis = "y"; }
    if (type === "area") { type = "line"; fill = true; }
    var allowed = ["bar", "line", "pie", "doughnut", "scatter", "radar", "polarArea", "bubble"];
    if (allowed.indexOf(type) < 0) throw new Error("Jenis grafik tidak dikenal: " + type);
    if (!Array.isArray(spec.datasets) || !spec.datasets.length) throw new Error("datasets kosong");
    var pieLike = type === "pie" || type === "doughnut" || type === "polarArea";
    var datasets = spec.datasets.map(function (d, i) {
      var color = d.color || PALETTE[i % PALETTE.length];
      var data = Array.isArray(d.data) ? d.data : [];
      var ds = { label: d.label || ("Seri " + (i + 1)), data: data };
      if (pieLike) {
        ds.backgroundColor = data.map(function (_, k) { return PALETTE[k % PALETTE.length]; });
        ds.borderColor = c.bg;
      } else {
        ds.backgroundColor = (type === "line" || type === "radar") ? color + "33" : color;
        ds.borderColor = color;
        ds.fill = fill || !!d.fill;
        ds.tension = 0.25;
        ds.pointRadius = type === "scatter" || type === "bubble" ? 4 : 2;
      }
      return ds;
    });
    var axis = function (title, stacked, zero) {
      return {
        stacked: !!stacked, beginAtZero: zero,
        title: { display: !!title, text: title || "", color: c.fg },
        ticks: { color: c.fg }, grid: { color: c.grid }
      };
    };
    return {
      type: type,
      data: { labels: spec.labels || [], datasets: datasets },
      options: {
        responsive: true, maintainAspectRatio: false, animation: false, indexAxis: indexAxis,
        plugins: {
          title: { display: !!spec.title, text: spec.title || "", color: c.fg, font: { size: 14, weight: "600" } },
          legend: { display: pieLike || datasets.length > 1, labels: { color: c.fg } }
        },
        scales: (pieLike || type === "radar") ? undefined : { x: axis(spec.xLabel, spec.stacked, false), y: axis(spec.yLabel, spec.stacked, true) }
      }
    };
  }

  /** Latar belakang solid agar PNG hasil ekspor tidak transparan. */
  function bgPlugin(dark) {
    var bg = colors(dark).bg;
    return {
      id: "kaiBg",
      beforeDraw: function (chart) {
        var ctx = chart.canvas.getContext("2d");
        ctx.save(); ctx.globalCompositeOperation = "destination-over";
        ctx.fillStyle = bg; ctx.fillRect(0, 0, chart.width, chart.height); ctx.restore();
      }
    };
  }

  function renderChart(canvas, spec, dark) {
    var c = colors(dark);
    g.Chart.defaults.color = c.fg;
    g.Chart.defaults.borderColor = c.grid;
    var cfg = toChartConfig(spec, dark);
    cfg.plugins = [bgPlugin(dark)];
    return new g.Chart(canvas, cfg);
  }

  var mermaidReady = false;
  async function renderMermaid(el, code, dark) {
    if (!mermaidReady || renderMermaid._dark !== dark) {
      g.mermaid.initialize({
        startOnLoad: false, securityLevel: "strict", theme: dark ? "dark" : "default",
        htmlLabels: false, fontFamily: "sans-serif", suppressErrorRendering: true
      });
      mermaidReady = true; renderMermaid._dark = dark;
    }
    var id = "m" + Math.random().toString(36).slice(2);
    var res = await g.mermaid.render(id, code);
    el.innerHTML = res.svg;
    var svg = el.querySelector("svg");
    // Mermaid sudah memberi max-width sesuai ukuran asli; cukup jaga tinggi proporsional.
    if (svg) svg.style.height = "auto";
    return svg;
  }

  /** SVG -> PNG (data URL) dengan latar solid. */
  function svgToPng(svg, dark, scale) {
    scale = scale || 2;
    return new Promise(function (resolve, reject) {
      var xml = new XMLSerializer().serializeToString(svg);
      var box = svg.viewBox && svg.viewBox.baseVal && svg.viewBox.baseVal.width ? svg.viewBox.baseVal : svg.getBoundingClientRect();
      var w = Math.ceil(box.width), h = Math.ceil(box.height);
      var img = new Image();
      img.onload = function () {
        var cv = document.createElement("canvas");
        cv.width = w * scale; cv.height = h * scale;
        var ctx = cv.getContext("2d");
        ctx.fillStyle = colors(dark).bg; ctx.fillRect(0, 0, cv.width, cv.height);
        ctx.drawImage(img, 0, 0, cv.width, cv.height);
        try { resolve(cv.toDataURL("image/png")); } catch (e) { reject(e); }
      };
      img.onerror = function () { reject(new Error("Gagal mengubah SVG")); };
      img.src = "data:image/svg+xml;base64," + btoa(unescape(encodeURIComponent(xml)));
    });
  }

  function decodeB64(b64) {
    var bin = atob(b64), bytes = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    return new TextDecoder().decode(bytes);
  }

  g.KaiVisual = {
    PALETTE: PALETTE, toChartConfig: toChartConfig, renderChart: renderChart, bgPlugin: bgPlugin,
    renderMermaid: renderMermaid, svgToPng: svgToPng, decodeB64: decodeB64
  };
})(window);
