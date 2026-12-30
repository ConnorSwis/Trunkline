package dev.trunkline.mod.persist;

/** What a write is, so that the disk reserve can refuse the right ones (internet contract section 6). */
public enum StorageClass {
    /** A new document, phone, domain or record a player will own: refused below the reserve. */
    OWNED_NEW,
    /** A change of what exists, a receipt or a balance: always written. */
    OWNED_UPDATE,
    /** Caches, histories and the like: refused below the reserve. */
    DISPOSABLE
}
