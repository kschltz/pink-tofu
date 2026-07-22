(ns pink-tofu.cases.store
  "Case blob store: encrypt a Case with the session DEK and write to Store.
   Load/decrypt by id. Fail closed when session is locked.

   Layout (relative to vault root):
     cases/<id>.bin  ; opaque AEAD blob (nonce || ct+tag) of EDN-encoded case"
  (:require [pink-tofu.case :as c]
            [pink-tofu.session :as sess]
            [pink-tofu.protocols :as p]
            [pink-tofu.malli :as m]
            [pink-tofu.cases.dedupe :as dedupe]
            [clojure.edn :as edn]
            [clojure.string :as str])
  (:import [javax.crypto AEADBadTagException]
           [java.io ByteArrayInputStream PushbackReader InputStreamReader]
           [java.nio.charset StandardCharsets]))

(def ^:private cases-dir "cases")

(defn- case-path
  "Build the relative store path for a case id."
  [case-id]
  (str cases-dir "/" case-id ".bin"))

;; ---------------------------------------------------------------------------
;; Encode / decode bytes (EDN)
;; ---------------------------------------------------------------------------

(defn- encode-edn
  "Serialize a Case to EDN bytes (UTF-8)."
  [case]
  (.getBytes (pr-str case) "UTF-8"))

(defn- decode-edn
  "Deserialize EDN bytes to a Clojure value."
  [^bytes b]
  (with-open [r (PushbackReader.
                  (InputStreamReader.
                    (ByteArrayInputStream. b)
                    StandardCharsets/UTF_8))]
    (edn/read r)))

;; ---------------------------------------------------------------------------
;; Retain / load
;; ---------------------------------------------------------------------------

(defn- existing-problems
  "Return all existing :problem strings in the vault (for dedupe)."
  [store crypto]
  (let [paths (p/-list store "cases")]
    (->> paths
         (filter #(str/ends-with? % ".bin"))
         (keep (fn [path]
                 (let [blob (p/-read store path)]
                   (when blob
                     (try
                       (let [plaintext (p/-decrypt crypto blob nil)
                             case (decode-edn plaintext)]
                         (:problem case))
                       (catch Exception _ nil)))))
               )
         (vec))))

(defn retain!
  "Encrypt a Case with the session DEK and write it to the Store.
   Validates the case against the schema first.
   Dedupe: rejects with ex-info :type :near-duplicate if an existing
   case has Jaccard similarity >= 0.85 to the new :problem.
   Throws ex-info :type :session-locked if session is locked.
   Throws ex-info :type :invalid-case if schema validation fails.
   Returns the case id on success."
  [session case]
  ;; Validate case schema
  (when-not (c/valid? case)
    (throw (ex-info "Invalid case" {:type :invalid-case :case case})))
  (when-not (sess/unlocked? session)
    (throw (ex-info "Session is locked" {:type :session-locked})))
  (let [plaintext (encode-edn case)
        crypto (sess/session-crypto session)
        ciphertext (p/-encrypt crypto plaintext nil)
        store (:store session)
        path (case-path (:id case))
        ;; Dedupe check
        existing (existing-problems store crypto)
        near-dup (dedupe/find-near-duplicate (:problem case) existing)]
    (when near-dup
      (throw (ex-info "Near-duplicate case exists"
                      {:type :near-duplicate
                       :existing-problem near-dup
                       :new-problem (:problem case)})))
    (p/-write store path ciphertext)
    (:id case)))

(defn load-case
  "Load and decrypt a case by id from the Store.
   Validates the decrypted case against the schema.
   Throws ex-info :type :session-locked if session is locked.
   Throws ex-info :type :not-found if the case blob is missing.
   Throws AEADBadTagException if the blob is tampered or the key is wrong."
  [session case-id]
  (when-not (sess/unlocked? session)
    (throw (ex-info "Session is locked" {:type :session-locked})))
  (let [store (:store session)
        path (case-path case-id)
        ciphertext (p/-read store path)]
    (when (nil? ciphertext)
      (throw (ex-info "Case not found" {:type :not-found :id case-id :path path})))
    (let [crypto (sess/session-crypto session)
          plaintext (p/-decrypt crypto ciphertext nil)
          case (decode-edn plaintext)]
      (when-not (c/valid? case)
        (throw (ex-info "Loaded case fails schema" {:type :invalid-case :case case})))
      case)))

(defn retrieve-by-id
  "Retrieve a case by id. Returns the case on hit, nil on miss.
   Throws ex-info :type :session-locked if session is locked.
   Throws AEADBadTagException if the blob is tampered or the key is wrong."
  [session case-id]
  (when-not (sess/unlocked? session)
    (throw (ex-info "Session is locked" {:type :session-locked})))
  (let [store (:store session)
        path (case-path case-id)
        ciphertext (p/-read store path)]
    (if (nil? ciphertext)
      nil ;; miss
      (let [crypto (sess/session-crypto session)
            plaintext (p/-decrypt crypto ciphertext nil)
            case (decode-edn plaintext)]
        (when-not (c/valid? case)
          (throw (ex-info "Loaded case fails schema" {:type :invalid-case :case case})))
        case))))
