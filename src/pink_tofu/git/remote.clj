(ns pink-tofu.git.remote
  "Remote URL resolution and git remote configuration.
   Credentials are never accepted here — they stay in the environment /
   git credential helper / SSH agent (BYOK). Default host is GitHub."
  (:require [clojure.string :as str]
            [pink-tofu.git.local :as lg]
            [pink-tofu.malli :as m]))

;; ---------------------------------------------------------------------------
;; Env seams (public for tests via with-redefs)
;; ---------------------------------------------------------------------------

(defn env-git-host
  "PINK_TOFU_GIT_HOST if set, else \"github.com\"."
  []
  (let [v (System/getenv "PINK_TOFU_GIT_HOST")]
    (if (and (string? v) (not (str/blank? v))) v "github.com")))

(defn env-git-remote-name
  "PINK_TOFU_GIT_REMOTE if set, else \"origin\"."
  []
  (let [v (System/getenv "PINK_TOFU_GIT_REMOTE")]
    (if (and (string? v) (not (str/blank? v))) v "origin")))

(defn env-git-remote-url
  "PINK_TOFU_GIT_REMOTE_URL if set and non-blank, else nil.
   May be a full URL or owner/repo shorthand."
  []
  (let [v (System/getenv "PINK_TOFU_GIT_REMOTE_URL")]
    (when (and (string? v) (not (str/blank? v)))
      v)))

;; ---------------------------------------------------------------------------
;; URL resolution
;; ---------------------------------------------------------------------------

(defn- strip-git-suffix [^String s]
  (if (str/ends-with? s ".git")
    (subs s 0 (- (count s) 4))
    s))

(defn shorthand?
  "True when spec looks like owner/repo (optional .git), not a URL or path."
  [^String spec]
  (boolean (re-matches #"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+(?:\.git)?" spec)))

(defn- literal-remote-spec?
  "True when spec should be used as-is (URL, scp, absolute/relative path)."
  [^String spec]
  (or (str/includes? spec "://")
      (str/starts-with? spec "git@")
      (str/starts-with? spec "/")
      (str/starts-with? spec "./")
      (str/starts-with? spec "../")
      ;; scp-like host:path (has colon before any slash)
      (let [colon (.indexOf spec (int \:))
            slash (.indexOf spec (int \/))]
        (and (pos? colon) (or (neg? slash) (< colon slash))))))

(defn resolve-remote-url*
  "Resolve a remote spec to a concrete git URL.
   - Full URLs / paths / scp forms pass through.
   - owner/repo (optional .git) expands to https://{host}/owner/repo.git
   Default host is github.com (or :host / PINK_TOFU_GIT_HOST)."
  [spec {:keys [host] :or {host nil}}]
  (let [host (or (when (and (string? host) (not (str/blank? host))) host)
                 (env-git-host))]
    (cond
      (literal-remote-spec? spec)
      spec

      (shorthand? spec)
      (str "https://" host "/" (strip-git-suffix spec) ".git")

      :else
      (throw (ex-info "Unrecognized remote spec (want URL, path, or owner/repo)"
                      {:type :bad-remote-spec :spec spec})))))

(def resolve-remote-url
  "Malli-instrumented remote URL resolution."
  (m/instrument
   {:input [:tuple :string :map]
    :output :string}
   resolve-remote-url*))

;; ---------------------------------------------------------------------------
;; Configure remotes via git CLI
;; ---------------------------------------------------------------------------

(defn- remote-exists?
  [repo-root git-bin name]
  (zero? (:exit (lg/run-git repo-root git-bin ["remote" "get-url" name]))))

(defn set-remote!*
  "Add or update a named remote on the repo. Returns {:name :url}."
  [repo-root name url {:keys [git-bin host] :or {git-bin "git"}}]
  (let [url (resolve-remote-url* url (cond-> {} host (assoc :host host)))]
    (if (remote-exists? repo-root git-bin name)
      (let [r (lg/run-git repo-root git-bin ["remote" "set-url" name url])]
        (when-not (zero? (:exit r))
          (throw (ex-info "git remote set-url failed"
                          {:type :git-remote-failed :exit (:exit r)
                           :err (:err r) :out (:out r)}))))
      (let [r (lg/run-git repo-root git-bin ["remote" "add" name url])]
        (when-not (zero? (:exit r))
          (throw (ex-info "git remote add failed"
                          {:type :git-remote-failed :exit (:exit r)
                           :err (:err r) :out (:out r)})))))
    {:name name :url url}))

(def set-remote!
  "Malli-instrumented set-remote!."
  (m/instrument
   {:input [:tuple :string :string :string :map]
    :output [:map [:name :string] [:url :string]]}
   set-remote!*))

(defn get-remote-url*
  "Return the URL for a named remote, or nil if missing."
  [repo-root name {:keys [git-bin] :or {git-bin "git"}}]
  (let [{:keys [exit out]} (lg/run-git repo-root git-bin ["remote" "get-url" name])]
    (when (zero? exit)
      (str/trim out))))

(def get-remote-url
  (m/instrument
   {:input [:tuple :string :string :map]
    :output :any}
   get-remote-url*))

(defn apply-env-remote!
  "If PINK_TOFU_GIT_REMOTE_URL is set, configure that remote on the repo.
   Returns {:name :url} or nil when env URL is unset."
  [repo-root]
  (when-let [url (env-git-remote-url)]
    (set-remote!* repo-root (env-git-remote-name) url {})))
