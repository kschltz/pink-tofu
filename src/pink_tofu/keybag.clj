(ns pink-tofu.keybag
  "Keybag: persistable vault key material.
   Stores KDF params + passphrase-wrapped DEK + recovery-wrapped DEK
   under fixed relative paths in the vault root via the Store protocol.

   Layout (relative to vault root):
     keybag/kdf-params.edn         ; EDN map of KDF params (base64-encoded salt)
     keybag/passphrase-wrap.bin    ; opaque bytes: wrap(KEK, DEK) via AesGcmKek
     keybag/recovery-wrap.bin      ; opaque bytes: wrap(recovery-key, DEK) — placeholder until T11

   Never in keybag: passphrase, raw DEK, recovery secret, QR image."
  (:require [pink-tofu.protocols :as p]
            [pink-tofu.malli :as m]
            [clojure.edn :as edn])
  (:import [java.util Base64]
           [java.io ByteArrayInputStream PushbackReader InputStreamReader]
           [java.nio.charset StandardCharsets]))

;; ---------------------------------------------------------------------------
;; Fixed layout
;; ---------------------------------------------------------------------------

(def ^:private kdf-params-path "keybag/kdf-params.edn")
(def ^:private passphrase-wrap-path "keybag/passphrase-wrap.bin")
(def ^:private recovery-wrap-path "keybag/recovery-wrap.bin")

;; ---------------------------------------------------------------------------
;; Byte encoding for EDN (base64 strings, EDN-safe)
;; ---------------------------------------------------------------------------

(defn- bytes->b64
  "Encode a byte array to a base64 string for EDN serialization."
  [^bytes b]
  (.encodeToString (Base64/getEncoder) b))

(defn- b64->bytes
  "Decode a base64 string back to a byte array."
  [^String s]
  (.decode (Base64/getDecoder) s))

;; ---------------------------------------------------------------------------
;; Malli schemas
;; ---------------------------------------------------------------------------

(def kdf-params-schema
  "Schema for the KDF params map persisted in keybag/kdf-params.edn."
  [:map
   [:memory-kib pos-int?]
   [:iterations pos-int?]
   [:parallelism pos-int?]
   [:salt [:fn bytes?]]
   [:hash-length pos-int?]])

(def keybag-schema
  "Schema for the in-memory keybag structure (all fields together)."
  [:map
   [:kdf-params kdf-params-schema]
   [:passphrase-wrap [:fn bytes?]]
   [:recovery-wrap [:fn bytes?]]])

;; ---------------------------------------------------------------------------
;; Save / load
;; ---------------------------------------------------------------------------

(defn- kdf-params->edn
  "Convert KDF params map to an EDN-safe map (bytes -> base64 string)."
  [{:keys [memory-kib iterations parallelism salt hash-length]}]
  {:memory-kib memory-kib
   :iterations iterations
   :parallelism parallelism
   :salt (bytes->b64 salt)
   :hash-length hash-length})

(defn- edn->kdf-params
  "Convert EDN-loaded map back to KDF params (base64 string -> bytes)."
  [{:keys [memory-kib iterations parallelism salt hash-length]}]
  {:memory-kib memory-kib
   :iterations iterations
   :parallelism parallelism
   :salt (b64->bytes salt)
   :hash-length hash-length})

(defn- write-edn
  "Serialize a Clojure value to bytes via EDN (UTF-8)."
  [v]
  (.getBytes (pr-str v) "UTF-8"))

(defn- read-edn
  "Deserialize EDN bytes to a Clojure value."
  [^bytes b]
  (with-open [r (PushbackReader.
                  (InputStreamReader.
                    (ByteArrayInputStream. b)
                    StandardCharsets/UTF_8))]
    (edn/read r)))

(defn save!
  "Persist a keybag to the store.

   keybag  - map with :kdf-params, :passphrase-wrap, :recovery-wrap
   store   - Store protocol impl (e.g. filesystem store)

   Returns true on success."
  [store keybag]
  (m/validate keybag-schema keybag)
  (p/-write store kdf-params-path (write-edn (kdf-params->edn (:kdf-params keybag))))
  (p/-write store passphrase-wrap-path (:passphrase-wrap keybag))
  (p/-write store recovery-wrap-path (:recovery-wrap keybag))
  true)

(defn load-keybag
  "Load a keybag from the store. Returns the keybag map.
   Throws ex-info if the KDF params file is missing."
  [store]
  (let [params-bytes (p/-read store kdf-params-path)]
    (when (nil? params-bytes)
      (throw (ex-info "Keybag not found: missing kdf-params.edn"
                      {:path kdf-params-path})))
    {:kdf-params (edn->kdf-params (read-edn params-bytes))
     :passphrase-wrap (p/-read store passphrase-wrap-path)
     :recovery-wrap (p/-read store recovery-wrap-path)}))

(defn exists?
  "True when the keybag KDF params file is present under the store."
  [store]
  (some? (p/-read store kdf-params-path)))

;; ---------------------------------------------------------------------------
;; Layout introspection
;; ---------------------------------------------------------------------------

(defn paths
  "Return the fixed relative paths used by the keybag (for inspection/tests)."
  []
  {:kdf-params kdf-params-path
   :passphrase-wrap passphrase-wrap-path
   :recovery-wrap recovery-wrap-path})
