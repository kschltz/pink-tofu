(ns pink-tofu.cases.bm25-test
  "Tests for BM25 retrieval over vault cases."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.cases.retrieve :as ret]
            [pink-tofu.cases.bm25 :as bm25]
            [pink-tofu.cases.store :as cs]
            [pink-tofu.case :as c]
            [pink-tofu.session :as sess]
            [pink-tofu.store.filesystem :as fs])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "cases-bm25-test-"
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

;; ---------------------------------------------------------------------------
;; Fixture cases
;; ---------------------------------------------------------------------------

(def ^:private fixtures
  ;; Each entry: [id problem solution outcome]
  [["c1" "How do I reset a postgres database connection?" "Call db/reset!" :success]
   ["c2" "Postgres connection pool exhausted error" "Increase pool size" :failure]
   ["c3" "How to bake sourdough bread at home" "Use starter, long ferment" :success]
   ["c4" "React component not re-rendering after state change" "Check key prop" :success]
   ["c5" "Database connection timeout in production" "Set connection timeout env var" :success]
   ["c6" "How to debug a segfault in C code" "Use gdb with core dump" :success]])

(defn- seed-vault!
  [session]
  (doseq [[id problem solution status] fixtures]
    (let [case (c/new-case problem solution {:status status})]
      ;; override the auto-generated id with our fixture id
      (cs/retain! session (assoc case :id id)))))

;; ---------------------------------------------------------------------------
;; BM25 unit tests
;; ---------------------------------------------------------------------------

(deftest bm25-ranks-relevant-higher
  "BM25 puts relevant docs above irrelevant ones."
  (let [docs (into {} (map (juxt first second)) fixtures)
        scores (bm25/score "postgres database connection" docs)]
    ;; c1, c2, c5 should rank above c3, c4, c6
    (is (pos? (get scores "c1")))
    (is (pos? (get scores "c2")))
    (is (pos? (get scores "c5")))
    (is (zero? (get scores "c3")))
    (is (zero? (get scores "c4")))
    (is (zero? (get scores "c6")))))

(deftest bm25-orders-by-score
  "BM25 results are sorted by score descending."
  (let [docs (into {} (map (juxt first second)) fixtures)
        scores (bm25/score "postgres connection" docs)
        ordered-ids (keys scores)]
    ;; First should be c1 or c2 (most relevant)
    (is (contains? #{"c1" "c2"} (first ordered-ids)))))

;; ---------------------------------------------------------------------------
;; retrieve integration tests
;; ---------------------------------------------------------------------------

(deftest retrieve-returns-le-k
  "retrieve returns at most K results."
  (let [root (make-temp-root)
        s (init-and-unlock root)]
    (seed-vault! s)
    (let [results (ret/retrieve s "postgres connection" 2)]
      (is (<= (count results) 2)))))

(deftest retrieve-default-k-is-4
  "Default K is 4."
  (let [root (make-temp-root)
        s (init-and-unlock root)]
    (seed-vault! s)
    (let [results (ret/retrieve s "postgres connection")]
      (is (<= (count results) 4)))))

(deftest retrieve-results-have-outcomes
  "Each retrieved result includes :outcome."
  (let [root (make-temp-root)
        s (init-and-unlock root)]
    (seed-vault! s)
    (let [results (ret/retrieve s "postgres connection" 3)]
      (doseq [r results]
        (is (some? (:outcome r)))
        (is (contains? #{:success :failure} (-> r :outcome :status)))))))

(deftest retrieve-orders-by-bm25
  "retrieve returns cases ordered by BM25 score (most relevant first)."
  (let [root (make-temp-root)
        s (init-and-unlock root)]
    (seed-vault! s)
    (let [results (ret/retrieve s "postgres database connection" 3)
          ids (mapv :id results)]
      ;; Top result should be c1 (exact match for "postgres database connection")
      (is (= "c1" (first ids))))))

(deftest retrieve-empty-vault
  "retrieve on empty vault returns empty vector."
  (let [root (make-temp-root)
        s (init-and-unlock root)]
    (is (= [] (ret/retrieve s "anything")))))

(deftest retrieve-locked-throws
  "retrieve throws ex-info :type :session-locked when locked."
  (let [root (make-temp-root)
        s (init-and-unlock root)]
    (seed-vault! s)
    (sess/lock! s)
    (is (thrown? clojure.lang.ExceptionInfo
                 (ret/retrieve s "postgres")))))

(deftest retrieve-deterministic
  "retrieve is deterministic (same input -> same output)."
  (let [root (make-temp-root)
        s (init-and-unlock root)]
    (seed-vault! s)
    (let [r1 (ret/retrieve s "postgres connection" 3)
          r2 (ret/retrieve s "postgres connection" 3)]
      (is (= (mapv :id r1) (mapv :id r2))))))
