(ns pink-tofu.mcp.server
  "MCP server for Pink Tofu. Exposes vault tools over stdio.
   T23: ping
   T24: vault_init, vault_unlock, vault_lock
   T25: retain, retrieve
   T26: vault_recover, sync"
  (:require [io.modelcontext.clojure-sdk.stdio-server :as io-server]
            [pink-tofu.vault :as vault]
            [pink-tofu.session :as sess]
            [pink-tofu.case :as c]
            [pink-tofu.cases.store :as cs]
            [pink-tofu.cases.retrieve :as cretrieve]
            [pink-tofu.recovery :as rec]
            [pink-tofu.sync :as sync]
            [pink-tofu.git.fake :as fake-git])
  (:import [java.util Base64])
  (:gen-class))

;; ---------------------------------------------------------------------------
;; Server state
;; ---------------------------------------------------------------------------

(defonce ^:private state (atom nil))

(defn- wipe-bytes! [^bytes b]
  (when b
    (dotimes [i (alength b)]
      (aset-byte b i 0))))

(defn- ->b64 [^bytes b]
  (.encodeToString (Base64/getEncoder) b))

(defn- text-result [v] {:type "text" :text (pr-str v)})
(defn- error-result [msg] {:type "text" :text msg :isError true})

;; ---------------------------------------------------------------------------
;; Argument normalization
;; ---------------------------------------------------------------------------

(defn- ->kw-keys
  "Convert a map's string keys to keywords (idempotent)."
  [m]
  (when m
    (into {}
          (map (fn [[k v]]
                 [(if (string? k) (keyword k) k) v]))
          m)))

(defn- current-session []
  (when-let [st @state]
    (:session st)))

(defn- err-if-no-session []
  (if-let [s (current-session)]
    s
    (error-result "No vault initialized. Call vault_init first.")))

(defn- err-if-locked [s]
  (if (sess/unlocked? s)
    s
    (error-result "Session is locked. Call vault_unlock first.")))

;; ---------------------------------------------------------------------------
;; ping
;; ---------------------------------------------------------------------------

(def ping-tool
  {:name "ping"
   :description "Health check. Returns {\"ok\": true}."
   :inputSchema {:type "object" :properties {} :required []}
   :handler (fn [_args] {:type "text" :text "{\"ok\":true}"})})

;; ---------------------------------------------------------------------------
;; vault_init
;; ---------------------------------------------------------------------------

(defn- handle-vault-init [args]
  (let [{:keys [root passphrase kdf_cheap]} (->kw-keys args)]
    (try
      (let [kdf-params (if (false? kdf_cheap)
                        vault/default-kdf-params
                        {:memory-kib 8 :iterations 1 :parallelism 1 :hash-length 32})
            result (vault/vault-init! root passphrase :kdf-params kdf-params)
            qr-png (:qr-png result)
            recovery-secret (:recovery-secret result)
            fallback (:fallback result)]
        (wipe-bytes! recovery-secret)
        (reset! state {:root root
                       :store (:store result)
                       :session (:session result)
                       :qr-png qr-png})
        (text-result {:root root
                      :status "initialized"
                      :qr_png_b64 (->b64 qr-png)
                      :fallback fallback
                      :note "QR and fallback are one-shot. Recovery secret is NOT returned."}))
      (catch Exception e
        (error-result (str "vault_init failed: " (.getMessage e)))))))

(def vault-init-tool
  {:name "vault_init"
   :description "Initialize a new vault. Returns one-shot QR (base64) + fallback."
   :inputSchema {:type "object"
                 :properties {"root" {:type "string" :description "Vault root directory path"}
                             "passphrase" {:type "string" :description "User passphrase"}
                             "kdf_cheap" {:type "boolean" :description "Use cheap KDF params (for tests). Default true."}}
                 :required ["root" "passphrase"]}
   :handler handle-vault-init})

;; ---------------------------------------------------------------------------
;; vault_unlock
;; ---------------------------------------------------------------------------

(defn- handle-vault-unlock [args]
  (let [{:keys [passphrase]} (->kw-keys args)
        s (current-session)]
    (cond
      (nil? s)
      (error-result "No vault initialized. Call vault_init first.")

      (sess/unlocked? s)
      (text-result {:unlocked true :status "already-unlocked"})

      :else
      (try
        (sess/unlock! s passphrase)
        (text-result {:unlocked true :status "unlocked"})
        (catch Exception _
          (error-result "vault_unlock failed: :wrong-passphrase"))))))

