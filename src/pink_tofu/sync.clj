(ns pink-tofu.sync
  "Sync: stage + commit vault material via the Git protocol.
   Discovers paths under the vault root via the Store protocol
   (no filesystem traversal in this layer).
   Push is opt-in (default skip). Real pushes go through the Git protocol
   (LocalGit talks to configured remotes; tests use FakeGit or a local bare repo)."
  (:require [pink-tofu.protocols :as p]
            [clojure.string :as str]))

(defn- walk-paths
  "Recursively list all relative file paths under the given prefix via the Store.
   Returns a vector of relative paths (e.g. 'keybag/kdf-params.edn').
   Excludes the prefix itself if it has no children."
  [store prefix]
  (letfn [(walk [pfx acc]
            (let [children (try (p/-list store pfx) (catch Exception _ nil))]
              (cond
                (nil? children) ;; listing threw = it's a file (leaf) or doesn't exist
                (if (str/blank? pfx) acc (conj acc pfx))
                (empty? children) ;; empty dir = no files
                acc
                :else
                (reduce (fn [a c] (walk c a)) acc children))))]
    (walk prefix [])))

(defn- vault-paths
  "Discover all vault material paths to sync.
   Lists everything under keybag/ and cases/ via the Store."
  [store]
  (let [prefixes ["keybag" "cases"]
        prefix-paths (fn [p] (walk-paths store p))]
    (->> prefixes
         (mapcat prefix-paths)
         (vec))))

(defn sync!
  "Stage + commit vault material via the Git protocol.

   Steps:
     1. Discover vault file paths under prefixes via the Store (emptiness check + return)
     2. git/-add the prefix pathspecs (dirs) — avoids ARG_MAX and ignored-file abort
     3. git/-commit with the given message (no-op success if already clean)
     4. Optionally git/-push if :remote is in opts

   Args:
     store  - Store protocol impl (for path discovery)
     git    - Git protocol impl (e.g. FakeGit for tests)
     message - commit message
     opts   - optional map:
               :remote - if present (non-nil), push to that remote after commit
               :prefixes - vector of path prefixes to sync (default [\"keybag\" \"cases\"])

   Returns the vector of discovered file paths under the prefixes.
   Throws if no paths were found (nothing to sync)."
  ([store git message] (sync! store git message {}))
  ([store git message {:keys [remote prefixes]
                       :or {prefixes ["keybag" "cases"]}}]
   (let [paths (->> prefixes
                    (mapcat #(walk-paths store %))
                    (vec))
         ;; Only stage prefixes that actually have files (e.g. skip missing cases/).
         to-add (->> prefixes
                     (filter (fn [pfx]
                               (some #(or (= % pfx)
                                          (str/starts-with? % (str pfx "/")))
                                     paths)))
                     (vec))]
     (when (empty? paths)
       (throw (ex-info "Nothing to sync: no paths under vault prefixes"
                       {:prefixes prefixes})))
     ;; Stage by prefix pathspec (e.g. "keybag" "cases"), not every file.
     (p/-add git to-add)
     (p/-commit git message)
     (when (some? remote)
       (p/-push git remote))
     paths)))
