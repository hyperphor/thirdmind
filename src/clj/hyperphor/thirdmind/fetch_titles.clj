(ns hyperphor.thirdmind.fetch-titles
  "#FetchTitles on a page: link every bare URL already on it (smart URLs only do new ones), then
  turn the tag into #FetchedTitles. Also `lein fetch-titles`."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [hyperphor.thirdmind.ask-claude :as ac]
            [hyperphor.thirdmind.config :as config]
            [hyperphor.thirdmind.graph-write :as gw]
            [hyperphor.thirdmind.parse :as parse]
            [hyperphor.thirdmind.smart-url :as smart-url]))

(def tag "FetchTitles")
(def done-tag "FetchedTitles")

(def ^:private tag-re #"(?i)(?<=^|\s)#(?:\[\[FetchTitles\]\]|FetchTitles)(?![\w-])")

(defn tagged? [content] (boolean (re-find tag-re (parse/strip-code (str content)))))

(defn mark-done
  "line with #FetchTitles turned into #FetchedTitles."
  [line]
  (str/replace line tag-re (str "#" done-tag)))

(defn- within? [p q] (and (<= (count q) (count p)) (= q (subvec p 0 (count q)))))

(defn- eligible-blocks
  "Blocks whose bare URLs get linked: not fenced code, not in an #AskClaude answer."
  [blocks]
  (let [answers (keep #(when (ac/wrapper? (:content %)) (:path %)) blocks)]
    (filter #(and (smart-url/eligible? (:content %))
                  (not-any? (partial within? (:path %)) answers))
            blocks)))

(defn page-urls
  "Distinct bare URLs on a parsed page, in order."
  [blocks]
  (distinct (mapcat (comp smart-url/bare-urls :content) (eligible-blocks blocks))))

(defn- edit-lines
  "lines with each url in titles linked, and the tag marked done."
  [lines blocks titles]
  (let [link  (fn [line] (reduce-kv smart-url/link-line line titles))
        lines (reduce (fn [ls b] (reduce #(update %1 %2 link) ls (:line-nos b)))
                      lines (eligible-blocks blocks))]
    (reduce (fn [ls b] (reduce #(update %1 %2 mark-done) ls (:line-nos b)))
            lines (filter (comp tagged? :content) blocks))))

(defn fetch-titles!
  "Link the bare URLs in graph file rel and mark its #FetchTitles done. Titles come from
  (fetch-title url), which throws on failure; those URLs stay bare. With dry-run? nothing is written.
  Returns {:titles {url title} :failed {url message} :written? bool}."
  [cfg rel fetch-title & {:keys [dry-run?]}]
  (when-let [{:keys [blocks]} (gw/snapshot cfg rel)]
    (let [tried  (for [u (page-urls blocks)]
                   (try [u (fetch-title u) nil] (catch Exception e [u nil (ex-message e)])))
          titles (into {} (for [[u t] tried :when t] [u t]))
          failed (into {} (for [[u _ err] tried :when err] [u err]))]
      {:titles   titles
       :failed   failed
       :written? (boolean (and (not dry-run?)
                               (gw/rewrite! cfg rel (fn [{:keys [lines blocks]}] (edit-lines lines blocks titles)))))})))

;;; CLI

(defn- graph-file [dir page]
  (let [files (parse/graph-files dir)
        rel-of (fn [[_ _ rel]] rel)]
    (or (some #(when (or (= page (rel-of %)) (= (io/file page) (first %))) (rel-of %)) files)
        (some (fn [[^java.io.File f journal? rel]]
                (when (= (str/lower-case page) (some-> (parse/file-page-name (.getName f) journal?) str/lower-case))
                  rel))
              files)
        (some (fn [[f journal? rel]]
                (when (= (str/lower-case page) (some-> (:name (parse/parse-file f journal? rel)) str/lower-case)) rel))
              files))))

(defn tagged-files
  "Rel paths of graph files with a block carrying #FetchTitles."
  [dir]
  (for [[f journal? rel] (parse/graph-files dir)
        :when (re-find #"(?i)FetchTitles" (slurp f))
        :when (some (comp tagged? :content) (:blocks (parse/parse-file f journal? rel)))]
    rel))

(defn -main
  "Usage: lein fetch-titles [config.edn] [--dry-run] (--tagged | <page or file> ...)"
  [& args]
  ;; positional args are pages, not a graph dir, so the default config applies
  (let [[cfg args] (if (config/config-file? (first args))
                     [(config/load-config (first args)) (rest args)]
                     [(some-> (config/default-file) config/load-config) args])
        dry-run?   (some #{"--dry-run"} args)
        dir        (:graph cfg)
        pages      (remove #(str/starts-with? % "--") args)
        rels       (if (some #{"--tagged"} args)
                     (tagged-files dir)
                     (for [p pages] (or (graph-file dir p) (do (println "No such page:" p) nil))))]
    (when (or (not dir) (and (empty? pages) (not (some #{"--tagged"} args))))
      (println "Usage: lein fetch-titles [config.edn] [--dry-run] (--tagged | <page or file> ...)")
      (println "  links the bare URLs on each page, and turns any #FetchTitles there into #FetchedTitles")
      (println "  --tagged   every page carrying #FetchTitles")
      (println "  --dry-run  show the titles, write nothing")
      (System/exit 1))
    (doseq [rel (remove nil? rels)]
      (let [{:keys [titles failed written?]}
            (fetch-titles! {:dir dir :quiet-ms 2000} rel smart-url/fetch-title :dry-run? dry-run?)]
        (println (str rel (cond dry-run? " (dry run)" written? "" :else " (not written)")))
        (doseq [[u t] titles] (println "  " u "→" t))
        (doseq [[_ err] failed] (println "   failed:" err))))
    (shutdown-agents)))
