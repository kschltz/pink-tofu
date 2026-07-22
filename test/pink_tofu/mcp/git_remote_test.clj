(ns pink-tofu.mcp.git-remote-test
  "MCP git_remote + sync push against a local bare remote (no network)."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [pink-tofu.mcp.server :as mcp]
            [pink-tofu.git.fake :as fg]
            [pink-tofu.git.local :as lg]
            [pink-tofu.git.remote :as remote])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root []
  (let [tmp (Files/createTempDirectory "mcp-git-remote-"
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
    (mcp/reset-server-state!)
    (reset! temp-dirs [])
    (try (f) (finally
               (mcp/reset-server-state!)
               (doseq [^Path d @temp-dirs]
                 (try (delete-recursively d) (catch Exception _ nil)))))))

(defn- handler [tool] (:handler tool))
(defn- text-of [r] (:text r))
(defn- is-error? [r] (true? (:isError r)))

(deftest git-remote-requires-vault
  (let [r ((handler mcp/git-remote-tool) {:url "acme/vault"})]
    (is (is-error? r))))

(deftest git-remote-configures-github-shorthand
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        r ((handler mcp/git-remote-tool) {:url "acme/vault"})
        text (text-of r)]
    (is (false? (is-error? r)) text)
    (is (.contains text "https://github.com/acme/vault.git"))
    (is (= "https://github.com/acme/vault.git"
           (remote/get-remote-url root "origin" {})))))

(deftest git-remote-custom-host
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        r ((handler mcp/git-remote-tool) {:url "acme/vault" :host "git.example.com"})
        text (text-of r)]
    (is (false? (is-error? r)) text)
    (is (.contains text "https://git.example.com/acme/vault.git"))))

(deftest sync-uses-localgit-by-default
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        r ((handler mcp/sync-tool) {:message "initial commit"})
        text (text-of r)]
    (is (false? (is-error? r)) text)
    (is (.contains text ":status \"synced\""))
    (is (.contains text "LocalGit"))
    (let [{:keys [exit out]} (lg/run-git root "git" ["log" "--oneline"])]
      (is (zero? exit))
      (is (.contains out "initial commit")))))

(deftest sync-push-true-to-bare-remote
  (let [root (make-temp-root)
        bare (make-temp-root)
        _ (lg/run-git bare "git" ["init" "--bare"])
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        _ ((handler mcp/git-remote-tool) {:url bare})
        r ((handler mcp/sync-tool) {:message "push me" :push true})
        text (text-of r)]
    (is (false? (is-error? r)) text)
    (is (.contains text ":ops [:add :commit :push]"))
    (let [{:keys [exit out]} (lg/run-git bare "git" ["log" "--oneline"])]
      (is (zero? exit))
      (is (.contains out "push me")))))

(deftest sync-with-fakegit-still-works-when-injected
  (let [root (make-temp-root)
        _ ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
        g (fg/fake-git)
        _ (mcp/set-git-impl! g)
        r ((handler mcp/sync-tool) {:message "fake path" :remote "origin"})]
    (is (false? (is-error? r)))
    (is (= [:add :commit :push] (fg/ops g)))))

(deftest apply-env-remote-on-init
  (let [root (make-temp-root)
        bare (make-temp-root)
        _ (lg/run-git bare "git" ["init" "--bare"])]
    (with-redefs [remote/env-git-remote-url (fn [] bare)
                  remote/env-git-remote-name (fn [] "origin")]
      (let [r ((handler mcp/vault-init-tool) {:root root :passphrase "p" :kdf_cheap true})
            text (text-of r)]
        (is (false? (is-error? r)) text)
        (is (= bare (remote/get-remote-url root "origin" {})))))))
