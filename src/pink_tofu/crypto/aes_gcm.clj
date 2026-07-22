(ns pink-tofu.crypto.aes-gcm
  "Shared AES-256-GCM helpers and data-path Crypto implementation.
   Ciphertext = 12-byte nonce || ciphertext+tag.
   This ns holds the DEK-side Crypto record (AesGcmCrypto).
   The KEK-side record (AesGcmKek) lives in pink-tofu.crypto.wrap."
  (:require [pink-tofu.protocols :as p]
            [pink-tofu.malli :as m])
  (:import [javax.crypto Cipher KeyGenerator]
           [javax.crypto.spec GCMParameterSpec SecretKeySpec]
           [java.security SecureRandom]))

(def ^:private gcm-tag-bits 128)
(def ^:private nonce-bytes 12)

(defn generate-key
  "Generate a 32-byte AES-256 key (DEK or KEK)."
  []
  (let [kg (KeyGenerator/getInstance "AES")]
    (.init kg 256)
    (.getEncoded (.generateKey kg))))

(defn- random-nonce
  "Generate a 12-byte random nonce."
  []
  (let [n (byte-array nonce-bytes)]
    (.nextBytes (SecureRandom.) n)
    n))

(defn aead-encrypt
  "Shared AEAD encrypt. Returns nonce || ciphertext+tag.
   key-bytes: 32-byte AES key
   plaintext: bytes
   aad: bytes or nil"
  [key-bytes plaintext aad]
  (let [nonce (random-nonce)
        cipher (doto (Cipher/getInstance "AES/GCM/NoPadding")
                 (.init Cipher/ENCRYPT_MODE
                        (SecretKeySpec. key-bytes "AES")
                        (GCMParameterSpec. gcm-tag-bits nonce)))
        _ (when aad (.updateAAD cipher aad))
        ct (.doFinal cipher plaintext)
        out (byte-array (+ nonce-bytes (alength ct)))]
    (System/arraycopy nonce 0 out 0 nonce-bytes)
    (System/arraycopy ct 0 out nonce-bytes (alength ct))
    out))

(defn aead-decrypt
  "Shared AEAD decrypt. Takes nonce || ciphertext+tag.
   key-bytes: 32-byte AES key
   blob: nonce||ct+tag
   aad: bytes or nil
   Throws AEADBadTagException if tampered or wrong key."
  [key-bytes blob aad]
  (let [nonce (byte-array nonce-bytes)
        _ (System/arraycopy blob 0 nonce 0 nonce-bytes)
        ct-len (- (alength blob) nonce-bytes)
        ct (byte-array ct-len)
        _ (System/arraycopy blob nonce-bytes ct 0 ct-len)
        cipher (doto (Cipher/getInstance "AES/GCM/NoPadding")
                 (.init Cipher/DECRYPT_MODE
                        (SecretKeySpec. key-bytes "AES")
                        (GCMParameterSpec. gcm-tag-bits nonce)))]
    (when aad (.updateAAD cipher aad))
    (.doFinal cipher ct)))

(defrecord AesGcmCrypto [key-bytes]
  p/Crypto
  (-encrypt [_ plaintext aad]
    (aead-encrypt key-bytes plaintext aad))
  (-decrypt [_ blob aad]
    (aead-decrypt key-bytes blob aad))
  (-wrap [_ _ _] (throw (UnsupportedOperationException. "wrap: see pink-tofu.crypto.wrap")))
  (-unwrap [_ _ _] (throw (UnsupportedOperationException. "unwrap: see pink-tofu.crypto.wrap"))))

(defn aes-gcm [key-bytes]
  "Construct an AesGcmCrypto instance from a 32-byte key.
   Throws ex-info if key is not 32 bytes."
  (when-not (and (bytes? key-bytes) (= 32 (alength ^bytes key-bytes)))
    (throw (ex-info "AES-256 key must be 32 bytes" {:len (some-> key-bytes alength)})))
  (->AesGcmCrypto key-bytes))

;; Public wrappers with malli instrumentation
(def encrypt
  "Encrypt plaintext with the given crypto instance.
   Returns nonce || ciphertext+tag.
   Malli-instrumented."
  (m/instrument
   {:input [:tuple :any :any :any]
    :output :any}
   (fn [crypto plaintext aad] (p/-encrypt crypto plaintext aad))))

(def decrypt
  "Decrypt nonce||ciphertext blob with the given crypto instance.
   Throws AEADBadTagException if tampered or wrong key.
   Malli-instrumented."
  (m/instrument
   {:input [:tuple :any :any :any]
    :output :any}
   (fn [crypto blob aad] (p/-decrypt crypto blob aad))))
