(ns pink-tofu.case-test
  "Tests for Case malli schema."
  (:require [clojure.test :refer [deftest is]]
            [pink-tofu.case :as c]))

(defn- valid-case []
  (c/new-case "How do I reset a DB connection?"
              "Call db/reset! then verify with health check."
              {:status :success :note "Worked on Postgres 15"}))

;; ---------------------------------------------------------------------------
;; Valid cases
;; ---------------------------------------------------------------------------

(deftest valid-case-passes
  "A well-formed case validates against the schema."
  (let [case (valid-case)]
    (is (c/valid? case))))

(deftest valid-without-outcome-note
  "Outcome note is optional (maybe string)."
  (let [case (c/new-case "Q?" "A." {:status :failure})]
    (is (c/valid? case))))

(deftest new-case-generates-uuid
  "new-case generates a UUID string for :id."
  (let [case (valid-case)]
    (is (string? (:id case)))
    (is (pos? (count (:id case))))))

(deftest new-case-sets-timestamp
  "new-case sets :created-at to a positive integer (epoch millis)."
  (let [case (valid-case)]
    (is (integer? (:created-at case)))
    (is (pos? (:created-at case)))))

;; ---------------------------------------------------------------------------
;; Invalid cases
;; ---------------------------------------------------------------------------

(deftest missing-id-fails
  "Missing :id fails validation."
  (let [case (dissoc (valid-case) :id)]
    (is (false? (c/valid? case)))))

(deftest missing-problem-fails
  "Missing :problem fails validation."
  (let [case (dissoc (valid-case) :problem)]
    (is (false? (c/valid? case)))))

(deftest missing-solution-fails
  "Missing :solution fails validation."
  (let [case (dissoc (valid-case) :solution)]
    (is (false? (c/valid? case)))))

(deftest missing-outcome-fails
  "Missing :outcome fails validation."
  (let [case (dissoc (valid-case) :outcome)]
    (is (false? (c/valid? case)))))

(deftest missing-created-at-fails
  "Missing :created-at fails validation."
  (let [case (dissoc (valid-case) :created-at)]
    (is (false? (c/valid? case)))))

(deftest wrong-type-problem-fails
  "Non-string :problem fails validation."
  (let [case (assoc (valid-case) :problem 12345)]
    (is (false? (c/valid? case)))))

(deftest wrong-type-outcome-status-fails
  "Invalid :outcome/status enum value fails."
  (let [case (assoc-in (valid-case) [:outcome :status] :maybe)]
    (is (false? (c/valid? case)))))

(deftest empty-case-fails
  "An empty map fails validation."
  (is (false? (c/valid? {}))))

(deftest nil-fails
  "nil fails validation."
  (is (false? (c/valid? nil))))
