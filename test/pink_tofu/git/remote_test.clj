(ns pink-tofu.git.remote-test
  "Tests for remote URL resolution and git remote configuration.
   No network — remotes point at local bare repos."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.git.remote :as remote]
            [pink-tofu.git.local :as lg]
            [pink-tofu.protocols :as p]
            [pink-tofu.store.filesystem :as fs])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "git-remote-test-"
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

;; ---------------------------------------------------------------------------
;; URL resolution
;; ---------------------------------------------------------------------------

(deftest resolve-github-shorthand-default-host
  (with-redefs [remote/env-git-host (fn [] "github.com")]
    (is (= "https://github.com/acme/vault.git"
           (remote/resolve-remote-url "acme/vault" {})))))

(deftest resolve-shorthand-strips-git-suffix
  (with-redefs [remote/env-git-host (fn [] "github.com")]
    (is (= "https://github.com/acme/vault.git"
           (remote/resolve-remote-url "acme/vault.git" {})))))

(deftest resolve-shorthand-custom-host
  (is (= "https://git.example.com/acme/vault.git"
         (remote/resolve-remote-url "acme/vault" {:host "git.example.com"}))))

(deftest resolve-shorthand-env-host
  (with-redefs [remote/env-git-host (fn [] "gitlab.example")]
    (is (= "https://gitlab.example/acme/vault.git"
           (remote/resolve-remote-url "acme/vault" {})))))

(deftest resolve-passes-through-https
  (is (= "https://gitlab.com/a/b.git"
         (remote/resolve-remote-url "https://gitlab.com/a/b.git" {}))))

(deftest resolve-passes-through-ssh
  (is (= "git@github.com:a/b.git"
         (remote/resolve-remote-url "git@github.com:a/b.git" {}))))

(deftest resolve-passes-through-absolute-path
  (is (= "/tmp/bare.git"
         (remote/resolve-remote-url "/tmp/bare.git" {}))))

(deftest resolve-rejects-garbage
  (is (thrown? clojure.lang.ExceptionInfo
               (remote/resolve-remote-url "not a remote" {}))))

;; ---------------------------------------------------------------------------
;; set-remote! against local bare repo
;; ---------------------------------------------------------------------------

(deftest set-remote-add-and-update
  (let [root (make-temp-root)
        bare (make-temp-root)
        _ (lg/run-git bare "git" ["init" "--bare"])
        _ (lg/git-init! root)
        r1 (remote/set-remote! root "origin" bare {})
        r2 (remote/set-remote! root "origin" bare {})]
    (is (= "origin" (:name r1)))
    (is (= bare (:url r1)))
    (is (= bare (remote/get-remote-url root "origin" {})))
    (is (= bare (:url r2)))))

(deftest set-remote-expands-shorthand
  (let [root (make-temp-root)
        _ (lg/git-init! root)
        r (remote/set-remote! root "origin" "acme/vault" {:host "github.com"})]
    (is (= "https://github.com/acme/vault.git" (:url r)))
    (is (= "https://github.com/acme/vault.git"
           (remote/get-remote-url root "origin" {})))))

(deftest push-via-configured-remote
  "LocalGit -push reaches a bare remote after set-remote!."
  (let [work (make-temp-root)
        bare (make-temp-root)
        _ (lg/run-git bare "git" ["init" "--bare"])
        _ (lg/git-init! work)
        g (lg/local-git work)
        _ (p/-write (fs/filesystem-store work) "hello.txt" (.getBytes "hi" "UTF-8"))
        _ (p/-add g ["hello.txt"])
        _ (p/-commit g "first")
        _ (remote/set-remote! work "origin" bare {})]
    (is (true? (p/-push g "origin")))
    (let [{:keys [exit out]} (lg/run-git bare "git" ["log" "--oneline"])]
      (is (zero? exit))
      (is (.contains out "first")))))
