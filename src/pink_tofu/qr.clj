(ns pink-tofu.qr
  "QR code generation for recovery material.
   Uses Google ZXing for encoding. Returns PNG image bytes.

   Payload format: pt1:<base64url-recovery-secret>
   - 'pt1' = pink-tofu recovery v1
   - Allows future format rotation; scanners can detect version.

   Error correction: Q (25% recovery) - good balance of density and resilience.
   Never written to Store/vault - one-time display only."
  (:require [pink-tofu.protocols :as p]
            [pink-tofu.malli :as m]
            [pink-tofu.recovery :as rec])
  (:import [com.google.zxing BarcodeFormat]
           [com.google.zxing.common BitMatrix]
           [com.google.zxing.qrcode QRCodeWriter QRCodeWriter]
           [com.google.zxing.qrcode.decoder ErrorCorrectionLevel]
           [com.google.zxing.client.j2se MatrixToImageWriter]
           [java.io ByteArrayOutputStream]
           [java.util Base64]))

;; ---------------------------------------------------------------------------
;; Versioned payload format
;; ---------------------------------------------------------------------------

(def ^:private payload-prefix "pt1:")
;; pt1 = pink-tofu recovery v1

(defn- payload
  "Build a versioned QR payload string from a recovery secret."
  [recovery-secret]
  (str payload-prefix (rec/recovery-secret->b64 recovery-secret)))

(defn- parse-payload
  "Parse a versioned payload back to a recovery secret.
   Returns the secret bytes, or throws if the version is unknown."
  [^String s]
  (when-not (.startsWith s payload-prefix)
    (throw (ex-info "Unknown QR payload format"
                    {:payload s :expected-prefix payload-prefix})))
  (let [b64-str (subs s (count payload-prefix))]
    (rec/b64->recovery-secret b64-str)))

;; ---------------------------------------------------------------------------
;; QR record
;; ---------------------------------------------------------------------------

(defrecord ZxingQR []
  p/QR
  (-encode [_ recovery-secret]
    (let [text (payload recovery-secret)
          hints (doto (java.util.HashMap.)
                  (.put com.google.zxing.EncodeHintType/ERROR_CORRECTION
                        ErrorCorrectionLevel/Q)
                  (.put com.google.zxing.EncodeHintType/CHARACTER_SET "UTF-8")
                  (.put com.google.zxing.EncodeHintType/MARGIN 1))
          ^BitMatrix matrix (.encode (QRCodeWriter.)
                                      text
                                      BarcodeFormat/QR_CODE
                                      500
                                      500
                                      hints)
          out (ByteArrayOutputStream.)]
      (MatrixToImageWriter/writeToStream matrix "PNG" out)
      (.toByteArray out))))

;; ---------------------------------------------------------------------------
;; Constructor + instrumented public API
;; ---------------------------------------------------------------------------

(defn zxing-qr
  "Construct a ZxingQR instance."
  []
  (->ZxingQR))

(def encode
  "Encode a recovery secret into QR PNG bytes. Malli-instrumented.
   Returns a byte array (PNG format)."
  (m/instrument
   {:input [:tuple :any [:fn bytes?]]
    :output [:fn bytes?]}
   (fn [qr recovery-secret] (p/-encode qr recovery-secret))))

;; ---------------------------------------------------------------------------
;; Decode helper (for tests + future use)
;; ---------------------------------------------------------------------------

(defn decode-bytes
  "Decode a QR PNG byte array back to its payload string.
   Returns the raw versioned payload string.
   Throws if no QR code is found or it can't be decoded."
  ^String [^bytes png-bytes]
  (let [input (java.io.ByteArrayInputStream. png-bytes)
        hints (doto (java.util.HashMap.)
                (.put com.google.zxing.DecodeHintType/CHARACTER_SET "UTF-8"))
        source (com.google.zxing.client.j2se.BufferedImageLuminanceSource.
                (javax.imageio.ImageIO/read input))
        binarizer (com.google.zxing.common.HybridBinarizer. source)
        bitmap (com.google.zxing.BinaryBitmap. binarizer)
        reader (com.google.zxing.qrcode.QRCodeReader.)
        result (.decode reader bitmap hints)]
    (.getText result)))

(defn decode-to-secret
  "Decode a QR PNG byte array back to the original recovery secret.
   Convenience helper for tests / verification."
  ^bytes [png-bytes]
  (parse-payload (decode-bytes png-bytes)))
