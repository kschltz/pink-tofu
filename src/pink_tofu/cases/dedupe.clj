(ns pink-tofu.cases.dedupe
  "Retain-time deduplication via token-overlap similarity.
   If an existing case's :problem is >= threshold similar to the
   new one, reject the retain with ex-info :type :near-duplicate."
  (:require [clojure.string :as str]
            [clojure.set :as set]))

(def ^{:doc "Reject retain if any existing case has Jaccard >= this with new case."}
  default-threshold 0.85)

(defn- safe-div
  [a b]
  (if (zero? b) 0.0 (/ (double a) (double b))))

(defn- tokenize
  [^String s]
  (-> s str/lower-case (str/split #"[^a-z0-9]+") (->> (remove str/blank?) set)))

(defn jaccard
  "Jaccard similarity between two strings (token sets)."
  [^String a ^String b]
  (let [ta (tokenize a)
        tb (tokenize b)
        inter (count (set/intersection ta tb))
        union (count (set/union ta tb))]
    (if (zero? union) 0.0 (safe-div inter union))))

(defn find-near-duplicate
  "Given a new problem string and a seq of existing problem strings,
   return the first existing problem with Jaccard >= threshold, or nil."
  ([new-problem existing] (find-near-duplicate new-problem existing default-threshold))
  ([new-problem existing threshold]
   (some (fn [p]
           (when (>= (jaccard new-problem p) threshold)
             p))
         existing)))
