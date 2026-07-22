(ns pink-tofu.git.fake-test
  "Tests for the FakeGit implementation."
  (:require [clojure.test :refer [deftest is]]
            [pink-tofu.git.fake :as fg]
            [pink-tofu.protocols :as p]))

;; ---------------------------------------------------------------------------
;; Construction + protocol satisfaction
;; ---------------------------------------------------------------------------

(deftest fake-git-satisfies-protocol
  "FakeGit satisfies the Git protocol."
  (let [g (fg/fake-git)]
    (is (satisfies? p/Git g))))

(deftest fresh-fake-has-no-calls
  "A new fake has an empty call log."
  (let [g (fg/fake-git)]
    (is (empty? (fg/calls g)))))

;; ---------------------------------------------------------------------------
;; Recording
;; ---------------------------------------------------------------------------

(deftest status-records-call
  "-status records a :status call and returns a status map."
  (let [g (fg/fake-git)
        result (p/-status g)]
    (is (= [{:op :status :args []}] (fg/calls g)))
    (is (map? result))
    (is (contains? result :clean?))))

(deftest add-records-paths
  "-add records the paths."
  (let [g (fg/fake-git)
        _ (p/-add g ["keybag/kdf-params.edn" "cases/abc.bin"])
        _ (p/-add g ["cases/def.bin"])]
    (is (= [:add :add] (fg/ops g)))
    (is (= ["keybag/kdf-params.edn" "cases/abc.bin" "cases/def.bin"]
           (fg/paths-committed g)))))

(deftest commit-records-message
  "-commit records the commit message."
  (let [g (fg/fake-git)
        _ (p/-commit g "init: add keybag")
        _ (p/-commit g "retain case abc")]
    (is (= ["init: add keybag" "retain case abc"] (fg/commit-messages g)))))

(deftest push-records-remote
  "-push records the remote name."
  (let [g (fg/fake-git)
        _ (p/-push g "origin")]
    (is (= [{:op :push :args ["origin"]}] (fg/calls g)))))

(deftest pull-records-remote
  "-pull records the remote name."
  (let [g (fg/fake-git)
        _ (p/-pull g "origin")]
    (is (= [{:op :pull :args ["origin"]}] (fg/calls g)))))

;; ---------------------------------------------------------------------------
;; Scripted sequence
;; ---------------------------------------------------------------------------

(deftest scripted-add-commit-sequence
  "Fake records a full add+commit sequence."
  (let [g (fg/fake-git)]
    ;; Simulate vault-init + retain + sync
    (p/-add g ["keybag/kdf-params.edn"
               "keybag/passphrase-wrap.bin"
               "keybag/recovery-wrap.bin"])
    (p/-commit g "vault init")
    (p/-add g ["cases/abc.bin"])
    (p/-commit g "retain case abc")
    (p/-push g "origin")
    (is (= [:add :commit :add :commit :push] (fg/ops g)))
    (is (= 5 (count (fg/calls g))))))

;; ---------------------------------------------------------------------------
;; Reset
;; ---------------------------------------------------------------------------

(deftest reset-clears-calls
  "clear-calls! clears the call log."
  (let [g (fg/fake-git)]
    (p/-add g ["x"])
    (p/-commit g "msg")
    (is (= 2 (count (fg/calls g))))
    (fg/clear-calls! g)
    (is (empty? (fg/calls g)))))
