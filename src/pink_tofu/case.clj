(ns pink-tofu.case
  "Case schema: a unit of knowledge in the CBR vault.
   Minimal v1 shape. Encrypt/store comes in T16."
  (:require [pink-tofu.malli :as m])
  (:import [java.util UUID]))

;; ---------------------------------------------------------------------------
;; Outcome schema
;; ---------------------------------------------------------------------------

(def outcome-schema
  "Outcome of a case: success or failure, with an optional note."
  [:map
   [:status [:enum :success :failure]]
   [:note {:optional true} :string]])

;; ---------------------------------------------------------------------------
;; Case schema
;; ---------------------------------------------------------------------------

(def case-schema
  "A Case: a unit of knowledge for the CBR vault.
   Minimal v1 shape; encrypt/store in T16."
  [:map
   [:id :string]                              ;; UUID string
   [:problem :string]                          ;; the question / problem statement
   [:solution :string]                         ;; the solution or trajectory
   [:outcome outcome-schema]                   ;; result of applying the solution
   [:created-at :int]])                        ;; epoch millis

;; ---------------------------------------------------------------------------
;; Helpers
;; ---------------------------------------------------------------------------

(defn new-case
  "Create a new Case with a fresh UUID and current timestamp.
   Caller provides problem, solution, and outcome."
  [problem solution outcome & {:keys [id created-at]
                                :or {id (str (UUID/randomUUID))
                                     created-at (System/currentTimeMillis)}}]
  {:id id
   :problem problem
   :solution solution
   :outcome outcome
   :created-at created-at})

(defn valid?
  "Check whether a value matches the case schema."
  [v]
  (try
    (m/validate case-schema v)
    true
    (catch Exception _ false)))
