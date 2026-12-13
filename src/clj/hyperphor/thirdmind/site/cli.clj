(ns hyperphor.thirdmind.site.cli
  "`lein site published | why | build | push | leaks`: the static site, from the db and the config's
  :site (config/site-settings). See usage."
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as sh]
            [clojure.string :as str]
            [hyperphor.thirdmind.blyg.cli :as blyg]
            [hyperphor.thirdmind.blyg.content :as c]
            [hyperphor.thirdmind.config :as config]
            [hyperphor.thirdmind.core :as core]
            [hyperphor.thirdmind.ingest :as ingest]
            [hyperphor.thirdmind.site.include :as include]
            [hyperphor.thirdmind.site.render :as render]
            [hyperphor.thirdmind.site.repo :as repo]
            [hyperphor.thirdmind.times :as times]
            [hyperphor.thirdmind.watch :as watch]
            [hyperphor.tunamelt.core :as t]))

(defn slugs
  "{slug page-uri} for published page uris."
  [pages]
  (into {} (for [u pages] [(c/slug (:name (t/get u))) u])))

(defn- words
  "Lower-case letter/digit runs of s, space-joined."
  [s]
  (str/join " " (map str/lower-case (re-seq #"[\p{L}\p{N}]+" s))))

(declare block-words*)

(defn- block-words
  "First 6 words a block shows: properties, macros, images and link targets dropped. nil if under 3
  words, or for code, which renders too differently to match."
  [content]
  (block-words* content 6))

(defn- block-words*
  [content n]
  (let [ws (-> (if (str/includes? content "```") "" content)
               (str/replace #"(?m)^\s*[A-Za-z0-9_.\-]+::.*$" "")
               (str/replace #"\{\{(?:(?!\}\}).)*\}\}" "")
               (str/replace #"!\[[^\]]*\]\([^)]*\)(\{[^}]*\})?" "")
               (str/replace #"\]\([^)]*\)" "]")
               (str/replace #"https?://\S+" "")
               (str/replace #"\(\([^()\s]+\)\)" "")
               (str/replace #"(?i)#(?:\[\[)?AskClaude(?:\]\])?" "")   ; a hover icon, not text
               (str/replace #"<[^>]*>" " ")
               (words)
               (str/split #" "))]
    (when (>= (count (remove str/blank? ws)) 3) (str/join " " (take n ws)))))

(defn- live-dir? [opts out]
  (= (.getCanonicalPath (io/file out)) (some-> (:output-dir opts) io/file .getCanonicalPath)))

(defn push!
  "Commit (with message, if not blank) and push only the live site dir, in its git repo."
  [opts message]
  (let [dir  (io/file (:output-dir opts))
        top  (:out (sh/sh "git" "-C" (str dir) "rev-parse" "--show-toplevel"))
        _    (when (str/blank? top) (println (str dir) "isn't in a git repo") (System/exit 1))
        repo (io/file (str/trim top))
        path (str (.relativize (.toPath (.getCanonicalFile repo)) (.toPath (.getCanonicalFile dir))))
        ;; on a case-insensitive disk git still sees claude after the file became Claude: untrack
        ;; names not on disk exactly, or the server keeps both
        names   (memoize (fn [^java.io.File d] (set (.list d))))
        tracked (remove str/blank? (str/split (:out (sh/sh "git" "-C" (str repo) "ls-files" "-z" "--" path)) #"\x00"))
        stale   (remove #(let [f (io/file repo %)] (some-> (.getParentFile f) names (contains? (.getName f)))) tracked)]
    (doseq [batch (partition-all 200 stale)]
      (apply sh/sh "git" "-C" (str repo) "rm" "-q" "--cached" "--" batch))
    (when (seq stale) (println "Untracked" (count stale) "files not on disk under that exact name"))
    (println (name (blyg/push! repo path (:remote opts "website")
                               (if (str/blank? message) (str "Site publish " (java.time.LocalDate/now)) message)))
             path)))

(def ^:private usage
  "lein site published [--list] | why <page name>[, <page name>...]
  | build [--out dir] [--live]   (default :site :build-dir; --live: the live site, :output-dir)
                   with :site :zip, also zipped to that path; with :site :one-file, also written
                   there as one HTML file that opens with a double-click
                   with :repo in place of :graph, a site from that repo's markdown files (no db)
  | status [--unguided]   (a :repo config) markdown files the :guides file doesn't classify yet, and
                   paths it names that are gone (skill: skills/repo-site)
  | push [message]   commit and push only the live site dir (to :site :remote, default website)
  | leaks [dir]      unpublished blocks whose text shows in a built page (default the live site)
  build first syncs the db with the graph (building it if missing), unless --no-sync. The first
  --live build into a dir with no manifest takes over the files there (all but :site :preserve-dirs, default [\"blyg\"]),
  deleting those it doesn't write.
  all take --db path and --rebuild; diff and verify are still to come (design/static-site.md)")

(defn- h64
  "A 64-bit hash of s, from two independent 32-bit ones (too few collisions to matter here)."
  [^String s]
  (bit-or (bit-shift-left (long (.hashCode s)) 32) (bit-and (long (hash s)) 0xffffffff)))

(defn- grams
  "Hashes of the k-word runs of word string s, for k in ks."
  [s ks]
  (let [ws (vec (remove str/blank? (str/split s #" ")))]
    (set (for [k ks, i (range (inc (- (count ws) k)))] (h64 (str/join " " (subvec ws i (+ i k))))))))

(defn- body-text [html]
  (let [a (or (str/index-of html "<body") 0)]
    (words (-> (subs html a) (str/replace #"<[^>]*>" " ") (str/replace #"&(?:#\d+|#x[0-9a-fA-F]+|[a-zA-Z]+);" " ")))))

(defn leaks
  "Blocks the walk left out (on any page, journals included) whose first 15 words (all, if fewer)
  appear anywhere in a built page's body, sidebar included, and whose first 6 are in no published
  block or page title: [[words [slug]]]. Should be empty. Blocks under 3 words aren't checked."
  [{:keys [pages included]} realm built]
  (let [ks     [3 4 5 6]
        files  (for [slug (keys (slugs pages)) :let [f (io/file built slug)] :when (.isFile f)] [slug (body-text (slurp f))])
        seen   (into #{} (mapcat #(grams (second %) ks)) files)
        blocks (t/find "block" {:realm realm})
        shown  (into #{} (mapcat #(let [c (str (:content (:obj %)))]
                                    (concat (grams (words c) ks) (grams (str (block-words* c 100000)) ks))))
                     (concat (filter #(included (:uri %)) blocks)
                             (for [p pages] {:obj {:content (:name (t/get p))}})))]
    (for [{u :uri o :obj} blocks
          :when (not (included u))
          :let [w (block-words (str (:content o)))]
          :when w
          :let [h (h64 w)]
          :when (and (seen h) (not (shown h)))
          ;; confirm with the first 15 words, so a short shared phrase isn't reported
          :let [lw    (block-words* (str (:content o)) 15)
                where (vec (for [[slug text] files :when (str/includes? (str " " text " ") (str " " lw " "))] slug))]
          :when (seq where)]
      [w where])))

(defn- build-repo!
  "build for a config with :repo: a site from its markdown files (site/repo), no db."
  [cfg cmd more]
  (when-not (#{"build" "status"} cmd) (println "A :repo config only builds (and shows status)") (System/exit 1))
  (when (= cmd "status")
    (let [{:keys [guides exists? pages unclassified unknown unguided]} (repo/status (:repo cfg) (:site cfg))
          show (fn [label ps] (println (str label " (" (count ps) ")")) (doseq [p ps] (println "  " p)))]
      (println (count pages) "markdown files in" (:repo cfg))
      (cond (nil? guides)   (println "No :site :guides file set")
            (not exists?)   (do (println "No guides file yet at" guides)
                                (show "To classify" pages))
            :else (do (println "Guides:" guides)
                      (show "Not classified" unclassified)
                      (show "Named in the guides but not a page (moved or deleted)" unknown)
                      (if (some #{"--unguided"} more)
                        (show "In no guide" unguided)
                        (println "In no guide:" (count unguided) "(--unguided lists them)")))))
    (System/exit 0))
  (let [opts (:site cfg)
        out  (or (second (drop-while #(not= "--out" %) more)) (:build-dir opts) "target/site")
        r    (repo/build! (:repo cfg) opts out)]
    (println (dissoc r :missing :guide-missing) "→" out)
    (doseq [u (:missing r)] (println "  file: link to no file:" u))
    (doseq [p (:guide-missing r)] (println "  guides name no page:" p))))

(defn -main [& args]
  (when-not (#{"published" "why" "build" "push" "leaks" "status"} (first args))
    (println usage)
    (System/exit 1))
  (let [[cmd & more] args
        [cfg more]   (if (config/config-file? (first more))
                       [(config/load-config (first more)) (rest more)]
                       [(some-> (config/default-file) config/load-config) more])
        _            (when-not cfg (println "No config (config/*.edn)") (System/exit 1))
        _            (when (:repo cfg) (build-repo! cfg cmd more) (System/exit 0))
        opts         (config/site-settings cfg)
        _            (when-not (:main-page opts)
                       (println "No main page: set :site {:main-page \"<page name>\"} in" (:file cfg)) (System/exit 1))
        db           (or (second (drop-while #(not= "--db" %) more)) (:db cfg))
        more         (remove #{"--db" db} more)
        more         (if (= cmd "build") more (cons "--no-sync" more))]
    (when (= cmd "push")
      (push! opts (str/join " " (remove #(str/starts-with? % "--") more)))
      (System/exit 0))
    (cond
      (some #{"--rebuild"} more)
      (do (when (= db (:db cfg)) (println "--rebuild needs a --db other than the config's") (System/exit 1))
          (core/fresh-store! db (:realm cfg))
          (ingest/ingest! (:graph cfg) (:realm cfg)))

      ;; catch up with the graph (or build a new db), as lein watch does on start
      (not (some #{"--no-sync"} more))
      (do (t/configure! {:store db :realm (:realm cfg)})
          (watch/init! {:dir (:graph cfg) :realm (:realm cfg) :db db
                        :times? (times/git-repo? (:graph cfg))}))

      :else (t/configure! {:store db :realm (:realm cfg)}))
    (let [{:keys [pages hidden] :as inc} (include/published (:realm cfg) opts)]
      (case cmd
        "published"
        (do (println (count pages) "pages published," (count hidden) "blocks hidden on them")
            (when (some #{"--list"} more) (run! println (sort (keys (slugs pages))))))

        "build"
        (let [live? (some #{"--live"} more)
              out   (or (second (drop-while #(not= "--out" %) more))
                        (if live? (:output-dir opts) (:build-dir opts)) (:output-dir opts) "target/site")]
          ;; the live site is written only when asked for
          (when (and (not live?) (live-dir? opts out))
            (println "Not building into the live site dir" out "without --live") (System/exit 1))
          (when live?
            (when-let [n (render/adopt! out (:preserve-dirs opts ["blyg"]))]
              (println "Took over" n "files already in" out "(deleted unless rebuilt)")))
          (let [r (render/build! (render/ctx (:realm cfg) opts inc) out)]
            (println (dissoc r :missing) "→" out)
            (doseq [u (:missing r)] (println "  file: link to no file:" u))))

        "why"
        (let [{:keys [via exit? included start]} inc
              aliases (ingest/db-aliases (:realm cfg))
              label (fn [u] (let [o (t/get u), c (some-> (:content o) (str/replace #"\s+" " "))]
                              (str (if c (str "  block (" (:name (t/get (:page o))) "): " (subs c 0 (min 90 (count c))))
                                         (str "  page: " (:name o)))
                                   (when-let [why (start u)] (str "  ← starts the walk: " why)))))]
          (doseq [name (map str/trim (str/split (str/join " " (remove #(str/starts-with? % "--") more)) #","))
                  :let [u (ingest/page-uri (:realm cfg) (let [k (ingest/page-key name)] (get aliases k k)))]]
            (println name "→" (cond (nil? (t/get u)) "no such page" (pages u) "PUBLISHED"
                                    (included u) "included, not shown" :else "not published")
                     (if (exit? u) "(exit point: journal, or exit-tagged here or above)" ""))
            (when (included u) (doseq [x (take-while some? (iterate via u))] (println (label x))))))

        "leaks"
        (let [built (or (first (remove #(str/starts-with? % "--") more)) (:output-dir opts))
              ls    (leaks inc (:realm cfg) built)]
          (println (count ls) "unpublished blocks whose words appear in a page in" built "but in no published block (should be 0):")
          (doseq [[w slugs] ls] (println "  " w "|" (str/join " " slugs)))
          (System/exit (if (seq ls) 1 0)))

        nil))))
