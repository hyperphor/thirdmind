(ns hyperphor.thirdmind.site.render
  "Site pages as HTML in goddinpotty's markup (so its CSS and scripts keep working), from the db and
  site/include's result. Rendering reads only those (and the local files published file: links
  name, site/files), so the same inputs give the same bytes."
  (:require [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [hiccup.util :refer [raw-string]]
            [hiccup2.core :as h]
            [hyperphor.thirdmind.blyg.content :as c]
            [hyperphor.thirdmind.ingest :as ingest]
            [hyperphor.thirdmind.parse :as parse]
            [hyperphor.thirdmind.site.files :as files]
            [hyperphor.thirdmind.site.onefile :as onefile]
            [hyperphor.thirdmind.ui.render :as r]
            [hyperphor.tunamelt.core :as t]))

(defn- uri-key [uri] (java.net.URLDecoder/decode ^String (subs uri (inc (str/last-index-of uri "/"))) "UTF-8"))

;;; Twin Pages (http://webseitz.fluxent.com/wiki/TwinPages) and tweet embeds: fetch caches in goddinpotty's
;;; enduro format (:twin-cache, :tweet-cache), read only

(defn read-enduro-cache
  "{arg value} from a one-argument enduro cache file, or {} if absent."
  [file]
  (if (and file (.isFile (io/file file)))
    (into {} (for [[k v] (edn/read-string (slurp file))] [(first k) v]))
    {}))

;;; Context

(defn ctx
  "Render context. inc is site/include's result; settings as config/site-settings."
  [realm settings {:keys [pages included] :as inc}]
  (let [aliases (ingest/db-aliases realm)
        fetch   (memoize t/get)
        canon   (fn [name] (ingest/page-uri realm (let [k (ingest/page-key name)] (get aliases k k))))
        slugs   (into {} (for [p pages] [p (c/slug (:name (fetch p)))]))
        shown?  (fn [u] (boolean (and (included u) (slugs (:page (fetch u))))))]
    (merge settings
           {:realm realm :fetch fetch :canon canon :slugs slugs :shown? shown? :inc inc
            :blocks (memoize (fn [page] (t/find "block" {:attrs {:page page}})))
            ;; local files that shown blocks link to (file:), crawled: site/files's plan
            :linked (delay (files/plan (for [u included :when (shown? u)] (:content (fetch u)))
                                       (:linked-files-dir settings "linked-files")))
            :twins  (read-enduro-cache (:twin-cache settings))
            ;; tweet URL → oEmbed HTML, so tweets show without Twitter's script
            :tweets (into {} (for [[u v] (read-enduro-cache (:tweet-cache settings)) :when (string? v)]
                               [u (str/trim (str/replace v #"<script[^>]*></script>" ""))]))})))

(defn href
  "The link to the page file named slug: slug itself, or with :suffix-links? slug and :page-suffix,
  so links work in a site opened from disk (no server to map Foo to Foo.html)."
  [ctx slug]
  (when slug (str slug (when (:suffix-links? ctx) (:page-suffix ctx)))))

(defn- page-href [{:keys [canon slugs] :as ctx} name] (href ctx (slugs (canon name))))

(defn anchor
  "A block's anchor: its id:: if it has one (as goddinpotty's pages use), else its ThirdMind id."
  [uri obj]
  (let [k (uri-key uri)] (if (str/includes? k "~") (or (:tmid obj) k) k)))

(defn- block-href [{:keys [realm fetch slugs shown?] :as ctx} id]
  (let [u (ingest/block-uri realm id)]
    (when (shown? u) (str (href ctx (slugs (:page (fetch u)))) "#" (anchor u (fetch u))))))

;;; Blocks

(def ^:private hover-tags #{"askclaude"})

(defn- sidenote [inner]
  (str "<span class=\"sidenote-container\"><span class=\"superscript\"></span><div class=\"sidenote\">"
       "<span class=\"superscript side\"></span>" inner "</div></span>"))

(defn- hover [tag popup]
  (str "<span class=\"hover-tag-container\"><span class=\"hover-tag-lozenge\" onclick=\"toggleHoverTag(this)\">"
       (str/replace tag #"(?<=[a-z0-9])(?=[A-Z])" " ") "</span><div class=\"hover-tag-popup\">" popup "</div></span>"))

(defn- render-ctx [{:keys [realm fetch shown?] :as ctx} popup]
  {:page       (constantly {:key "" :stub false})
   :page-href  #(page-href ctx %)
   :link-class "pagelink"
   :unlinked   #(str "<span class=\"empty\">" % "</span>")
   :tag-prefix ""
   ;; a placeholder, replaced after markdown rendering (see unhover): the popup is block-level HTML,
   ;; which commonmark would break up inside a paragraph
   :tag-html   #(when (hover-tags (str/lower-case %)) (str "\u0002" % "\u0003"))
   :sidenote   sidenote
   ;; a block ref shows its target only if the target is published
   :block      (fn [id] (let [u (ingest/block-uri realm id)] (when (shown? u) (:content (fetch u)))))
   :block-href #(block-href ctx %)
   ;; a ref to an unpublished block shows nothing, not even its id
   :missing-block (constantly "")})

(def ^:private tweet-link-re
  #"<blockquote class=\"twitter-tweet\"><a href=\"([^\"]+)\">[^<]*</a></blockquote>|<a href=\"(https://(?:twitter|x)\.com/[^\"]+/status/\d+[^\"]*)\">\2</a>")

(defn- embed-tweets
  "Tweets ({{tweet}} or a bare status URL) as their cached oEmbed HTML, where the cache has them."
  [tweets html]
  (str/replace html tweet-link-re
               (fn [[m a b]]
                 (let [u (str/replace (or a b) #"^https://x\.com/" "https://twitter.com/")]
                   (or (tweets u) (tweets (str/replace u #"\?.*$" "")) m)))))

(defn- file-links
  "html with file: URLs in href and src pointed at their copies in the site (see site/files),
  where there is one."
  [ctx html]
  (if-let [href (some-> (:linked ctx) deref :href)]
    (str/replace html #"(href|src)=\"(file:[^\"]*)\""
                 (fn [[m attr url]]
                   ;; a ?query or #fragment is not part of the file's name: look up the file, keep the tail
                   (let [u (str/replace url "&amp;" "&")
                         [_ base tail] (re-matches #"(?s)([^?#]*)([?#].*)?" u)]
                     (if-let [h (href base)]
                       (str attr "=\"" (r/escape (str h tail)) "\"")
                       m))))
    html))

(defn- site-html
  "Renderer output adjusted to goddinpotty's conventions: relative asset URLs, images opening
  full size, external links in a new tab, cached tweets inline, one paragraph as a span, anything
  else in one div (li.block is a flex box, which would set several elements side by side).
  file: links go to the site's copies of their files."
  [ctx html]
  (let [;; goddinpotty's css keeps whitespace in quotes, so newlines between tags would show
        html (str/replace (str/trim html) #">\s*\n\s*<" "><")
        html (if-let [[_ inner] (re-matches #"(?s)<p>((?:(?!</?p>).)*)</p>" html)]
               (str "<span>" inner "</span>")
               (str "<div>" html "</div>"))]
    (-> (file-links ctx (embed-tweets (:tweets ctx {}) html))
        (str/replace #"(src|href)=\"(?:/|\.\./)assets/" "$1=\"assets/")
        ;; an image already inside a link (raw <a href=..><img src=assets/..></a>, a clickable thumbnail)
        ;; keeps that link; the rest open full size
        (str/replace #"(<a [^>]*>)\s*<img src=\"(assets/[^\"]*)\"" "$1<img data-in-link=\"1\" src=\"$2\"")
        (str/replace #"<img src=\"(assets/[^\"]*)\"([^>]*)>" "<a class=\"imga\" href=\"$1\" target=\"_image\"><img src=\"$1\"$2></a>")
        (str/replace #"<img data-in-link=\"1\" src=" "<img src=")
        (str/replace #"<a href=\"(https?:[^\"]*)\"" "<a class=\"external\" href=\"$1\" target=\"_blank\""))))

(defn- children-of [{:keys [blocks shown?]} page]
  (let [by-parent (group-by (comp :parent :obj) (filter #(shown? (:uri %)) (blocks page)))]
    (fn [u] (sort-by (comp :order :obj) (by-parent u)))))

(defn- hover-block? [o] (some #(hover-tags (str/lower-case %)) (parse/loose-tags (str (:content o)))))

(declare block-ul)

(def ^:private hidden-props
  #{"title" "original-title" "alias" "aliases" "id" "created-at" "updated-at" "public" "collapsed" "heading"
    "access-date" "library-catalog"})

(defn- props-html
  "goddinpotty's rendering of a block's visible properties: <li><b>key</b>: value</li> each, by key."
  [ctx rctx obj]
  (apply str (for [[k v] (sort-by (comp str/lower-case name key) obj)
                   :when (and (= "prop" (namespace k)) (not (hidden-props (str/lower-case (name k)))))]
               ;; tags:: values are page refs bracketed or not, as ingest reads them
               (let [v (if (= "tags" (str/lower-case (name k)))
                         (str/join ", " (map #(str "[[" % "]]") (ingest/split-list (str v))))
                         (str v))]
                 (str "<li><b>" (r/escape (name k)) "</b>: "
                      (str/replace (site-html ctx (r/block-html rctx v)) #"^<span>(.*)</span>$" "$1") "</li>")))))

(defn- unhover
  "html with hover-tag placeholders (from render-ctx's :tag-html) replaced by lozenge and popup."
  [html popup]
  (str/replace html #"\u0002([^\u0003]*)\u0003" (fn [[_ tag]] (hover tag (or popup "")))))

(defn- block-li [ctx kids {:keys [uri obj]} depth]
  (let [subs  (for [k (kids uri)] (block-ul ctx kids k (inc depth)))
        ;; the popup's css is white-space: pre-line, so newlines between tags would show
        popup (when (hover-block? obj) (str/replace (str (h/html (seq subs))) #">\s+<" "><"))
        rctx  (render-ctx ctx popup)
        html  (unhover (str (when-not (str/blank? (:content obj)) (site-html ctx (r/block-html rctx (str (:content obj)))))
                            (props-html ctx rctx obj))
                       popup)
        level (:prop/heading obj)]
    [[:li.block (raw-string (if (integer? level) (format "<h%d>%s</h%d>" level html level) html))]
     (if popup nil subs)]))

(defn- block-ul [ctx kids {:keys [uri obj] :as b} depth]
  (let [[li subs] (block-li ctx kids b depth)]
    [:ul {:id (anchor uri obj) :class (if (< depth 2) "nondent" "")} "\n" li subs]))

(defn outline
  "goddinpotty's outline for page uri: its shown blocks, nested."
  [ctx page]
  (let [kids (children-of ctx page)
        o    ((:fetch ctx) page)]
    ;; the first item holds the page's properties, as goddinpotty shows its pre-block
    [:ul.nondent {:id (str "page-" (c/slug (:name o)))} "\n"
     [:li.block (raw-string (props-html ctx (render-ctx ctx nil) o))]
     (for [b (kids page)] (block-ul ctx kids b 1))]))

;;; Widgets

(defn card [header & body] [:div.card.my-3 [:h5.card-header header] (into [:div.card-body.gp-card-body] body)])

(defn- page-link [ctx uri & [text]]
  (let [o ((:fetch ctx) uri)]
    (if-let [s ((:slugs ctx) uri)]
      [:a.pagelink {:href (href ctx s)} (raw-string (r/title-html (or text (:name o))))]
      [:span.empty (or text (:name o))])))

(defn- about-widget [ctx]
  (let [p ((:canon ctx) (:about-page ctx "AboutBlock"))]
    (when ((:slugs ctx) p)
      [:div.card.my-3 [:h5.card-header "About"] [:div.card-body.minicard-body (outline ctx p)]])))

(def search-widget
  [:div.card.my-3
   [:h5.card-header [:span#searchh "Search"] [:input#searcht.form-control {:type "text" :onkeyup "keypress(event)"}]]
   [:div#searchb.card-body [:div#searcho]]])

(defn- headings
  "[[level anchor text] ...] for a page's shown heading blocks, in outline order."
  [ctx page]
  (let [kids (children-of ctx page)]
    (letfn [(walk [u] (mapcat (fn [{bu :uri o :obj}]
                                (let [c (str (:content o))
                                      lvl (or (:prop/heading o) (some-> (re-find #"^(#{1,6})\s" c) second count))]
                                  (cons (when (integer? lvl)
                                          [lvl (anchor bu o) (-> c (str/replace #"^#{1,6}\s+" "") str/split-lines first
                                                                 (str/replace parse/wikilink-re "$1") r/title-text)])
                                        (walk bu))))
                              (kids u)))]
      (remove nil? (walk page)))))

(defn- contents-widget [ctx page]
  (let [hs (headings ctx page)]
    (when (> (count hs) 2)
      (card "Page Contents"
            [:ul.ulz (for [[lvl a text] hs]
                       [:li [:span {:style (str "width: " (* 15 (dec lvl)) "px;")}] [:a {:href (str "#" a)} text]])]))))

(defn- tree
  "{segment subtree} of the published page names under root (a name with no /)."
  [names root]
  (reduce (fn [m n] (if (str/starts-with? n (str root "/"))
                      (assoc-in m (rest (str/split n #"/")) (get-in m (rest (str/split n #"/")) {}))
                      m))
          {} names))

(defn- tree-hiccup [ctx path subtree]
  (let [u ((:canon ctx) (str/join "/" path))]
    (when ((:slugs ctx) u)
      [:div [:li (page-link ctx u (last path))]
       (when (seq subtree)
         [:ul (for [k (sort-by str/lower-case (keys subtree))] (tree-hiccup ctx (conj path k) (subtree k)))])])))

(defn- page-tree-widget [ctx page]
  (let [name  (:name ((:fetch ctx) page))
        root  (first (str/split name #"/"))
        names (map #(:name ((:fetch ctx) %)) (keys (:slugs ctx)))
        sub   (tree names root)]
    (when (or (str/includes? name "/") (seq sub))
      (when-let [t (tree-hiccup ctx [root] sub)] (card "Page Tree" t)))))

(defn- incoming-widget [{:keys [fetch shown?] :as ctx} page]
  (let [refs (->> (t/referrers page {:attr :refs :type "block"})
                  (map #(select-keys % [:uri :obj])) distinct
                  (filter #(shown? (:uri %)))
                  (sort-by (fn [{o :obj}] [(str/lower-case (str (:name (fetch (:page o))))) (:order o)])))]
    (when (seq refs)
      (card "Incoming links"
            [:div.incoming
             (for [{:keys [uri obj] :as b} refs]
               [:div "from " (page-link ctx (:page obj))
                [:div (block-ul ctx (children-of ctx (:page obj)) b 0)]])]))))

(defn- twin-widget [ctx name]
  (when-let [html (get (:twins ctx) name)]
    (when-not (re-find #"No twinpages|No Space passed" html)
      [:div.card.my-3 [:h5.card-header [:a {:href "http://hyperphor.com/ammdi/Twin-Pages"} "Twin Pages"]]
       [:div.card-body (raw-string html)]])))

;;; Dates: block times (times.clj) over the page's shown blocks

(defn- day [ms]
  (.format (.toLocalDate (.atZone (java.time.Instant/ofEpochMilli ms) (java.time.ZoneId/of "America/Los_Angeles")))
           (java.time.format.DateTimeFormatter/ofPattern "dd MMM yyyy" java.util.Locale/US)))

(defn- date-range [{:keys [blocks shown?]} page]
  (let [os (filter :created (map :obj (filter #(shown? (:uri %)) (blocks page))))]
    (when (seq os)
      [:div.date (day (apply min (map :created os))) " - " (day (apply max (map :updated os)))])))

;;; The page

(defn- first-image [html] (second (re-find #"<img src=\"([^\"]+)\"" html)))

(defn main-slug [ctx] (or (:main-slug ctx) (c/slug (:main-page ctx))))

(defn index-slug
  "The generated Index page's slug: All-Pages with a :page-suffix, as Index.html would be index.html
  on a case-insensitive disk."
  [ctx]
  (if (:page-suffix ctx) "All-Pages" "Index"))

(defn layout
  "goddinpotty's page frame (templating/page-hiccup) around contents. The navbar brand is :brand
  (default the main page's name), linking to :main-slug (default the main page's slug)."
  [ctx {:keys [title title-html slug contents widgets head-extra]}]
  (let [body  (str (h/html contents))
        image (first-image body)]
    [:html
     [:head
      (when-let [ga (:google-analytics ctx)]
        (list [:script {:async true :src (str "https://www.googletagmanager.com/gtag/js?id=" ga)}]
              [:script (raw-string (format "\n  window.dataLayer = window.dataLayer || [];\n  function gtag(){dataLayer.push(arguments);}\n  gtag('js', new Date());\n\n  gtag('config', '%s');\n" ga))]))
      [:meta {:charset "utf-8"}]
      [:meta {:name "viewport" :content "width=device-width, initial-scale=1.0"}]
      [:meta {:name "og:type" :content "article"}]
      [:meta {:name "og:url" :content (str (:base-url ctx) (href ctx slug))}]
      [:meta {:name "og:title" :content title}]
      [:meta {:name "og:description" :content (or (:description ctx) title)}]
      (when image [:meta {:name "og:image" :content image}])
      [:title (if-let [s (:short-title ctx)] (str s ": " title) title)]
      [:link {:rel "stylesheet" :href "https://cdn.jsdelivr.net/npm/bootstrap@5.1.1/dist/css/bootstrap.min.css"
              :integrity "sha384-F3w7mX95PdgyTmZZMECAngseQB83DfGTowi0iMjiWaeVhAn4FJkqJByhZMI3AhiU" :crossorigin "anonymous"}]
      [:link {:rel "stylesheet" :href "assets/default.css"}]
      (for [css (:site-css ctx)] [:link {:rel "stylesheet" :href css}])
      [:link {:rel "stylesheet" :href "assets/thirdmind-site.css"}]
      [:link {:rel "preconnect" :href "https://fonts.gstatic.com"}]
      [:link {:rel "stylesheet" :href "https://fonts.googleapis.com/css2?family=EB+Garamond:wght@400;550&display=swap"}]
      [:link {:rel "stylesheet" :href "https://fonts.googleapis.com/css2?family=Varela+Round:wght@400;600&display=swap"}]
      [:script {:src "https://cdn.jsdelivr.net/npm/mathjax@3/es5/tex-chtml-full.js" :type "text/javascript"}]
      [:script {:src "assets/elasticlunr.min.js"}]
      [:script {:src "assets/search.js"}]
      (when (str/includes? body "twitter-tweet") [:script {:async true :src "https://platform.twitter.com/widgets.js"}])
      head-extra]
     [:body
      [:nav.navbar.navbar-expand-lg.navbar-dark.bg-dork.fixed-top
       [:div.container.navbar-x
        [:a.pagelink.navbar-brand {:href (href ctx (main-slug ctx))} (:brand ctx (:main-page ctx))]
        [:ul.navbar-nav.ml-auto
         (when (:blyg? ctx) [:li.nav-item [:a.pagelink.nav-link {:href "blyg/"} "Blyg"]])
         (for [[label target] (:navbar ctx)]
           [:li.nav-item [:a.pagelink.nav-link {:href (href ctx (if (= target "Index") (index-slug ctx) (c/slug target)))} label]])]]]
      [:div.container.main
       [:div.row
        (into [:div.col-md-3.sidebar] (remove nil? widgets))
        [:div.col-lg-7 [:div.main [:h1 (raw-string title-html)] (raw-string body)]]]]
      [:footer.py-5.footer [:div.container (when-let [c (:colophon ctx)] (into [:p.m-0.text-center.text-white] c))]]
      [:script {:src "https://cdn.jsdelivr.net/npm/bootstrap@5.1.1/dist/js/bootstrap.bundle.min.js"
                :integrity "sha384-/bQdsTh/da6pkI1MST/rWKFNjaCP5gBSY4sEBT38Q/9RBh9AH40zEOg7Hlq2THRZ" :crossorigin "anonymous"}]]]))

;;; Maps (phase 3): one graph for the site, graphs/map.json, drawn in the browser by assets/map.js

(defn vega-head
  "Scripts for the maps. A site opened from disk (:suffix-links?) can't fetch graphs/map.json, so it
  loads the same data as a script, graphs/map.js."
  [ctx]
  (list [:script {:src "https://cdn.jsdelivr.net/npm/vega@5.20.2"}]
        [:script {:src "https://cdn.jsdelivr.net/npm/vega-embed@6.17.0"}]
        (when (:suffix-links? ctx) [:script {:src "graphs/map.js"}])
        [:script {:src "assets/map.js"}]))

(defn map-widget [ctx slug]
  [:div.card.my-3
   [:h5.card-header
    [:a {:data-bs-toggle "collapse" :data-bs-target "#mapgraph" :aria-expanded "false"
         :aria-controls "mapgraph" :onclick "toggleMap();"} "Map"]
    [:span {:style "float: right; display: flex;"} [:a.pagelink {:href (href ctx "Map")} "Full"]]]
   [:div#mapgraph.collapse {:class "show"}
    [:div.card-body {:style "padding: 2px;"}
     [:div.graph {:id "pagemap" :style "height: 350px;"}]
     [:script (raw-string (format "thirdmindPageMap('#pagemap', %s);" (json/write-str (href ctx slug) :escape-slash false)))]]]])

(defn- logseq-url [ctx name]
  (str "logseq://graph/" (:graph-name ctx) "?page=" (java.net.URLEncoder/encode (str name) "UTF-8")))

(defn page-html
  "The HTML file for published page uri. :map-widget? false leaves out the sidebar map; a site of
  one page has no search box."
  [ctx page]
  (let [o    ((:fetch ctx) page)
        name (:name o)
        slug ((:slugs ctx) page)]
    (str (h/html
          (layout ctx {:title      (r/title-text name)
                       :title-html (r/title-html name)
                       :slug       slug
                       :contents   [:div [:div (date-range ctx page)]
                                    [:span.local " " [:a {:href (r/tine-url name)} "Open in Tine"] " · " [:a {:href (logseq-url ctx name)} "Open in Logseq"]]
                                    [:hr] (outline ctx page) [:hr]]
                       :head-extra (when (:map-widget? ctx true) (vega-head ctx))
                       ;; nothing to search on a one-page site
                       :widgets    [(about-widget ctx) (when (> (count (:slugs ctx)) 1) search-widget) (contents-widget ctx page)
                                    (when (:map-widget? ctx true) (map-widget ctx slug))
                                    (page-tree-widget ctx page) (incoming-widget ctx page) (twin-widget ctx name)]})))))

;;; Site-wide: the search index (assets/index.js, read by search.js and the Index page's grid.js)
;;; and the Index page

(defn- depths
  "{page uri, link steps from an entry page} for published pages, from include's :via."
  [{:keys [via]} pages]
  (let [d (memoize (fn d [u] (if-let [p (via u)] (inc (d p)) 0)))]
    (into {} (for [p pages] [p (d p)]))))

(defn plain [html]
  (-> html (str/replace #"<[^>]*>" " ")
      (str/replace #"&(?:#\d+|#x[0-9a-fA-F]+|[a-zA-Z]+);" #(case % "&amp;" "&" "&lt;" "<" "&gt;" ">" "&quot;" "\"" "&apos;" "'" "&#39;" "'" " "))
      (str/replace #"\s+" " ") str/trim))

(defn iso-day [ms]
  (str (.toLocalDate (.atZone (java.time.Instant/ofEpochMilli ms) (java.time.ZoneId/of "America/Los_Angeles")))))

(defn search-index
  "assets/index.js: one row per published page, as goddinpotty's search/index wrote (date as yyyy-mm-dd)."
  [{:keys [fetch slugs blocks shown? inc] :as ctx}]
  (let [ds (depths inc (keys slugs))]
    (json/write-str
     (vec (map-indexed
           (fn [i [p slug]]
             (let [o    (fetch p)
                   body (plain (str (h/html (outline ctx p))))
                   ts   (keep (comp :updated :obj) (filter #(shown? (:uri %)) (blocks p)))]
               (cond-> {:id i :url (href ctx slug) :title (r/title-text (:name o)) :body body
                        :depth (ds p) :size (count body)}
                 (seq (:alias o)) (assoc :alias (str/join " " (:alias o)))
                 (seq ts)         (assoc :date (iso-day (apply max ts))))))
           (sort-by val slugs)))
     :escape-slash false)))

(defn index-page [ctx]
  (str (h/html
        (layout ctx {:title "Index" :title-html "Index" :slug (index-slug ctx)
                     :contents [:div#myGrid {:style "height:800px;"}]
                     :head-extra (list [:script {:src "https://cdn.jsdelivr.net/npm/ag-grid-community/dist/ag-grid-community.min.js"}]
                                       [:script {:src "assets/grid.js"}])
                     :widgets [(about-widget ctx) search-widget]}))))

(def default-graph-exclude
  "Tags left off maps: they link everything that uses them (goddinpotty's :graph-exclude-tags)."
  ["AskClaude" "book" "influence"])

(defn map-data
  "graphs/map.json: {:nodes [{:name :link :depth :entry}] :nbrs [[node index ...]]}, published
  pages by name, linked where a shown block on one refs the other (or one is the other's namespace
  parent). Neighbours sorted by index, so the 8 a map follows are stable."
  [{:keys [fetch slugs blocks shown? canon inc] :as ctx}]
  (let [excl  (set (map canon (:graph-exclude ctx default-graph-exclude)))
        pages (vec (sort-by #(str/lower-case (str (:name (fetch %)))) (remove excl (keys slugs))))
        idx   (zipmap pages (range))
        ds    (depths inc pages)
        edges (set (for [p pages
                         t (concat (for [{u :uri o :obj} (blocks p) :when (shown? u), t (:refs o)] t)
                                   (some->> (:name (fetch p)) (re-find #"^(.*)/[^/]*$") second canon list))
                         :let [a (idx p) b (idx t)]
                         :when (and b (not= a b))]
                     [(min a b) (max a b)]))
        nbrs  (reduce (fn [v [a b]] (-> v (update a conj b) (update b conj a))) (vec (repeat (count pages) [])) edges)]
    (json/write-str
     {:nodes (for [p pages] {:name (r/title-text (:name (fetch p))) :link (href ctx (slugs p)) :depth (ds p) :entry (zero? (ds p))})
      :nbrs  (map sort nbrs)}
     :escape-slash false)))

(defn map-page [ctx]
  (str (h/html
        (layout ctx {:title "Map" :title-html "Map" :slug "Map"
                     :contents [:div "Not really a map in any sense of the word. It's on my to-do list, make an actual 2D navigable plane layout, hopefully clustered sanely. But with constant positions, to the extent possible.  "
                                [:div.graph {:id "fullmap" :style "height: 1000px;"}]
                                [:script (raw-string "thirdmindFullMap('#fullmap');")]]
                     :head-extra (vega-head ctx)
                     :widgets []}))))

;;; Files

(defn index-html [ctx]
  (str (h/html [:meta {:http-equiv "refresh" :content (str "0; url=" (href ctx (main-slug ctx)))}])))

(def ^:private asset-ref-re #"(?:\]\(|src=\")\.\./assets/([^)\n\"]+)[)\"]")

(defn image-files
  "Graph asset paths (under assets/) that published blocks reference."
  [{:keys [inc fetch shown?]}]
  (set (for [u (:included inc) :when (shown? u)
             [_ p] (re-seq asset-ref-re (str (:content (fetch u))))]
         (str/trim p))))

;;; From goddinpotty (default.css with its .imga fix); elasticlunr is MIT, its header kept
(def bundled
  ["default.css" "hyper-roam.css" "external-link.svg" "search.js" "elasticlunr.min.js" "grid.js"
   "map.js" "thirdmind-site.css"])

(defn site-files
  "{path text} for the files every site has, given its search index and map data (JSON) and its
  pages [[slug html] ...]. Page files get :page-suffix (eg \".html\"); links don't, unless
  :suffix-links? (see href). The generated Index and Map pages win over pages of those names."
  [{sfx :page-suffix :as ctx} index map-json pages]
  ;; .nojekyll: GitHub Pages would otherwise drop files starting with _ (eg __Erlebnis__)
  (-> {"index.html" (index-html ctx) ".nojekyll" "" "assets/index.js" index "graphs/map.json" map-json}
      ;; a site opened from disk can't fetch files: these load the same data as scripts
      (cond-> (:suffix-links? ctx) (assoc "graphs/map.js" (str "var thirdmindMapData = " map-json ";\n")
                                          "assets/search-data.js" (str "var thirdmindSearchDocs = " index ";\n")))
      (into (for [f bundled] [(str "assets/" f) (slurp (io/resource (str "site/" f)))]))
      (into (for [[path html] (concat pages [[(index-slug ctx) (index-page ctx)] ["Map" (map-page ctx)]])]
              [(str path sfx) html]))))

(defn outputs
  "{path html} for the whole site, less copied files."
  [ctx]
  (site-files ctx (search-index ctx) (map-data ctx) (for [[p slug] (:slugs ctx)] [slug (page-html ctx p)])))

(def manifest-name ".thirdmind-site.edn")

(defn adopt!
  "Take over a dir another generator wrote: record its files, except under keep (dirs, eg [\"blyg\"]),
  as the last build's, so the next build! deletes those it doesn't write. No-op if out has a manifest."
  [out keep]
  (let [outd (io/file out) mf (io/file outd manifest-name)]
    (when-not (.isFile mf)
      (let [base  (.toPath outd)
            kept? (fn [p] (some #(or (= p %) (str/starts-with? p (str % "/"))) keep))
            files (for [^java.io.File f (file-seq outd) :when (.isFile f)
                        :let [p (str (.relativize base (.toPath f)))] :when (not (kept? p))]
                    p)]
        (spit mf (pr-str (vec (sort files))))
        (count files)))))

;; On a case-insensitive disk, writing Foo over an existing foo keeps the name foo, and the
;; (case-sensitive) server then 404s /Foo: delete the old file first.
(defn- fix-case! [names ^java.io.File f]
  (when (and (.exists f) (not ((names (.getParentFile f)) (.getName f))))
    (io/delete-file f)))

(defn- write-if-changed! [^java.io.File f ^String s]
  (when-not (and (.isFile f) (= s (slurp f)))
    (io/make-parents f)
    (spit f s)
    true))

(defn- copy-if-changed! [^java.io.File src ^java.io.File dst]
  (when-not (and (.isFile dst) (= (.length src) (.length dst)) (= (.lastModified src) (.lastModified dst)))
    (io/make-parents dst)
    (io/copy src dst)
    (.setLastModified dst (.lastModified src))
    true))

(defn- launcher
  "A top-level index.html for a site in folder dir (out): a redirect to where out's index.html goes."
  [out dir]
  (let [f      (io/file out "index.html")
        target (str dir "/" (or (when (.isFile f)
                                  (some->> (slurp f) (re-find #"content=\"\d+;\s*url=([^\"]+)\"") second
                                           (#(str/replace % "&amp;" "&"))))
                                "index.html"))]
    (str (h/html {:mode :html}
                 [:html [:head [:meta {:charset "utf-8"}]
                         [:meta {:http-equiv "refresh" :content (str "0; url=" target)}]]
                  [:body [:p "Opening " [:a {:href target} "the site"] "…"]]]))))

(defn zip!
  "Write zip-file holding the files at paths (relative to out) in a folder dir (default site), with an
  index.html beside it that opens the site: unpacked, there's one thing to click."
  [out paths zip-file & [dir]]
  (let [dir  (or dir "site")
        outd (io/file out) zf (io/file zip-file)
        tmp  (io/file (str zip-file ".tmp"))
        time (.lastModified (io/file outd "index.html"))]
    (io/make-parents zf)
    (with-open [z (java.util.zip.ZipOutputStream. (io/output-stream tmp))]
      (.putNextEntry z (doto (java.util.zip.ZipEntry. "index.html") (.setTime time)))
      (.write z (.getBytes ^String (launcher out dir) "UTF-8"))
      (.closeEntry z)
      (doseq [p (sort paths) :let [f (io/file outd p)] :when (.isFile f)]
        (.putNextEntry z (doto (java.util.zip.ZipEntry. (str dir "/" p)) (.setTime (.lastModified f))))
        (io/copy f z)
        (.closeEntry z)))
    (java.nio.file.Files/move (.toPath tmp) (.toPath zf)
                              (into-array java.nio.file.CopyOption [java.nio.file.StandardCopyOption/REPLACE_EXISTING]))
    (str zf)))

(declare write-flat!)

(defn write!
  "Write a site into out: files {path text} and copies [[path File] ...] if changed, and the statics
  from :static-dir into assets/ (each replacing a bundled file of the same name); delete what the
  previous write (out's manifest) wrote that's gone. With :zip (a path), also write the site there as
  a zip, and with :one-file (a path) as one HTML file (site/onefile.clj), when anything changed or
  it's missing. With :nest (a folder name, eg \"site\") the site goes in out/<nest>/, with only an
  index.html that opens it beside it: the layout of the zip. Returns counts."
  [ctx out files copies]
  (if-let [dir (:nest ctx)]
    (let [top (io/file out)
          mf  (io/file top manifest-name)]
      ;; a flat build there before: take its files away
      (when (.isFile mf)
        (doseq [p (edn/read-string (slurp mf))] (io/delete-file (io/file top p) true))
        (io/delete-file mf true)
        (doseq [^java.io.File d (reverse (file-seq top))
                :when (and (.isDirectory d) (not= d top) (empty? (.list d)))]
          (.delete d)))
      (let [r (write! (-> ctx (dissoc :nest) (assoc :zip-dir dir)) (io/file top dir) files copies)]
        (write-if-changed! (io/file top "index.html") (launcher (io/file top dir) dir))
        r))
    (write-flat! ctx out files copies)))

(defn- write-flat!
  [ctx out files copies]
  (let [outd    (io/file out)
        statics (for [^java.io.File f (some-> (:static-dir ctx) io/file .listFiles)
                      :when (and (.isFile f) (not (re-find #"^[#.]|^README" (.getName f))))]
                  [(str "assets/" (.getName f)) f])
        files   (apply dissoc files (map first statics))
        mf      (io/file outd manifest-name)
        before  (if (.isFile mf) (set (edn/read-string (slurp mf))) #{})
        now     (set (concat (keys files) (map first statics) (map first copies)))
        names   (memoize (fn [^java.io.File d] (set (.list d))))
        written (count (filter identity (for [[p s] files :let [f (io/file outd p)]]
                                          (do (fix-case! names f) (write-if-changed! f s)))))
        copied  (count (filter identity (for [[p src] (concat statics copies) :let [f (io/file outd p)]]
                                          (do (fix-case! names f) (copy-if-changed! src f)))))
        ;; on a case-insensitive disk, deleting Index.html would delete index.html
        lower   (set (map str/lower-case now))
        gone    (remove #(or (now %) (lower (str/lower-case %))) before)]
    (doseq [p gone] (io/delete-file (io/file outd p) true))
    (spit mf (pr-str (vec (sort now))))
    (let [changed? (pos? (+ written copied (count gone)))
          due      #(when (and % (or changed? (not (.isFile (io/file %))))) %)]
      (merge {:written written :copied copied :deleted (count gone)}
             (when-let [z (due (:zip ctx))] {:zip (zip! out now z (:zip-dir ctx))})
             (when-let [f (due (:one-file ctx))] {:one-file (onefile/write! out now f)})))))

(defn build!
  "Write the site into out (see write!): pages, index.html and bundled assets, referenced graph images
  into assets/, local files that file: links reach into :linked-files-dir (default linked-files/).
  Returns counts (:linked: files from file: links; :missing: file: URLs naming no file)."
  [ctx out]
  (let [linked (some-> (:linked ctx) deref)
        extra  (group-by #(string? (val %)) (:files linked))
        r      (write! ctx out (into (outputs ctx) (extra true))
                       (concat (for [p (image-files ctx)
                                     :let [f (io/file (:graph-dir ctx) "assets" p)] :when (.isFile f)]
                                 [(str "assets/" p) f])
                               (extra false)))]
    (merge {:pages (count (:slugs ctx))} (dissoc r :zip :one-file)
           {:linked (count (:files linked)) :missing (:missing linked [])}
           (select-keys r [:zip :one-file]))))
