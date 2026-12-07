(ns hyperphor.thirdmind.site.files
  "Local files that published blocks link to with file: URLs, for the site to copy. Each linked file
  is crawled: an HTML, CSS or SVG file's refs (href=, src=, url()) to other local files, relative or
  absolute, are copied too, recursively. Files reached from one another form a group, copied under
  <dir>/<group>/ in their own layout relative to the deepest directory holding the group, so relative
  links between them work as they are; absolute ones (file:///x, /x) are rewritten to relative paths.
  Refs that only scripts make aren't seen."
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (java.io File)
           (java.net URLDecoder URLEncoder)
           (java.nio.file Path)))

;;; Refs in HTML and CSS

(def ^:private attr-re #"(?i)\b(?:href|src)\s*=\s*(?:\"([^\"]*)\"|'([^']*)')")
(def ^:private css-url-re #"(?i)url\(\s*(?:\"([^\"]*)\"|'([^']*)'|([^)'\"\s]+))\s*\)")

(defn refs
  "[[start end ref] ...]: the refs in an HTML or CSS text (href=, src=, url()), by position."
  [^String text]
  (sort (for [re [attr-re css-url-re]
              hit (let [m (re-matcher re text)]
                    (loop [acc []]
                      (if (.find m)
                        (let [g (int (first (filter #(.group m (int %)) (range 1 (inc (.groupCount m))))))]
                          (recur (conj acc [(.start m g) (.end m g) (.group m g)])))
                        acc)))]
          hit)))

(defn- split-tail
  "[path tail]: ref without, then with, its ?query and #fragment."
  [ref]
  (if-let [i (some->> (re-find #"[?#]" ref) (str/index-of ref))]
    [(subs ref 0 i) (subs ref i)]
    [ref ""]))

(defn- decode [s] (try (URLDecoder/decode (str/replace s "+" "%2B") "UTF-8") (catch Exception _ s)))

(defn file-url-path
  "The filesystem path a file: URL names (file:///a%20b, file:/a, file://localhost/a), or nil."
  [url]
  (when-let [[_ p] (re-find #"(?i)^file:(?://(?:localhost)?)?(/.*)$" url)]
    (decode (first (split-tail p)))))

(defn- file-url? [s] (boolean (re-find #"(?i)^file:" s)))

(defn- existing
  "The canonical file f names (a dir: its index.html), if it exists."
  [^File f]
  (let [f (if (.isDirectory f) (io/file f "index.html") f)]
    (when (.isFile f) (.getCanonicalFile f))))

(defn resolve-ref
  "The existing local file ref points to from file `from`, or nil: nil for other schemes (http:,
  data:, mailto: ...), protocol-relative //host refs and bare #anchors."
  [^File from ref]
  (let [ref (str/trim (str/replace ref "&amp;" "&"))]
    (when-not (or (str/blank? ref) (str/starts-with? ref "#") (str/starts-with? ref "//")
                  (and (re-find #"^[A-Za-z][A-Za-z0-9+.\-]*:" ref) (not (file-url? ref))))
      (let [path (if (file-url? ref) (file-url-path ref) (decode (first (split-tail ref))))]
        (when-not (str/blank? path)
          (existing (if (str/starts-with? path "/") (io/file path) (io/file (.getParentFile from) path))))))))

(defn- text? [^File f] (re-find #"(?i)\.(html?|xhtml|css|svg)$" (.getName f)))

(defn crawl
  "The set of canonical files reachable from roots (canonical Files) through refs in HTML, CSS and SVG files."
  [roots]
  (loop [seen (set roots), todo (vec seen)]
    (if-let [^File f (peek todo)]
      (let [new (when (text? f) (remove seen (keep #(resolve-ref f (nth % 2)) (refs (slurp f)))))]
        (recur (into seen new) (into (pop todo) new)))
      seen)))

(defn common-dir
  "The deepest directory containing every file of files."
  ^File [files]
  (let [parts (fn [^File f] (vec (iterator-seq (.iterator (.toPath (.getParentFile f))))))
        ps    (map parts files)
        n     (count (take-while (fn [i] (apply = (map #(get % i) ps))) (range (apply min (map count ps)))))
        root  (.getRoot (.toPath ^File (first files)))]
    (.toFile ^Path (reduce #(.resolve ^Path %1 ^Path %2) root (take n (first ps))))))

(defn- under? [^File dir ^File d] (.startsWith (.toPath d) (.toPath dir)))

(defn groups
  "Reach sets merged where they share a file or one's common dir holds the other's: [[common-dir files] ...],
  by dir. Every file is then in one group, and a group's files keep their layout."
  [reach-sets]
  (loop [gs (vec (map set reach-sets))]
    (let [dirs (mapv common-dir gs)
          pair (first (for [i (range (count gs)), j (range (inc i) (count gs))
                            :when (or (some (gs j) (gs i))
                                      (under? (dirs i) (dirs j)) (under? (dirs j) (dirs i)))]
                        [i j]))]
      (if-let [[i j] pair]
        (recur (conj (vec (keep-indexed #(when-not (#{i j} %1) %2) gs)) (into (gs i) (gs j))))
        (sort-by (comp str first) (map vector dirs gs))))))

(defn- rel ^String [^File from-dir ^File to]
  (str/replace (str (.relativize (.toPath from-dir) (.toPath to))) File/separator "/"))

(defn url-path
  "A relative file path as a URL path: each segment percent-encoded where needed."
  [p]
  (str/join "/" (map #(-> (URLEncoder/encode ^String % "UTF-8") (str/replace "+" "%20")
                          (str/replace "%7E" "~") (str/replace "%40" "@") (str/replace "%2C" ","))
                     (str/split p #"/" -1))))

(defn- absolute-ref? [ref]
  (or (file-url? ref) (and (str/starts-with? ref "/") (not (str/starts-with? ref "//")))))

(defn rewrite
  "text of file f with its absolute refs to files in reached (a set) made relative; nil if none."
  [^File f ^String text reached]
  (let [hits (for [[s e ref] (refs text)
                   :let [ref (str/trim ref)]
                   :when (absolute-ref? ref)
                   :let [target (resolve-ref f ref)] :when (reached target)]
               [s e (str (url-path (rel (.getParentFile f) target)) (second (split-tail ref)))])]
    (when (seq hits)
      (let [sb (StringBuilder.)]
        (loop [pos 0, [[s e r] & more] hits]
          (cond
            (nil? s)  (str (.append sb (subs text pos)))
            (< s pos) (recur pos more)          ; inside the last one (a url() in an href)
            :else     (do (.append sb (subs text pos s)) (.append sb ^String r) (recur e more))))))))

;;; The plan

(def ^:private file-url-re #"(?i)file:[^\s)\]>\"'`]+")

(defn plan
  "For block contents linking to files: {:files {site path → File, or String (rewritten text)}
  :href (fn [file-url] site path, or nil) :missing [file: URLs naming no file]}, files under dir.
  With root (a dir), a group under it goes in its path from root (so dir/<path in root>/...)."
  ([contents dir] (plan contents dir nil))
  ([contents dir root]
   (let [urls    (distinct (mapcat #(re-seq file-url-re (str %)) contents))
         target  (fn [u] (some-> (file-url-path u) io/file existing))
         missing (vec (remove target urls))
         roots   (distinct (keep target urls))
         gs      (groups (map #(crawl [%]) roots))
         root    (some-> root io/file .getCanonicalFile)
         in-root (fn [^File d] (when (and root (under? root d))
                                 (if (= root d) "." (rel root d))))
         ;; a group's folder: its path in root, or its common dir's name, numbered if another's has it too
         names   (loop [[[^File d] & more] gs, used (frequencies (keep (comp in-root first) gs)), acc []]
                   (if-not d
                     acc
                     (if-let [r (in-root d)]
                       (recur more used (conj acc r))
                       (let [base (or (not-empty (.getName d)) "root")
                             n    (used base 0)]
                         (recur more (assoc used base (inc n)) (conj acc (if (zero? n) base (str base "-" (inc n)))))))))
         dest    (into {} (for [[[d fs] nm] (map vector gs names), ^File f fs]
                            [f (str dir "/" (if (= nm ".") "" (str nm "/")) (rel d f))]))
         reached (set (keys dest))]
     {:files   (into {} (for [[^File f p] dest]
                          [p (or (when (text? f) (rewrite f (slurp f) reached)) f)]))
      :missing missing
      :href    (fn [url] (when-let [f (target url)]
                           (when-let [p (dest f)] (str (url-path p) (second (split-tail url))))))})))
