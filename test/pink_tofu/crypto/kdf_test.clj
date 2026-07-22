(ns pink-tofu.crypto.kdf-test
  "Tests for Argon2id KDF."
  (:require [clojure.test :refer [deftest is]]
            [pink-tofu.crypto.kdf :as kdf]))

(defn- bytes=
  "Compare two byte arrays for equality."
  [^bytes a ^bytes b]
  (and (= (alength a) (alength b))
       (every? true? (map #(= %1 %2) a b))))

(defn- cheap-params
  "Cheap params for unit tests. Production uses default-params."
  [salt]
  {:memory-kib 8
   :iterations 1
   :parallelism 1
   :salt salt
   :hash-length 32})

(deftest derive-kek-deterministic
  "Same passphrase + params -> identical KEK."
  (let [passphrase "test-passphrase"
        salt (kdf/generate-salt 16)
        kek1 (kdf/derive-kek passphrase (cheap-params salt))
        kek2 (kdf/derive-kek passphrase (cheap-params salt))]
    (is (bytes= kek1 kek2) "KEK must be deterministic")))

(deftest derive-kek-length
  "KEK must be 32 bytes (256 bits) for AES-256."
  (let [salt (kdf/generate-salt 16)
        kek (kdf/derive-kek "test" (cheap-params salt))]
    (is (= 32 (alength kek)) "KEK must be 32 bytes")))

(deftest derive-kek-hash-length-16
  "Explicit :hash-length 16 must produce a 16-byte KEK."
  (let [salt (kdf/generate-salt 16)
        params (assoc (cheap-params salt) :hash-length 16)
        kek (kdf/derive-kek "test" params)]
    (is (= 16 (alength kek)) "KEK must honor :hash-length 16")))

(deftest derive-kek-different-salt
  "Different salt -> different KEK."
  (let [passphrase "test-passphrase"
        salt1 (kdf/generate-salt 16)
        salt2 (kdf/generate-salt 16)
        kek1 (kdf/derive-kek passphrase (cheap-params salt1))
        kek2 (kdf/derive-kek passphrase (cheap-params salt2))]
    (is (not (bytes= kek1 kek2)) "Different salt must produce different KEK")))

(deftest generate-salt-randomness
  "Generated salts must be unique."
  (let [salt1 (kdf/generate-salt 16)
        salt2 (kdf/generate-salt 16)]
    (is (not (bytes= salt1 salt2)) "Salts must be unique")))
