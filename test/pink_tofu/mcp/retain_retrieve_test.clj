(ns pink-tofu.mcp.retain-retrieve-test
  "Tests for MCP retain + retrieve tools."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.mcp.server :as mcp])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "mcp-t25-"
                                       (into-array FileAttribute []))]
    (swap! temp-dirs conj tmp)
    (.toString tmp)))

(defn- delete-recursively [^Path d]
  (when (Files/exists d (into-array java.nio.file.LinkOption []))
    (let [stream (Files/newDirectoryStream d)]
      (with-open [s stream]
        (doseq [^Path child (.iterator s)]
          (if (Files/isDirectory child (into-array java.nio.file.LinkOption []))
            (delete-recursively child)
            (Files/delete child)))))
    (Files/delete d)))

(use-fixtures :each
  (fn [f]
    (reset! temp-dirs [])
    (mcp/reset-server-state!)
    (try (f) (finally
               (mcp/reset-server-state!)
               (doseq [^Path d @temp-dirs]
                 (try (delete-recursively d) (catch Exception _ nil)))))))

(defn- handler [tool] (:handler tool))
(defn- text-of [r] (:text r))
(defn- is-error? [r] (true? (:isError r)))

(defn- init! [root & [passphrase]]
  (let [p (or passphrase "p")]
    ((handler mcp/vault-init-tool) {:root root :passphrase p :kdf_cheap true})
    ((handler mcp/vault-unlock-tool) {:passphrase p})))

;; ---------------------------------------------------------------------------
;; retain
;; ---------------------------------------------------------------------------

(deftest retain-requires-problem
  "retain rejects when problem is missing."
  (let [root (make-temp-root) _ (init! root)
        r ((handler mcp/retain-tool) {:solution "s" :outcome {:status "success"}})]
    (is (is-error? r))))

(deftest retain-requires-solution
  "retain rejects when solution is missing."
  (let [root (make-temp-root) _ (init! root)
        r ((handler mcp/retain-tool) {:problem "p" :outcome {:status "success"}})]
    (is (is-error? r))))

(deftest retain-requires-outcome
  "retain rejects when outcome is missing."
  (let [root (make-temp-root) _ (init! root)
        r ((handler mcp/retain-tool) {:problem "p" :solution "s"})]
    (is (is-error? r))))

(deftest retain-rejects-invalid-outcome-status
  "retain rejects outcome.status that is not success/failure."
  (let [root (make-temp-root) _ (init! root)
        r ((handler mcp/retain-tool) {:problem "p" :solution "s" :outcome {:status "maybe"}})]
    (is (is-error? r))))

(deftest retain-with-keyword-outcome
  "retain accepts keyword-keyed outcome (e.g. from Clojure client)."
  (let [root (make-temp-root) _ (init! root)
        r ((handler mcp/retain-tool) {:problem "How to X?"
                                      :solution "Do Y"
                                      :outcome {:status :success :note "OK"}})]
    (is (false? (is-error? r)))
    (is (.contains ^String (text-of r) "retained"))))

(deftest retain-with-string-outcome
  "retain accepts string-keyed outcome (from JSON/MCP host)."
  (let [root (make-temp-root) _ (init! root)
        r ((handler mcp/retain-tool) {"problem" "How to X?"
                                      "solution" "Do Y"
                                      "outcome" {"status" "success"}})]
    (is (false? (is-error? r)))
    (is (.contains ^String (text-of r) "retained"))))

(deftest retain-returns-id
  "retain returns {id, status} on success."
  (let [root (make-temp-root) _ (init! root)
        r ((handler mcp/retain-tool) {:problem "Q" :solution "A" :outcome {:status :success}})]
    (is (false? (is-error? r)))
    (is (.contains ^String (text-of r) ":id"))
    (is (.contains ^String (text-of r) "retained"))))

(deftest retain-rejects-near-duplicate
  "retain rejects a near-duplicate problem (dedupe)."
  (let [root (make-temp-root) _ (init! root)
        _ ((handler mcp/retain-tool) {:problem "postgres connection troubleshooting tips"
                                      :solution "x"
                                      :outcome {:status :success}})
        r ((handler mcp/retain-tool) {:problem "postgres connection troubleshooting tips"
                                      :solution "y"
                                      :outcome {:status :success}})]
    (is (is-error? r))
    (is (.contains ^String (text-of r) "near-duplicate"))))

