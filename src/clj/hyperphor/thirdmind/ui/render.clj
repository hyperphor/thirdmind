(ns hyperphor.thirdmind.ui.render
  "Logseq block content → HTML. Wikilinks, tags and block refs become links; the rest is commonmark."
  (:require [clojure.string :as str]
            [hyperphor.thirdmind.parse :as parse])
  (:import [org.commonmark.parser Parser]
           [org.commonmark.renderer.html HtmlRenderer]
           [org.commonmark.ext.autolink AutolinkExtension]
           [org.commonmark.ext.gfm.tables TablesExtension]))

;;; Logseq refs are rewritten to inline HTML (outside code) before commonmark sees the text,
;;; using parse's regexes so rendered links match the refs ingest stored.

(def ^:private extensions [(AutolinkExtension/create) (TablesExtension/create)])
(def ^:private parser   (-> (Parser/builder) (.extensions extensions) .build))
(def ^:private renderer (-> (HtmlRenderer/builder) (.extensions extensions) .build))

(defn escape
  "HTML-escape s."
  [s]
  (str/escape (str s) {\& "&amp;" \< "&lt;" \> "&gt;" \" "&quot;"}))

;; Logseq (from Roam) writes italics as __x__, which commonmark would make bold
(def ^:private italic-re #"(?<![\w/])__([^_\s](?:[^\n]*?[^_\s])?)__(?![\w])")

(defn- label
  "Link text: HTML-escaped, code chars backslash-escaped; emphasis (eg __Title__) still renders."
  [s]
  (-> (escape s)
      (str/replace #"([\\`])" "\\\\$1")
      (str/replace italic-re "<em>$1</em>")))

(defn url-encode
  "Percent-encode s for a URL path or query (spaces as %20)."
  [s]
  (str/replace (java.net.URLEncoder/encode (str s) "UTF-8") "+" "%20"))

(defn tine-url
  "Link that opens page-name in Tine (its tine://page/<name> scheme, on the graph Tine has open)."
  [page-name]
  (str "tine://page/" (url-encode page-name)))

(defn page-href [key] (str "/page/" key))
(defn block-href [id] (str "/block/" (url-encode id)))

(defn- page-link [ctx name text class]
  (if-let [href-of (:page-href ctx)]
    (if-let [href (href-of name)]
      (format "<a class=\"%s\" href=\"%s\">%s</a>" (get ctx :link-class class) (escape href) (label text))
      ((get ctx :unlinked identity) (label text)))
    (let [key (:key ((:page ctx) name))]
      (format "<a class=\"%s%s\" href=\"%s\">%s</a>"
              class (if (:stub ((:page ctx) name)) " stub" "") (page-href key) (label text)))))

(defn- plain-text
  "First line of block content with refs reduced to their names, for block-ref labels."
  [content]
  (-> (first (str/split-lines (str content)))
      (str/replace #"^(?:>\s*|#+\s+)" "")
      (str/replace parse/wikilink-re "$1")
      (str/replace parse/block-ref-re "…")))

(defn- block-link [ctx id]
  (if-let [content ((:block ctx) id)]
    (if-let [href (if-let [f (:block-href ctx)] (f id) (block-href id))]
      (format "<a class=\"bref\" href=\"%s\">%s</a>" (escape href) (label (plain-text content)))
      (format "<span class=\"bref\">%s</span>" (label (plain-text content))))
    (if-let [f (:missing-block ctx)]
      (f id)
      (format "<span class=\"bref missing\">((%s))</span>" (escape id)))))

;;; Images and asset links. Logseq paths (../assets/...) often hold spaces and ?, which
;;; commonmark won't take as a destination, so these go straight to HTML too.

(def ^:private image-re #"!\[([^\]\n]*)\]\(([^)\n]+)\)(\{[^}\n]*\})?")
(def ^:private asset-link-re #"\[([^\]\n]*)\]\((\.\./assets/[^)\n]+)\)")
;; [label]([[Page]]): a page link with its own text
(def ^:private labeled-link-re #"\[([^\]\n]+)\]\(\[\[([^\[\]]+)\]\]\)")

(defn asset-href
  "Served URL for a link destination: ../assets/x → /assets/x (encoded); others unchanged."
  [dest]
  (if-let [[_ path] (re-matches #"\.\./assets/(.*)" (str/trim dest))]
    (str "/assets/" (str/join "/" (map url-encode (str/split path #"/"))))
    (str/trim dest)))

(defn- image [alt dest attrs]
  (let [width (some->> attrs (re-find #":width\s+(\d+)") second)]
    (format "<img src=\"%s\" alt=\"%s\"%s>" (escape (asset-href dest)) (escape alt)
            (if width (format " width=\"%s\"" width) ""))))

;;; {{macro arg}}

(def ^:private macro-re #"\{\{([A-Za-z][\w-]*)\s*((?:(?!\}\}).)*)\}\}")

(defn- macro-url
  "First URL in a macro arg (which may be a [title](url) link)."
  [arg]
  (re-find #"https?://[^\s)\]}]+" (str arg)))

(defn youtube-id [url]
  (or (second (re-find #"https://youtu\.be/([\w-]+)" url))
      (second (re-find #"https://(?:www\.|m\.)?youtube\.com/watch\?(?:.*&)?v=([\w-]+)" url))
      (second (re-find #"https://(?:www\.|m\.)?youtube\.com/(?:shorts|embed|live)/([\w-]+)" url))))

(defn- iframe [src vertical?]
  (format "<iframe class=\"video%s\" src=\"%s\" allow=\"encrypted-media; picture-in-picture\" allowfullscreen loading=\"lazy\"></iframe>"
          (if vertical? " vertical" "") (escape src)))

(defn- video [url]
  (if-let [id (some-> url youtube-id)]
    (iframe (str "https://www.youtube.com/embed/" id) (str/includes? url "/shorts/"))
    (if-let [id (some->> url (re-find #"https://vimeo\.com/(\d+)") second)]
      (iframe (str "https://player.vimeo.com/video/" id) false)
      (format "<a href=\"%s\">%s</a>" (escape url) (escape url)))))

;; widgets.js (added by the page layout when present) turns these into embedded tweets
(defn- tweet [url]
  (let [url (str/replace url #"^https://(?:www\.)?x\.com/" "https://twitter.com/")]
    (format "<blockquote class=\"twitter-tweet\"><a href=\"%s\">%s</a></blockquote>" (escape url) (escape url))))

(defn embed-src
  "The URL to put in an iframe for url: Spotify pages become their /embed/ player, others as given."
  [url]
  (if-let [[_ path] (re-matches #"https://open\.spotify\.com/(?:embed/)?((?:playlist|album|track|episode|show|artist)/[^?#\s]+).*" url)]
    (str "https://open.spotify.com/embed/" path)
    url))

(defn- generic-iframe
  "{{iframe url}}: url framed full width; Spotify single items get their short player."
  [url]
  (let [src (embed-src url)
        h   (if (re-find #"spotify\.com/embed/(?:track|episode)/" src) 152 400)]
    (format "<iframe class=\"embed\" src=\"%s\" style=\"width:100%%;height:%dpx;border:0;border-radius:12px\" allow=\"autoplay; clipboard-write; encrypted-media; fullscreen; picture-in-picture\" loading=\"lazy\"></iframe>"
            (escape src) h)))

(declare link-refs)

(defn- tag-link
  "A #tag: ctx's :tag-html for it if that gives one, else a link labelled (:tag-prefix, default #) + name."
  [ctx t]
  (or (when-let [f (:tag-html ctx)] (f t))
      (page-link ctx t (str (get ctx :tag-prefix "#") t) "tag")))

(defn- macro [ctx m name arg]
  (let [url (macro-url arg)]
    (case (str/lower-case name)
      ("tweet" "twitter") (if url (tweet url) (escape m))
      ("video" "youtube") (if url (video url) (escape m))
      "iframe"   (if url (generic-iframe url) (escape m))
      "embed"    (if-let [[_ id] (re-find parse/block-ref-re arg)]
                   (block-link ctx id)
                   (link-refs ctx arg))
      "sidenote" (if-let [f (:sidenote ctx)]
                   (f (link-refs ctx arg))
                   (str "<span class=\"sidenote\">" (link-refs ctx arg) "</span>"))
      (str "<span class=\"macro\">" (escape m) "</span>"))))

(def ^:private ref-re
  (re-pattern (str/join "|" (map #(str "(?:" % ")")
                                 [macro-re image-re asset-link-re labeled-link-re
                                  parse/bracket-tag-re parse/wikilink-re parse/block-ref-re parse/tag-re
                                  italic-re]))))

(defn- link-refs
  "Replace refs, images and asset links in a non-code segment with HTML."
  [ctx s]
  (str/replace s ref-re
               (fn [[m mac-name mac-arg img-alt img-dest img-attrs asset-label asset-dest link-label link-page
                     btag wiki bref tag italic]]
                 (cond mac-name   (macro ctx m mac-name mac-arg)
                       img-dest   (image img-alt img-dest img-attrs)
                       asset-dest (format "<a class=\"asset\" href=\"%s\">%s</a>"
                                          (escape (asset-href asset-dest)) (label asset-label))
                       link-page (page-link ctx link-page link-label "ref")
                       btag (tag-link ctx btag)
                       wiki (page-link ctx wiki wiki "ref")
                       bref (block-link ctx bref)
                       italic (str "<em>" (link-refs ctx italic) "</em>")
                       :else (let [t (parse/trim-tag tag)]
                               (str (tag-link ctx t) (subs tag (count t))))))))

(defn link-logseq
  "Content with Logseq refs outside code turned into HTML links."
  [ctx content]
  (let [m (re-matcher parse/code-re content)]
    (loop [pos 0, out (StringBuilder.)]
      (if (.find m)
        (recur (.end m) (doto out
                          (.append (link-refs ctx (subs content pos (.start m))))
                          (.append (.group m))))
        (str (.append out (link-refs ctx (subs content pos))))))))

(defn markdown->html
  "Commonmark rendering of s."
  [s]
  (.render renderer (.parse parser s)))

(def ^:private max-embed-depth 3)

(defn block-html
  "HTML for a block's content (marker excluded). A block that is only ((id)) shows the target
  block's content in place, as Logseq does. ctx:
  :page  (fn [name] {:key canonical-page-key :stub bool})
  :block (fn [id] content or nil)
  :page-href, :block-href (optional) (fn [name-or-id] href, or nil for plain text) replace UI links
  optional, with :page-href: :link-class, :unlinked (fn [label-html]), :tag-prefix, :tag-html (fn [tag]
  html or nil), :sidenote (fn [inner-html]), :missing-block (fn [id] html for a ref :block can't give)"
  [ctx content]
  (let [id     (second (or (re-matches parse/block-ref-re (str/trim content))
                           (re-matches #"\{\{embed\s+\(\(([^()\s]+)\)\)\s*\}\}" (str/trim content))))
        target (when id ((:block ctx) id))
        depth  (get ctx ::depth 0)]
    (if (and target (< depth max-embed-depth))
      (str "<div class=\"transclusion\">"
           (block-html (assoc ctx ::depth (inc depth)) target)
           (when-let [href (if-let [f (:block-href ctx)] (f id) (block-href id))]
             (format "<a class=\"bref-src\" href=\"%s\" title=\"referenced block\">↗</a>" (escape href)))
           "</div>\n")
      (markdown->html (link-logseq ctx content)))))

(defn title-html
  "Inline HTML for a page name, so markdown in names (eg __Erlebnis__) renders."
  [name]
  (let [h (str/trim (markdown->html (label name)))]
    (if-let [[_ inner] (re-matches #"(?s)<p>(.*)</p>" h)] inner (escape name))))

(defn title-text
  "Page name with markdown emphasis markers removed, for <title> and sorting."
  [name]
  (str/replace (str name) #"(\*\*|__|\*|_)(.+?)\1" "$2"))

(defn split-marker
  "[marker rest] if content starts with a task marker like TODO, else [nil content]."
  [marker content]
  (if (and marker (str/starts-with? content marker))
    [marker (str/triml (subs content (count marker)))]
    [nil content]))
