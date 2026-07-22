(ns pink-tofu.git.local
  "Real local git implementation of the Git protocol.
   Invokes the `git` CLI via ProcessBuilder against a local repo root.
   Push/pull talk to whatever remotes are configured (GitHub by default via
   pink-tofu.git.remote helpers). CI tests use a local bare repo — no network."
  (:require [pink-tofu.protocols :as p]
            [pink-tofu.malli :as m]
            [clojure.string :as str])
  (:import [java.lang ProcessBuilder]
           [java.io File]
           [java.nio.file Files Path Paths LinkOption]))

;; ---------------------------------------------------------------------------
;; Process helpers
;; ---------------------------------------------------------------------------

(defn run-git
  "Run a git command in the given directory. Public for test use.
   Returns {:exit int :out string :err string}."
  [^String cwd ^String git-bin args]
  (let [pb (ProcessBuilder. (into-array String (cons git-bin args)))
        _ (.directory pb (File. cwd))
        _ (.redirectErrorStream pb false)
        proc (.start pb)
        out-stream (.getInputStream proc)
        err-stream (.getErrorStream proc)]
    (with-open [out out-stream
                err err-stream
                out-reader (java.io.InputStreamReader. out)
                err-reader (java.io.InputStreamReader. err)
                out-buf (java.io.BufferedReader. out-reader)
                err-buf (java.io.BufferedReader. err-reader)]
      (let [out-text (slurp out-buf)
            err-text (slurp err-buf)
            exit (.waitFor proc)]
        {:exit exit :out out-text :err err-text}))))

(defn- require-zero-exit!
  [{:keys [exit out err]} cmd]
  (when (not (zero? exit))
    (throw (ex-info (str "git command failed: " cmd)
                    {:type :git-failed :exit exit :out out :err err}))))

;; ---------------------------------------------------------------------------
;; LocalGit record
;; ---------------------------------------------------------------------------

(defrecord LocalGit [repo-root git-bin]
  p/Git
  (-status [_]
    (let [{:keys [exit out]} (run-git repo-root git-bin ["status" "--porcelain"])]
      (let [lines (str/split-lines out)
            untracked (filter #(str/starts-with? % "??") lines)
            modified (remove #(str/starts-with? % "??") lines)]
        {:clean? (and (zero? exit) (empty? lines))
         :untracked (mapv #(subs % 3) untracked)
         :modified (vec modified)
         :raw out})))
  (-add [_ paths]
    (let [{:keys [exit out err]} (run-git repo-root git-bin (into ["add"] paths))]
      (require-zero-exit! {:exit exit :out out :err err} (str "add " (str/join " " paths)))
      true))
  (-commit [_ message]
    (let [{:keys [exit out err]} (run-git repo-root git-bin ["commit" "-m" message])
          nothing-to-commit?
          (and (not (zero? exit))
               (or (str/includes? (str out err) "nothing to commit")
                   (str/includes? (str out err) "no changes added to commit")))]
      (when-not (or (zero? exit) nothing-to-commit?)
        (require-zero-exit! {:exit exit :out out :err err} (str "commit -m " message)))
      true))
  (-push [_ remote]
    (require-zero-exit!
     (run-git repo-root git-bin ["push" "-u" remote "HEAD"])
     (str "push " remote))
    true)
  (-pull [_ remote]
    (require-zero-exit!
     (run-git repo-root git-bin ["pull" remote])
     (str "pull " remote))
    true))

;; ---------------------------------------------------------------------------
;; Constructor + init helper + malli-instrumented public API
;; ---------------------------------------------------------------------------

(defn local-git
  "Construct a LocalGit rooted at the given directory."
  [repo-root]
  (->LocalGit repo-root "git"))

(defn git-init!
  "Initialize a git repo at the given root (idempotent).
   Sets user.email and user.name locally to allow commits.
   Returns a LocalGit instance."
  [repo-root & {:keys [git-bin user-email user-name]
                :or {git-bin "git"
                     user-email "pink-tofu@local"
                     user-name "pink-tofu"}}]
  (let [path (Paths/get ^String repo-root (into-array String []))]
    (when-not (Files/exists path (into-array LinkOption []))
      (throw (ex-info "Git repo root does not exist" {:repo-root repo-root})))
    ;; git init (idempotent - fails if already a repo, ignore that)
    (run-git repo-root git-bin ["init"])
    ;; Set local user identity (needed for commit)
    (require-zero-exit! (run-git repo-root git-bin ["config" "user.email" user-email])
                        "config user.email")
    (require-zero-exit! (run-git repo-root git-bin ["config" "user.name" user-name])
                        "config user.name")
    (local-git repo-root)))

(def push!
  "Push HEAD to the named remote. Malli-instrumented."
  (m/instrument
   {:input [:tuple :any :string]
    :output :boolean}
   (fn [git remote] (p/-push git remote))))

(def pull!
  "Pull from the named remote. Malli-instrumented."
  (m/instrument
   {:input [:tuple :any :string]
    :output :boolean}
   (fn [git remote] (p/-pull git remote))))

(def add!
  (m/instrument
   {:input [:tuple :any [:vector :string]]
    :output :boolean}
   (fn [git paths] (p/-add git paths))))

(def commit!
  (m/instrument
   {:input [:tuple :any :string]
    :output :boolean}
   (fn [git message] (p/-commit git message))))
