(ns pink-tofu.qr-test
  "Tests for QR code generation and decode roundtrip."
  (:require [clojure.test :refer [deftest is]]
            [pink-tofu.qr :as qr]
            [pink-tofu.recovery :as rec]
            [pink-tofu.protocols :as p]))

(defn- bytes=
  [^bytes a ^bytes b]
  (and (= (alength a) (alength b))
       (every? true? (map #(= %1 %2) a b))))

;; PNG magic bytes: 89 50 4E 47 0D 0A 1A 0A
(def ^:private png-magic
  (byte-array [-119 80 78 71 13 10 26 10]))

(defn- has-png-magic?
  [^bytes b]
  (and (>= (alength b) 8)
       (bytes= png-magic (byte-array (take 8 b)))))

;; ---------------------------------------------------------------------------
;; Encode
;; ---------------------------------------------------------------------------

(deftest encode-produces-png-bytes
  "Encode returns non-empty PNG image bytes."
  (let [secret (rec/generate-recovery-secret)
        qr-impl (qr/zxing-qr)
        png (qr/encode qr-impl secret)]
    (is (bytes? png))
    (is (pos? (alength png)) "PNG must be non-empty")
    (is (has-png-magic? png) "Must have PNG magic bytes")))

(deftest encode-fallback-string-via-decode
  "Decoded payload starts with version prefix pt1:."
  (let [secret (rec/generate-recovery-secret)
        qr-impl (qr/zxing-qr)
        png (qr/encode qr-impl secret)
        decoded (qr/decode-bytes png)]
    (is (.startsWith ^String decoded "pt1:")
        "payload must have version prefix")))

;; ---------------------------------------------------------------------------
;; Roundtrip via decode helper
;; ---------------------------------------------------------------------------

(deftest encode-decode-roundtrip
  "Encode then decode returns the original recovery secret."
  (let [secret (rec/generate-recovery-secret)
        qr-impl (qr/zxing-qr)
        png (qr/encode qr-impl secret)
        decoded (qr/decode-to-secret png)]
    (is (bytes= secret decoded) "decoded secret must equal original")))

(deftest payload-format-versioned
  "QR payload uses versioned format (pt1: + base64url)."
  (let [secret (rec/generate-recovery-secret)
        qr-impl (qr/zxing-qr)
        png (qr/encode qr-impl secret)
        decoded (qr/decode-bytes png)]
    (is (.startsWith ^String decoded "pt1:"))
    (let [b64-part (subs decoded 4)]
      (is (string? b64-part))
      ;; base64url uses A-Z a-z 0-9 - _
      (is (re-matches #"[A-Za-z0-9_-]+=*" b64-part)
          "payload suffix is base64url"))))

;; ---------------------------------------------------------------------------
;; Protocol satisfaction
;; ---------------------------------------------------------------------------

(deftest protocol-satisfaction
  "ZxingQR satisfies the QR protocol."
  (let [qr-impl (qr/zxing-qr)]
    (is (satisfies? p/QR qr-impl))))

(deftest protocol-encode
  "Protocol -encode works on ZxingQR."
  (let [secret (rec/generate-recovery-secret)
        qr-impl (qr/zxing-qr)
        png (p/-encode qr-impl secret)]
    (is (has-png-magic? png))))

;; ---------------------------------------------------------------------------
;; Does NOT touch Store
;; ---------------------------------------------------------------------------

(deftest encode-does-not-write-store
  "Encode is pure: no filesystem side effects. We assert by counting files in CWD."
  (let [secret (rec/generate-recovery-secret)
        qr-impl (qr/zxing-qr)
        before-count (count (file-seq (java.io.File. ".")))
        _ (qr/encode qr-impl secret)
        after-count (count (file-seq (java.io.File. ".")))]
    (is (= before-count after-count)
        "encode must not create files in working directory")))
