(ns hyperphor.thirdmind.site.repo
  "A site from a repo, or any directory, of markdown files (design/repo-man.md, level 0). Each .md
  file is a page, rendered with commonmark (GFM tables, strikethrough, task lists, footnotes,
  GitHub-style heading anchors). Each directory holding pages gets a listing page too; the root's is
  the Directory page. Relative links between files become site links. Links to other local files copy
  them into the site (site/files) at their paths in the repo. A file named in a code span or in plain
  text (`docs/X.md`, X.md) becomes a link when it names a page. Search, the Index grid and the maps
  work as on a graph's site, and with :suffix-links? the site works opened from disk.
  Settings are the config's :site, as for a graph, with :main-page a path (default README.md) and
  :exclude regexes over paths (files git ignores, and dot files, are always left out); file: links to
  files outside the repo are left as they are unless :outside-files?. With :guides,
  a JSON file of reading guides and a classification of the files (an LLM's work, see read-guides),
  there are Guides pages too (level 1)."
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as sh]
            [clojure.data.json :as json]
            [clojure.string :as str]
            [hiccup.util :refer [escape-html raw-string]]
            [hiccup2.core :as h]
            [hyperphor.thirdmind.site.files :as files]
            [hyperphor.thirdmind.site.render :as render])
  (:import (java.io File)
           (java.net URLDecoder)
           (org.commonmark.ext.autolink AutolinkExtension)
           (org.commonmark.ext.footnotes FootnotesExtension)
           (org.commonmark.ext.gfm.strikethrough StrikethroughExtension)
           (org.commonmark.ext.gfm.tables TablesExtension)
           (org.commonmark.ext.task.list.items TaskListItemsExtension)
           (org.commonmark.node Code Heading Node Text)
           (org.commonmark.parser Parser)
           (org.commonmark.renderer.html AttributeProvider AttributeProviderFactory HtmlRenderer)))

;;; The files