(def vault-unlock-tool
  {:name "vault_unlock"
   :description "Unlock the current vault session with a passphrase."
   :inputSchema {:type "object"
                 :properties {"passphrase" {:type "string" :description "User passphrase"}}
                 :required ["passphrase"]}
   :handler handle-vault-unlock})

;; ---------------------------------------------------------------------------
;; vault_lock
;; ---------------------------------------------------------------------------

(defn- handle-vault-lock [_args]
  (let [s (current-session)]
    (if (nil? s)
      (error-result "No vault initialized.")
      (do
        (sess/lock! s)
        (text-result {:locked true :status "locked"})))))

(def vault-lock-tool
  {:name "vault_lock"
   :description "Lock the current vault session. Wipes DEK from memory."
   :inputSchema {:type "object" :properties {} :required []}
   :handler handle-vault-lock})

;; ---------------------------------------------------------------------------
;; retain
;; ---------------------------------------------------------------------------

(defn- normalize-outcome
  "Coerce outcome to {:status :success|:failure :note <str|nil>}.
   Returns nil on invalid input."
  [outcome note]
  (let [m (->kw-keys outcome)
        status (:status m)
        ok? (contains? #{:success :failure "success" "failure"} status)]
    (when ok?
      (let [base (if (or (= status :success) (= status "success"))
                   {:status :success}
                   {:status :failure})
            n (or (:note m) note)]
        (if n (assoc base :note n) base)))))

(defn- handle-retain [args]
  (let [args (->kw-keys args)
        problem (get args :problem)
        solution (get args :solution)
        outcome (get args :outcome)
        note (get args :note)]
    (cond
      (nil? problem)
      (error-result "retain: 'problem' is required")

      (nil? solution)
      (error-result "retain: 'solution' is required")

      (nil? outcome)
      (error-result "retain: 'outcome' is required (map with :status)")

      :else
      (let [s (err-if-no-session)]
        (if (and (map? s) (:isError s))
          s
          (let [s (err-if-locked s)]
            (if (and (map? s) (:isError s))
              s
              (if-let [normalized (normalize-outcome outcome note)]
                (try
                  (let [id (cs/retain! s (c/new-case problem solution normalized))]
                    (text-result {:id id :status "retained"}))
                  (catch Exception e
                    (let [etype (or (:type (ex-data e)) "error")]
                      (error-result (str "retain failed: " etype " — " (.getMessage e))))))
                (error-result "retain: outcome.status must be \"success\" or \"failure\"")))))))))

(def retain-tool
  {:name "retain"
   :description "Retain a case in the vault. Args: problem, solution, outcome ({status: success|failure, note?}). Returns {id, status}."
   :inputSchema {:type "object"
                 :properties {"problem" {:type "string" :description "Problem statement"}
                             "solution" {:type "string" :description "Solution or trajectory"}
                             "outcome" {:type "object"
                                        :description "Outcome map with status (success|failure) and optional note"
                                        :properties {"status" {:type "string" :enum ["success" "failure"]}
                                                    "note" {:type "string"}}}
                             "note" {:type "string" :description "Optional note (shortcut; merged into outcome)"}}
                 :required ["problem" "solution" "outcome"]}
   :handler handle-retain})

;; ---------------------------------------------------------------------------
;; retrieve
;; ---------------------------------------------------------------------------

(defn- ->bundle
  "Project a full case to a minimal bundle (id, problem, solution, outcome, created-at)."
  [case]
  (select-keys case [:id :problem :solution :outcome :created-at]))

(defn- handle-retrieve [args]
  (let [args (->kw-keys args)
        query (get args :query)
        k (get args :k 4)]
    (cond
      (nil? query)
      (error-result "retrieve: 'query' is required")

      :else
      (let [s (err-if-no-session)]
        (if (and (map? s) (:isError s))
          s
          (let [s (err-if-locked s)]
            (if (and (map? s) (:isError s))
              s
              (try
                (let [results (cretrieve/retrieve s query (int k))]
                  (text-result {:query query
                                :k k
                                :count (count results)
                                :results (mapv ->bundle results)}))
                (catch Exception e
                  (error-result (str "retrieve failed: " (.getMessage e))))))))))))

(def retrieve-tool
  {:name "retrieve"
   :description "Retrieve top-K cases by BM25 on :problem. Args: query (string), k (int, default 4). Returns {query, k, count, results}."
   :inputSchema {:type "object"
                 :properties {"query" {:type "string" :description "Query string"}
                             "k" {:type "integer" :description "Max results (default 4)"}}
                 :required ["query"]}
   :handler handle-retrieve})

;; ---------------------------------------------------------------------------
;; vault_recover
;; ---------------------------------------------------------------------------

(defn- handle-vault-recover [args]
  (let [args (->kw-keys args)
        old-recovery-b64 (get args :old_recovery)
        new-passphrase (get args :new_passphrase)
        s (current-session)]
    (cond
      (nil? old-recovery-b64)
      (error-result "vault_recover: 'old_recovery' is required (base64url string from vault_init)")

      (nil? new-passphrase)
      (error-result "vault_recover: 'new_passphrase' is required")

      (nil? s)
      (error-result "vault_recover: no vault initialized. Call vault_init first.")

      :else
      (try
        (let [old-secret (rec/b64->recovery-secret old-recovery-b64)
              root (:root @state)
              result (vault/vault-recover! root old-secret new-passphrase
                                           :kdf-params
                                           (or (:kdf-params @state)
                                               {:memory-kib 65536 :iterations 3 :parallelism 1 :hash-length 32}))
              qr-png (:qr-png result)
              new-fallback (:fallback result)
              new-recovery (:recovery-secret result)]
          (wipe-bytes! new-recovery)
          (reset! state {:root root
                         :store (:store result)
                         :session (:session result)
                         :qr-png qr-png})
          (text-result {:root root
                        :status "recovered"
                        :qr_png_b64 (->b64 qr-png)
                        :fallback new-fallback
                        :note "New passphrase and recovery secret. Old kit is invalid. QR is one-shot."}))
        (catch Exception e
          (error-result (str "vault_recover failed: " (.getMessage e))))))))

(def vault-recover-tool
  {:name "vault_recover"
   :description "Rotate the vault: unlock with old recovery, set new passphrase, generate new recovery. Returns one-shot new QR + fallback. Old kit is invalid."
   :inputSchema {:type "object"
                 :properties {"old_recovery" {:type "string" :description "Base64url recovery secret from vault_init"}
                             "new_passphrase" {:type "string" :description "New passphrase"}}
                 :required ["old_recovery" "new_passphrase"]}
   :handler handle-vault-recover})

;; ---------------------------------------------------------------------------
;; sync
;; ---------------------------------------------------------------------------

(defn- handle-sync [args]
  (let [args (->kw-keys args)
        message (get args :message)
        remote (get args :remote)
        prefixes (get args :prefixes ["keybag" "cases"])
        s (current-session)]
    (cond
      (nil? s)
      (error-result "sync: no vault initialized. Call vault_init first.")

      (nil? message)
      (error-result "sync: 'message' is required")

      :else
      (try
        (let [git (or (:git @state) (fake-git/fake-git))
              store (:store @state)
              opts (cond-> {:prefixes prefixes} remote (assoc :remote remote))
              paths (sync/sync! store git message opts)]
          (text-result {:status "synced"
                        :paths paths
                        :ops [:add :commit]
                        :remote remote
                        :message message
                        :note (str "git impl: " (if (:git @state) "configured" "FakeGit (default)"))}))
        (catch Exception e
          (error-result (str "sync failed: " (.getMessage e))))))))

(def sync-tool
  {:name "sync"
   :description "Stage + commit vault material via Git protocol. Default git impl is FakeGit (in-memory). Returns {status, paths, ops}."
   :inputSchema {:type "object"
                 :properties {"message" {:type "string" :description "Commit message"}
                             "remote" {:type "string" :description "Optional remote to push to after commit"}
                             "prefixes" {:type "array" :description "Vault path prefixes to sync (default [keybag, cases])"}}
                 :required ["message"]}
   :handler handle-sync})

;; ---------------------------------------------------------------------------
;; Server spec
;; ---------------------------------------------------------------------------

(def server-spec
  {:name "pink-tofu"
   :version "0.1.0"
   :tools [ping-tool
           vault-init-tool
           vault-unlock-tool
           vault-lock-tool
           retain-tool
           retrieve-tool
           vault-recover-tool
           sync-tool]})

;; ---------------------------------------------------------------------------
;; Test helpers
;; ---------------------------------------------------------------------------

(defn reset-server-state! [] (reset! state nil))
(defn current-state [] @state)
(defn set-git-impl! [g] (swap! state assoc :git g))

;; ---------------------------------------------------------------------------
;; Lifecycle
;; ---------------------------------------------------------------------------

(defn start!
  ([]
   (start! {}))
  ([opts]
   (io-server/run! (merge server-spec
                          {:server-id (or (:server-id opts) (random-uuid))}))))

(defn -main [& _args] @(start!))