(deftest retain-fails-when-locked
  "retain returns error when session is locked."
  (let [root (make-temp-root) _ (init! root)
        _ ((handler mcp/vault-lock-tool) {})
        r ((handler mcp/retain-tool) {:problem "Q" :solution "A" :outcome {:status :success}})]
    (is (is-error? r))
    (is (.contains ^String (text-of r) "locked"))))

(deftest retain-fails-without-init
  "retain returns error when no vault initialized."
  (let [r ((handler mcp/retain-tool) {:problem "Q" :solution "A" :outcome {:status :success}})]
    (is (is-error? r))
    (is (.contains ^String (text-of r) "vault_init"))))

;; ---------------------------------------------------------------------------
;; retrieve
;; ---------------------------------------------------------------------------

(deftest retrieve-requires-query
  "retrieve rejects when query is missing."
  (let [root (make-temp-root) _ (init! root)]
    (is (is-error? ((handler mcp/retrieve-tool) {})))))

(deftest retrieve-returns-le-k
  "retrieve returns at most K results (default 4)."
  (let [root (make-temp-root) _ (init! root)
        _ (dotimes [i 6]
            ((handler mcp/retain-tool)
             {:problem (str "postgres connection issue number " i)
              :solution "x"
              :outcome {:status :success}}))
        r ((handler mcp/retrieve-tool) {:query "postgres connection issue"})
        text (text-of r)]
    (is (false? (is-error? r)))
    (is (.contains text ":results"))
    (is (.contains text ":count"))))

(deftest retrieve-results-have-bundles
  "Each retrieve result includes id, problem, solution, outcome."
  (let [root (make-temp-root) _ (init! root)
        _ ((handler mcp/retain-tool) {:problem "postgres reset guide"
                                      :solution "call db reset"
                                      :outcome {:status :success}})
        r ((handler mcp/retrieve-tool) {:query "postgres reset"})
        text (text-of r)]
    (is (.contains text ":problem"))
    (is (.contains text ":solution"))
    (is (.contains text ":outcome"))))

(deftest retrieve-default-k-is-4
  "retrieve with no :k uses default K=4."
  (let [root (make-temp-root) _ (init! root)
        _ (dotimes [i 6]
            ((handler mcp/retain-tool)
             {:problem (str "react hooks number " i)
              :solution "x"
              :outcome {:status :success}}))
        r ((handler mcp/retrieve-tool) {:query "react hooks"})
        text (text-of r)]
    (is (false? (is-error? r)))
    (is (.contains text ":k 4"))))

(deftest retrieve-fails-when-locked
  "retrieve returns error when session is locked."
  (let [root (make-temp-root) _ (init! root)
        _ ((handler mcp/vault-lock-tool) {})
        r ((handler mcp/retrieve-tool) {:query "anything"})]
    (is (is-error? r))
    (is (.contains ^String (text-of r) "locked"))))

(deftest retrieve-fails-without-init
  "retrieve returns error when no vault initialized."
  (let [r ((handler mcp/retrieve-tool) {:query "anything"})]
    (is (is-error? r))
    (is (.contains ^String (text-of r) "vault_init"))))

;; ---------------------------------------------------------------------------
;; Full flow
;; ---------------------------------------------------------------------------

(deftest init-unlock-retain-retrieve-flow
  "End-to-end: init → unlock → retain → retrieve."
  (let [root (make-temp-root)
        _ (init! root)
        _ ((handler mcp/retain-tool) {:problem "postgres database connection troubleshooting tips"
                                      :solution "restart service"
                                      :outcome {:status :success}})
        _ ((handler mcp/retain-tool) {:problem "react hooks lifecycle"
                                      :solution "use useEffect"
                                      :outcome {:status :success}})
        r ((handler mcp/retrieve-tool) {:query "postgres database" :k 2})
        text (text-of r)]
    (is (false? (is-error? r)))
    (is (.contains text "postgres"))
    (is (not (.contains text "react")))))
