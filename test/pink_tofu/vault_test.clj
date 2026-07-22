(ns pink-tofu.vault-test
  "Tests for vault-init! one-shot composition."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.vault :as vault]
            [pink-tofu.session :as sess]
            [pink-tofu.protocols :as p]
            [pink-tofu.keybag :as kb]
            [pink-tofu.store.filesystem :as fs])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "vault-init-"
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
       (every? true? (map = png-magic b))))

(defn- bytes=
  [^bytes a ^bytes b]
  (and (= (alength a) (alength b))
       (every? true? (map #(= %1 %2) a b))))

;; ---------------------------------------------------------------------------
;; vault-init!
;; ---------------------------------------------------------------------------

(deftest init-creates-keybag-files
  "vault-init! creates the three keybag files under the root."
  (let [root (make-temp-root)
        result (vault/vault-init! root "pass" :kdf-params cheap-params)
        store (:store result)
        paths (kb/paths)]
    (is (some? (p/-read store (:kdf-params paths))))
    (is (some? (p/-read store (:passphrase-wrap paths))))
    (is (some? (p/-read store (:recovery-wrap paths))))))

(deftest init-returns-qr-and-fallback
  "vault-init! returns {:qr-png bytes :fallback string :recovery-secret bytes}."
  (let [root (make-temp-root)
        result (vault/vault-init! root "pass" :kdf-params cheap-params)]
    (is (bytes? (:qr-png result)))
    (is (pos? (alength (:qr-png result))))
    (is (has-png-magic? (:qr-png result)))
    (is (string? (:fallback result)))
    (is (pos? (count (:fallback result))))
    (is (bytes? (:recovery-secret result)))
    (is (= 32 (alength (:recovery-secret result))))))

(deftest init-qr-not-in-vault-root
  "QR bytes must NOT be written under the vault root."
  (let [root (make-temp-root)
        result (vault/vault-init! root "pass" :kdf-params cheap-params)
        store (:store result)
        ;; Use the Store protocol to list all files under the root
        ;; The root listing gives us top-level dirs (e.g. "keybag")
        top-level (fs/list-paths store nil)
        all-files (atom [])]
    ;; Recursively walk using the store
    (letfn [(walk [paths]
              (doseq [p paths]
                (let [children (try (fs/list-paths store p)
                                    (catch Exception _ []))]
                  (if (empty? children)
                    (swap! all-files conj p)
                    (walk children)))))]
      (walk top-level))
    ;; Every file under the vault root must NOT be a PNG
    (doseq [f @all-files]
      (let [b (try (p/-read store f) (catch Exception _ nil))]
        (when b
          (is (not (has-png-magic? b))
              (str "no PNG under vault root; found: " f)))))))

(deftest init-session-locked
  "Returned session is locked (no DEK held until explicit unlock)."
  (let [root (make-temp-root)
        result (vault/vault-init! root "pass" :kdf-params cheap-params)
        session (:session result)]
    (is (false? (sess/unlocked? session)))))

;; ---------------------------------------------------------------------------
;; DEK not on disk
;; ---------------------------------------------------------------------------

(deftest init-dek-not-on-disk
  "On-disk wrap bytes must NOT equal the recovery secret (proxy for DEK safety)."
  (let [root (make-temp-root)
        result (vault/vault-init! root "pass" :kdf-params cheap-params)
        recovery-secret (:recovery-secret result)
        store (:store result)
        paths (kb/paths)
        p-wrap (p/-read store (:passphrase-wrap paths))
        r-wrap (p/-read store (:recovery-wrap paths))]
    (is (not (bytes= recovery-secret p-wrap)))
    (is (not (bytes= recovery-secret r-wrap)))
    ;; Wraps must be AEAD-shaped: nonce(12) + DEK(32) + tag(16) = 60 bytes
    (is (= 60 (alength p-wrap)) "passphrase-wrap is AEAD-shaped (60 bytes)")
    (is (= 60 (alength r-wrap)) "recovery-wrap is AEAD-shaped (60 bytes)")))

;; ---------------------------------------------------------------------------
;; Unlock paths after init
;; ---------------------------------------------------------------------------

(deftest passphrase-unlock-after-init
  "After vault-init!, passphrase unlock works on the returned session."
  (let [root (make-temp-root)
        result (vault/vault-init! root "right" :kdf-params cheap-params)
        session (:session result)]
    (sess/unlock! session "right")
    (is (true? (sess/unlocked? session)))
    ;; Can encrypt/decrypt
    (let [crypto (sess/session-crypto session)
          pt (.getBytes "vault-init data" "UTF-8")
          ct (p/-encrypt crypto pt nil)
          dt (p/-decrypt crypto ct nil)]
      (is (= "vault-init data" (String. dt "UTF-8"))))))

(deftest recovery-unlock-after-init
  "After vault-init!, recovery unlock works with the returned secret."
  (let [root (make-temp-root)
        result (vault/vault-init! root "pass" :kdf-params cheap-params)
        session (:session result)
        recovery-secret (:recovery-secret result)]
    (sess/unlock-with-recovery! session recovery-secret)
    (is (true? (sess/unlocked? session)))
    (let [crypto (sess/session-crypto session)
          pt (.getBytes "recovered" "UTF-8")
          ct (p/-encrypt crypto pt nil)
          dt (p/-decrypt crypto ct nil)]
      (is (= "recovered" (String. dt "UTF-8"))))))

;; ---------------------------------------------------------------------------
;; QR decodes back to recovery secret
;; ---------------------------------------------------------------------------

(deftest qr-roundtrips-after-init
  "QR from vault-init! decodes to the recovery secret via the QR module."
  (let [root (make-temp-root)
        result (vault/vault-init! root "pass" :kdf-params cheap-params)
        png (:qr-png result)
        recovery-secret (:recovery-secret result)
        decoded (pink-tofu.qr/decode-to-secret png)]
    (is (bytes= recovery-secret decoded))))

;; ---------------------------------------------------------------------------
;; vault-open!
;; ---------------------------------------------------------------------------

(deftest open-existing-vault-locked
  "vault-open! binds a locked session to an existing keybag."
  (let [root (make-temp-root)
        _ (vault/vault-init! root "pass" :kdf-params cheap-params)
        opened (vault/vault-open! root)]
    (is (= root (:root opened)))
    (is (false? (sess/unlocked? (:session opened))))
    (sess/unlock! (:session opened) "pass")
    (is (true? (sess/unlocked? (:session opened))))))

(deftest open-missing-vault-fails
  "vault-open! throws :vault-not-found when no keybag."
  (let [root (make-temp-root)]
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"No vault keybag"
                          (vault/vault-open! root)))
    (try
      (vault/vault-open! root)
      (catch clojure.lang.ExceptionInfo e
        (is (= :vault-not-found (:type (ex-data e))))))))

(deftest init-refuses-existing-vault
  "vault-init! throws :vault-already-exists when keybag present."
  (let [root (make-temp-root)
        _ (vault/vault-init! root "pass" :kdf-params cheap-params)]
    (try
      (vault/vault-init! root "other" :kdf-params cheap-params)
      (is false "expected throw")
      (catch clojure.lang.ExceptionInfo e
        (is (= :vault-already-exists (:type (ex-data e))))))))
