(ns pink-tofu.store.filesystem
  "Filesystem implementation of the Store protocol.
   Operates on a single vault root directory.
   Paths are relative to root; absolute paths and '..' traversal are rejected.
   Opaque bytes only — no encryption here."
  (:require [pink-tofu.protocols :as p]
            [pink-tofu.malli :as m]
            [clojure.string :as str])
  (:import [java.nio.file Files Path Paths LinkOption StandardOpenOption StandardCopyOption]
           [java.nio.file.attribute FileAttribute]))

;; ---------------------------------------------------------------------------
;; Path safety
;; ---------------------------------------------------------------------------

(defn- reject-unsafe-path
  "Throw if path is absolute, contains '..' segments, or is empty.
   Allows forward-slash relative paths like 'a/b/c'."
  [^String path]
  (cond
    (or (nil? path) (= "" path))
    (throw (ex-info "Store path must be non-empty" {:path path}))

    (.startsWith path "/")
    (throw (ex-info "Store path must be relative" {:path path}))

    (or (.startsWith path "../")
        (.endsWith path "/..")
        (= path "..")
        (.contains path "/../")
        (.contains path "\\"))
    (throw (ex-info "Store path must not contain '..' traversal" {:path path}))

    :else nil))

(defn- safe-resolve
  "Resolve a relative path against root, returning a Path.
   Assumes path has already been validated by reject-unsafe-path."
  [^Path root ^String path]
  (let [parts (str/split path #"/")]
    (.resolve root (Paths/get (first parts) (into-array String (rest parts))))))

;; ---------------------------------------------------------------------------
;; FilesystemStore
;; ---------------------------------------------------------------------------

(defrecord FilesystemStore [root]
  p/Store
  (-read [_ path]
    (reject-unsafe-path path)
    (let [full (safe-resolve root path)]
      (when (Files/exists full (into-array LinkOption []))
        (Files/readAllBytes full))))

  (-write [_ path bytes]
    (reject-unsafe-path path)
    (let [full (safe-resolve root path)
          parent (.getParent full)]
      (when parent
        (Files/createDirectories parent (into-array FileAttribute [])))
      (let [tmp (Files/createTempFile parent "write-" ".tmp" (into-array FileAttribute []))]
        (try
          (with-open [out (Files/newOutputStream tmp
                                                 (into-array StandardOpenOption
                                                             [StandardOpenOption/WRITE
                                                              StandardOpenOption/TRUNCATE_EXISTING]))]
            (.write out ^bytes bytes))
          (Files/move tmp full (into-array java.nio.file.CopyOption
                                           [StandardCopyOption/ATOMIC_MOVE
                                            StandardCopyOption/REPLACE_EXISTING]))
          (catch Exception e
            (when (Files/exists tmp (into-array LinkOption []))
              (Files/delete tmp))
            (throw e))))
      true))

  (-delete [_ path]
    (reject-unsafe-path path)
    (let [full (safe-resolve root path)]
      (when (Files/exists full (into-array LinkOption []))
        (Files/delete full)))
    true)

  (-list [_ prefix]
    (when prefix (reject-unsafe-path prefix))
    (let [base (if (or (nil? prefix) (= "" prefix))
                 root
                 (safe-resolve root prefix))]
      (if (Files/exists base (into-array LinkOption []))
        (with-open [s (Files/newDirectoryStream base)]
          (->> (.iterator s)
               iterator-seq
               (mapv #(str (.relativize root ^Path %)))))
        []))))

;; ---------------------------------------------------------------------------
;; Constructor + instrumented public API
;; ---------------------------------------------------------------------------

(defn filesystem-store
  "Construct a FilesystemStore rooted at the given path.
   The root must exist and be a directory."
  [root]
  (let [root-path (Paths/get ^String root (into-array String []))]
    (when-not (Files/exists root-path (into-array LinkOption []))
      (throw (ex-info "Store root does not exist" {:root root})))
    (when-not (Files/isDirectory root-path (into-array LinkOption []))
      (throw (ex-info "Store root is not a directory" {:root root})))
    (->FilesystemStore root-path)))

(def read-bytes
  (m/instrument
   {:input [:tuple :any :string]
    :output :any}
   (fn [store path] (p/-read store path))))

(def write-bytes
  (m/instrument
   {:input [:tuple :any :string [:fn bytes?]]
    :output :any}
   (fn [store path bytes] (p/-write store path bytes))))

(def delete
  (m/instrument
   {:input [:tuple :any :string]
    :output :any}
   (fn [store path] (p/-delete store path))))

(def list-paths
  (m/instrument
   {:input [:tuple :any :any]
    :output :any}
   (fn [store prefix] (p/-list store prefix))))
