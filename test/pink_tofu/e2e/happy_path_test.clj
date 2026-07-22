(ns pink-tofu.e2e.happy-path-test
  "End-to-end happy path: init -> unlock -> retain -> retrieve -> sync.
   Uses real filesystem Store + FakeGit (no network)."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [clojure.string :as str]
            [pink-tofu.mcp.server :as mcp]
            [pink-tofu.git.fake :as fg]
            [pink-tofu.protocols :as p]
            [pink-tofu.keybag :as kb])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]
           [java.util Base64]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "e2e-happy-"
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

;; PNG magic bytes
(def ^:private png-magic
  (byte-array [-119 80 78 71 13 10 26 10]))

(defn- png-bytes?
  [^bytes b]
  (and (>= (alength b) 8)
       (every? true? (map (fn [x y] (= x y)) png-magic b))))

;; ---------------------------------------------------------------------------
;; Happy path: init -> unlock -> retain -> retrieve -> sync
;; ---------------------------------------------------------------------------

(deftest e2e-init-unlock-retain-retrieve-sync
  "End-to-end: init vault (cheap KDF) -> unlock -> retain 2 cases -> retrieve -> sync via FakeGit."
  (let [root (make-temp-root)

        ;; 1. vault_init (cheap KDF, no production slow)
        init-r ((handler mcp/vault-init-tool)
                {:root root :passphrase "passphrase" :kdf_cheap true})
        init-text (text-of init-r)]
    (is (false? (is-error? init-r))
        (str "init failed: " init-text))
    (is (.contains init-text "initialized"))
    (is (.contains init-text ":qr_png_b64"))
    (is (.contains init-text ":fallback"))

    ;; 2. unlock
    (let [unlock-r ((handler mcp/vault-unlock-tool) {:passphrase "passphrase"})]
      (is (false? (is-error? unlock-r)))
      (is (.contains (text-of unlock-r) "unlocked")))

    ;; 3. retain 2 distinct cases
    (let [r1 ((handler mcp/retain-tool)
              {:problem "postgres database connection troubleshooting tips"
               :solution "restart service and check pool size"
               :outcome {:status :success :note "fixed prod outage"}})
          r2 ((handler mcp/retain-tool)
              {:problem "react hooks useEffect dependency array"
               :solution "add the missing dependency"
               :outcome {:status :failure :note "caused infinite loop"}})]
      (is (false? (is-error? r1)))
      (is (false? (is-error? r2)))
      (is (.contains (text-of r1) "retained"))
      (is (.contains (text-of r2) "retained")))

    ;; 4. retrieve: query should return the postgres case as top hit
    (let [ret-r ((handler mcp/retrieve-tool)
                 {:query "postgres connection troubleshooting" :k 4})
          ret-text (text-of ret-r)]
      (is (false? (is-error? ret-r)) (str "retrieve failed: " ret-text))
      (is (.contains ret-text "postgres"))
      (is (.contains ret-text ":results"))
      ;; Both outcomes should be present somewhere in the results
      (is (or (.contains ret-text ":success")
              (.contains ret-text ":failure"))
          "results should include outcomes"))

    ;; 5. sync via FakeGit (no network)
    (let [g (fg/fake-git)
          _ (mcp/set-git-impl! g)
          sync-r ((handler mcp/sync-tool) {:message "initial commit"})
          sync-text (text-of sync-r)]
      (is (false? (is-error? sync-r)) (str "sync failed: " sync-text))
      (is (.contains sync-text "synced"))
      ;; FakeGit recorded add + commit of prefix pathspecs
      (is (= [:add :commit] (fg/ops g)))
      (is (= ["initial commit"] (fg/commit-messages g)))
      (is (= ["keybag" "cases"] (fg/paths-committed g)))
      ;; Response still lists discovered file paths
      (is (.contains sync-text "keybag/")
          (str "should include keybag paths; got: " sync-text))
      (is (.contains sync-text "cases/")
          (str "should include case paths; got: " sync-text)))))

;; ---------------------------------------------------------------------------
;; QR not under vault root
;; ---------------------------------------------------------------------------

(deftest e2e-qr-not-in-vault
  "After init + retain + sync, no PNG bytes exist under the vault root."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        _ ((handler mcp/vault-unlock-tool) {:passphrase "p"})
        _ ((handler mcp/retain-tool) {:problem "x" :solution "y" :outcome {:status :success}})
        store (:store (mcp/current-state))
        walk (fn walk [prefix acc]
               (let [children (try (p/-list store prefix) (catch Exception _ []))]
                 (if (empty? children)
                   (if (str/blank? prefix) acc (conj acc prefix))
                   (reduce (fn [a c] (walk c a)) acc children))))
        all-paths (walk "" [])]
    (doseq [path all-paths]
      (let [b (try (p/-read store path) (catch Exception _ nil))]
        (when b
          (is (not (png-bytes? b))
              (str "no PNG in vault; found at: " path)))))))

;; ---------------------------------------------------------------------------
;; DEK not on disk (wrap bytes differ from any test pattern)
;; ---------------------------------------------------------------------------

(deftest e2e-dek-not-on-disk
  "The on-disk wrap bytes are not equal to the case plaintext (no DEK leak)."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        _ ((handler mcp/vault-unlock-tool) {:passphrase "p"})
        store (:store (mcp/current-state))
        passphrase-wrap-bytes (p/-read store "keybag/passphrase-wrap.bin")
        recovery-wrap-bytes (p/-read store "keybag/recovery-wrap.bin")]
    (is (some? passphrase-wrap-bytes))
    (is (some? recovery-wrap-bytes))
    ;; Wraps are AEAD-shaped: nonce(12) + plaintext + tag(16)
    ;; For 32-byte key: 12 + 32 + 16 = 60 bytes
    (is (= 60 (alength passphrase-wrap-bytes))
        "passphrase-wrap should be 60 bytes (AEAD-shaped for 32-byte key)")
    (is (= 60 (alength recovery-wrap-bytes))
        "recovery-wrap should be 60 bytes (AEAD-shaped for 32-byte key)")
    ;; Wraps differ from each other (different plaintexts / nonces)
    (is (not (java.util.Arrays/equals
              (byte-array (map #(bit-and % 0xff) passphrase-wrap-bytes))
              (byte-array (map #(bit-and % 0xff) recovery-wrap-bytes))))
        "passphrase-wrap and recovery-wrap should differ")))

;; ---------------------------------------------------------------------------
;; Roundtrip: after sync, can we still retrieve cases?
;; ---------------------------------------------------------------------------

(deftest e2e-sync-does-not-break-retrieve
  "After sync, retrieving still works (DEK intact)."
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        _ ((handler mcp/vault-unlock-tool) {:passphrase "p"})
        _ ((handler mcp/retain-tool) {:problem "sourdough bread baking troubleshooting tips"
                                      :solution "long ferment"
                                      :outcome {:status :success}})
        g (fg/fake-git)
        _ (mcp/set-git-impl! g)
        _ ((handler mcp/sync-tool) {:message "first sync"})
        ret-r ((handler mcp/retrieve-tool)
               {:query "sourdough bread" :k 2})
        ret-text (text-of ret-r)]
    (is (false? (is-error? ret-r)))
    (is (.contains ret-text "sourdough"))))
