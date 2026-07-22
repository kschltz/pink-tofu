(ns pink-tofu.cases.bm25
  "BM25 ranking over case problem text.
   Simple tokenization (lowercase, split on non-word chars).
   Default K = 4 per architecture ladder."
  (:require [clojure.string :as str]))

;; ---------------------------------------------------------------------------
;; Tokenization
;; ---------------------------------------------------------------------------

(defn- tokenize
  "Lowercase, split on non-word chars, drop empties."
  [^String s]
  (-> s
      str/lower-case
      (str/split #"[^a-z0-9]+")
      (->> (remove str/blank?)
           (vec))))

;; ---------------------------------------------------------------------------
;; BM25 scoring
;; ---------------------------------------------------------------------------

(def ^:private default-k1 1.2)
(def ^:private default-b 0.75)

(defn- build-index
  "Build BM25 index: {doc-id {:tokens [..] :tf {term count} :len int}}"
  [docs]
  (into {}
        (for [[id text] docs]
          (let [toks (tokenize text)]
            [id {:tokens toks
                 :len (count toks)
                 :tf (frequencies toks)}]))))

(defn- avg-doc-len
  [index]
  (if (empty? index)
    0.0
    (/ (reduce + (map #(-> % second :len) index))
       (count index))))

(defn- idf-for
  "Inverse document frequency for term in index.
   Uses a BM25-style IDF with smoothing (always >= 0.1 for terms that
   appear in at least one doc) so small case bases still produce
   useful rankings."
  [term index]
  (let [n (count index)
        df (count (filter #(contains? (-> % second :tf) term) index))]
    (if (zero? df)
      0.0
      (max 0.1 (Math/log (+ 1.0 (/ (double n) (double df))))))))

(defn- doc-score
  "BM25 score for a single doc given query tokens."
  [doc q-tokens k1 b avg-len index]
  (let [{:keys [tf len]} doc]
    (reduce + 0.0
            (for [term q-tokens
                  :let [tf-val (get tf term 0)]]
              (if (zero? tf-val)
                0.0
                (let [num (* tf-val (+ k1 1.0))
                      denom (+ tf-val (* k1 (- 1.0 (* b (- 1.0 (/ (double len) (max avg-len 1)))))))]
                  (* (idf-for term index) (/ num (double denom)))))))))

(defn score
  "Compute BM25 scores for query against a collection of {id text} docs.
   Returns a sorted map of {id score} (descending by score, then id for ties).
   k1, b are BM25 parameters (defaults 1.2, 0.75)."
  ([query docs] (score query docs {}))
  ([query docs {:keys [k1 b] :or {k1 default-k1 b default-b}}]
   (let [index (build-index docs)
         avg-len (avg-doc-len index)
         q-tokens (tokenize query)
         scores (into {}
                      (for [[id doc] index]
                        [id (doc-score doc q-tokens k1 b avg-len index)]))]
     (into (sorted-map-by (fn [a b]
                            (compare [(get scores b) b] [(get scores a) a])))
           scores))))
