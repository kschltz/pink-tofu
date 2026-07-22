(ns pink-tofu.git.local-test
  "Tests for the real LocalGit implementation (uses local git CLI)."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [clojure.string :as str]
            [pink-tofu.git.local :as lg]
            [pink-tofu.sync :as sync]
            [pink-tofu.cases.store :as cs]
            [pink-tofu.case :as c]
            [pink-tofu.session :as sess]
            [pink-tofu.store.filesystem :as fs]
            [pink-tofu.protocols :as p])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "git-local-test-"
                                       (into-array FileAttribute []))]
    (swap! temp-dirs conj tmp)
    (.toString tmp)))

(defn- delete-recursively [^Path d]
  (when (Files/exists d (into-array java.nio.file.LinkOption []))
    (let [stream (Files/newDirectoryStream d)]
      (with-open [s stream]
        (doseq [^Path child (.iterator s)]
          (if (Files/isDirectory child (into-array java.nio.file.LinkOption []))
            (delete-recursively child)
            (Files/delete child)))))
    (Files/delete d)))

(use-fixtures :each
  (fn [f]
    (reset! temp-dirs [])
    (try (f) (finally
               (doseq [^Path d @temp-dirs]
                 (try (delete-recursively d) (catch Exception _ nil)))))))

(def ^:private cheap-params
  {:memory-kib 8 :iterations 1 :parallelism 1 :hash-length 32})

(defn- init-and-unlock
  [root]
  (sess/init-keybag! (fs/filesystem-store root) "p" cheap-params)
  (let [s (sess/session (fs/filesystem-store root))]
    (sess/unlock! s "p")
    s))

(defn- git-log
  "Return the git log (one-line) for the given repo root."
  [repo-root]
  (let [{:keys [exit out]} (lg/run-git repo-root "git" ["log" "--oneline"])]
    (when (zero? exit)
      out)))

;; ---------------------------------------------------------------------------
;; git-init! + LocalGit
;; ---------------------------------------------------------------------------

(deftest git-init-creates-repo
  "git-init! creates a .git directory in the root."
  (let [root (make-temp-root)]
    (lg/git-init! root)
    (is (Files/exists (java.nio.file.Paths/get root (into-array String [".git"]))
                      (into-array java.nio.file.LinkOption [])))))

(deftest git-init-is-idempotent
  "git-init! can be called twice without error."
  (let [root (make-temp-root)]
    (lg/git-init! root)
    (is (some? (lg/git-init! root)))))

(deftest local-git-satisfies-protocol
  "LocalGit satisfies the Git protocol."
  (let [root (make-temp-root)
        _ (lg/git-init! root)
        g (lg/local-git root)]
    (is (satisfies? p/Git g))))

;; ---------------------------------------------------------------------------
;; Status / add / commit via real git
;; ---------------------------------------------------------------------------

(deftest add-then-commit-creates-real-commit
  "After -add and -commit, git log shows the commit."
  (let [root (make-temp-root)
        _ (lg/git-init! root)
        g (lg/local-git root)
        ;; Write a file
        _ (p/-write (fs/filesystem-store root) "test.txt" (.getBytes "hello" "UTF-8"))]
    (p/-add g ["test.txt"])
    (p/-commit g "initial test")
    (let [log (str (lg/run-git root "git" ["log" "--oneline"]))]
      (is (.contains log "initial test")))))

(deftest sync-creates-real-commit
  "End-to-end: init vault, retain, sync via LocalGit → real commit exists."
  (let [root (make-temp-root)
        _ (lg/git-init! root)
        s (init-and-unlock root)
        store (:store s)
        g (lg/local-git root)
        _ (cs/retain! s (c/new-case "Q?" "A." {:status :success}))
        _ (sync/sync! store g "retain + sync")]
    (let [log (str (lg/run-git root "git" ["log" "--oneline"]))
          ls-files (str (lg/run-git root "git" ["ls-files"]))]
      (is (.contains log "retain + sync") "commit message should appear in log")
      (is (.contains ls-files "keybag/") "keybag paths should be tracked")
      (is (.contains ls-files "cases/") "case paths should be tracked"))))

;; ---------------------------------------------------------------------------
;; Push / pull against a local bare remote (no network)
;; ---------------------------------------------------------------------------

(deftest push-to-bare-remote
  "-push publishes HEAD to a local bare remote."
  (let [work (make-temp-root)
        bare (make-temp-root)
        _ (lg/run-git bare "git" ["init" "--bare"])
        _ (lg/git-init! work)
        g (lg/local-git work)
        _ (p/-write (fs/filesystem-store work) "x.txt" (.getBytes "x" "UTF-8"))
        _ (p/-add g ["x.txt"])
        _ (p/-commit g "push-me")
        _ (lg/run-git work "git" ["remote" "add" "origin" bare])]
    (is (true? (p/-push g "origin")))
    (let [{:keys [exit out]} (lg/run-git bare "git" ["log" "--oneline"])]
      (is (zero? exit))
      (is (.contains out "push-me")))))

(deftest pull-from-bare-remote
  "-pull fetches commits from a local bare remote into a clone."
  (let [parent (make-temp-root)
        bare (str parent "/bare.git")
        work (str parent "/work")
        other (str parent "/other")
        _ (.mkdir (java.io.File. bare))
        _ (.mkdir (java.io.File. work))
        _ (lg/run-git bare "git" ["init" "--bare"])
        _ (lg/git-init! work)
        g (lg/local-git work)
        _ (p/-write (fs/filesystem-store work) "y.txt" (.getBytes "y" "UTF-8"))
        _ (p/-add g ["y.txt"])
        _ (p/-commit g "seed")
        _ (lg/run-git work "git" ["remote" "add" "origin" bare])
        _ (p/-push g "origin")
        ;; clone into other via git CLI, then pull an additional commit
        _ (lg/run-git parent "git" ["clone" bare "other"])
        g2 (lg/local-git other)
        _ (p/-write (fs/filesystem-store work) "z.txt" (.getBytes "z" "UTF-8"))
        _ (p/-add g ["z.txt"])
        _ (p/-commit g "second")
        _ (p/-push g "origin")]
    (is (true? (p/-pull g2 "origin")))
    (is (Files/exists (java.nio.file.Paths/get other (into-array String ["z.txt"]))
                      (into-array java.nio.file.LinkOption [])))))
