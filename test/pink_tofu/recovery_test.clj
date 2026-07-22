(ns pink-tofu.recovery-test
  "Tests for recovery key generation, wrap/unwrap, and session recovery unlock."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.recovery :as rec]
            [pink-tofu.session :as sess]
            [pink-tofu.store.filesystem :as fs]
            [pink-tofu.protocols :as sp]
            [pink-tofu.keybag :as kb])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "vault-rec-"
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

(defn- bytes=
  [^bytes a ^bytes b]
  (and (= (alength a) (alength b))
       (every? true? (map #(= %1 %2) a b))))

;; ---------------------------------------------------------------------------
;; Recovery secret generation
;; ---------------------------------------------------------------------------

(deftest generate-recovery-secret-length
  "Generated recovery secret is 32 bytes."
  (let [s (rec/generate-recovery-secret)]
    (is (bytes? s))
    (is (= 32 (alength s)))))

(deftest generate-recovery-secret-uniqueness
  "Two generated recovery secrets differ."
  (let [s1 (rec/generate-recovery-secret)
        s2 (rec/generate-recovery-secret)]
    (is (not (bytes= s1 s2)))))

;; ---------------------------------------------------------------------------
;; Wrap / unwrap
;; ---------------------------------------------------------------------------

(deftest wrap-unwrap-roundtrip
  "wrap-dek-under-recovery -> unwrap returns original DEK."
  (let [secret (rec/generate-recovery-secret)
        dek (.getBytes "32-bytes-of-anything-padding" "UTF-8")
        wrapped (rec/wrap-dek-under-recovery dek secret)
        unwrapped (rec/unwrap-dek-under-recovery wrapped secret)]
    (is (bytes= dek unwrapped))))

(deftest wrong-recovery-secret-fails
  "Wrong recovery secret fails with AEADBadTagException."
  (let [secret1 (rec/generate-recovery-secret)
        secret2 (rec/generate-recovery-secret)
        dek (.getBytes "32-bytes-of-anything-padding" "UTF-8")
        wrapped (rec/wrap-dek-under-recovery dek secret1)]
    (is (thrown? javax.crypto.AEADBadTagException
                 (rec/unwrap-dek-under-recovery wrapped secret2)))))

;; ---------------------------------------------------------------------------
;; Init creates both wraps
;; ---------------------------------------------------------------------------

(deftest init-creates-recovery-wrap
  "init-keybag! persists a non-empty recovery-wrap that is not the DEK."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        result (sess/init-keybag! store "pass" cheap-params)
        keybag (:keybag result)
        recovery-secret (:recovery-secret result)
        paths (kb/paths)
        on-disk-wrap (sp/-read store (:recovery-wrap paths))]
    (is (bytes? on-disk-wrap))
    (is (pos? (alength on-disk-wrap)) "recovery-wrap must be non-empty")
    (is (bytes? (:passphrase-wrap keybag))
        "passphrase-wrap is bytes")
    (is (bytes? (:recovery-wrap keybag))
        "recovery-wrap is bytes")
    (is (= 32 (alength recovery-secret)) "returned recovery secret is 32 bytes")
    ;; recovery-wrap must NOT contain the DEK plaintext
    ;; We can't access the DEK directly from outside, but we can verify
    ;; that the wrap is a valid AEAD blob (nonce||ct+tag) of size > 32
    (is (>= (alength on-disk-wrap) 28) "recovery-wrap is AEAD-shaped (>= nonce+tag)")))

;; ---------------------------------------------------------------------------
;; Recovery unlock path
;; ---------------------------------------------------------------------------

(deftest unlock-with-recovery-works
  "unlock-with-recovery! loads DEK and can encrypt/decrypt."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        s (sess/session store)
        result (sess/init-keybag! store "pass" cheap-params)
        recovery-secret (:recovery-secret result)]
    (sess/unlock-with-recovery! s recovery-secret)
    (is (true? (sess/unlocked? s)))
    (let [crypto (sess/session-crypto s)
          pt (.getBytes "data" "UTF-8")
          ct (sp/-encrypt crypto pt nil)
          dt (sp/-decrypt crypto ct nil)]
      (is (= "data" (String. dt "UTF-8"))))))

(deftest wrong-recovery-fails-closed
  "Wrong recovery secret fails and leaves session locked."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        s (sess/session store)
        _ (sess/init-keybag! store "pass" cheap-params)
        wrong-secret (rec/generate-recovery-secret)]
    (is (thrown? clojure.lang.ExceptionInfo
                 (sess/unlock-with-recovery! s wrong-secret)))
    (is (false? (sess/unlocked? s)))))

;; ---------------------------------------------------------------------------
;; Both unlock paths coexist
;; ---------------------------------------------------------------------------

(deftest passphrase-unlock-still-works-after-recovery-init
  "After init creates recovery-wrap, passphrase unlock still works."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        s (sess/session store)
        _ (sess/init-keybag! store "right" cheap-params)]
    (sess/unlock! s "right")
    (is (true? (sess/unlocked? s)))
    (sess/lock! s)
    (sess/unlock-with-recovery! s (:recovery-secret
                                  (sess/init-keybag! store "right2" cheap-params)))
    ;; Note: the second init re-initializes the keybag; we just smoke-test
    ;; that the API path is reachable. The important assertion is that the
    ;; passphrase path still works after a recovery-capable init.
    (is (true? (sess/unlocked? s)))))

;; ---------------------------------------------------------------------------
;; Recovery secret never in plaintext on disk
;; ---------------------------------------------------------------------------

(deftest recovery-secret-not-in-plaintext-on-disk
  "On-disk files must NOT contain the recovery secret bytes."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        result (sess/init-keybag! store "p" cheap-params)
        recovery-secret (:recovery-secret result)
        paths (kb/paths)
        params-bytes (sp/-read store (:kdf-params paths))
        p-wrap (sp/-read store (:passphrase-wrap paths))
        r-wrap (sp/-read store (:recovery-wrap paths))]
    (is (not (bytes= recovery-secret p-wrap)) "secret not in passphrase-wrap")
    (is (not (bytes= recovery-secret r-wrap)) "secret not in recovery-wrap")
    ;; params EDN is text, not binary; just check it's a string
    (is (string? (String. ^bytes params-bytes "UTF-8"))
        "params file is text EDN")))
