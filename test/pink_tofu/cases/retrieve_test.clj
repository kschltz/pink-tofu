(ns pink-tofu.cases.retrieve-test
  "Tests for retrieve-by-id (hit / miss / locked)."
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
  (let [tmp (Files/createTempDirectory "cases-retrieve-test-"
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
;; retrieve-by-id: hit
;; ---------------------------------------------------------------------------

(deftest retrieve-hit
  "retrieve-by-id returns the case on hit."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        case (sample-case)]
    (cs/retain! s case)
    (let [loaded (cs/retrieve-by-id s (:id case))]
      (is (some? loaded))
      (is (= (:id case) (:id loaded)))
      (is (= (:problem case) (:problem loaded)))
      (is (= (:solution case) (:solution loaded)))
      (is (= (:outcome case) (:outcome loaded)))
      (is (= (:created-at case) (:created-at loaded))))))

;; ---------------------------------------------------------------------------
;; retrieve-by-id: miss
;; ---------------------------------------------------------------------------

(deftest retrieve-miss-returns-nil
  "retrieve-by-id returns nil when the case blob is missing."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        missing-id "00000000-0000-0000-0000-000000000000"]
    (is (nil? (cs/retrieve-by-id s missing-id)))))

(deftest retrieve-miss-does-not-throw
  "retrieve-by-id does NOT throw on miss (unlike load-case)."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        missing-id "11111111-1111-1111-1111-111111111111"]
    (is (nil? (try (cs/retrieve-by-id s missing-id)
                   (catch Exception _ ::thrown))))))

;; ---------------------------------------------------------------------------
;; retrieve-by-id: locked session
;; ---------------------------------------------------------------------------

(deftest retrieve-locked-throws
  "retrieve-by-id throws ex-info :type :session-locked when locked."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        case (sample-case)]
    (cs/retain! s case)
    (sess/lock! s)
    (is (thrown? clojure.lang.ExceptionInfo
                 (cs/retrieve-by-id s (:id case))))))

(deftest retrieve-locked-throws-on-miss-too
  "retrieve-by-id throws when locked even for missing ids (lock check first)."
  (let [root (make-temp-root)
        s (init-and-unlock root)]
    (sess/lock! s)
    (is (thrown? clojure.lang.ExceptionInfo
                 (cs/retrieve-by-id s "00000000-0000-0000-0000-000000000000")))))

;; ---------------------------------------------------------------------------
;; retrieve-by-id: tamper fails closed
;; ---------------------------------------------------------------------------

(deftest retrieve-tampered-throws
  "retrieve-by-id throws AEADBadTagException on tampered blob."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        case (sample-case)]
    (cs/retain! s case)
    (let [path (str "cases/" (:id case) ".bin")
          store (:store s)
          blob (p/-read store path)
          tampered (byte-array (alength blob))]
      (System/arraycopy blob 0 tampered 0 (alength blob))
      (aset-byte tampered 20 (unchecked-byte (bit-xor (aget tampered 20) 0x01)))
      (p/-write store path tampered))
    (is (thrown? javax.crypto.AEADBadTagException
                 (cs/retrieve-by-id s (:id case))))))
