(ns pink-tofu.git.fake
  "Fake/in-memory implementation of the Git protocol.
   Records all calls in an atom for test inspection.
   No real git process, no network."
  (:require [pink-tofu.protocols :as p]))

;; ---------------------------------------------------------------------------
;; FakeGit record
;; ---------------------------------------------------------------------------

(defrecord FakeGit [calls-atom]
  p/Git
  (-status [_]
    (swap! calls-atom conj {:op :status :args []})
    ;; Return a simple status map; not a real git status struct
    {:clean? true
     :untracked []
     :modified []})
  (-add [_ paths]
    (swap! calls-atom conj {:op :add :args [paths]})
    true)
  (-commit [_ message]
    (swap! calls-atom conj {:op :commit :args [message]})
    true)
  (-push [_ remote]
    (swap! calls-atom conj {:op :push :args [remote]})
    true)
  (-pull [_ remote]
    (swap! calls-atom conj {:op :pull :args [remote]})
    true))

;; ---------------------------------------------------------------------------
;; Constructor
;; ---------------------------------------------------------------------------

(defn fake-git
  "Construct a FakeGit with an empty call log.
   Use (.-calls-atom g) to inspect recorded calls, or (:calls g)."
  []
  (->FakeGit (atom [])))

;; ---------------------------------------------------------------------------
;; Inspection helpers
;; ---------------------------------------------------------------------------

(defn calls
  "Return the recorded call log for a FakeGit."
  [fake-git]
  @(:calls-atom fake-git))

(defn ops
  "Return just the operation names in call order."
  [fake-git]
  (mapv :op (calls fake-git)))

(defn clear-calls!
  "Clear the call log."
  [fake-git]
  (reset! (:calls-atom fake-git) []))

(defn paths-committed
  "Return the paths that were added across all :add calls (flattened)."
  [fake-git]
  (->> (calls fake-git)
       (filter #(= :add (:op %)))
       (mapcat #(apply concat (:args %)))
       (vec)))

(defn commit-messages
  "Return all commit messages in order."
  [fake-git]
  (->> (calls fake-git)
       (filter #(= :commit (:op %)))
       (map #(first (:args %)))
       (vec)))
