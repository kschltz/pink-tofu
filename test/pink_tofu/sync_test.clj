(ns pink-tofu.sync-test
  "Tests for sync! via the Git protocol (using FakeGit)."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [clojure.string :as str]
            [pink-tofu.sync :as sync]
            [pink-tofu.git.fake :as fg]
            [pink-tofu.cases.store :as cs]
            [pink-tofu.case :as c]
            [pink-tofu.session :as sess]
            [pink-tofu.store.filesystem :as fs])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "sync-test-"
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

;; ---------------------------------------------------------------------------
;; sync!
;; ---------------------------------------------------------------------------

(deftest sync-records-add-and-commit
  "sync! calls :add and :commit on the Git impl."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        git (fg/fake-git)
        _ (sess/init-keybag! store "p" cheap-params)]
    (sync/sync! store git "init")
    (is (= [:add :commit] (fg/ops git)))
    (is (= ["init"] (fg/commit-messages git)))))

(deftest sync-stages-keybag-paths
  "sync! discovers keybag files and stages prefix pathspecs."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        git (fg/fake-git)
        _ (sess/init-keybag! store "p" cheap-params)
        paths (sync/sync! store git "init")]
    (is (= ["keybag"] (fg/paths-committed git)))
    (is (some #(str/ends-with? % "kdf-params.edn") paths))
    (is (some #(str/ends-with? % "passphrase-wrap.bin") paths))
    (is (some #(str/ends-with? % "recovery-wrap.bin") paths))))

(deftest sync-stages-case-paths
  "sync! discovers case files after a retain."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        store (:store s)
        git (fg/fake-git)
        _ (cs/retain! s (c/new-case "How to X?" "Do Y" {:status :success}))
        paths (sync/sync! store git "retain case")]
    (is (= ["keybag" "cases"] (fg/paths-committed git)))
    (is (some #(str/starts-with? % "cases/") paths))
    (is (some #(str/ends-with? % ".bin") paths))))

(deftest sync-skips-push-by-default
  "sync! does not push unless :remote is provided."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        git (fg/fake-git)
        _ (sess/init-keybag! store "p" cheap-params)]
    (sync/sync! store git "init")
    (is (not (some #(= :push (:op %)) (fg/calls git))))))

(deftest sync-pushes-with-remote-opt
  "sync! pushes when :remote is in opts."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        git (fg/fake-git)
        _ (sess/init-keybag! store "p" cheap-params)]
    (sync/sync! store git "init" {:remote "origin"})
    (is (= [:add :commit :push] (fg/ops git)))))

(deftest sync-empty-vault-throws
  "sync! throws ex-info if no paths to sync."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        git (fg/fake-git)]
    (is (thrown? clojure.lang.ExceptionInfo
                 (sync/sync! store git "nothing")))))

;; ---------------------------------------------------------------------------
;; End-to-end flow: retain → sync → fake saw both case + keybag
;; ---------------------------------------------------------------------------

(deftest retain-sync-flow
  "retain then sync: stages prefixes; returns keybag + case file paths."
  (let [root (make-temp-root)
        s (init-and-unlock root)
        store (:store s)
        git (fg/fake-git)
        _ (cs/retain! s (c/new-case "Q?" "A." {:status :success}))
        paths (sync/sync! store git "retain + sync")]
    (is (= ["keybag" "cases"] (fg/paths-committed git)))
    (is (some #(str/starts-with? % "keybag/") paths) "should include keybag paths")
    (is (some #(str/starts-with? % "cases/") paths) "should include case paths")
    (is (= ["retain + sync"] (fg/commit-messages git)))))
