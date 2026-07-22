(ns pink-tofu.cases.rerank
  "Outcome-aware re-ranking after BM25.
   When BM25 scores are close, prefer :success outcomes but still
   allow a close :failure when informative.

   Rule: a :success case gets a small tiebreak bonus (5% of max score).
   BM25 dominates for clearly-better-scoring cases regardless of outcome.")

(def ^:private tie-break-bonus 0.10)

(defn- safe-div
  [a b]
  (if (zero? b) 0.0 (/ (double a) (double b))))

(defn rerank
  "Re-rank BM25 results by outcome when scores are close.
   Input: vector of [score case] pairs.
   Output: vector of cases ordered by adjusted score.

   Tiebreak rule: each :success case gets a bonus of `tie-break-bonus`
   times the max score. This is small enough that a clearly-better-scoring
   :failure still wins, but flips near-tied results in favor of :success."
  [scored-cases]
  (let [scored (vec scored-cases)
        n (count scored)]
    (if (< n 2)
      (mapv second scored)
      (let [max-score (apply max (map first scored))
            bonus (* tie-break-bonus (double max-score))
            ranked
            (sort-by
             (fn [[score case]]
               (let [bonus-val (if (= :success (-> case :outcome :status))
                                 bonus
                                 0.0)]
                 (- (+ score bonus-val))))
             scored)]
        (mapv second ranked)))))