(def default-exclude
  "Paths left out: dot files and dirs, and installed packages."
  [#"(^|/)\." #"(^|/)node_modules/" #"(^|/)site-packages/" #"(^|/)__pycache__/"])

(defn- git? [dir] (.exists (io/file dir ".git")))

(defn- git [dir & args] (:out (apply sh/sh "git" "-C" (str dir) args)))

(defn repo-files
  "Paths (relative, with /) of the files in dir: git's tracked and untracked but not ignored ones if
  dir is a git repo, else all; less those matching an exclude regex."
  [dir exclude]
  (let [d     (.getCanonicalFile (io/file dir))
        paths (if (git? d)
                (str/split (git d "ls-files" "-z" "--cached" "--others" "--exclude-standard") #"\u0000")
                (for [^File f (file-seq d) :when (.isFile f)]
                  (str/replace (str (.relativize (.toPath d) (.toPath f))) File/separator "/")))]
    (sort (distinct (for [p paths
                          :when (and (not (str/blank? p)) (.isFile (io/file d p))
                                     (not (some #(re-find % p) exclude)))]
                      p)))))

(defn- md? [p] (boolean (re-find #"(?i)\.(md|markdown)$" p)))

(defn- dir-of [p] (let [i (str/last-index-of p "/")] (if i (subs p 0 i) "")))

(defn- base-name [p] (subs p (inc (or (str/last-index-of p "/") -1))))

(defn- dirs-of
  "p's directory and its ancestors, up to the root (\"\")."
  [p]
  (take-while some? (iterate #(when (seq %) (dir-of %)) (dir-of p))))

(defn- slug-part [s] (str/replace s #"[^\p{L}\p{N}._~-]+" "-"))

(defn page-slug
  "A page's file name: its path less .md, with / as . (docs/A B.md → docs.A-B)."
  [path]
  (slug-part (str/replace (str/replace path #"(?i)\.(md|markdown)$" "") "/" ".")))

(defn dir-slug
  "A directory's listing page: Dir, or Dir.<path with / as .>."
  [dir]
  (if (= dir "") "Dir" (str "Dir." (slug-part (str/replace dir "/" ".")))))

;;; Markdown

(def ^:private extensions
  [(AutolinkExtension/create) (TablesExtension/create) (StrikethroughExtension/create)
   (TaskListItemsExtension/create) (FootnotesExtension/create)])

(def ^:private parser (-> (Parser/builder) (.extensions extensions) .build))

(defn- node-text [^Node n]
  (cond (instance? Text n) (.getLiteral ^Text n)
        (instance? Code n) (.getLiteral ^Code n)
        :else (apply str (map node-text (take-while some? (iterate #(.getNext ^Node %) (.getFirstChild n)))))))

(defn heading-id
  "GitHub's anchor for a heading's text: lower case, punctuation dropped, spaces as -."
  [text]
  (-> (str/lower-case text) (str/replace #"[^\p{L}\p{N}\p{M}_\- ]" "") (str/replace " " "-")))

(def ^:private heading-ids
  ;; ids on headings, numbered within a document as GitHub does (x, x-1, x-2); one per render
  (reify AttributeProviderFactory
    (create [_ _]
      (let [seen (atom {})]
        (reify AttributeProvider
          (setAttributes [_ node _ attrs]
            (when (instance? Heading node)
              (let [id (heading-id (node-text node))
                    n  (get @seen id 0)]
                (swap! seen update id (fnil inc 0))
                (.put attrs "id" (if (zero? n) id (str id "-" n)))))))))))

(def ^:private renderer
  (-> (HtmlRenderer/builder) (.extensions extensions) (.attributeProviderFactory heading-ids) .build))

(defn markdown->html [md] (.render ^HtmlRenderer renderer (.parse ^Parser parser md)))

(def ^:private front-matter-re #"(?s)\A---\r?\n.*?\r?\n---\r?\n")

(defn split-title
  "[title body]: md's first-line # heading (after any front matter) and the rest, or [nil md]."
  [md]
  (let [md (str/replace-first md front-matter-re "")]
    (if-let [[m t] (re-find #"\A\s*#\s+(.+?)\s*#*\s*(?:\r?\n|\z)" md)]
      [t (subs md (count m))]
      [nil md])))

(defn inline-html
  "A title's markdown as inline HTML."
  [md]
  (str/replace (str/trim (markdown->html md)) #"(?s)\A<p>(.*)</p>\z" "$1"))

;;; Resolving refs

(defn- under-root
  "The path in root of the file or dir that `path` (relative to dir, or to root if it starts with /)
  names, if it's in root: \"\" for root itself."
  [^File root dir path]
  (let [rel (if (str/starts-with? path "/") (str/replace path #"^/+" "") (str (when (seq dir) (str dir "/")) path))
        f   (.normalize (.toPath (if (str/blank? rel) root (io/file root rel))))
        r (.toPath root)]
    (when (.startsWith f r)
      (str/replace (str (.relativize r f)) File/separator "/"))))

(defn- decode [s] (try (URLDecoder/decode (str/replace s "+" "%2B") "UTF-8") (catch Exception _ s)))

(defn- split-tail [ref]
  (if-let [i (some->> (re-find #"[?#]" ref) (str/index-of ref))] [(subs ref 0 i) (subs ref i)] [ref ""]))

(defn- dir-target
  "What a link to directory d goes to: its README's page, else its listing page, else nil."
  [{:keys [pages dirs]} d]
  (let [pre (if (= d "") "" (str d "/"))]
    (or (some #(when (pages (str pre %)) [:page (str pre %)]) ["README.md" "readme.md" "Readme.md" "index.md"])
        (when (dirs d) [:dir d]))))

(defn resolve-link
  "What a relative link (href or src) in page path goes to: [:page path], [:dir path], [:file path]
  (another file in the repo), :outside (out of the repo), or nil (no such file)."
  [{:keys [^File root pages files] :as site} path ref]
  (let [[p _] (split-tail ref)
        p     (decode p)]
    (if (str/blank? p)
      [:page path]
      (if-let [q (under-root root (dir-of path) p)]
        (cond (pages q)                           [:page q]
              (files q)                           [:file q]
              (.isDirectory (io/file root q))     (or (dir-target site q) [:file-dir q])
              (.isFile (io/file root q))          [:file q]
              :else                               nil)
        :outside))))

(defn resolve-mention
  "The page or directory a path named in text from page path means, if any: relative to path's dir,
  to the root, or the one page whose path ends with it."
  [{:keys [pages page-paths] :as site} path text]
  (let [t (str/replace text #"/$" "")]
    (or (some #(let [r (resolve-link site path %)] (when (and (vector? r) (#{:page :dir} (first r))) r))
              [t (str "/" t)])
        (when (md? t)
          (let [hits (filter #(or (= % t) (str/ends-with? % (str "/" t))) page-paths)]
            (when (= 1 (count hits)) [:page (first hits)]))))))

;;; Pages

(defn- abs-url
  "A file: URL for the file at path in root (site/files copies what these name)."
  [^File root path]
  (str "file://" (files/url-path (str (.getPath root) "/" path))))

(defn- target-href [{:keys [ctx root]} [kind p] tail]
  (case kind
    :page (str (render/href ctx (page-slug p)) tail)
    :dir  (str (render/href ctx (dir-slug p)) tail)
    :file (str (abs-url root p) tail)
    nil))

(defn- external? [ref] (re-find #"^(?:[A-Za-z][A-Za-z0-9+.\-]*:|//|#)" ref))

(defn- link-refs
  "Page path's html with relative hrefs and srcs resolved: to pages, listing pages, or file: URLs for
  site/files to copy. A link to nothing in the repo loses its href (class missing)."
  [site path html]
  (str/replace html #"(<a\s+)?(href|src)=\"([^\"]*)\""
               (fn [[m a attr ref]]
                 (let [ref' (str/replace ref "&amp;" "&")]
                   (if (or (external? ref') (str/blank? ref'))
                     m
                     (let [t (resolve-link site path ref')]
                       (if-let [h (when (vector? t) (target-href site t (second (split-tail ref'))))]
                         (str a attr "=\"" (str/replace h "&" "&amp;") "\"")
                         (if a
                           (str a "class=\"missing\" title=\"" (cond (= t :outside) "outside the repo: "
                                                                   (vector? t)     "a directory with no pages: "
                                                                   :else           "no such file: ")
                                (str/replace ref "\"" "&quot;") "\"")
                           m))))))))

(def ^:private mention-re #"(?<![\w/.-])(?:[\w.~-]+/)*[\w.~-]*\w\.md(?:#[\w-]+)?(?![\w/-])")

(defn- link-mentions
  "Code spans and plain text naming a page (`docs/X.md`, X.md) as links, outside existing links and
  code blocks."
  [site path html]
  (let [link (fn [text inner]
               (let [[p tail] (split-tail (str/replace text "&amp;" "&"))
                     t (resolve-mention site path p)]
                 (if (and t (not= t [:page path]))
                   (str "<a class=\"pagelink\" href=\"" (target-href site t tail) "\">" inner "</a>")
                   inner)))]
    (str/replace html #"(?s)<pre\b.*?</pre>|<a\b.*?</a>|<code>([^<]*)</code>|<[^>]*>|[^<]+"
                 (fn [[m code]]
                   (cond code (link code m)
                         (str/starts-with? m "<") m
                         :else (str/replace m mention-re #(link % %)))))))

(defn- tidy
  "Markup for the site's CSS: tables as Bootstrap tables, external links in a new tab."
  [html]
  (-> html
      (str/replace "<table>" "<table class=\"table table-sm table-bordered\">")
      (str/replace #"<a href=\"(https?:[^\"]*)\"" "<a class=\"external\" href=\"$1\" target=\"_blank\"")))

(defn- load-page [^File root path]
  (let [md          (slurp (io/file root path))
        [title body] (split-title md)
        name        (str/replace (base-name path) #"(?i)\.(md|markdown)$" "")
        title       (or title (if (re-find #"(?i)^readme$" name)
                                (str (if (= "" (dir-of path)) (.getName root) (base-name (dir-of path))) " README")
                                name))]
    {:path path :slug (page-slug path) :title-md title
     :title (or (not-empty (render/plain (inline-html title))) name) :body body}))

;;; Site structure: git dates, links, depths

(defn- git-dates
  "{path yyyy-mm-dd} of each file's last commit, for a git repo."
  [^File root]
  (when (git? root)
    (loop [[l & ls] (str/split-lines (git root "log" "--format=%x01%cs" "--name-only")), day nil, acc {}]
      (cond (nil? l)                       acc
            (str/starts-with? l "\u0001")  (recur ls (subs l 1) acc)
            (or (str/blank? l) (acc l))    (recur ls day acc)
            :else                          (recur ls day (assoc acc l day))))))

(defn- page-hrefs
  "The pages page html links to (paths), from its hrefs."
  [{:keys [by-href]} html]
  (set (keep #(by-href (first (split-tail (second %)))) (re-seq #"href=\"([^\"]*)\"" html))))

(defn- depths
  "{path steps} from the main page, following links and from a README to the pages under it;
  pages not reached one more than the furthest."
  [main out]
  (let [d (loop [front [main] seen {main 0} n 0]
            (if (empty? front)
              seen
              (let [nxt (distinct (remove seen (mapcat out front)))]
                (recur nxt (into seen (map vector nxt (repeat (inc n)))) (inc n)))))
        far (inc (apply max 0 (vals d)))]
    (fn [p] (get d p far))))

;;; Guides (repo-man level 1): reading paths and classification an LLM wrote, read from :guides,
;;; a JSON file:
;;;   {"title": "Guides", "intro": "markdown",
;;;    "kinds":  [{"id": "design", "label": "Design docs and specs"}, ...],
;;;    "guides": [{"id": "start-here", "title": "Start here", "summary": "markdown", "track": true,
;;;                "sections": [{"title": "...", "text": "markdown",
;;;                              "pages": ["README.md", {"path": "x/Y.md", "note": "markdown"}, ...]}]}],
;;;    "pages":  {"x/Y.md": {"kind": "design", "summary": "one line"}, ...}}
;;; A track is read in order (numbered); a topic guide is its main document, then the details.

(defn read-guides
  "The guides file, normalized: :guides with each section's :pages as [{:path :note}]."
  [file]
  (let [g (json/read-str (slurp file))]
    {:title  (get g "title" "Guides")
     :intro  (get g "intro")
     :kinds  (vec (for [k (get g "kinds")] [(get k "id") (get k "label" (get k "id"))]))
     :pages  (get g "pages" {})
     :guides (vec (for [x (get g "guides")]
                    {:id (get x "id") :title (get x "title") :summary (get x "summary") :track? (boolean (get x "track"))
                     :sections (vec (for [sc (get x "sections")]
                                      {:title (get sc "title") :text (get sc "text")
                                       :pages (vec (for [it (get sc "pages")]
                                                     (if (string? it) {:path it} {:path (get it "path") :note (get it "note")})))}))}))}))

(defn guide-slug [id] (str "Guide." (slug-part id)))

(defn- guide-paths [g] (mapv :path (mapcat :pages (:sections g))))

(defn- md-inline [s] (raw-string (inline-html (str s))))

(defn- md-block [s] (when s (raw-string (markdown->html (str s)))))

;;; Rendering

(defn- page-a [{:keys [ctx page-of]} p & [text]]
  [:a.pagelink {:href (render/href ctx (page-slug p))} (or text (:title (page-of p)))])

(defn- info [{:keys [guides]} p] (get-in guides [:pages p]))

(defn- kind-badge [{:keys [guides] :as site} p]
  (when-let [k (get (info site p) "kind")]
    [:span.kind {:class (str "kind-" (slug-part k))} (or (some (fn [[id label]] (when (= id k) label)) (:kinds guides)) k)]))

(defn- breadcrumb [{:keys [ctx root dirs]} path]
  (let [ds (reverse (rest (take-while some? (iterate #(when (seq %) (dir-of %)) path))))]
    (into [:span.repo-path]
          (concat (for [d ds :let [label (if (= d "") (.getName ^File root) (base-name d))]]
                    (list (if (dirs d) [:a.pagelink {:href (render/href ctx (dir-slug d))} label] label) " / "))
                  [(if (dirs path) "" [:span.file (base-name path)])]))))

(defn- source-link [{:keys [source-url]} path]
  (when source-url (list " · " [:a.external {:href (str source-url path) :target "_blank"} "source"])))

(defn- toc [html]
  (for [[_ lvl id inner] (re-seq #"(?s)<h([2-4]) id=\"([^\"]*)\">(.*?)</h\1>" html)]
    [(Integer/parseInt lvl) id (render/plain inner)]))

(defn- contents-widget [html]
  (let [hs (toc html)]
    (when (> (count hs) 2)
      (render/card "Page Contents"
                   [:ul.ulz (for [[lvl a text] hs]
                              [:li [:span {:style (str "width: " (* 15 (- lvl 2)) "px;")}] [:a {:href (str "#" a)} text]])]))))

(defn- listing
  "Hiccup for directory d: its subdirectories, then its pages (current marked; with summaries? their
  summaries)."
  [{:keys [ctx dirs by-dir page-of] :as site} d current & [summaries?]]
  [:ul.ulz
   (for [s (sort (filter #(= d (dir-of %)) (disj dirs "")))]
     [:li [:a.pagelink {:href (render/href ctx (dir-slug s))} (base-name s) "/"]])
   (for [p (by-dir d)]
     [:li (if (= p current) [:b (:title (page-of p))] (page-a site p))
      (when summaries? (when-let [sm (get (info site p) "summary")] [:span.summary " — " (md-inline sm)]))])])

(defn- dir-widget [{:keys [ctx root] :as site} path]
  (let [d (dir-of path)]
    (render/card [:a.pagelink {:href (render/href ctx (dir-slug d))} (if (= d "") (.getName ^File root) (str d "/"))]
                 (listing site d path))))

(defn- incoming-widget [{:keys [ctx incoming page-of] :as site} path]
  (when-let [ps (seq (sort-by #(str/lower-case (:title (page-of %))) (incoming path)))]
    (render/card "Incoming links" [:ul.ulz (for [p ps] [:li (page-a site p)])])))

(defn- guides-widget
  "Where path sits in each guide that has it: the step, and the previous and next documents."
  [{:keys [ctx guides] :as site} path]
  (when-let [gs (seq (for [g (:guides guides) :let [ps (guide-paths g) i (.indexOf ^java.util.List ps path)] :when (>= i 0)]
                       [g ps i]))]
    (render/card [:a.pagelink {:href (render/href ctx "Guides")} "In the guides"]
                 [:ul.ulz
                  (for [[g ps i] gs]
                    [:li.guide-step
                     [:div [:a.pagelink {:href (render/href ctx (guide-slug (:id g)))} (:title g)]
                      [:span.summary " " (inc i) " of " (count ps)]]
                     [:div.prevnext
                      (when (pos? i) (list "← " (page-a site (ps (dec i)))))
                      (when (and (pos? i) (< (inc i) (count ps))) [:br])
                      (when (< (inc i) (count ps)) (list "→ " (page-a site (ps (inc i)))))]])])))

(defn- page-frame [{:keys [ctx page-of] :as site} {:keys [title title-html slug contents widgets]}]
  (str (h/html
        (render/layout ctx {:title title :title-html title-html :slug slug :contents contents
                            :head-extra (when (:map-widget? ctx true) (render/vega-head ctx))
                            :widgets (concat [(when (> (count page-of) 1) render/search-widget)] widgets)}))))

(defn- page-html [{:keys [ctx] :as site} {:keys [path slug title title-md]} html]
  (page-frame site {:title title :title-html (inline-html title-md) :slug slug
                    :contents [:div [:div.repo-head (breadcrumb site path) (source-link site path)
                                     (when-let [b (kind-badge site path)] (list " " b))]
                               (when-let [sm (get (info site path) "summary")] [:p.lede (md-inline sm)])
                               [:hr] [:div.mdoc (raw-string html)] [:hr]]
                    :widgets [(guides-widget site path) (contents-widget html)
                              (when (:map-widget? ctx true) (render/map-widget ctx slug))
                              (dir-widget site path) (incoming-widget site path)]}))

(defn- dir-html [{:keys [ctx root] :as site} d]
  (let [readme (when-let [[k p] (dir-target site d)] (when (= k :page) p))]
    (page-frame site {:title (if (= d "") (.getName ^File root) (str d "/"))
                      :title-html (escape-html (if (= d "") (.getName ^File root) (str d "/")))
                      :slug (dir-slug d)
                      :contents [:div [:div.repo-head (breadcrumb site d)] [:hr]
                                 (when readme [:p "See " (page-a site readme (base-name readme))])
                                 [:div.mdoc (listing site d nil true)]]
                      :widgets []})))

(defn- doc-item
  "A document in a guide or list: link, kind (unless badge? false), then the note (or its summary)."
  [{:keys [pages] :as site} p note & [badge?]]
  (if (pages p)
    (list (page-a site p) (when (not= badge? false) (list " " (kind-badge site p)))
          (when-let [t (or note (get (info site p) "summary"))] [:div.summary (md-inline t)]))
    [:span.missing p]))

(defn- guide-html [{:keys [ctx guides] :as site} g]
  (let [starts (reductions + 1 (map (comp count :pages) (:sections g)))]
    (page-frame site {:title (render/plain (inline-html (:title g))) :title-html (inline-html (:title g))
                      :slug (guide-slug (:id g))
                      :contents [:div [:div.repo-head [:a.pagelink {:href (render/href ctx "Guides")} (:title guides)]
                                       " · " (if (:track? g) "a reading track" "a topic guide")]
                                 (when (:summary g) [:div.lede (md-block (:summary g))])
                                 [:hr]
                                 (into [:div.mdoc.guide]
                                       (for [[sc start] (map vector (:sections g) starts)]
                                         (list (when-not (str/blank? (:title sc)) [:h2 {:id (heading-id (:title sc))} (md-inline (:title sc))])
                                               (md-block (:text sc))
                                               [(if (:track? g) :ol :ul) (when (:track? g) {:start start})
                                                (for [{:keys [path note]} (:pages sc)] [:li (doc-item site path note)])])))]
                      :widgets [(render/card "Other guides"
                                             [:ul.ulz (for [o (:guides guides) :when (not= o g)]
                                                        [:li [:a.pagelink {:href (render/href ctx (guide-slug (:id o)))} (md-inline (:title o))]])])]})))

(defn- guides-home [{:keys [ctx guides page-paths page-of] :as site}]
  (let [by-kind (group-by #(get (info site %) "kind") page-paths)
        kinds   (concat (:kinds guides) (for [k (sort (remove (set (map first (:kinds guides))) (keys by-kind))) :when k] [k k]))]
    (page-frame site {:title (:title guides) :title-html (escape-html (:title guides)) :slug "Guides"
                      :contents [:div (when (:intro guides) [:div.lede (md-block (:intro guides))]) [:hr]
                                 [:div.mdoc
                                  [:ul.guides
                                   (for [g (:guides guides)]
                                     [:li [:a.pagelink {:href (render/href ctx (guide-slug (:id g)))} (md-inline (:title g))]
                                      [:span.summary " · " (if (:track? g) "track" "topic") ", " (count (guide-paths g)) " documents"]
                                      (when (:summary g) [:div.summary (md-block (:summary g))])])]
                                  [:h2 {:id "by-kind"} "Every document, by kind"]
                                  (for [[k label] kinds :when (by-kind k)]
                                    (list [:h3 {:id (str "kind-" (slug-part k))} label " " [:span.summary "(" (count (by-kind k)) ")"]]
                                          [:ul (for [p (sort-by #(str/lower-case (:title (page-of %))) (by-kind k))]
                                                 [:li (doc-item site p nil false)])]))
                                  (when-let [ps (seq (by-kind nil))]
                                    (list [:h3 "Not classified"] [:ul (for [p ps] [:li (page-a site p)])]))]]
                      :widgets [(render/card "Guides" [:ul.ulz (for [g (:guides guides)]
                                                                 [:li [:a.pagelink {:href (render/href ctx (guide-slug (:id g)))} (md-inline (:title g))]])])]})))

;;; The site

(defn- file-links
  "html with file: URLs in href and src pointed at their copies in the site, where plan has one."
  [plan html]
  (str/replace html #"(href|src)=\"(file:[^\"]*)\""
               (fn [[m attr url]]
                 (if-let [h ((:href plan) (str/replace url "&amp;" "&"))]
                   (str attr "=\"" (str/replace h "&" "&amp;") "\"")
                   m))))

(defn- source-url
  "The URL prefix for viewing a file's source: :source-url, else GitHub's for the origin remote's
  default branch."
  [root settings]
  (or (:source-url settings)
      (when (git? root)
        (let [remote (str/trim (git root "remote" "get-url" "origin"))
              branch (str/replace (str/trim (git root "rev-parse" "--abbrev-ref" "origin/HEAD")) #"^origin/" "")]
          (when-let [[_ repo] (re-find #"github\.com[:/](.+?)(?:\.git)?$" remote)]
            (str "https://github.com/" repo "/blob/" (if (str/blank? branch) "main" branch) "/"))))))

(defn- page-order
  "A dir's pages: README first, then by title."
  [page-of ps]
  (sort-by (fn [p] [(if (re-find #"(?i)^readme\.md$" (base-name p)) 0 1) (str/lower-case (:title (page-of p)))]) ps))

(defn status
  "Where the :guides file stands against repo's markdown files, for keeping it current as they change:
  :pages, all of them; :unclassified, those with no kind in it; :unknown, paths it names that aren't
  pages (moved or deleted); :unguided, pages no guide lists. A missing guides file classifies nothing."
  [repo settings]
  (let [root   (.getCanonicalFile (io/file repo))
        paths  (filter md? (repo-files root (concat default-exclude (map re-pattern (:exclude settings)))))
        page?  (set paths)
        g      (some-> (:guides settings) io/file (#(when (.isFile ^File %) (read-guides %))))
        guided (set (mapcat guide-paths (:guides g)))]
    {:guides       (:guides settings)
     :exists?      (boolean g)
     :pages        (vec paths)
     :unclassified (vec (remove #(get-in g [:pages % "kind"]) paths))
     :unknown      (vec (sort (distinct (remove page? (concat guided (keys (:pages g)))))))
     :unguided     (vec (remove guided paths))}))

(defn build!
  "Write the site for the markdown files in repo into out (see render/write!). settings: the config's
  :site; with :guides (a JSON file, see read-guides) also the Guides pages, and :main-page may be
  \"Guides\". Returns counts, and :guide-missing: paths the guides name that aren't pages."
  [repo settings out]
  (let [root    (.getCanonicalFile (io/file repo))
        all     (repo-files root (concat default-exclude (map re-pattern (:exclude settings))))
        paths   (filter md? all)
        page-of (into {} (for [p paths] [p (load-page root p)]))
        guides  (some-> (:guides settings) io/file (#(when (.isFile ^File %) (read-guides %)))) ; none written yet: no Guides
        main    (:main-page settings "README.md")
        home?   (and guides (= main "Guides"))
        _       (when-not (or home? (page-of main)) (throw (ex-info (str "No main page " main " in " root) {})))
        ctx     (merge {:navbar (into (if guides [["Guides" "Guides"]] [])
                                      [["Directory" "Dir"] ["All Pages" "Index"] ["Map" "Map"]])}
                       settings
                       {:main-slug (if home? "Guides" (page-slug main))
                        :brand (:brand settings (:short-title settings (.getName root)))
                        :canon (constantly nil) :slugs {}})
        site    {:ctx ctx :root root :pages (set paths) :page-paths paths :files (set all)
                 :dirs (set (mapcat dirs-of paths)) :page-of page-of :guides guides
                 :by-dir (into {} (for [[d ps] (group-by dir-of paths)] [d (page-order page-of ps)]))
                 :source-url (source-url root settings)
                 :by-href (into {} (for [p paths] [(render/href ctx (page-slug p)) p]))}
        html0   (into {} (for [p paths]
                           [p (->> (markdown->html (:body (page-of p))) (link-refs site p) (link-mentions site p) tidy)]))
        ;; file: links out of the repo are left alone (and not crawled) unless :outside-files?
        mine?   (fn [u] (or (:outside-files? settings)
                            (some-> (files/file-url-path u) io/file .getCanonicalFile .toPath (.startsWith (.toPath root)))))
        plan    (files/plan (for [x (vals html0), [_ u] (re-seq #"(?:href|src)=\"(file:[^\"]*)\"" x)
                                  :let [u (str/replace u "&amp;" "&")] :when (mine? u)]
                              u)
                            (:linked-files-dir settings "files") root)
        html    (into {} (for [[p x] html0] [p (file-links plan x)]))
        ;; the README nearest above p (in its dir, or an ancestor's for a README)
        readme  (fn [p] (some #(when-let [[k r] (dir-target site %)] (when (and (= k :page) (not= r p)) r)) (dirs-of p)))
        links   (into {} (for [p paths] [p (disj (page-hrefs site (html p)) p)]))
        ;; map nodes: pages by path, and guides as "guide:<id>" under "guides"
        gkey    #(str "guide:" (:id %))
        gs      (:guides guides)
        ;; for the map and depths: links, a README to the pages under it, a guide to its documents
        down    (merge-with into links (group-by readme (filter readme paths))
                            (into {} (for [g gs] [(gkey g) (filterv page-of (guide-paths g))]))
                            (when guides {"guides" (mapv gkey gs)}))
        start   (cond home? "guides" (page-of main) main)
        depth   (depths start #(get down % []))
        site    (assoc site :incoming (reduce (fn [m [p ts]] (reduce #(update %1 %2 (fnil conj #{}) p) m ts)) {} links))
        dates   (git-dates root)
        gnodes  (concat (for [g gs] [(gkey g) (render/plain (inline-html (:title g))) (guide-slug (:id g))])
                        (when guides [["guides" (:title guides) "Guides"]]))
        nodes   (vec (sort-by #(str/lower-case (second %))
                              (concat (for [p paths] [p (:title (page-of p)) (page-slug p)]) gnodes)))
        idx     (zipmap (map first nodes) (range))
        gpages  (when guides (cons ["Guides" (guides-home site)] (for [g gs] [(guide-slug (:id g)) (guide-html site g)])))
        ghtml   (into {} gpages)
        index   (json/write-str
                 (vec (map-indexed (fn [i [k title slug]]
                                     (let [body (render/plain (or (html k) (ghtml slug) ""))]
                                       (cond-> {:id i :url (render/href ctx slug) :title title :body body
                                                :depth (depth k) :size (count body)}
                                         (page-of k) (assoc :date (or (get dates k)
                                                                      (render/iso-day (.lastModified (io/file root k))))))))
                                   nodes))
                 :escape-slash false)
        edges   (set (for [[p ts] down, t ts :let [a (idx p) b (idx t)] :when (and a b (not= a b))]
                       [(min a b) (max a b)]))
        nbrs    (reduce (fn [v [a b]] (-> v (update a conj b) (update b conj a))) (vec (repeat (count nodes) [])) edges)
        mapj    (json/write-str {:nodes (for [[k title slug] nodes] {:name title :link (render/href ctx slug)
                                                                     :depth (depth k) :entry (= k start)})
                                 :nbrs  (map sort nbrs)}
                                :escape-slash false)
        pages   (concat (for [p paths] [(page-slug p) (page-html site (page-of p) (html p))])
                        (for [d (:dirs site)] [(dir-slug d) (dir-html site d)])
                        gpages)
        extra   (group-by #(string? (val %)) (:files plan))
        r       (render/write! ctx out (into (render/site-files ctx index mapj pages) (extra true)) (extra false))]
    (merge {:pages (count paths) :dirs (count (:dirs site))}
           (when guides {:guides (count gs)
                         :classified (count (filter #(get (info site %) "kind") paths))})
           (dissoc r :zip :one-file)
           {:linked (count (:files plan)) :missing (:missing plan)}
           (when guides
             {:guide-missing (vec (distinct (remove page-of (concat (mapcat guide-paths gs) (keys (:pages guides))))))})
           (select-keys r [:zip :one-file]))))
