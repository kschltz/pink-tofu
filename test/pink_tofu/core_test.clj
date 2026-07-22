;; Pink Tofu — core tests
;; Placeholder test for T01.

(ns pink-tofu.core-test
  (:require [clojure.test :refer [deftest is]]
            [pink-tofu.core :refer [hello]]))

(deftest hello-test
  (is (= "Pink Tofu ready." (hello))))
