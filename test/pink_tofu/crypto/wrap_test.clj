(ns pink-tofu.crypto.wrap-test
  "Tests for envelope encryption: wrap/unwrap DEK under KEK."
  (:require [clojure.test :refer [deftest is]]
            [pink-tofu.crypto.wrap :as w]
            [pink-tofu.crypto.aes-gcm :as aes]
            [pink-tofu.protocols :as p])
  (:import [javax.crypto AEADBadTagException]))

(defn- bytes=
  [^bytes a ^bytes b]
  (and (= (alength a) (alength b))
       (every? true? (map #(= %1 %2) a b))))

(deftest generate-dek-test
  "generate-dek returns 32 random bytes."
  (let [dek (w/generate-dek)]
    (is (bytes? dek))
    (is (= 32 (alength dek)))))

(deftest generate-dek-uniqueness
  "Two generated DEKs must differ."
  (let [dek1 (w/generate-dek)
        dek2 (w/generate-dek)]
    (is (not (bytes= dek1 dek2)))))

(deftest wrap-unwrap-identity
  "wrap -> unwrap returns original DEK (REPL: wrap -> unwrap identity)."
  (let [kek (w/aes-gcm-kek (aes/generate-key))
        dek (w/generate-dek)
        wrapped (w/wrap-dek kek dek)
        unwrapped (w/unwrap-dek kek wrapped)]
    (is (bytes= dek unwrapped) "unwrap must return original DEK")))

(deftest wrong-kek-fails-closed
  "Wrong KEK must fail closed with AEADBadTagException."
  (let [kek1 (w/aes-gcm-kek (aes/generate-key))
        kek2 (w/aes-gcm-kek (aes/generate-key))
        dek (w/generate-dek)
        wrapped (w/wrap-dek kek1 dek)]
    (is (thrown? AEADBadTagException
                 (w/unwrap-dek kek2 wrapped))
        "wrong KEK must throw AEADBadTagException")))

(deftest tampered-wrapped-fails-closed
  "Tampered wrapped blob must fail closed."
  (let [kek (w/aes-gcm-kek (aes/generate-key))
        dek (w/generate-dek)
        wrapped (w/wrap-dek kek dek)
        tampered (byte-array (alength wrapped))]
    (System/arraycopy wrapped 0 tampered 0 (alength wrapped))
    (aset-byte tampered 20 (unchecked-byte (bit-xor (aget tampered 20) 0x01)))
    (is (thrown? AEADBadTagException
                 (w/unwrap-dek kek tampered))
        "tampered wrap must throw AEADBadTagException")))

(deftest kek-key-validation
  "AesGcmKek must reject non-32-byte KEK."
  (is (thrown? clojure.lang.ExceptionInfo
               (w/aes-gcm-kek (byte-array 16)))
      "16-byte KEK must be rejected"))

(deftest protocol-roundtrip
  "-wrap / -unwrap via protocol work on AesGcmKek."
  (let [kek (w/aes-gcm-kek (aes/generate-key))
        dek (w/generate-dek)
        wrapped (p/-wrap kek dek nil)
        unwrapped (p/-unwrap kek wrapped nil)]
    (is (bytes= dek unwrapped))))

(deftest kek-cannot-encrypt-data
  "AesGcmKek rejects -encrypt / -decrypt (data path lives in AesGcmCrypto)."
  (let [kek (w/aes-gcm-kek (aes/generate-key))]
    (is (thrown? UnsupportedOperationException (p/-encrypt kek (.getBytes "x") nil)))
    (is (thrown? UnsupportedOperationException (p/-decrypt kek (byte-array 0) nil)))))
