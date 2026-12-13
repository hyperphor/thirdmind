(ns hyperphor.thirdmind.site.files-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [hyperphor.thirdmind.core :as core]
            [hyperphor.thirdmind.ingest :as ingest]
            [hyperphor.thirdmind.site.files :as files]
            [hyperphor.thirdmind.site.include :as include]
            [hyperphor.thirdmind.site.render :as render]))

(defn- tmp-dir [prefix]
  (.getCanonicalFile (.toFile (java.nio.file.Files/createTempDirectory prefix (make-array java.nio.file.attribute.FileAttribute 0)))))

(defn- put [dir path text] (let [f (io/file dir path)] (io/make-parents f) (spit f text) f))

(defn- rm-rf [d] (doseq [x (reverse (file-seq (io/file d)))] (.delete ^java.io.File x)))

(deftest refs-and-urls
  (is (= ["a.html" "b c.png" "x.css" "http://e.com/" "img/bg.png"]
         (map #(nth % 2) (files/refs "<a href=\"a.html\"><img src='b c.png'><link href=\"x.css\"><a href=\"http://e.com/\"><div style=\"background: url(img/bg.png)\">"))))
  (is (= "/a b/c.html" (files/file-url-path "file:///a%20b/c.html#top")))
  (is (= "/a/c.html" (files/file-url-path "file:/a/c.html")))
  (is (nil? (files/file-url-path "https://x.com/a"))))

(deftest crawl-and-rewrite
  (let [d (tmp-dir "files-src")]
    (try
      (let [top   (put d "proj/site/index.html" (str "<a href=\"p.html#s\">p</a><a href=\"sub/\">sub</a>"
                                                      "<a href=\"https://x.com\">x</a><a href=\"#top\">t</a>"
                                                      "<a href=\"missing.html\">m</a>"))
            p     (put d "proj/site/p.html" "<link rel=stylesheet href=\"../css/s.css\"><a href=\"index.html\">back</a>")
            sub   (put d "proj/site/sub/index.html" (str "<a href=\"file://" d "/proj/data/x.json\">abs</a>"))
            css   (put d "proj/css/s.css" "body { background: url('../img/bg.png') }")
            img   (put d "proj/img/bg.png" "png")
            json  (put d "proj/data/x.json" "{}")
            _     (put d "proj/other/unreached.html" "")
            fs    (files/crawl [top])]
        (is (= #{top p sub css img json} fs) "relative, dir and file: refs followed; others not")
        (is (= (io/file d "proj") (files/common-dir fs)))
        (is (= "<a href=\"../../data/x.json\">abs</a>" (files/rewrite sub (slurp sub) fs)) "absolute refs become relative")
        (is (nil? (files/rewrite p (slurp p) fs)) "nothing to rewrite"))
      (finally (rm-rf d)))))

(deftest plan-groups
  (let [d (tmp-dir "files-plan")]
    (try
      (put d "a/docs/r.html" "<a href=\"../build/i.html\">i</a>")
      (put d "a/build/i.html" "i")
      (put d "b/docs/x.pdf" "pdf")
      (put d "c/docs/y.pdf" "pdf")
      (let [{fs :files href :href missing :missing}
            (files/plan [(str "[r](file://" d "/a/docs/r.html#top) and file://" d "/b/docs/x.pdf")
                         (str "[y](file://" d "/c/docs/y.pdf) [gone](file:///no/such.pdf)")]
                        "lf")]
        (is (= #{"lf/a/docs/r.html" "lf/a/build/i.html" "lf/docs/x.pdf" "lf/docs-2/y.pdf"} (set (keys fs)))
            "linked trees keep their layout; unrelated files get their own folder")
        (is (= "lf/a/docs/r.html#top" (href (str "file://" d "/a/docs/r.html#top"))))
        (is (= ["file:///no/such.pdf"] missing))
        (is (nil? (href "file:///no/such.pdf"))))
      (finally (rm-rf d)))))

(deftest site-build-copies-linked-files
  (let [src   (tmp-dir "files-linked")
        graph (tmp-dir "files-graph")
        out   (tmp-dir "files-out")
        db    (java.io.File/createTempFile "files" ".db")
        realm "fl"]
    (try
      (put src "docs/report.html" (str "<link href=\"style.css\" rel=stylesheet><a href=\"../build/site/index.html\">site</a>"
                                       "<img src=\"file://" src "/docs/pic.png\">"))
      (put src "docs/style.css" "h1 {}")
      (put src "docs/pic.png" "png")
      (put src "build/site/index.html" "<a href=\"Thing.html\">thing</a>")
      (put src "build/site/Thing.html" "thing")
      (put src "secret/plan.pdf" "secret")
      (put graph "pages/Home.md" (str "- See the [report](file://" src "/docs/report.html#top)\n"
                                      "- And [gone](file:///no/such/file.html)\n"
                                      "- Notes\n\t- Secret [plan](file://" src "/secret/plan.pdf) #Private\n"))
      (core/fresh-store! (str db) realm)
      (ingest/ingest! (str graph) realm)
      (let [opts {:exit-tags ["Private"] :entry-pages ["Home"] :main-page "Home"}
            ctx  (render/ctx realm opts (include/published realm opts))
            r    (render/build! ctx out)
            page (slurp (io/file out "Home"))
            lf   #(io/file out "linked-files" (.getName src) %)]
        (testing "linked files copied in their layout"
          (is (= 5 (:linked r)))
          (is (= "thing" (slurp (lf "build/site/Thing.html"))))
          (is (= "<link href=\"style.css\" rel=stylesheet><a href=\"../build/site/index.html\">site</a><img src=\"pic.png\">"
                 (slurp (lf "docs/report.html")))
              "an absolute ref in a copied file is made relative"))
        (testing "the page links to the copies"
          (is (str/includes? page (str "href=\"linked-files/" (.getName src) "/docs/report.html#top\"")))
          (is (str/includes? page "file:///no/such/file.html") "a missing file's link is left alone")
          (is (= ["file:///no/such/file.html"] (:missing r))))
        (is (not (.exists (io/file out "linked-files" "secret"))) "files linked only from hidden blocks aren't copied")
        (is (= {:written 0 :copied 0 :deleted 0} (select-keys (render/build! ctx out) [:written :copied :deleted]))
            "a second build changes nothing")
        (testing ":zip"
          (let [z  (str (io/file out "site.zip"))
                r  (render/build! (assoc ctx :zip z) out)
                es (with-open [zf (java.util.zip.ZipFile. z)] (set (map #(.getName %) (enumeration-seq (.entries zf)))))]
            (is (= z (:zip r)) "written when missing, though nothing else changed")
            (is (es "site/Home"))
            (is (es (str "site/linked-files/" (.getName src) "/docs/report.html")))
            (is (es "index.html") "a launcher beside site/")
            (is (str/includes? (with-open [zf (java.util.zip.ZipFile. z)]
                                 (slurp (.getInputStream zf (.getEntry zf "index.html"))))
                               "url=site/")
                "which opens the site")
            (is (not-any? #(str/includes? % ".thirdmind-site") es))
            (is (nil? (:zip (render/build! (assoc ctx :zip z) out))) "not rewritten when nothing changed")))
        (testing ":nest: the build folder laid out like the zip"
          (io/delete-file (io/file out "site.zip"))
          (render/build! (assoc ctx :nest "site") out)
          (is (= #{"index.html" "site"} (set (.list out))) "the flat build's files are gone")
          (is (.isFile (io/file out "site" "Home")))
          (is (.isFile (io/file out "site" "linked-files" (.getName src) "docs" "report.html")))
          (is (str/includes? (slurp (io/file out "index.html")) "url=site/"))
          (is (= {:written 0 :copied 0 :deleted 0}
                 (select-keys (render/build! (assoc ctx :nest "site") out) [:written :copied :deleted]))
              "a second build changes nothing")))
      (finally (core/delete-store-files! db) (run! rm-rf [src graph out])))))
