(ns hyperphor.thirdmind.site.onefile
  "A built site as one HTML file (site setting :one-file), for people who'd get a zip and not know to
  unpack it: double-click and it opens. Every page's body, the linked files and the search data go
  in one gzipped JSON payload; resources/site/onefile.js unpacks it and shows pages by the URL's
  hash (#Page.html, #Page.html#heading). The local css and scripts the pages' heads name are
  inlined; what they fetch from CDNs (Bootstrap, Vega, MathJax, fonts) still needs the network."
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io ByteArrayOutputStream]
           [java.nio ByteBuffer]
           [java.nio.charset CodingErrorAction StandardCharsets]
           [java.util Base64]
           [java.util.zip GZIPOutputStream]))

(defn- page? [p] (and (str/ends-with? p ".html") (not (str/includes? p "/"))))

(defn- local? [url] (not (re-find #"^(?:[a-zA-Z][a-zA-Z0-9+.-]*:|//|#)" url)))

(defn- utf8
  "The bytes as a String, or nil if they aren't UTF-8 text."
  [^bytes bs]
  (try (str (.decode (doto (.newDecoder StandardCharsets/UTF_8)
                       (.onMalformedInput CodingErrorAction/REPORT)
                       (.onUnmappableCharacter CodingErrorAction/REPORT))
                     (ByteBuffer/wrap bs)))
       (catch java.nio.charset.CharacterCodingException _ nil)))

(defn- file-bytes ^bytes [f]
  (java.nio.file.Files/readAllBytes (.toPath (io/file f))))

(def ^:private mime
  {"svg" "image/svg+xml" "png" "image/png" "jpg" "image/jpeg" "jpeg" "image/jpeg" "gif" "image/gif"
   "webp" "image/webp" "pdf" "application/pdf" "html" "text/html;charset=utf-8"
   "htm" "text/html;charset=utf-8" "css" "text/css"})

(defn- mime-of [p text?]
  (or (mime (str/lower-case (or (second (re-find #"\.([^./]+)$" p)) "")))
      (if text? "text/plain;charset=utf-8" "application/octet-stream")))

(defn- data-uri [p f]
  (let [bs (file-bytes f)]
    (str "data:" (mime-of p (utf8 bs)) ";base64," (.encodeToString (Base64/getEncoder) bs))))

(defn- inline-css
  "Css file f with its local url()s made data: URIs."
  [f]
  (str/replace (slurp f) #"url\(\s*([\"']?)([^\"')]+)\1\s*\)"
               (fn [[m _ u]]
                 (let [g (io/file (.getParentFile (io/file f)) u)]
                   (if (and (local? u) (.isFile g)) (str "url(\"" (data-uri u g) "\")") m)))))

(defn- script-text [s] (str/replace s #"(?i)</script" "<\\\\/script"))

(def ^:private head-tag #"(?s)<script\b[^>]*>.*?</script>|<link\b[^>]*>")

(defn- attr [tag a] (second (re-find (re-pattern (str "\\b" a "=\"([^\"]*)\"")) tag)))

(defn- head-tags
  "The script and link tags of the pages' heads, each once, in order of first appearance."
  [heads]
  (distinct (mapcat #(re-seq head-tag %) heads)))

(defn- inline-tag
  "A head tag with what it names in out inlined."
  [out tag]
  (let [src (attr tag "src") href (attr tag "href")
        f   (some->> (or src href) (#(when (local? %) %)) (io/file out))]
    (cond (not (and f (.isFile f))) tag
          src (str "<script>" (script-text (slurp f)) "</script>")
          (= "stylesheet" (attr tag "rel")) (str "<style>" (inline-css f) "</style>")
          :else tag)))

(defn- split-page
  "A built page's {:title :head :html :js :ext}: its body without scripts, the body's inline scripts'
  text, and its body's external script tags."
  [s]
  (let [head (or (second (re-find #"(?s)<head[^>]*>(.*?)</head>" s)) "")
        body (or (second (re-find #"(?s)<body[^>]*>(.*)</body>" s)) s)
        scripts (re-seq #"(?s)<script\b([^>]*)>(.*?)</script>" body)]
    {:title (some-> (re-find #"(?s)<title>(.*?)</title>" head) second)
     :head  head
     :html  (str/replace body #"(?s)<script\b[^>]*>.*?</script>" "")
     :js    (vec (for [[_ a t] scripts :when (not (re-find #"\bsrc=" a))] t))
     :ext   (for [[tag a] scripts :when (re-find #"\bsrc=" a)] tag)}))

(defn- gzip-b64 ^String [^String s]
  (let [bo (ByteArrayOutputStream.)]
    (with-open [z (GZIPOutputStream. bo)] (.write z (.getBytes s StandardCharsets/UTF_8)))
    (.encodeToString (Base64/getEncoder) (.toByteArray bo))))

(defn- unescape [s] (str/replace s #"&amp;" "&"))

(defn html
  "The site in out (a built site dir; paths: what's in it) as one HTML document."
  [out paths]
  (let [paths  (set paths)
        pages  (into (sorted-map) (for [p paths :when (and (page? p) (not= p "index.html"))]
                                    [p (split-page (slurp (io/file out p)))]))
        index  (some-> (io/file out "index.html") (#(when (.isFile %) (slurp %))))
        ;; index.html is a page, or a redirect to the main page
        start  (or (some->> index (re-find #"content=\"\d+;\s*url=([^\"]+)\"") second unescape)
                   (when index "index.html")
                   (first (keys pages)))
        pages  (cond-> pages (and index (= start "index.html")) (assoc "index.html" (split-page index)))
        lead   (or (pages start) (val (first pages)))
        tags   (head-tags (map :head (vals pages)))
        files  (into (sorted-map)
                     (for [p paths
                           :when (not (or (page? p) (= p "index.html") (str/starts-with? p ".")
                                          (re-find #"^(?:assets|graphs)/.*\.(?:js|css|json)$" p)))
                           :let [f (io/file out p)] :when (.isFile f)
                           :let [bs (file-bytes f) t (utf8 bs)]]
                       [p (if t {"m" (mime-of p true) "s" t}
                              {"m" (mime-of p false) "b" (.encodeToString (Base64/getEncoder) bs)})]))
        search (let [f (io/file out "assets/index.js")] (if (.isFile f) (slurp f) "[]"))
        payload (str "{\"start\":" (json/write-str start)
                     ",\"pages\":" (json/write-str (update-vals pages (fn [{:keys [title html js]}]
                                                                        {"t" title "h" html "j" js}))
                                                   :escape-slash false)
                     ",\"files\":" (json/write-str files :escape-slash false)
                     ",\"search\":" search "}")]
    (str "<!DOCTYPE html>\n<html><head><meta charset=\"utf-8\" />"
         "<meta content=\"width=device-width, initial-scale=1.0\" name=\"viewport\" />"
         "<title>" (:title lead) "</title>"
         "<script>var thirdmindHref = function (l) { return '#' + l; };</script>"
         (str/join (map #(inline-tag out %) tags))
         "</head><body><div id=\"tm-loading\" style=\"padding:2em;font-family:sans-serif\">Loading…</div>"
         "<script type=\"text/plain\" id=\"tm-data\">" (gzip-b64 payload) "</script>"
         (str/join (distinct (mapcat :ext (vals pages))))
         "<script>" (script-text (slurp (io/resource "site/onefile.js"))) "</script>"
         "</body></html>\n")))

(defn write!
  "Write the site in out as one HTML file, file. Returns its path."
  [out paths file]
  (let [f (io/file file) tmp (io/file (str file ".tmp"))]
    (io/make-parents f)
    (spit tmp (html out paths))
    (java.nio.file.Files/move (.toPath tmp) (.toPath f)
                              (into-array java.nio.file.CopyOption [java.nio.file.StandardCopyOption/REPLACE_EXISTING]))
    (str f)))
