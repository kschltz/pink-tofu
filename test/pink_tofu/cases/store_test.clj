(ns pink-tofu.cases.store-test
  "Tests for encrypted case store."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.cases.store :as cs]
            [pink-tofu.case :as c]
            [pink-tofu.session :as sess]
            [pink-tofu.store.filesystem :as fs]
            [pink-tofu.protocols :as p])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "cases-store-test-"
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

(defn- init-and-unlock
  [root]
  (sess/init-keybag! (fs/filesystem-store root) "p" cheap-params)
  (let [s (sess/session (fs/filesystem-store root))]
    (sess/unlock! s "p")
    s))

(defn- sample-case
  []
  (c/new-case "How do I reset a DB connection?"
              "Call db/reset! then verify with health check."
              {:status :success :note "Worked on Postgres 15"}))

;; ---------------------------------------------------------------------------
;; Retain / load roundtrip
;; ---------------------------------------------------------------------------

(deftest retain-load-roundtrip
  "Retain then load returns an equal case."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        case (sample-case)]
    (cs/retain! s case)
    (let [loaded (cs/load-case s (:id case))]
      (is (= (:id case) (:id loaded)))
      (is (= (:problem case) (:problem loaded)))
      (is (= (:solution case) (:solution loaded)))
      (is (= (:outcome case) (:outcome loaded)))
      (is (= (:created-at case) (:created-at loaded))))))

(deftest retain-returns-id
  "retain! returns the case id."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        case (sample-case)]
    (is (= (:id case) (cs/retain! s case)))))

(deftest retain-writes-blob
  "After retain!, a blob exists at cases/<id>.bin."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        case (sample-case)]
    (cs/retain! s case)
    (let [path (str "cases/" (:id case) ".bin")
          blob (p/-read (:store s) path)]
      (is (bytes? blob))
      (is (pos? (alength blob))))))

;; ---------------------------------------------------------------------------
;; Tamper detection
;; ---------------------------------------------------------------------------

(deftest tampered-ciphertext-fails
  "Tampering with a case blob causes AEADBadTagException on load."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        case (sample-case)]
    (cs/retain! s case)
    (let [path (str "cases/" (:id case) ".bin")
          store (:store s)
          blob (p/-read store path)
          tampered (byte-array (alength blob))]
      (System/arraycopy blob 0 tampered 0 (alength blob))
      ;; Flip one byte in the ciphertext (after the 12-byte nonce)
      (aset-byte tampered 20 (unchecked-byte (bit-xor (aget tampered 20) 0x01)))
      (p/-write store path tampered))
    (is (thrown? javax.crypto.AEADBadTagException
                 (cs/load-case s (:id case))))))

;; ---------------------------------------------------------------------------
;; Locked session
;; ---------------------------------------------------------------------------

(deftest locked-cannot-retain
  "Locked session cannot retain cases."
  (let [root (make-temp-root)
        s (sess/session (fs/filesystem-store root))]
    (sess/init-keybag! (:store s) "p" cheap-params)
    (is (false? (sess/unlocked? s)))
    (is (thrown? clojure.lang.ExceptionInfo
                 (cs/retain! s (sample-case))))))

(deftest locked-cannot-load
  "Locked session cannot load cases."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        case (sample-case)]
    (cs/retain! s case)
    (sess/lock! s)
    (is (thrown? clojure.lang.ExceptionInfo
                 (cs/load-case s (:id case))))))

;; ---------------------------------------------------------------------------
;; Schema validation
;; ---------------------------------------------------------------------------

(deftest retain-rejects-invalid-case
  "retain! rejects cases that fail schema validation."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        bad (dissoc (sample-case) :id)]
    (is (thrown? clojure.lang.ExceptionInfo
                 (cs/retain! s bad)))))

;; ---------------------------------------------------------------------------
;; Not found
;; ---------------------------------------------------------------------------

(deftest load-missing-throws
  "load-case throws ex-info :type :not-found for missing ids."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        missing-id "00000000-0000-0000-0000-000000000000"]
    (is (thrown? clojure.lang.ExceptionInfo
                 (cs/load-case s missing-id)))))
