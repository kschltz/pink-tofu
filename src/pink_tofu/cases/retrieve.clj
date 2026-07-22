(ns pink-tofu.cases.retrieve
  "BM25-based top-K retrieval over vault cases.
   Lists/decrypts all case blobs under the session, ranks by BM25 on
   the :problem text, applies outcome-aware re-rank for close scores,
   returns <=K neighbors with :outcome."
  (:require [pink-tofu.case :as c]
            [pink-tofu.session :as sess]
            [pink-tofu.protocols :as p]
            [pink-tofu.cases.bm25 :as bm25]
            [pink-tofu.cases.rerank :as rerank]
            [clojure.string :as str]
            [clojure.edn :as edn])
  (:import [java.io ByteArrayInputStream PushbackReader InputStreamReader]
           [java.nio.charset StandardCharsets]))

(def default-k 4)

;; ---------------------------------------------------------------------------
;; List case ids from store
;; ---------------------------------------------------------------------------

(defn- list-case-ids
  "List all case ids from the store's cases/ directory."
  [store]
  (let [paths (p/-list store "cases")]
    (->> paths
         (filter #(str/ends-with? % ".bin"))
         (map #(str/replace % #"^cases/" ""))
         (map #(str/replace % #"\.bin$" ""))
         (vec))))

;; ---------------------------------------------------------------------------
;; EDN helpers (duplicated to avoid circular dep with store)
;; ---------------------------------------------------------------------------

(defn- decode-edn
  [^bytes b]
  (with-open [r (PushbackReader.
                  (InputStreamReader.
                    (ByteArrayInputStream. b)
                    StandardCharsets/UTF_8))]
    (edn/read r)))

;; ---------------------------------------------------------------------------
;; retrieve
;; ---------------------------------------------------------------------------

(defn retrieve
  "Top-K BM25 retrieval over vault cases, with outcome re-rank.
   Returns a vector of up to K cases ordered by adjusted score.
   Each result includes the full case map (with :outcome).
   Throws ex-info :type :session-locked if session is locked.
   Throws AEADBadTagException on tamper.

   Args:
     session  - unlocked session
     query    - query string (ranked against :problem text)
     k        - max results (default 4)"
  ([session query] (retrieve session query default-k))
  ([session query k]
   (when-not (sess/unlocked? session)
     (throw (ex-info "Session is locked" {:type :session-locked})))
   (let [store (:store session)
         crypto (sess/session-crypto session)
         ids (list-case-ids store)
         ;; Load + decrypt all cases
         cases (for [id ids
                     :let [path (str "cases/" id ".bin")
                           blob (p/-read store path)]
                     :when (some? blob)]
                 (let [plaintext (p/-decrypt crypto blob nil)
                       case (decode-edn plaintext)]
                   (when (c/valid? case)
                     case)))
         cases-valid (vec (remove nil? cases))
         ;; Build {id problem-text} for BM25
         docs (into {} (map (juxt :id :problem) cases-valid))
         scores (bm25/score query docs)
         ;; Pair scores with cases
         scored (mapv (fn [[id s]]
                        [s (some #(when (= id (:id %)) %) cases-valid)])
                      scores)
         ;; Drop zero-score and re-rank
         top (->> scored
                  (remove (fn [[s _]] (zero? s)))
                  (vec))
         reranked (rerank/rerank top)
         top-k (->> reranked (take k))]
     top-k)))
