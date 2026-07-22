(ns pink-tofu.vault-recover-test
  "Tests for vault-recover! rotation flow."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.vault :as vault]
            [pink-tofu.session :as sess]
            [pink-tofu.protocols :as p]
            [pink-tofu.keybag :as kb]
            [pink-tofu.qr :as qr])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "vault-rec-test-"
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
    (try (f) (finally
               (doseq [^Path d @temp-dirs]
                 (try (delete-recursively d) (catch Exception _ nil)))))))

(def ^:private cheap-params
  {:memory-kib 8 :iterations 1 :parallelism 1 :hash-length 32})

;; PNG magic bytes
(def ^:private png-magic
  (byte-array [-119 80 78 71 13 10 26 10]))

(defn- has-png-magic?
  [^bytes b]
  (and (>= (alength b) 8)
       (every? true? (map (fn [x y] (= x y)) png-magic b))))

(defn- bytes-equal?
  [^bytes a ^bytes b]
  (and (= (alength a) (alength b))
       (every? true? (map (fn [x y] (= x y)) a b))))

;; ---------------------------------------------------------------------------
;; Helper: init a vault and return the init result
;; ---------------------------------------------------------------------------

(defn- init-vault
  [root]
  (vault/vault-init! root "old-pass" :kdf-params cheap-params))

;; ---------------------------------------------------------------------------
;; vault-recover!
;; ---------------------------------------------------------------------------

(deftest recover-new-passphrase-unlocks
  "After recover, the new passphrase unlocks."
  (let [root (make-temp-root)
        init (init-vault root)
        old-recovery (:recovery-secret init)
        recover-result (vault/vault-recover! root old-recovery "new-pass"
                                            :kdf-params cheap-params)
        new-session (:session recover-result)]
    (sess/unlock! new-session "new-pass")
    (is (true? (sess/unlocked? new-session)))))

(deftest recover-old-passphrase-fails
  "After recover, the old passphrase fails closed."
  (let [root (make-temp-root)
        init (init-vault root)
        old-recovery (:recovery-secret init)
        recover-result (vault/vault-recover! root old-recovery "new-pass"
                                            :kdf-params cheap-params)
        new-session (:session recover-result)]
    (is (thrown? clojure.lang.ExceptionInfo
                 (sess/unlock! new-session "old-pass")))))

(deftest recover-new-recovery-unlocks
  "After recover, the new recovery secret unlocks."
  (let [root (make-temp-root)
        init (init-vault root)
        old-recovery (:recovery-secret init)
        recover-result (vault/vault-recover! root old-recovery "new-pass"
                                            :kdf-params cheap-params)
        new-recovery (:recovery-secret recover-result)
        new-session (:session recover-result)]
    (sess/unlock-with-recovery! new-session new-recovery)
    (is (true? (sess/unlocked? new-session)))))

(deftest recover-old-recovery-fails
  "After recover, the old recovery secret FAILS closed."
  (let [root (make-temp-root)
        init (init-vault root)
        old-recovery (:recovery-secret init)
        recover-result (vault/vault-recover! root old-recovery "new-pass"
                                            :kdf-params cheap-params)
        new-session (:session recover-result)]
    (is (thrown? clojure.lang.ExceptionInfo
                 (sess/unlock-with-recovery! new-session old-recovery)))))

(deftest recover-returns-new-qr-and-fallback
  "After recover, new QR + fallback are returned."
  (let [root (make-temp-root)
        init (init-vault root)
        old-recovery (:recovery-secret init)
        recover-result (vault/vault-recover! root old-recovery "new-pass"
                                            :kdf-params cheap-params)]
    (is (bytes? (:qr-png recover-result)))
    (is (pos? (alength (:qr-png recover-result))))
    (is (has-png-magic? (:qr-png recover-result)))
    (is (string? (:fallback recover-result)))
    (is (pos? (count (:fallback recover-result))))
    (is (bytes? (:recovery-secret recover-result)))
    (is (= 32 (alength (:recovery-secret recover-result))))))

(deftest recover-qr-not-in-vault
  "Recover must not write QR PNG into the vault store."
  (let [root (make-temp-root)
        init (init-vault root)
        old-recovery (:recovery-secret init)
        _ (vault/vault-recover! root old-recovery "new-pass"
                                :kdf-params cheap-params)
        store (pink-tofu.store.filesystem/filesystem-store root)]
    (let [walk-files (fn walk [paths acc]
                       (reduce (fn [a p]
                                 (let [children (try (pink-tofu.store.filesystem/list-paths store p)
                                                     (catch Exception _ []))]
                                   (if (empty? children)
                                     (conj a p)
                                     (walk children a))))
                               acc
                               paths))
          all-files (walk-files (pink-tofu.store.filesystem/list-paths store nil) [])]
      (doseq [f all-files]
        (let [b (try (p/-read store f) (catch Exception _ nil))]
          (when b
            (is (not (has-png-magic? b))
                (str "no PNG in vault; found: " f))))))))

(deftest recover-new-recovery-differs-from-old
  "The new recovery secret is different from the old one."
  (let [root (make-temp-root)
        init (init-vault root)
        old-recovery (:recovery-secret init)
        recover-result (vault/vault-recover! root old-recovery "new-pass"
                                            :kdf-params cheap-params)
        new-recovery (:recovery-secret recover-result)]
    (is (not (bytes-equal? old-recovery new-recovery)))))

(deftest recover-qr-decodes-to-new-secret
  "The new QR decodes back to the new recovery secret."
  (let [root (make-temp-root)
        init (init-vault root)
        old-recovery (:recovery-secret init)
        recover-result (vault/vault-recover! root old-recovery "new-pass"
                                            :kdf-params cheap-params)
        png (:qr-png recover-result)
        new-recovery (:recovery-secret recover-result)
        decoded (qr/decode-to-secret png)]
    (is (bytes-equal? new-recovery decoded))))

(deftest recover-new-keybag-persisted
  "After recover, the keybag on disk reflects the new wraps."
  (let [root (make-temp-root)
        init (init-vault root)
        old-recovery (:recovery-secret init)
        old-p-wrap (p/-read (:store init) (get (kb/paths) :passphrase-wrap))
        old-r-wrap (p/-read (:store init) (get (kb/paths) :recovery-wrap))
        recover-result (vault/vault-recover! root old-recovery "new-pass"
                                            :kdf-params cheap-params)
        new-p-wrap (p/-read (:store recover-result) (get (kb/paths) :passphrase-wrap))
        new-r-wrap (p/-read (:store recover-result) (get (kb/paths) :recovery-wrap))]
    (is (not (bytes-equal? old-p-wrap new-p-wrap)) "passphrase-wrap changed")
    (is (not (bytes-equal? old-r-wrap new-r-wrap)) "recovery-wrap changed")))
