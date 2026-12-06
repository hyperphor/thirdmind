(ns hyperphor.thirdmind.site.cli-test
  (:require [clojure.test :refer [deftest is]]
            [hyperphor.thirdmind.config :as config]
            [hyperphor.thirdmind.site.cli :as cli]))

(deftest site-settings
  (let [s (config/site-settings {:graph "/g" :realm "g" :site {:main-page "Home"}})]
    (is (= ["Private"] (:exit-tags s)) "#Private is hidden unless exit tags are configured")
    (is (= "Home" (:main-page s)))
    (is (false? (:blyg? s)) "no Blyg link without :blygger"))
  (is (= [] (:exit-tags (config/site-settings {:site {:main-page "Home" :exit-tags []}}))) "an explicit [] is kept")
  (is (true? (:blyg? (config/site-settings {:site {:main-page "Home"} :blygger {:mount "blyg"}})))))

(deftest push-untracks-stale-case
  (let [tmp    #(.toFile (java.nio.file.Files/createTempDirectory % (make-array java.nio.file.attribute.FileAttribute 0)))
        remote (tmp "site-remote") repo (tmp "site-repo")
        sh     (fn [d & args] (apply clojure.java.shell/sh (concat args [:dir (str d)])))
        f      #(clojure.java.io/file repo %)]
    (try
      (sh remote "git" "init" "-q" "--bare")
      (sh repo "git" "init" "-q")
      (sh repo "git" "config" "user.email" "t@example.com") (sh repo "git" "config" "user.name" "t")
      (clojure.java.io/make-parents (f "site/claude")) (spit (f "site/claude") "old") (spit (f "site/Home") "h")
      (sh repo "git" "add" ".") (sh repo "git" "commit" "-qm" "init")
      (sh repo "git" "remote" "add" "website" (str remote))
      (sh repo "git" "push" "-q" "website" "HEAD:refs/heads/main") (sh repo "git" "branch" "-u" "website/main")
      (.delete (f "site/claude")) (spit (f "site/Claude") "new")
      (with-out-str (cli/push! {:output-dir (str (f "site"))} "msg"))
      (is (= ["site/Claude" "site/Home"]
             (sort (clojure.string/split-lines (:out (sh remote "git" "ls-tree" "-r" "--name-only" "main"))))))
      (is (= "msg\n" (:out (sh remote "git" "log" "-1" "--format=%s" "main"))))
      (finally (doseq [d [remote repo], x (reverse (file-seq d))] (.delete ^java.io.File x))))))
