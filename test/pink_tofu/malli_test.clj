;; Pink Tofu — malli instrumentation tests
;; Verify instrumentation rejects bad input and accepts good input.

(ns pink-tofu.malli-test
  (:require [clojure.test :refer [deftest is testing]]
            [pink-tofu.malli :as m]))

;; Simple function to instrument
(defn add [a b]
  (+ a b))

(defn greet [name]
  (str "Hello, " name "!"))

(deftest instrument-good-input-test
  "Instrumented fn accepts valid input and returns expected value."
  (let [instrumented-add (m/instrument {:input [:tuple :int :int] :output :int} add)]
    (is (= 3 (instrumented-add 1 2)))
    (is (= 0 (instrumented-add -1 1)))))

(deftest instrument-bad-input-test
  "Instrumented fn rejects invalid input with exception."
  (let [instrumented-add (m/instrument {:input [:tuple :int :int] :output :int} add)]
    (is (thrown? Exception (instrumented-add "a" "b")))))

(deftest instrument-good-output-test
  "Instrumented fn accepts valid output."
  (let [instrumented-greet (m/instrument {:input [:tuple :string] :output :string} greet)]
    (is (= "Hello, Alice!" (instrumented-greet "Alice")))))

(deftest instrument-bad-output-test
  "Instrumented fn rejects invalid output."
  (let [bad-fn (fn [x] 42) ; returns int when string expected
        instrumented (m/instrument {:input [:tuple :string] :output :string} bad-fn)]
    (is (thrown? Exception (instrumented "test")))))

(deftest validate-test
  "Standalone validate function works correctly."
  (is (= 42 (m/validate :int 42)))
  (is (thrown? Exception (m/validate :int "not an int"))))
