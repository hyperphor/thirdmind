(ns hyperphor.thirdmind.site.onefile-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [hyperphor.thirdmind.site.onefile :as onefile])
  (:import [java.util Base64]
           [java.util.zip GZIPInputStream]))

(defn- payload [html]
  (let [b64 (second (re-find #"id=\"tm-data\">([^<]*)<" html))]
    (json/read-str (slurp (GZIPInputStream. (io/input-stream (.decode (Base64/getDecoder) ^String b64)))))))

(deftest one-file
  (let [dir (doto (java.io.File/createTempFile "onefile" "") .delete .mkdirs)
        put (fn [p s] (let [f (io/file dir p)] (io/make-parents f) (spit f s)))]
    (put "index.html" "<meta content=\"0; url=Home.html\" http-equiv=\"refresh\" />")
    (put "Home.html" (str "<html><head><title>Home</title><link href=\"assets/a.css\" rel=\"stylesheet\" />"
                          "<script src=\"assets/a.js\"></script></head><body><p>Hi <a href=\"Other.html\">o</a></p>"
                          "<script>go('Home');</script><script src=\"https://cdn/x.js\"></script></body></html>"))
    (put "Other.html" "<html><head><title>Other</title></head><body>Other</body></html>")
    (put "assets/a.css" "p { background: url(dot.svg) }")
    (put "assets/dot.svg" "<svg/>")
    (put "assets/a.js" "var a = '</script>';")
    (put "assets/index.js" "[{\"id\":0}]")
    (put "files/x.ttl" "@prefix x: <y> .")
    (let [paths ["index.html" "Home.html" "Other.html" "assets/a.css" "assets/dot.svg" "assets/a.js"
                 "assets/index.js" "files/x.ttl"]
          html  (onefile/html dir paths)
          p     (payload html)]
      (is (= "Home.html" (p "start")))
      (is (= #{"Home.html" "Other.html"} (set (keys (p "pages")))))
      (is (= ["go('Home');"] (get-in p ["pages" "Home.html" "j"])))
      (is (not (str/includes? (get-in p ["pages" "Home.html" "h"]) "<script")))
      (is (= {"m" "text/plain;charset=utf-8" "s" "@prefix x: <y> ."} (get-in p ["files" "files/x.ttl"])))
      (is (= [{"id" 0}] (p "search")))
      (is (str/includes? html "url(\"data:image/svg+xml;base64,"))
      (is (str/includes? html "var a = '<\\/script>';"))
      (is (str/includes? html "<script src=\"https://cdn/x.js\"></script>")))))
