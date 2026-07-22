(ns pink-tofu.session-test
  "Tests for in-memory session: lock/unlock with passphrase."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.session :as sess]
            [pink-tofu.store.filesystem :as fs]
            [pink-tofu.protocols :as p])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "vault-sess-"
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

;; ---------------------------------------------------------------------------
;; Lock / unlock
;; ---------------------------------------------------------------------------

(deftest new-session-is-locked
  "A fresh session is locked."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        s (sess/session store)]
    (is (false? (sess/unlocked? s)))))

(deftest unlock-then-locked
  "After unlock!, the session is unlocked; after lock!, it is locked again."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        s (sess/session store)]
    (sess/init-keybag! store "correct-horse" cheap-params)
    (sess/unlock! s "correct-horse")
    (is (true? (sess/unlocked? s)))
    (sess/lock! s)
    (is (false? (sess/unlocked? s)))))

;; ---------------------------------------------------------------------------
;; Data ops while unlocked
;; ---------------------------------------------------------------------------

(deftest unlocked-can-encrypt-decrypt
  "While unlocked, session-crypto can encrypt and decrypt."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        s (sess/session store)]
    (sess/init-keybag! store "pass123" cheap-params)
    (sess/unlock! s "pass123")
    (let [crypto (sess/session-crypto s)
          plaintext (.getBytes "hello secret" "UTF-8")
          aad nil
          ciphertext (p/-encrypt crypto plaintext aad)
          decrypted (p/-decrypt crypto ciphertext aad)]
      (is (= "hello secret" (String. decrypted "UTF-8"))))))

(deftest with-dek-runs-callback
  "with-dek passes a crypto instance to f and returns f's result."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        s (sess/session store)]
    (sess/init-keybag! store "p" cheap-params)
    (sess/unlock! s "p")
    (let [result (sess/with-dek s (fn [crypto]
                                    (.getBytes (str "got:" (alength (.key-bytes crypto))))))]
      (is (= "got:32" (String. result "UTF-8"))))))

;; ---------------------------------------------------------------------------
;; Data ops while locked (fail closed)
;; ---------------------------------------------------------------------------

(deftest locked-session-crypto-throws
  "session-crypto throws ex-info when locked."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        s (sess/session store)]
    (is (thrown? clojure.lang.ExceptionInfo (sess/session-crypto s)))))

(deftest locked-with-dek-throws
  "with-dek throws ex-info when locked."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        s (sess/session store)]
    (is (thrown? clojure.lang.ExceptionInfo (sess/with-dek s (fn [_]))))))

;; ---------------------------------------------------------------------------
;; Wrong passphrase
;; ---------------------------------------------------------------------------

(deftest wrong-passphrase-fails-closed
  "Wrong passphrase throws and leaves the session locked (no DEK)."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        s (sess/session store)]
    (sess/init-keybag! store "right" cheap-params)
    (is (thrown? clojure.lang.ExceptionInfo (sess/unlock! s "wrong")))
    (is (false? (sess/unlocked? s)))))

;; ---------------------------------------------------------------------------
;; Lock after unlock
;; ---------------------------------------------------------------------------

(deftest lock-clears-dek
  "After lock!, session-crypto throws and unlock restores."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        s (sess/session store)]
    (sess/init-keybag! store "p" cheap-params)
    (sess/unlock! s "p")
    (sess/lock! s)
    (is (thrown? clojure.lang.ExceptionInfo (sess/session-crypto s)))
    (sess/unlock! s "p")
    (is (true? (sess/unlocked? s)))))
