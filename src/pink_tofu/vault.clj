(ns pink-tofu.vault
  "Vault lifecycle: init, recover, etc.
   T13: vault-init! - one-shot composition.
   T14: vault-recover! - rotate passphrase + recovery + new QR.
   Reuses pink-tofu.session, pink-tofu.store.filesystem, pink-tofu.qr."
  (:require [pink-tofu.session :as sess]
            [pink-tofu.store.filesystem :as fs]
            [pink-tofu.qr :as qr]
            [pink-tofu.recovery :as rec]
            [pink-tofu.crypto.kdf :as kdf]
            [pink-tofu.crypto.wrap :as w]
            [pink-tofu.keybag :as kb])
  (:import [java.nio.file Files Path Paths]
           [java.nio.file.attribute FileAttribute]))

;; ---------------------------------------------------------------------------
;; Default KDF params (production)
;; ---------------------------------------------------------------------------

(def default-kdf-params
  "Production KDF params: target ~200-500ms on modern hardware.
   Use kdf/default-params for the canonical values."
  kdf/default-params)

;; ---------------------------------------------------------------------------
;; vault-init!
;; ---------------------------------------------------------------------------

(defn vault-init!
  "One-shot vault initialization.

   Steps:
     1. Ensure vault root exists (create if missing), bind filesystem Store
     2. Generate DEK + recovery secret
     3. Build passphrase-wrap (via KDF) and recovery-wrap, save keybag
     4. Encode QR + human-readable fallback from recovery secret
     5. Return one-shot map: {:qr-png bytes :fallback string :session session
                              :recovery-secret bytes :store store :root path}

   QR and fallback are returned ONCE for the caller to display/backup.
   They are NEVER written to the vault Store.

   Args:
     root        - vault root directory path (string). Created if missing.
     passphrase  - user passphrase (string)
     opts        - optional map:
                    :kdf-params  - KDF params map (default: production defaults)
                    :qr          - QR protocol impl (default: zxing-qr)

   Returns the one-shot map. The session is created but LOCKED (no DEK)."
  [root passphrase & {:keys [kdf-params qr] :or {kdf-params default-kdf-params
                                                  qr (qr/zxing-qr)}}]
  (let [root-path (Paths/get ^String root (into-array String []))
        _ (when-not (Files/exists root-path (into-array java.nio.file.LinkOption []))
            (Files/createDirectories root-path (into-array FileAttribute [])))
        store (fs/filesystem-store root)
        _ (when (kb/exists? store)
            (throw (ex-info "Vault already initialized at root"
                            {:type :vault-already-exists :root root})))
        init-result (sess/init-keybag! store passphrase kdf-params)
        keybag (:keybag init-result)
        recovery-secret (:recovery-secret init-result)
        session (sess/session store)
        png-bytes (qr/encode qr recovery-secret)
        fallback (rec/recovery-secret->b64 recovery-secret)]
    {:qr-png png-bytes
     :fallback fallback
     :recovery-secret recovery-secret
     :session session
     :store store
     :root root
     :keybag keybag}))

;; ---------------------------------------------------------------------------
;; vault-open!
;; ---------------------------------------------------------------------------

(defn vault-open!
  "Bind a LOCKED session to an existing vault root (keybag must be present).

   Does not unlock — caller must unlock! / unlock-with-recovery!.
   Throws ex-info {:type :vault-not-found} when no keybag exists at root.

   Returns {:root path :store store :session session}."
  [root]
  (let [store (fs/filesystem-store root)]
    (when-not (kb/exists? store)
      (throw (ex-info "No vault keybag at root"
                      {:type :vault-not-found :root root})))
    {:root root
     :store store
     :session (sess/session store)}))

;; ---------------------------------------------------------------------------
;; vault-recover!
;; ---------------------------------------------------------------------------

(defn- wipe-bytes!
  "Zero-fill a byte array in place."
  [^bytes b]
  (when b
    (dotimes [i (alength b)]
      (aset-byte b i 0))))

(defn vault-recover!
  "Rotate the vault after a lost passphrase (or proactive rotation).

   Steps:
     1. Unlock the existing vault via the old recovery secret
     2. Derive a new KEK from the new passphrase (with fresh salt/params)
     3. Generate a new recovery secret
     4. Re-wrap the DEK under both new keys, save the keybag
     5. Encode new QR + fallback from the new recovery secret
     6. Wipe old secrets from memory where practical
     7. Return one-shot map with new credentials

   After this returns:
     - New passphrase unlocks the vault
     - Old passphrase FAILS
     - New recovery secret unlocks the vault
     - Old recovery secret FAILS (the old recovery-wrap is replaced)
     - New QR + fallback returned (not written to Store)

   Args:
     root             - vault root directory path (string)
     old-recovery     - bytes: the old recovery secret
     new-passphrase   - string: the new passphrase
     opts             - optional map:
                         :kdf-params - KDF params for new passphrase (default: production)
                         :qr         - QR protocol impl (default: zxing-qr)

   Returns the one-shot map (same shape as vault-init!)."
  [root old-recovery new-passphrase & {:keys [kdf-params qr]
                                        :or {kdf-params default-kdf-params
                                             qr (qr/zxing-qr)}}]
  (let [store (fs/filesystem-store root)
        ;; Step 1: unlock via old recovery
        session (sess/session store)]
    (sess/unlock-with-recovery! session old-recovery)
    (let [dek @(:dek-atom session)
          ;; Step 2: derive new KEK
          new-params (assoc kdf-params :salt (kdf/generate-salt 16))
          new-kek (w/aes-gcm-kek (kdf/derive-kek new-passphrase new-params))
          ;; Step 3: generate new recovery secret
          new-recovery (rec/generate-recovery-secret)
          ;; Step 4: re-wrap DEK under new keys
          new-keybag {:kdf-params new-params
                      :passphrase-wrap (w/wrap-dek new-kek dek)
                      :recovery-wrap (rec/wrap-dek-under-recovery dek new-recovery)}]
      (kb/save! store new-keybag)
      ;; Step 6: wipe old secrets from memory (new secrets are returned to caller)
      (wipe-bytes! old-recovery)
      (wipe-bytes! (:key-bytes new-kek))
      (sess/lock! session)
      ;; Step 5: encode new QR + fallback
      (let [png-bytes (qr/encode qr new-recovery)
            fallback (rec/recovery-secret->b64 new-recovery)]
        {:qr-png png-bytes
         :fallback fallback
         :recovery-secret new-recovery
         :session session
         :store store
         :root root
         :keybag new-keybag}))))
