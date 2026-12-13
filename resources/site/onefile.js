// A site in one HTML file (site/onefile.clj): #tm-data holds the gzipped JSON {start, pages: {path:
// {t: title, h: body html, j: [inline script]}}, files: {path: {m: mime, s: text | b: base64}},
// search: [search doc]}. The page shown is the one the hash names: #Page.html or #Page.html#heading.

var tmSite = null, tmCurrent = null, tmBlobs = {};

function tmLoad() {
    var el = document.getElementById("tm-data");
    var bin = atob(el.textContent.trim());
    var bytes = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
    el.remove();
    var stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream("gzip"));
    return new Response(stream).text().then(JSON.parse);
}

function tmPage(p) {
    if (tmSite.pages[p]) return p;
    if (tmSite.pages[p + ".html"]) return p + ".html";
    return null;
}

// A blob: URL for one of the site's files
function tmFileUrl(p) {
    if (!tmBlobs[p]) {
        var f = tmSite.files[p], data = f.s;
        if (f.b !== undefined) {
            var bin = atob(f.b);
            data = new Uint8Array(bin.length);
            for (var i = 0; i < bin.length; i++) data[i] = bin.charCodeAt(i);
        }
        tmBlobs[p] = URL.createObjectURL(new Blob([data], {type: f.m}));
    }
    return tmBlobs[p];
}

// What a link in a page (raw href) goes to: {page: "#Page.html..."}, {file: blob URL} or null
function tmTarget(raw) {
    if (!raw || /^([a-z][a-z0-9+.-]*:|\/\/)/i.test(raw)) return null;
    if (raw.charAt(0) == "#") return {page: "#" + tmCurrent + raw};
    var i = raw.indexOf("#"), path = i < 0 ? raw : raw.slice(0, i), frag = i < 0 ? "" : raw.slice(i);
    path = decodeURIComponent(path.replace(/^\.\//, "").replace(/\?.*$/, ""));
    var page = tmPage(path);
    if (page) return {page: "#" + page + frag};
    if (tmSite.files[path]) return {file: tmFileUrl(path)};
    return null;
}

function tmFixLinks(root) {
    root.querySelectorAll("a[href]").forEach(function (a) {
        var t = tmTarget(a.getAttribute("href"));
        if (t && t.page) { a.setAttribute("href", t.page); a.removeAttribute("target"); }
        else if (t && t.file) { a.setAttribute("href", t.file); a.setAttribute("target", "_blank"); }
    });
    root.querySelectorAll("img[src]").forEach(function (img) {
        var t = tmTarget(img.getAttribute("src"));
        if (t && t.file) img.setAttribute("src", t.file);
    });
}

function tmRender(page) {
    var pg = tmSite.pages[page];
    tmCurrent = page;
    document.title = pg.t || page;
    document.body.innerHTML = pg.h;
    tmFixLinks(document.body);
    pg.j.forEach(function (code) {
        var s = document.createElement("script");
        s.textContent = code;
        document.body.appendChild(s);
    });
    // the site's scripts set themselves up on DOMContentLoaded: once per page here
    document.dispatchEvent(new Event("DOMContentLoaded"));
    if (window.MathJax && MathJax.typesetPromise) MathJax.typesetPromise();
}

function tmShow() {
    var h = location.hash.replace(/^#/, ""), i = h.indexOf("#");
    var page = tmPage(decodeURIComponent(i < 0 ? h : h.slice(0, i))) || tmSite.start;
    var frag = i < 0 ? null : decodeURIComponent(h.slice(i + 1));
    var changed = page != tmCurrent;
    if (changed) tmRender(page);
    var el = frag && document.getElementById(frag);
    if (el) el.scrollIntoView();
    else if (changed) window.scrollTo(0, 0);
}

// Links made after a page is shown (search results, the All Pages grid)
document.addEventListener("click", function (e) {
    var a = e.target.closest && e.target.closest("a[href]");
    if (!a || !tmSite || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey || e.button != 0) return;
    var href = a.getAttribute("href");
    if (href.charAt(0) == "#" || /^blob:/.test(href)) return;
    var t = tmTarget(href);
    if (!t) return;
    e.preventDefault();
    if (t.page) location.hash = t.page;
    else window.open(t.file, "_blank");
}, true);

tmLoad().then(function (site) {
    tmSite = site;
    window.thirdmindSearchDocs = site.search;
    window.addEventListener("hashchange", tmShow);
    tmShow();
}).catch(function (err) {
    document.getElementById("tm-loading").textContent =
        "This page needs a current browser (Chrome, Edge, Firefox or Safari): " + err;
});
