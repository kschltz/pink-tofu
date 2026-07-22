(ns pink-tofu.store.filesystem-test
  "Tests for the filesystem Store implementation."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [clojure.java.io :as io]
            [pink-tofu.store.filesystem :as fs]
            [pink-tofu.protocols :as p])
  (:import [java.nio.file Files Path Paths LinkOption]
           [java.nio.file.attribute FileAttribute]))

(def ^:private temp-dirs (atom []))

(defn- make-temp-root
  "Create a fresh temp directory for a test."
  []
  (let [tmp (Files/createTempDirectory "vault-root-"
                                       (into-array FileAttribute []))]
    (swap! temp-dirs conj tmp)
    (.toString tmp)))

(defn- delete-recursively
  "Delete a directory and all its contents."
  [^Path d]
  (when (Files/exists d (into-array LinkOption []))
    (let [stream (Files/newDirectoryStream d)]
      (with-open [s stream]
        (doseq [^Path child (.iterator s)]
          (if (Files/isDirectory child (into-array LinkOption []))
            (delete-recursively child)
            (Files/delete child)))))
    (Files/delete d)))

(defn- clean-temp-dirs
  "Remove all temp directories created during a test run."
  []
  (doseq [^Path d @temp-dirs]
    (try (delete-recursively d) (catch Exception _ nil)))
  (reset! temp-dirs []))

(use-fixtures :each
  (fn [f]
    (reset! temp-dirs [])
    (try (f) (finally (clean-temp-dirs)))))

(defn- bytes=
  [^bytes a ^bytes b]
  (and (= (alength a) (alength b))
       (every? true? (map #(= %1 %2) a b))))

;; ---------------------------------------------------------------------------
;; Roundtrip
;; ---------------------------------------------------------------------------

(deftest write-read-roundtrip
  "Write bytes then read them back — must match."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        payload (.getBytes "hello world" "UTF-8")]
    (is (true? (fs/write-bytes store "blob.bin" payload)))
    (is (bytes= payload (fs/read-bytes store "blob.bin")))))

(deftest write-read-nested-paths
  "Write/read under nested directories."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        payload (.getBytes "nested" "UTF-8")]
    (fs/write-bytes store "a/b/c/leaf.txt" payload)
    (is (bytes= payload (fs/read-bytes store "a/b/c/leaf.txt")))))

;; ---------------------------------------------------------------------------
;; Read miss behavior
;; ---------------------------------------------------------------------------

(deftest read-missing-returns-nil
  "Read of a missing path returns nil (clear miss)."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)]
    (is (nil? (fs/read-bytes store "nope.txt")))))

;; ---------------------------------------------------------------------------
;; Delete
;; ---------------------------------------------------------------------------

(deftest delete-removes-file
  "Delete removes an existing file."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)
        payload (.getBytes "bye" "UTF-8")]
    (fs/write-bytes store "bye.txt" payload)
    (is (some? (fs/read-bytes store "bye.txt")))
    (is (true? (fs/delete store "bye.txt")))
    (is (nil? (fs/read-bytes store "bye.txt")))))

(deftest delete-missing-returns-true
  "Delete of a missing path is idempotent (returns true)."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)]
    (is (true? (fs/delete store "never-was.txt")))))

;; ---------------------------------------------------------------------------
;; List
;; ---------------------------------------------------------------------------

(deftest list-returns-relative-paths
  "List returns relative paths under the root."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)]
    (fs/write-bytes store "a.txt" (.getBytes "a" "UTF-8"))
    (fs/write-bytes store "b.txt" (.getBytes "b" "UTF-8"))
    (let [paths (set (fs/list-paths store nil))]
      (is (contains? paths "a.txt"))
      (is (contains? paths "b.txt")))))

(deftest list-under-prefix
  "List with a prefix scopes to that directory."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)]
    (fs/write-bytes store "x/a.txt" (.getBytes "a" "UTF-8"))
    (fs/write-bytes store "x/b.txt" (.getBytes "b" "UTF-8"))
    (fs/write-bytes store "y/c.txt" (.getBytes "c" "UTF-8"))
    (let [paths (set (fs/list-paths store "x"))]
      (is (contains? paths "x/a.txt"))
      (is (contains? paths "x/b.txt"))
      (is (not (contains? paths "y/c.txt"))))))

;; ---------------------------------------------------------------------------
;; Path traversal protection
;; ---------------------------------------------------------------------------

(deftest reject-absolute-path
  "Absolute paths are rejected."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)]
    (is (thrown? clojure.lang.ExceptionInfo
                 (fs/write-bytes store "/etc/passwd" (.getBytes "x" "UTF-8"))))))

(deftest reject-dotdot-traversal
  "Paths containing '..' are rejected."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)]
    (is (thrown? clojure.lang.ExceptionInfo
                 (fs/write-bytes store "../escape.txt" (.getBytes "x" "UTF-8"))))
    (is (thrown? clojure.lang.ExceptionInfo
                 (fs/read-bytes store "a/../../escape")))
    (is (thrown? clojure.lang.ExceptionInfo
                 (fs/delete store "a/..")))))

(deftest reject-empty-path
  "Empty paths are rejected."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)]
    (is (thrown? clojure.lang.ExceptionInfo
                 (fs/read-bytes store "")))
    (is (thrown? clojure.lang.ExceptionInfo
                 (fs/write-bytes store "" (.getBytes "x" "UTF-8"))))))

;; ---------------------------------------------------------------------------
;; Constructor validation
;; ---------------------------------------------------------------------------

(deftest reject-nonexistent-root
  "Constructor rejects a non-existent root."
  (is (thrown? clojure.lang.ExceptionInfo
               (fs/filesystem-store "/nonexistent/path/should/never/exist/here"))))

;; ---------------------------------------------------------------------------
;; Protocol satisfaction
;; ---------------------------------------------------------------------------

(deftest protocol-satisfaction
  "FilesystemStore satisfies the Store protocol."
  (let [root (make-temp-root)
        store (fs/filesystem-store root)]
    (is (satisfies? p/Store store))))
