(ns pink-tofu.crypto.kdf
  "Argon2id passphrase -> KEK. Params are persistable (salt + cost factors).

  Uses de.mkammerer/argon2-jvm (Argon2 binding for JVM via JNA).
  Public I/O is malli-instrumented."
  (:require [pink-tofu.malli :as m])
  (:import [de.mkammerer.argon2 Argon2Factory Argon2Factory$Argon2Types Argon2Advanced]
           [java.nio.charset StandardCharsets]
           [java.security SecureRandom]))

;; Malli schema for KDF parameters (persistable)
(def params-schema
  [:map
   [:memory-kib pos-int?]
   [:iterations pos-int?]
   [:parallelism pos-int?]
   [:salt [:fn bytes?]]
   [:hash-length pos-int?]])

(def default-params
  "Default Argon2id parameters. Target ~200-500ms on modern hardware."
  {:memory-kib 65536    ;; 64 MiB
   :iterations 3
   :parallelism 1
   :hash-length 32})     ;; 32-byte KEK for AES-256

(defn generate-salt
  "Generate cryptographically secure random salt bytes."
  ([] (generate-salt 16))
  ([length]
   (let [salt (byte-array length)
         rng (SecureRandom.)]
     (.nextBytes rng salt)
     salt)))

(defn- derive-kek*
  "Inner derivation. Takes passphrase string + params map."
  [passphrase {:keys [memory-kib iterations parallelism salt hash-length]}]
  (let [^Argon2Advanced argon2 (Argon2Factory/createAdvanced Argon2Factory$Argon2Types/ARGON2id)
        ^chars password (.toCharArray ^String passphrase)]
    (try
      (.pbkdf argon2
              (int iterations)
              (int memory-kib)
              (int parallelism)
              password
              StandardCharsets/UTF_8
              ^bytes salt
              (int hash-length))
      (finally
        (.wipeArray argon2 password)))))

(def derive-kek
  "Derive KEK from passphrase + params. Malli-instrumented.
   Output is a byte array whose length equals the requested :hash-length."
  (m/instrument
   {:input [:tuple :string params-schema]
    :output [:fn bytes?]}
   derive-kek*))
