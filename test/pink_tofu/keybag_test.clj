(ns pink-tofu.keybag-test
  "Tests for keybag save/load via Store protocol."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.keybag :as kb]
            [pink-tofu.store.filesystem :as fs]
            [pink-tofu.crypto.wrap :as w]
            [pink-tofu.crypto.aes-gcm :as aes]
            [pink-tofu.crypto.kdf :as kdf]
            [pink-tofu.protocols :as sp])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "vault-kb-"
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

(defn- bytes=
  [^bytes a ^bytes b]
  (and (= (alength a) (alength b))
       (every? true? (map #(= %1 %2) a b))))

(defn- make-sample-keybag
  "Build a keybag map with generated DEK and wraps."
  []
  (let [dek (w/generate-dek)
        kek1 (w/aes-gcm-kek (aes/generate-key))
        kek2 (w/aes-gcm-kek (aes/generate-key))]
    {:kdf-params {:memory-kib 65536
                  :iterations 3
                  :parallelism 1
                  :salt (kdf/generate-salt 16)
                  :hash-length 32}
     :passphrase-wrap (w/wrap-dek kek1 dek)
     :recovery-wrap (w/wrap-dek kek2 dek)}))

;; ---------------------------------------------------------------------------
;; Roundtrip
;; ---------------------------------------------------------------------------

(deftest save-load-roundtrip
  "Save then load returns an equal keybag."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        original (make-sample-keybag)]
    (is (true? (kb/save! store original)))
    (let [loaded (kb/load-keybag store)]
      (is (bytes= (:salt (:kdf-params original))
                 (:salt (:kdf-params loaded))))
      (is (= (dissoc (:kdf-params original) :salt)
             (dissoc (:kdf-params loaded) :salt)))
      (is (bytes= (:passphrase-wrap original) (:passphrase-wrap loaded)))
      (is (bytes= (:recovery-wrap original) (:recovery-wrap loaded))))))

(deftest exists-tracks-keybag-presence
  "kb/exists? is false before save and true after."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)]
    (is (false? (kb/exists? store)))
    (kb/save! store (make-sample-keybag))
    (is (true? (kb/exists? store)))))

;; ---------------------------------------------------------------------------
;; On-disk paths
;; ---------------------------------------------------------------------------

(deftest on-disk-paths-exist
  "After save!, the three keybag files exist at the documented relative paths."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        original (make-sample-keybag)]
    (kb/save! store original)
    (let [paths (kb/paths)]
      (is (some? (sp/-read store (:kdf-params paths))))
      (is (some? (sp/-read store (:passphrase-wrap paths))))
      (is (some? (sp/-read store (:recovery-wrap paths)))))))

;; ---------------------------------------------------------------------------
;; No plaintext DEK on disk
;; ---------------------------------------------------------------------------

(deftest no-plaintext-dek-on-disk
  "Stored wrap bytes must NOT equal the plaintext DEK."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        dek (w/generate-dek)
        kek (w/aes-gcm-kek (aes/generate-key))
        keybag {:kdf-params {:memory-kib 65536
                             :iterations 3
                             :parallelism 1
                             :salt (kdf/generate-salt 16)
                             :hash-length 32}
                :passphrase-wrap (w/wrap-dek kek dek)
                :recovery-wrap (w/wrap-dek kek dek)}]
    (kb/save! store keybag)
    (let [paths (kb/paths)
          p-wrap (sp/-read store (:passphrase-wrap paths))
          r-wrap (sp/-read store (:recovery-wrap paths))]
      (is (not (bytes= dek p-wrap)) "passphrase-wrap must not equal plaintext DEK")
      (is (not (bytes= dek r-wrap)) "recovery-wrap must not equal plaintext DEK"))))

;; ---------------------------------------------------------------------------
;; Load missing
;; ---------------------------------------------------------------------------

(deftest load-missing-throws
  "load on an empty vault throws a clear ex-info."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)]
    (is (thrown? clojure.lang.ExceptionInfo (kb/load-keybag store)))))

;; ---------------------------------------------------------------------------
;; Schema validation
;; ---------------------------------------------------------------------------

(deftest save-validates-schema
  "save! rejects keybags missing required fields."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)]
    (is (thrown? Exception (kb/save! store {})))
    (is (thrown? Exception (kb/save! store {:kdf-params {:memory-kib 1}})))))
