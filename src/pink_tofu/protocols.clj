;; Pink Tofu — Protocol definitions
;;
;; These protocols define the external I/O boundary for Pink Tofu.
;; All protocol implementations must use malli instrumentation (see pink-tofu.malli)
;; for input/output validation.
;;
;; This namespace contains only protocol definitions — no implementations.
;; Implementations are deferred to later tasks (T05+).

(ns pink-tofu.protocols)

;; ============================================================================
;; Crypto Protocol
;; ============================================================================
;; External I/O boundary for cryptographic operations.
;; Implements: AEAD encrypt/decrypt, key wrap/unwrap.
;;
;; All implementations must validate inputs/outputs with malli schemas.
;;
;; Methods:
;;   - encrypt: AEAD encryption with DEK
;;   - decrypt: AEAD decryption with DEK
;;   - wrap: Wrap DEK with KEK (for storage)
;;   - unwrap: Unwrap DEK with KEK (for use)

(defprotocol Crypto
  "Crypto protocol for AEAD encryption/decryption and key wrapping.
   External I/O boundary — all implementations must use malli instrumentation.

   Methods:
     -encrypt [this plaintext associated-data] -> ciphertext
     -decrypt [this ciphertext associated-data] -> plaintext
     -wrap [this dek kek] -> wrapped-dek
     -unwrap [this wrapped-dek kek] -> dek"
  (-encrypt [this plaintext associated-data])
  (-decrypt [this ciphertext associated-data])
  (-wrap [this dek kek])
  (-unwrap [this wrapped-dek kek]))

;; ============================================================================
;; Store Protocol
;; ============================================================================
;; External I/O boundary for vault filesystem/blob persistence.
;; Operates on the user-owned vault root directory.
;;
;; All implementations must validate inputs/outputs with malli schemas.
;;
;; Methods:
;;   - read: Read a blob from the vault
;;   - write: Write a blob to the vault
;;   - delete: Delete a blob from the vault
;;   - list: List blobs under a path

(defprotocol Store
  "Store protocol for vault filesystem/blob persistence.
   External I/O boundary — all implementations must use malli instrumentation.
   Operates on the user-owned vault root directory.

   Methods:
     -read [this path] -> bytes
     -write [this path bytes] -> true
     -delete [this path] -> true
     -list [this prefix] -> [paths]"
  (-read [this path])
  (-write [this path bytes])
  (-delete [this path])
  (-list [this prefix]))

;; ============================================================================
;; Git Protocol
;; ============================================================================
;; External I/O boundary for git version control and remote sync.
;; Operates on the vault root directory (same as Store).
;;
;; All implementations must validate inputs/outputs with malli schemas.
;;
;; Methods:
;;   - status: Check git status
;;   - add: Stage files
;;   - commit: Commit changes
;;   - push: Push to remote
;;   - pull: Pull from remote

(defprotocol Git
  "Git protocol for version control and remote sync.
   External I/O boundary — all implementations must use malli instrumentation.
   Operates on the vault root directory.

   Methods:
     -status [this] -> status-info
     -add [this paths] -> true
     -commit [this message] -> true
     -push [this remote] -> true
     -pull [this remote] -> true"
  (-status [this])
  (-add [this paths])
  (-commit [this message])
  (-push [this remote])
  (-pull [this remote]))

;; ============================================================================
;; QR Protocol
;; ============================================================================
;; External I/O boundary for QR code generation.
;; Encodes recovery material for display/scanning.
;;
;; All implementations must validate inputs/outputs with malli schemas.
;;
;; Note: QR codes are NOT committed to git — they are one-time display only.
;;
;; Methods:
;;   - encode: Generate QR code from recovery material

(defprotocol QR
  "QR protocol for recovery QR code generation.
   External I/O boundary — all implementations must use malli instrumentation.

   Note: QR codes are one-time display only and are NOT committed to git.

   Methods:
     -encode [this recovery-material] -> qr-image"
  (-encode [this recovery-material]))
