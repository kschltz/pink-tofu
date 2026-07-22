(ns pink-tofu.e2e.recover-path-test
  "E2E recover: init -> recover with old recovery + new passphrase -> old kit dead, new kit works.
   Uses MCP handlers for consistency with T27."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.mcp.server :as mcp])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "e2e-recover-"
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

(defn- handler [t] (:handler t))
(defn- text-of [r] (:text r))
(defn- is-error? [r] (true? (:isError r)))

(defn- extract-fallback
  "Pull the :fallback value out of a vault_init / vault_recover text response."
  [text]
  (second (re-find #":fallback \"([^\"]+)\"" text)))

;; ---------------------------------------------------------------------------
;; Recover: rotate passphrase + recovery; old kit dead, new kit works
;; ---------------------------------------------------------------------------

(deftest e2e-recover-rotates-and-invalidates-old-kit
  "End-to-end: init -> recover -> old passphrase fails, old recovery fails, new passphrase unlocks."
  (let [root (make-temp-root)

        ;; 1. vault_init (cheap KDF) with old passphrase
        init-r ((handler mcp/vault-init-tool)
                {:root root :passphrase "old-pass" :kdf_cheap true})
        init-text (text-of init-r)
        old-fallback (extract-fallback init-text)]
    (is (false? (is-error? init-r)) (str "init failed: " init-text))
    (is (some? old-fallback) "should have received a recovery fallback from init")

    ;; 2. vault_recover with old recovery + new passphrase
    (let [rec-r ((handler mcp/vault-recover-tool)
                 {:old_recovery old-fallback
                  :new_passphrase "new-pass"})
          rec-text (text-of rec-r)]
      (is (false? (is-error? rec-r)) (str "recover failed: " rec-text))
      (is (.contains rec-text "recovered"))
      (is (.contains rec-text ":qr_png_b64"))
      (is (.contains rec-text ":fallback"))
      ;; New fallback is captured but not used in this test (we test new passphrase)

      ;; 3. Old passphrase unlock FAILS
      (let [old-unlock ((handler mcp/vault-unlock-tool) {:passphrase "old-pass"})]
        (is (is-error? old-unlock)
            "old passphrase must NOT unlock after recover"))

      ;; 4. Old recovery unlock FAILS (try to recover again with old fallback)
      (let [old-recover ((handler mcp/vault-recover-tool)
                         {:old_recovery old-fallback
                          :new_passphrase "another-new-pass"})]
        (is (is-error? old-recover)
            "old recovery must NOT unlock after recover"))

      ;; 5. New passphrase unlock SUCCEEDS
      (let [new-unlock ((handler mcp/vault-unlock-tool) {:passphrase "new-pass"})]
        (is (false? (is-error? new-unlock)) (str "new unlock failed: " (text-of new-unlock)))
        (is (.contains (text-of new-unlock) "unlocked")))

      ;; 6. Retain a case with new DEK to prove it's usable
      (let [r ((handler mcp/retain-tool)
               {:problem "rotate recovery secret flow test"
                :solution "use the new fallback from vault_recover"
                :outcome {:status :success}})]
        (is (false? (is-error? r)) (str "retain after recover failed: " (text-of r)))
        (is (.contains (text-of r) "retained"))))))

;; ---------------------------------------------------------------------------
;; Recover produces a new fallback (not the same as old)
;; ---------------------------------------------------------------------------

(deftest e2e-recover-generates-new-fallback
  "After recover, the new fallback differs from the old."
  (let [root (make-temp-root)
        init-r ((handler mcp/vault-init-tool)
                {:root root :passphrase "p" :kdf_cheap true})
        old-fallback (extract-fallback (text-of init-r))
        rec-r ((handler mcp/vault-recover-tool)
               {:old_recovery old-fallback
                :new_passphrase "p2"})
        new-fallback (extract-fallback (text-of rec-r))]
    (is (false? (is-error? rec-r)))
    (is (some? new-fallback))
    (is (not= old-fallback new-fallback)
        "new fallback must differ from old (fresh recovery secret)")))
