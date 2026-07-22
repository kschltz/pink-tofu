(ns pink-tofu.mcp.recover-sync-test
  "Tests for MCP vault_recover + sync tools."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.mcp.server :as mcp]
            [pink-tofu.git.fake :as fg]
            [pink-tofu.session :as sess])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "mcp-t26-"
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

(defn- init-vault!
  [root & [passphrase]]
  (let [p (or passphrase "p")]
    ((handler mcp/vault-init-tool) {:root root :passphrase p :kdf_cheap true})
    ((handler mcp/vault-unlock-tool) {:passphrase p})
    ;; Return the fallback (recovery secret) for later use
    (let [init-result ((handler mcp/vault-init-tool) {:root root :passphrase p :kdf_cheap true})]
      ;; Note: re-init overwrites; we just need the fallback from the first init
      nil)))

;; ---------------------------------------------------------------------------
;; vault_recover
;; ---------------------------------------------------------------------------

(deftest recover-requires-old-recovery
  "vault_recover rejects when old_recovery is missing."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        r ((handler mcp/vault-recover-tool) {:new_passphrase "p2"})]
    (is (is-error? r))))

(deftest recover-requires-new-passphrase
  "vault_recover rejects when new_passphrase is missing."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        r ((handler mcp/vault-recover-tool) {:old_recovery "abc"})]
    (is (is-error? r))))

(deftest recover-returns-new-qr-and-fallback
  "vault_recover returns new qr_png_b64 + fallback."
  (let [root (make-temp-root)
        init-r ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        init-text (text-of init-r)
        ;; Extract fallback from init via regex on pr-str
        old-fallback (second (re-find #":fallback \"([^\"]+)\"" init-text))
        r ((handler mcp/vault-recover-tool) {:old_recovery old-fallback
                                             :new_passphrase "p2"})
        text (text-of r)]
    (is (false? (is-error? r)) (str "recover failed: " text))
    (is (.contains text "recovered"))
    (is (.contains text ":qr_png_b64"))
    (is (.contains text ":fallback"))))

(deftest recover-new-passphrase-unlocks
  "After recover, new passphrase unlocks the session."
  (let [root (make-temp-root)
        init-r ((handler mcp/vault-init-tool) {:root root :passphrase "old" :kdf_cheap true})
        old-fallback (second (re-find #":fallback \"([^\"]+)\"" (text-of init-r)))
        _ ((handler mcp/vault-recover-tool) {:old_recovery old-fallback
                                             :new_passphrase "new"})
        ;; After recover, session is locked; unlock with new passphrase
        r ((handler mcp/vault-unlock-tool) {:passphrase "new"})]
    (is (false? (is-error? r)))
    (is (.contains (text-of r) "unlocked"))))

(deftest recover-old-passphrase-fails
  "After recover, the old passphrase fails closed."
  (let [root (make-temp-root)
        init-r ((handler mcp/vault-init-tool) {:root root :passphrase "old" :kdf_cheap true})
        old-fallback (second (re-find #":fallback \"([^\"]+)\"" (text-of init-r)))
        _ ((handler mcp/vault-recover-tool) {:old_recovery old-fallback
                                             :new_passphrase "new"})
        r ((handler mcp/vault-unlock-tool) {:passphrase "old"})]
    (is (is-error? r))))

(deftest recover-old-recovery-fails
  "After recover, the old recovery secret fails closed."
  (let [root (make-temp-root)
        init-r ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        old-fallback (second (re-find #":fallback \"([^\"]+)\"" (text-of init-r)))
        _ ((handler mcp/vault-recover-tool) {:old_recovery old-fallback
                                             :new_passphrase "p2"})
        r ((handler mcp/vault-recover-tool) {:old_recovery old-fallback
                                             :new_passphrase "p3"})]
    (is (is-error? r))))

(deftest recover-fails-without-init
  "vault_recover returns error when no vault initialized."
  (let [r ((handler mcp/vault-recover-tool) {:old_recovery "abc" :new_passphrase "p"})]
    (is (is-error? r))))

(deftest recover-does-not-write-qr-to-vault
  "After recover, no PNG is written under the vault root."
  (let [root (make-temp-root)
        init-r ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        old-fallback (second (re-find #":fallback \"([^\"]+)\"" (text-of init-r)))
        _ ((handler mcp/vault-recover-tool) {:old_recovery old-fallback
                                             :new_passphrase "p2"})
        store (:store (mcp/current-state))]
    ;; Walk the store and verify no PNG magic bytes anywhere
    (let [walk (fn walk [prefix]
                 (let [children (try (pink-tofu.protocols/-list store prefix)
                                     (catch Exception _ []))]
                   (if (empty? children)
                     (when (not= prefix "") [prefix])
                     (mapcat #(walk %) children))))
          all-paths (mapcat walk ["" ""])]
      (doseq [path all-paths]
        (let [b (try (pink-tofu.protocols/-read store path) (catch Exception _ nil))]
          (when (and b (>= (alength b) 2))
            (is (not (and (= (unchecked-byte 0x89) (aget b 0))
                          (= (unchecked-byte 0x50) (aget b 1))))
                (str "no PNG in vault: " path))))))))

;; ---------------------------------------------------------------------------
;; sync
;; ---------------------------------------------------------------------------

(deftest sync-requires-message
  "sync rejects when message is missing."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})]
    (is (is-error? ((handler mcp/sync-tool) {})))))

(deftest sync-fails-without-init
  "sync returns error when no vault initialized."
  (let [r ((handler mcp/sync-tool) {:message "init"})]
    (is (is-error? r))))

(deftest sync-uses-fakegit-by-default
  "sync without configured git uses FakeGit; ops include add+commit."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        r ((handler mcp/sync-tool) {:message "initial commit"})
        text (text-of r)]
    (is (false? (is-error? r)) (str "sync failed: " text))
    (is (.contains text ":status \"synced\""))
    (is (.contains text ":ops [:add :commit]"))
    (is (.contains text "FakeGit"))))

(deftest sync-with-configured-fakegit-records-add-commit
  "sync with a FakeGit configured in state records add+commit calls."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        g (fg/fake-git)
        _ (mcp/set-git-impl! g)
        r ((handler mcp/sync-tool) {:message "first commit"})
        text (text-of r)]
    (is (false? (is-error? r)))
    (is (.contains text "configured"))
    ;; The FakeGit should have recorded the calls
    (is (= [:add :commit] (fg/ops g)))
    (is (= ["first commit"] (fg/commit-messages g)))))

(deftest sync-with-remote-includes-push
  "sync with :remote set pushes after commit."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        g (fg/fake-git)
        _ (mcp/set-git-impl! g)
        _ ((handler mcp/sync-tool) {:message "push test" :remote "origin"})]
    (is (= [:add :commit :push] (fg/ops g)))))

(deftest sync-stages-keybag-and-cases
  "sync stages both keybag/* and cases/* paths."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        _ ((handler mcp/vault-unlock-tool) {:passphrase "p"})
        _ ((handler mcp/retain-tool) {:problem "postgres connection troubleshooting tips"
                                      :solution "x"
                                      :outcome {:status :success}})
        g (fg/fake-git)
        _ (mcp/set-git-impl! g)
        r ((handler mcp/sync-tool) {:message "after retain"})
        text (text-of r)]
    (is (false? (is-error? r)))
    (let [paths (fg/paths-committed g)]
      (is (some #(clojure.string/starts-with? % "keybag/") paths))
      (is (some #(clojure.string/starts-with? % "cases/") paths)))))
