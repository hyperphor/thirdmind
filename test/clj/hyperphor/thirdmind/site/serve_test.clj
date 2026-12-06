(ns hyperphor.thirdmind.site.serve-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is]]
            [hyperphor.thirdmind.site.serve :as serve]))

(deftest serves-a-built-site
  (let [dir (.toFile (java.nio.file.Files/createTempDirectory "site-serve" (make-array java.nio.file.attribute.FileAttribute 0)))
        put #(do (io/make-parents (io/file dir %1)) (spit (io/file dir %1) %2))
        _   (do (put "index.html" "home") (put "What Lives?" "page") (put "Web3.0" "dotted")
                (put "assets/x.css" "css") (put "blyg/index.html" "blyg"))
        s   (serve/start! dir 0)
        get (fn [path] (let [c (.openConnection (java.net.URL. (str "http://127.0.0.1:" (serve/port s) path)))]
                         [(.getResponseCode c) (.getContentType c) (when (= 200 (.getResponseCode c)) (slurp (.getInputStream c)))]))]
    (try
      (is (= [200 "text/html; charset=utf-8" "home"] (get "/")))
      (is (= [200 "text/html; charset=utf-8" "page"] (get "/What%20Lives%3F")) "extensionless pages are HTML")
      (is (= "text/html; charset=utf-8" (second (get "/Web3.0"))) "so is a page name with a dot")
      (is (= [200 "text/css; charset=utf-8" "css"] (get "/assets/x.css")))
      (is (= "blyg" (last (get "/blyg/"))) "a dir serves its index.html")
      (is (= 404 (first (get "/nope"))))
      (is (= 404 (first (get "/..%2F..%2Fetc%2Fpasswd"))) "nothing outside the root")
      (finally (.stop s 0) (doseq [x (reverse (file-seq dir))] (.delete ^java.io.File x))))))
