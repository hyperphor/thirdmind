(ns hyperphor.thirdmind.site.repo-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [hyperphor.thirdmind.site.repo :as repo]))

(defn- tmp-dir [prefix]
  (.getCanonicalFile (.toFile (java.nio.file.Files/createTempDirectory prefix (make-array java.nio.file.attribute.FileAttribute 0)))))

(defn- put [dir path text] (let [f (io/file dir path)] (io/make-parents f) (spit f text) f))

(defn- rm-rf [d] (doseq [x (reverse (file-seq (io/file d)))] (.delete ^java.io.File x)))

(deftest markdown
  (is (= ["The Title" "body\n"] (repo/split-title "---\na: 1\n---\n# The Title\nbody\n")))
  (is (= [nil "No heading\n"] (repo/split-title "No heading\n")))
  (is (= "what-this-repo-is-and-is-not" (repo/heading-id "What this repo is (and is not)")))
  (is (str/includes? (repo/markdown->html "## A b\n\n## A b\n") "<h2 id=\"a-b-1\">") "repeated headings numbered")
  (is (str/includes? (repo/markdown->html "| a |\n|---|\n| 1 |\n") "<table>"))
  (is (= "docs.A-B" (repo/page-slug "docs/A B.md")))
  (is (= ["Dir" "Dir.docs.x"] (map repo/dir-slug ["" "docs/x"]))))

(deftest repo-site
  (let [src (tmp-dir "repo-src") out (tmp-dir "repo-out")]
    (try
      (put src "README.md" (str "# Top\n\nSee [the guide](docs/guide.md#setup), [docs](docs/), [data](data/t.ttl),\n"
                                "[gone](docs/gone.md), [out](../elsewhere.md) and `notes.md`.\n"))
      (put src "docs/guide.md" "# Guide\n\n## Setup\n\nBack to [top](../README.md); also docs/notes.md.\n\n```\nnotes.md\n```\n")
      (put src "docs/notes.md" "No title here.\n")
      (put src "data/t.ttl" "@prefix x: <x#> .\n")
      (put src ".hidden/skip.md" "# Skip\n")
      (put src "private/drop.md" "# Drop\n")
      (let [r    (repo/build! src {:page-suffix ".html" :suffix-links? true :exclude ["^private/"]} out)
            page #(slurp (io/file out (str % ".html")))
            top  (page "README")
            gd   (page "docs.guide")]
        (is (= {:pages 3 :dirs 2} (select-keys r [:pages :dirs])) "dot dirs and :exclude left out")
        (testing "links"
          (is (str/includes? top "href=\"docs.guide.html#setup\""))
          (is (str/includes? top "href=\"Dir.docs.html\"") "a dir without a README → its listing page")
          (is (str/includes? top "href=\"files/data/t.ttl\"") "other files copied at their repo path")
          (is (= "@prefix x: <x#> .\n" (slurp (io/file out "files/data/t.ttl"))))
          (is (str/includes? top "class=\"missing\" title=\"no such file: docs/gone.md\""))
          (is (str/includes? top "class=\"missing\" title=\"outside the repo: ../elsewhere.md\""))
          (is (str/includes? top "<a class=\"pagelink\" href=\"docs.notes.html\"><code>notes.md</code></a>")
              "a code span naming a page (by unique basename)")
          (is (str/includes? gd "<a class=\"pagelink\" href=\"docs.notes.html\">docs/notes.md</a>") "plain text naming a page")
          (is (str/includes? gd "<pre><code>notes.md") "not in code blocks")
          (is (str/includes? gd "href=\"README.html\"")))
        (testing "pages"
          (is (str/includes? gd "<h1>Guide</h1>"))
          (is (str/includes? (page "docs.notes") "<h1>notes</h1>") "no heading: the file name")
          (is (str/includes? gd "Incoming links"))
          (is (str/includes? (page "Dir.docs") "docs.guide.html")))
        (testing "search and map"
          (let [idx (json/read-str (slurp (io/file out "assets/index.js")) :key-fn keyword)
                m   (json/read-str (slurp (io/file out "graphs/map.json")) :key-fn keyword)]
            (is (= #{"Top" "Guide" "notes"} (set (map :title idx))))
            (is (= {"Top" 0 "Guide" 1 "notes" 1} (into {} (map (juxt :title :depth) idx))))
            (is (= 3 (count (:nodes m))))
            (is (str/starts-with? (slurp (io/file out "graphs/map.js")) "var thirdmindMapData = {"))
            (is (str/starts-with? (slurp (io/file out "assets/search-data.js")) "var thirdmindSearchDocs = ["))))
        (is (= {:written 0 :copied 0 :deleted 0}
               (select-keys (repo/build! src {:page-suffix ".html" :suffix-links? true :exclude ["^private/"]} out)
                            [:written :copied :deleted]))
            "a second build changes nothing"))
      (finally (run! rm-rf [src out])))))
