// Platform ports of docs/client-sdk-contract.md as seen by the HarmonyOS entry module.
// The portable core owns Transport (JsonTransport), CryptoEngine (CryptoProvider) and OtpReader;
// everything below is implemented by an adapter in this directory.

/** Device-bound, non-exportable key that seals local data (contract: KeyProtection). */
export interface KeyProtection {
  /** Returns an opaque envelope; fails closed on any platform error. */
  seal(plaintext: Uint8Array): Promise<Uint8Array>;
  /** Throws when the envelope is modified, truncated or sealed by another key. */
  open(envelope: Uint8Array): Promise<Uint8Array>;
  /** Deletes the key; sealed data becomes permanently unreadable. */
  destroy(): Promise<void>;
}

/** Durable named blobs with atomic replace (contract: VaultStorage). */
export interface VaultStorage {
  read(name: string): Uint8Array | null;
  /** Writes to a temporary file, fsyncs, then renames over the target. */
  writeAtomic(name: string, bytes: Uint8Array): void;
  remove(name: string): void;
}

/** Wall clock in whole seconds since the Unix epoch (contract: Clock). */
export interface Clock {
  epochSeconds(): number;
}

/** Sensitive text on the system pasteboard with a bounded lifetime (contract: Clipboard). */
export interface SensitiveClipboard {
  copy(text: string, lifetimeMillis: number): void;
}

/** Local user presence check (PIN / biometrics) gating access to cached secrets. */
export interface UserPresence {
  /** Resolves true only after a successful check; false for cancel, lockout or "no credential enrolled". */
  verify(title: string): Promise<boolean>;
}
