(ns pink-tofu.crypto.wrap
  "Envelope encryption: wrap/unwrap DEK under KEK.
   Uses AES-256-GCM with a versioned AAD to bind wrapped blobs to 'pink-tofu-wrap-v1'.

   Architecture: KEK lives in this ns (AesGcmKek record), DEK lives in
   pink-tofu.crypto.aes-gcm (AesGcmCrypto record). Both share the same
   AES-GCM primitive but are kept separate to avoid conflating the
   data-encryption key with the key-encryption key."
  (:require [pink-tofu.crypto.aes-gcm :as aes]
            [pink-tofu.protocols :as p]
            [pink-tofu.malli :as m]))

;; Versioned AAD: binds wrapped blobs to this format version.
;; If we ever rotate the wrap format, change the suffix and add migration logic.
(def ^:private wrap-aad
  "Versioned AAD for wrapped DEKs."
  (.getBytes "pink-tofu-wrap-v1" "UTF-8"))

(defrecord AesGcmKek [key-bytes]
  p/Crypto
  (-encrypt [_ _ _]
    (throw (UnsupportedOperationException. "AesGcmKek is for wrap/unwrap only; use AesGcmCrypto for data encryption")))
  (-decrypt [_ _ _]
    (throw (UnsupportedOperationException. "AesGcmKek is for wrap/unwrap only; use AesGcmCrypto for data decryption")))
  (-wrap [_ dek _kek]
    ;; 'this' holds the KEK in key-bytes. 'dek' is the DEK bytes to wrap.
    ;; The 'kek' arg is redundant here since the KEK is in the record, but
    ;; the protocol requires it for API consistency with other impls.
    (aes/aead-encrypt key-bytes dek wrap-aad))
  (-unwrap [_ wrapped-dek _kek]
    ;; 'this' holds the KEK. Decrypt the wrapped DEK.
    (aes/aead-decrypt key-bytes wrapped-dek wrap-aad)))

(defn aes-gcm-kek
  "Construct an AesGcmKek from a 32-byte KEK.
   Throws ex-info if KEK is not 32 bytes."
  [key-bytes]
  (when-not (and (bytes? key-bytes) (= 32 (alength ^bytes key-bytes)))
    (throw (ex-info "AES-256 KEK must be 32 bytes" {:len (some-> key-bytes alength)})))
  (->AesGcmKek key-bytes))

(defn generate-dek
  "Generate a random 32-byte DEK."
  []
  (aes/generate-key))

;; Instrumented public API — direct protocol calls via helper fns.
(def wrap-dek
  "Wrap a DEK under a KEK. Returns nonce||ct+tag bytes.
   Uses AesGcmKek internally. Malli-instrumented."
  (m/instrument
   {:input [:tuple :any :any]
    :output :any}
   (fn [kek-crypto dek]
     (p/-wrap kek-crypto dek nil))))

(def unwrap-dek
  "Unwrap a DEK using a KEK. Returns DEK bytes.
   Throws AEADBadTagException if wrong KEK or tampered.
   Uses AesGcmKek internally. Malli-instrumented."
  (m/instrument
   {:input [:tuple :any :any]
    :output :any}
   (fn [kek-crypto wrapped-dek]
     (p/-unwrap kek-crypto wrapped-dek nil))))
