(ns pink-tofu.crypto.aes-gcm-test
  (:require [clojure.test :refer [deftest is testing]]
            [pink-tofu.crypto.aes-gcm :as aes]))

(defn- bytes-from-str [s]
  (.getBytes s "UTF-8"))

(deftest encrypt-decrypt-roundtrip-test
  "AES-GCM roundtrip: encrypt then decrypt returns original plaintext."
  (let [key (aes/generate-key)
        crypto (aes/aes-gcm key)
        plaintext (bytes-from-str "Hello, AES-GCM!")
        ciphertext (aes/encrypt crypto plaintext nil)
        decrypted (aes/decrypt crypto ciphertext nil)]
    (is (= (vec plaintext) (vec decrypted)))))

(deftest encrypt-decrypt-roundtrip-with-aad-test
  "AES-GCM roundtrip with AAD (additional authenticated data)."
  (let [key (aes/generate-key)
        crypto (aes/aes-gcm key)
        plaintext (bytes-from-str "Secret message")
        aad (bytes-from-str "associated-data")
        ciphertext (aes/encrypt crypto plaintext aad)
        decrypted (aes/decrypt crypto ciphertext aad)]
    (is (= (vec plaintext) (vec decrypted)))))

(deftest tamper-detection-test
  "Flipping one ciphertext byte causes decrypt to throw AEADBadTagException."
  (let [key (aes/generate-key)
        crypto (aes/aes-gcm key)
        plaintext (bytes-from-str "Secret message")
        ciphertext (aes/encrypt crypto plaintext nil)]
    ;; Flip one byte in the ciphertext portion (after nonce)
    (let [tampered (byte-array (alength ciphertext))]
      (System/arraycopy ciphertext 0 tampered 0 (alength ciphertext))
      (aset tampered 13 (byte 0)) ;; 12 (nonce) + 1 = 13
      (is (thrown? javax.crypto.AEADBadTagException
                   (aes/decrypt crypto tampered nil))))))

(deftest wrong-key-detection-test
  "Decrypting with wrong key throws AEADBadTagException."
  (let [key1 (aes/generate-key)
        key2 (aes/generate-key)
        crypto1 (aes/aes-gcm key1)
        crypto2 (aes/aes-gcm key2)
        plaintext (bytes-from-str "Secret message")
        ciphertext (aes/encrypt crypto1 plaintext nil)]
    (is (thrown? javax.crypto.AEADBadTagException
                 (aes/decrypt crypto2 ciphertext nil)))))

(deftest generate-key-length-test
  "Generated key is 32 bytes (256 bits)."
  (is (= 32 (alength (aes/generate-key)))))

(deftest ciphertext-structure-test
  "Ciphertext is nonce (12 bytes) || ciphertext+tag."
  (let [key (aes/generate-key)
        crypto (aes/aes-gcm key)
        plaintext (bytes-from-str "Hello")
        ciphertext (aes/encrypt crypto plaintext nil)]
    (is (>= (alength ciphertext) 28)) ;; nonce (12) + plaintext (5) + tag (16) = 33
    (is (= 33 (alength ciphertext)))))
