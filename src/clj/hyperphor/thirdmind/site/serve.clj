(ns hyperphor.thirdmind.site.serve
  "A local static server for a built site (`lein site serve`): extensionless page files as HTML,
  index.html for a directory, nothing outside the root."
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import (com.sun.net.httpserver HttpExchange HttpHandler HttpServer)
           (java.net InetSocketAddress URLDecoder)))

(def ^:private types
  {"html" "text/html" "css" "text/css" "js" "text/javascript" "json" "application/json"
   "xml" "application/xml" "svg" "image/svg+xml" "png" "image/png" "jpg" "image/jpeg"
   "jpeg" "image/jpeg" "gif" "image/gif" "webp" "image/webp" "pdf" "application/pdf"
   "woff2" "font/woff2" "txt" "text/plain" "edn" "text/plain" "mp4" "video/mp4" "ico" "image/x-icon"})

(defn content-type
  "Mime type for a file name: by a known extension, else a page (page names can have dots)."
  [name]
  (get types (some-> (re-find #"\.([A-Za-z0-9]+)$" name) second str/lower-case) "text/html"))

(defn resolve-file
  "The file under root for a request path (URL-encoded), or nil if missing or outside root."
  [^java.io.File root ^String path]
  (let [base (.normalize (.toPath (.getAbsoluteFile root)))
        rel  (URLDecoder/decode (str/replace (str path) "+" "%2B") "UTF-8")
        p    (.normalize (.resolve base (str/replace rel #"^/+" "")))
        f    (.toFile p)
        f    (if (.isDirectory f) (io/file f "index.html") f)]
    ;; normalized, not canonical: .. can't climb out, but the site's own symlinks are followed
    (when (and (.startsWith p base) (.isFile f)) f)))

(defn- respond [^HttpExchange ex status type ^bytes body]
  (.add (.getResponseHeaders ex) "Content-Type" (str type (when (str/starts-with? type "text/") "; charset=utf-8")))
  (.add (.getResponseHeaders ex) "Cache-Control" "no-cache")
  (.sendResponseHeaders ex status (alength body))
  (with-open [o (.getResponseBody ex)] (.write o body)))

(defn start!
  "Serve dir on 127.0.0.1:port (0: any free port). Returns the server; (.stop s 0) stops it."
  [dir port]
  (let [root (.getCanonicalFile (io/file dir))
        s    (HttpServer/create (InetSocketAddress. "127.0.0.1" (int port)) 0)]
    (.createContext s "/"
                    (reify HttpHandler
                      (handle [_ ex]
                        (try
                          (if-let [f (resolve-file root (.getRawPath (.getRequestURI ex)))]
                            (respond ex 200 (content-type (.getName f)) (java.nio.file.Files/readAllBytes (.toPath f)))
                            (respond ex 404 "text/plain" (.getBytes "Not found" "UTF-8")))
                          (catch Exception e
                            (respond ex 500 "text/plain" (.getBytes (str e) "UTF-8")))))))
    (.setExecutor s (java.util.concurrent.Executors/newFixedThreadPool 8))
    (.start s)
    s))

(defn port [^HttpServer s] (.getPort (.getAddress s)))
