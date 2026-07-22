(ns pink-tofu.recovery
  "Recovery key: high-entropy secret for second unlock path.
   The recovery key wraps the DEK (same envelope as T07).
   The recovery key itself is NEVER persisted - only the wrapped DEK
   lives in the keybag. The key is returned to the caller once for
   offline backup (QR via T12, paper, etc.)."
  (:require [pink-tofu.crypto.wrap :as w])
  (:import [java.security SecureRandom]
           [java.util Base64]))

;; ---------------------------------------------------------------------------
;; Recovery key generation
;; ---------------------------------------------------------------------------

(def ^{:doc "Recovery key is 32 bytes (256 bits) - matches DEK/KEK strength."}
  recovery-key-length 32)

(defn generate-recovery-secret
  "Generate a fresh 32-byte recovery secret."
  []
  (let [secret (byte-array recovery-key-length)
        rng (SecureRandom.)]
    (.nextBytes rng secret)
    secret))

;; ---------------------------------------------------------------------------
;; Wrap / unwrap DEK under recovery key
;; ---------------------------------------------------------------------------

(defn wrap-dek-under-recovery
  "Wrap a DEK under a recovery secret. Returns opaque bytes."
  [dek recovery-secret]
  (w/wrap-dek (w/aes-gcm-kek recovery-secret) dek))

(defn unwrap-dek-under-recovery
  "Unwrap a DEK using a recovery secret. Throws AEADBadTagException if wrong."
  [wrapped-dek recovery-secret]
  (w/unwrap-dek (w/aes-gcm-kek recovery-secret) wrapped-dek))

;; ---------------------------------------------------------------------------
;; Human-readable encoding (for paper backup / fallback)
;; ---------------------------------------------------------------------------

(defn recovery-secret->b64
  "Encode a recovery secret as a base64url string (for human transcription).
   Returns a URL-safe base64 string - friendly for paper backup."
  [^bytes secret]
  (.encodeToString (Base64/getUrlEncoder) secret))

(defn b64->recovery-secret
  "Decode a base64url string back to a recovery secret."
  [^String s]
  (.decode (Base64/getUrlDecoder) s))
