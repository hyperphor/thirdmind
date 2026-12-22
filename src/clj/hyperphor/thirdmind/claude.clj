(ns hyperphor.thirdmind.claude
  "Minimal Claude client over ellum: (ask prompt) → answer text."
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [hyperphor.ellum.core :as llm]
            [hyperphor.ellum.providers.anthropic :as anthropic]))

;;; Settings fall back to the logseq-claude plugin's (apiKey, systemPrompt, webAccess), so both agree.

(def ^:private plugin-settings (io/file (System/getProperty "user.home") ".logseq/settings/logseq-claude.json"))

(defn- plugin [k]
  (when (.isFile plugin-settings)
    (get (json/read-str (slurp plugin-settings)) k)))

(def default-model "claude-opus-5-5")

(def request-timeout-ms "Per API request; a long web-search round can take minutes." (* 10 60 1000))

(defn- web-access?
  "Server-side web_search / web_fetch on, unless the plugin's webAccess setting is false."
  []
  (not (false? (plugin "webAccess"))))

(defn- key-source
  "Where the API key comes from, for error messages: the env var or the plugin settings, and the key's
  first and last few characters."
  []
  (let [env (System/getenv "ANTHROPIC_API_KEY")
        k   (or env (plugin "apiKey"))
        tag (when (and k (> (count k) 16)) (str " " (subs k 0 10) "…" (subs k (- (count k) 4))))]
    (cond env (str "ANTHROPIC_API_KEY" tag)
          k   (str "apiKey in " plugin-settings tag)
          :else "no key set")))

(defn- complete
  "llm/complete, with an error status explained: the API's own message (ellum puts it in the exception's
  message), and for an authentication error, which key was sent."
  [req]
  (try
    (llm/complete req)
    (catch clojure.lang.ExceptionInfo e
      (let [{:keys [type status]} (ex-data e)]
        (if (= type :http-error)
          (throw (ex-info (str (ex-message e)
                               (when (#{401 403} status) (str " — key: " (key-source))))
                          (ex-data e) e))
          (throw e))))))

(defn ask
  "Send prompt to Claude (with web search/fetch); returns the answer text. Throws on refusal, an empty
  answer, an error status (with the API's message) or a timeout. log, if given, gets a line per API round."
  [^String prompt & [log]]
  (let [log    (or log (fn [& _]))
        system (not-empty (plugin "systemPrompt"))
        resp   (complete
                {:provider     :anthropic
                 :messages     [{:role :user :content prompt}]
                 :model        (or (System/getenv "THIRDMIND_CLAUDE_MODEL") default-model)
                 :system       system
                 :max-tokens   16000
                 :api-key      (when-not (System/getenv "ANTHROPIC_API_KEY") (plugin "apiKey"))
                 :timeout      request-timeout-ms
                 :server-tools (when (web-access?) [anthropic/web-search anthropic/web-fetch])
                 :on-round     (fn [{:keys [round ms stop-reason]}]
                                 (log "Claude: round" round "done in" (quot ms 1000) "s, stop:" (name stop-reason)))})]
    (when (= :refusal (:stop-reason resp))
      (throw (ex-info "Claude declined to answer" {:stop "refusal"})))
    (when (str/blank? (:content resp)) (throw (ex-info "Empty answer from Claude" {})))
    (:content resp)))
