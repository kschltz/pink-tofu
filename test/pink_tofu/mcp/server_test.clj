(ns pink-tofu.mcp.server-test
  "Tests for the MCP server: ping, vault_init, vault_unlock, vault_lock."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.mcp.server :as mcp]
            [pink-tofu.protocols :as p]
            [pink-tofu.session :as sess])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]
           [java.util Base64]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "mcp-t24-"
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

(defn- handler
  [tool]
  (:handler tool))

(defn- ->text
  [result]
  (:text result))

(defn- is-error?
  [result]
  (true? (:isError result)))

;; ---------------------------------------------------------------------------
;; ping
;; ---------------------------------------------------------------------------

(deftest ping-handler-ok
  "ping handler returns ok."
  (let [r ((handler mcp/ping-tool) {})]
    (is (false? (is-error? r)))
    (is (.contains ^String (:text r) "ok"))))

;; ---------------------------------------------------------------------------
;; vault_init
;; ---------------------------------------------------------------------------

(deftest vault-init-creates-vault
  "vault_init creates a vault and returns QR + fallback."
  (let [root (make-temp-root)
        r ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        text (:text r)]
    (is (false? (is-error? r)) (str "init failed: " text))
    (is (.contains text "initialized"))
    (is (.contains text ":qr_png_b64"))
    (is (.contains text ":fallback"))))

(deftest vault-init-qr-decodes-to-png
  "The returned qr_png_b64 is valid PNG bytes."
  (let [root (make-temp-root)
        r ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        text (:text r)
        ;; Extract qr_png_b64 from the pr-str'd map
        b64 (second (re-find #":qr_png_b64 \"([^\"]+)\"" text))
        png-bytes (.decode (Base64/getDecoder) b64)]
    ;; PNG magic: 89 50 4E 47 0D 0A 1A 0A
    (is (pos? (alength png-bytes)))
    (is (= (unchecked-byte 0x89) (aget png-bytes 0)))
    (is (= (unchecked-byte 0x50) (aget png-bytes 1)))))

(deftest vault-init-does-not-write-qr-to-vault
  "QR PNG must not be written under the vault root."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        store (:store (mcp/current-state))
        all-paths (atom [])]
    (letfn [(walk [prefix]
              (let [children (try (p/-list store prefix) (catch Exception _ []))]
                (if (empty? children)
                  (when (not= prefix "") (swap! all-paths conj prefix))
                  (doseq [c children] (walk c)))))]
      (walk ""))
    (doseq [path @all-paths]
      (let [b (try (p/-read store path) (catch Exception _ nil))]
        (when b
          ;; Check no PNG magic
          (is (not (and (>= (alength b) 2)
                        (= (unchecked-byte 0x89) (aget b 0))
                        (= (unchecked-byte 0x50) (aget b 1))))
              (str "no PNG in vault: " path)))))))

(deftest vault-init-does-not-echo-secrets
  "vault_init response does NOT include the passphrase or recovery secret bytes."
  (let [root (make-temp-root)
        r ((handler mcp/vault-init-tool) {:root root :passphrase "secret-pass" :kdf_cheap true})
        text (:text r)]
    (is (not (.contains text "secret-pass"))
        "passphrase must not appear in init response")
    (is (not (.contains text ":recovery-secret"))
        "recovery-secret key must not appear in init response")))

;; ---------------------------------------------------------------------------
;; vault_unlock
;; ---------------------------------------------------------------------------

(deftest unlock-without-init-fails
  "vault_unlock without prior init/open and without root/env returns an error."
  (with-redefs [mcp/env-vault-root (constantly nil)]
    (let [r ((handler mcp/vault-unlock-tool) {:passphrase "p"})]
      (is (is-error? r)))))

(deftest unlock-correct-passphrase
  "vault_unlock with correct passphrase unlocks the session."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "secret-pass" :kdf_cheap true})
        r ((handler mcp/vault-unlock-tool) {:passphrase "secret-pass"})]
    (is (false? (is-error? r)))
    (is (.contains (:text r) "unlocked"))
    (is (true? (sess/unlocked? (:session (mcp/current-state)))))))

