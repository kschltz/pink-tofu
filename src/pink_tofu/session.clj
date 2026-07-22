(ns pink-tofu.session
  "In-memory session: holds unlocked DEK after passphrase or recovery unlock.
   Lock clears DEK; locked sessions fail closed on data ops.

   Recovery unlock path: T11+ (recovery key, wrapped DEK in keybag).
   No QR yet (T12). No git. No MCP."
  (:require [pink-tofu.keybag :as kb]
            [pink-tofu.crypto.kdf :as kdf]
            [pink-tofu.crypto.wrap :as w]
            [pink-tofu.crypto.aes-gcm :as aes]
            [pink-tofu.recovery :as rec]
            [pink-tofu.protocols :as p]
            [pink-tofu.malli :as m])
  (:import [javax.crypto AEADBadTagException]))

;; ---------------------------------------------------------------------------
;; Session record
;; ---------------------------------------------------------------------------

(defrecord Session [store dek-atom]
  ;; dek-atom holds the unlocked DEK bytes, or nil when locked
  )

;; ---------------------------------------------------------------------------
;; Constructor
;; ---------------------------------------------------------------------------

(defn session
  "Create a new locked session bound to a Store."
  [store]
  (->Session store (atom nil)))

;; ---------------------------------------------------------------------------
;; Init helper (test / vault-init building block)
;; ---------------------------------------------------------------------------

(defn init-keybag!
  "Initialize a fresh keybag under a passphrase AND a recovery secret.

   Generates a random 32-byte DEK, derives a KEK from passphrase+salt,
   wraps the DEK under both the passphrase KEK and a fresh recovery secret,
   and saves the keybag to the store.

   Returns a map with:
     :keybag       - the persisted keybag map
     :recovery-secret - the fresh 32-byte recovery secret (for caller to
                        hand to the user once for offline backup; NEVER
                        written to Store)

   Uses the provided kdf-params (caller chooses cheap vs production)."
  [store passphrase kdf-params]
  (let [dek (w/generate-dek)
        params-with-salt (assoc kdf-params :salt (kdf/generate-salt 16))
        kek (w/aes-gcm-kek (kdf/derive-kek passphrase params-with-salt))
        recovery-secret (rec/generate-recovery-secret)
        keybag {:kdf-params params-with-salt
                :passphrase-wrap (w/wrap-dek kek dek)
                :recovery-wrap (rec/wrap-dek-under-recovery dek recovery-secret)}]
    (kb/save! store keybag)
    {:keybag keybag
     :recovery-secret recovery-secret}))

;; ---------------------------------------------------------------------------
;; Wipe helper
;; ---------------------------------------------------------------------------

(defn- wipe!
  "Zero-fill a byte array in place."
  [^bytes b]
  (when b
    (dotimes [i (alength b)]
      (aset-byte b i 0))))

;; ---------------------------------------------------------------------------
;; Unlock / lock
;; ---------------------------------------------------------------------------

(defn unlock!
  "Unlock the session with a passphrase.
   Loads the keybag, derives KEK, unwraps DEK from passphrase-wrap.
   Holds DEK in the session atom.
   Throws ex-info with :type :wrong-passphrase if passphrase is wrong."
  [{:keys [store dek-atom]} passphrase]
  (let [keybag (kb/load-keybag store)
        kek (w/aes-gcm-kek (kdf/derive-kek passphrase (:kdf-params keybag)))
        dek (try
              (w/unwrap-dek kek (:passphrase-wrap keybag))
              (catch AEADBadTagException e
                (wipe! (:key-bytes kek))
                (throw (ex-info "Wrong passphrase"
                                {:type :wrong-passphrase}
                                e))))]
    (reset! dek-atom dek)
    true))

(defn unlock-with-recovery!
  "Unlock the session with a recovery secret.
   Loads the keybag, unwraps DEK from recovery-wrap using the secret.
   Holds DEK in the session atom.
   Throws ex-info with :type :wrong-recovery if the secret is wrong."
  [{:keys [store dek-atom]} recovery-secret]
  (let [keybag (kb/load-keybag store)
        dek (try
              (rec/unwrap-dek-under-recovery (:recovery-wrap keybag) recovery-secret)
              (catch AEADBadTagException e
                (throw (ex-info "Wrong recovery secret"
                                {:type :wrong-recovery}
                                e))))]
    (reset! dek-atom dek)
    true))

(defn lock!
  "Clear the DEK from the session. Returns true."
  [{:keys [dek-atom]}]
  (when-let [dek @dek-atom]
    (wipe! dek))
  (reset! dek-atom nil)
  true)

(defn unlocked?
  "Returns true if the session holds an unlocked DEK."
  [{:keys [dek-atom]}]
  (some? @dek-atom))

;; ---------------------------------------------------------------------------
;; Data ops (fail closed when locked)
;; ---------------------------------------------------------------------------

(defn- ensure-unlocked!
  [s]
  (when-not (unlocked? s)
    (throw (ex-info "Session is locked" {:type :session-locked}))))

(defn session-crypto
  "Return an AesGcmCrypto bound to the session's DEK.
   Throws ex-info if the session is locked."
  [s]
  (ensure-unlocked! s)
  (aes/aes-gcm @(:dek-atom s)))

(defn with-dek
  "Run f with an AesGcmCrypto bound to the session's DEK.
   Throws ex-info if the session is locked.
   f receives the crypto instance; its return value is returned."
  [s f]
  (ensure-unlocked! s)
  (f (aes/aes-gcm @(:dek-atom s))))
