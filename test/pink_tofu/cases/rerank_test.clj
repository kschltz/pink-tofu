(ns pink-tofu.cases.rerank-test
  "Tests for outcome re-rank and retain dedupe."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.cases.rerank :as rerank]
            [pink-tofu.cases.dedupe :as dedupe]
            [pink-tofu.cases.store :as cs]
            [pink-tofu.cases.retrieve :as ret]
            [pink-tofu.case :as c]
            [pink-tofu.session :as sess]
            [pink-tofu.store.filesystem :as fs])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "rerank-test-"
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
;; Re-rank unit tests
;; ---------------------------------------------------------------------------

(deftest rerank-promotes-success-on-tie
  "When scores are close, :success is promoted over :failure."
  (let [case-a {:id "a" :problem "x" :solution "A" :outcome {:status :failure}}
        case-b {:id "b" :problem "x" :solution "B" :outcome {:status :success}}
        ;; Case A has slightly higher BM25 but B is :success
        scored [[1.0 case-a] [0.95 case-b]]
        reranked (rerank/rerank scored)]
    (is (= "b" (:id (first reranked)))
        "success case should be promoted despite slightly lower score")))

(deftest rerank-keeps-clear-winner
  "When scores are far apart, BM25 order wins (no outcome flip)."
  (let [case-a {:id "a" :problem "x" :solution "A" :outcome {:status :failure}}
        case-b {:id "b" :problem "x" :solution "B" :outcome {:status :success}}
        ;; A's score is much higher (well outside 15% band)
        scored [[1.0 case-a] [0.5 case-b]]
        reranked (rerank/rerank scored)]
    (is (= "a" (:id (first reranked)))
        "clear BM25 winner stays on top even if :failure")))

(deftest rerank-handles-empty
  "rerank on empty/singleton input works."
  (is (= [] (rerank/rerank [])))
  (is (= [{:id "a"}] (rerank/rerank [[1.0 {:id "a"}]]))))

;; ---------------------------------------------------------------------------
;; Dedupe unit tests
;; ---------------------------------------------------------------------------

(deftest jaccard-identical-is-1
  "Jaccard of a string with itself is 1.0."
  (is (= 1.0 (dedupe/jaccard "hello world" "hello world"))))

(deftest jaccard-disjoint-is-0
  "Jaccard of disjoint strings is 0.0."
  (is (= 0.0 (dedupe/jaccard "hello" "world"))))

(deftest jaccard-partial
  "Jaccard of partial overlap is between 0 and 1."
  (let [s (dedupe/jaccard "foo bar baz" "foo bar qux")]
    (is (> s 0.0))
    (is (< s 1.0))))

(deftest find-near-duplicate-detects
  "find-near-duplicate returns the existing match above threshold."
  (let [existing ["How to reset postgres database connection"
                  "Sourdough bread baking tips"]
        near-dup (dedupe/find-near-duplicate
                  "How to reset postgres database connection"
                  existing)]
    (is (= "How to reset postgres database connection" near-dup))))

(deftest find-near-duplicate-returns-nil-for-unique
  "find-near-duplicate returns nil for sufficiently different strings."
  (let [existing ["sourdough bread" "guitar tuning"]
        result (dedupe/find-near-duplicate "react hooks lifecycle" existing)]
    (is (nil? result))))

;; ---------------------------------------------------------------------------
;; Retain dedupe integration
;; ---------------------------------------------------------------------------

(deftest retain-rejects-near-duplicate
  "retain! rejects a case that is a near-duplicate of an existing one."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        original (c/new-case "How to reset postgres database connection"
                             "Call db/reset!"
                             {:status :success})]
    (cs/retain! s original)
    (let [near-dup (c/new-case "How to reset postgres database connection"
                               "Call db/reset! and check"
                               {:status :success})]
      (is (thrown? clojure.lang.ExceptionInfo
                   (cs/retain! s near-dup)))))
  ;; Also check the ex-data
  (let [root (make-temp-root)
        s (init-and-unlock root)
        _ (cs/retain! s (c/new-case "foo bar baz" "x" {:status :success}))
        near-dup (c/new-case "foo bar baz" "y" {:status :success})]
    (try
      (cs/retain! s near-dup)
      (is false "should have thrown")
      (catch clojure.lang.ExceptionInfo e
        (is (= :near-duplicate (:type (ex-data e))))
        (is (some? (:existing-problem (ex-data e))))))))

(deftest retain-allows-different-cases
  "retain! allows cases that are not near-duplicates."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        c1 (c/new-case "postgres connection reset" "x" {:status :success})
        c2 (c/new-case "sourdough bread baking" "y" {:status :success})]
    (cs/retain! s c1)
    (is (some? (cs/retain! s c2)) "different case should be retained")))

;; ---------------------------------------------------------------------------
;; Re-rank integration with retrieve
;; ---------------------------------------------------------------------------

(deftest retrieve-applies-outcome-rerank
  "retrieve applies outcome re-rank: a close-score :success wins over :failure."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        ;; Two cases with different problems (not near-duplicates) but both
        ;; relevant to the query. c1 is :failure, c2 is :success.
        c1 (assoc (c/new-case "database connection troubleshooting tips"
                              "Increase pool" {:status :failure}) :id "c1")
        c2 (assoc (c/new-case "database connection troubleshooting guide"
                              "Restart service" {:status :success}) :id "c2")
        _ (cs/retain! s c1)
        _ (cs/retain! s c2)
        results (ret/retrieve s "database connection troubleshooting" 2)
        ids (mapv :id results)]
    ;; c2 (success) should be promoted to first via re-rank
    (is (= "c2" (first ids))
        "success case should be promoted via outcome re-rank")))