(deftest unlock-reopens-after-server-state-reset
  "After process-like state wipe, vault_unlock with root reopens and unlocks."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        _ (mcp/reset-server-state!)
        r ((handler mcp/vault-unlock-tool) {:passphrase "p" :root root})]
    (is (false? (is-error? r)))
    (is (true? (sess/unlocked? (:session (mcp/current-state)))))
    (is (= root (:root (mcp/current-state))))))

(deftest open-then-unlock-after-reset
  "vault_open then vault_unlock rebinds an existing vault."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        _ (mcp/reset-server-state!)
        open-r ((handler mcp/vault-open-tool) {:root root})]
    (is (false? (is-error? open-r)))
    (is (.contains (:text open-r) "opened"))
    (is (false? (sess/unlocked? (:session (mcp/current-state))))
        "open leaves session locked")
    (let [unlock-r ((handler mcp/vault-unlock-tool) {:passphrase "p"})]
      (is (false? (is-error? unlock-r)))
      (is (true? (sess/unlocked? (:session (mcp/current-state))))))))

(deftest unlock-via-env-root-after-reset
  "vault_unlock with no root uses PINK_TOFU_VAULT (via env-vault-root)."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        _ (mcp/reset-server-state!)]
    (with-redefs [mcp/env-vault-root (constantly root)]
      (let [r ((handler mcp/vault-unlock-tool) {:passphrase "p"})]
        (is (false? (is-error? r)))
        (is (true? (sess/unlocked? (:session (mcp/current-state)))))))))

(deftest unlock-wrong-passphrase-fails-closed
  "vault_unlock with wrong passphrase returns error, session stays locked."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "right" :kdf_cheap true})
        r ((handler mcp/vault-unlock-tool) {:passphrase "wrong"})]
    (is (is-error? r))
    (is (false? (sess/unlocked? (:session (mcp/current-state))))
        "session must remain locked after wrong passphrase")))

(deftest unlock-does-not-echo-secrets
  "vault_unlock response does NOT include the passphrase."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "super-secret-pass" :kdf_cheap true})
        r ((handler mcp/vault-unlock-tool) {:passphrase "super-secret-pass"})
        text (:text r)]
    (is (not (.contains text "super-secret-pass"))
        "passphrase value must not appear in unlock response")))

;; ---------------------------------------------------------------------------
;; vault_lock
;; ---------------------------------------------------------------------------

(deftest lock-after-unlock-succeeds
  "vault_lock after unlock returns locked and clears DEK."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        _ ((handler mcp/vault-unlock-tool) {:passphrase "p"})
        r ((handler mcp/vault-lock-tool) {})]
    (is (false? (is-error? r)))
    (is (.contains (:text r) "locked"))
    (is (false? (sess/unlocked? (:session (mcp/current-state)))))))

(deftest lock-when-already-locked-ok
  "vault_lock when session is already locked returns ok (idempotent)."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        r ((handler mcp/vault-lock-tool) {})]
    (is (false? (is-error? r)))))

(deftest lock-without-init-fails
  "vault_lock without prior init returns an error."
  (let [r ((handler mcp/vault-lock-tool) {})]
    (is (is-error? r))))

;; ---------------------------------------------------------------------------
;; Full flow
;; ---------------------------------------------------------------------------

(deftest init-unlock-lock-flow
  "End-to-end: init → unlock → lock → re-unlock works."
  (let [root (make-temp-root)]
    ;; init
    (is (false? (is-error? ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true}))))
    ;; unlock
    (is (false? (is-error? ((handler mcp/vault-unlock-tool) {:passphrase "p"}))))
    (is (true? (sess/unlocked? (:session (mcp/current-state)))))
    ;; lock
    (is (false? (is-error? ((handler mcp/vault-lock-tool) {}))))
    (is (false? (sess/unlocked? (:session (mcp/current-state)))))
    ;; re-unlock
    (is (false? (is-error? ((handler mcp/vault-unlock-tool) {:passphrase "p"}))))
    (is (true? (sess/unlocked? (:session (mcp/current-state)))))))
