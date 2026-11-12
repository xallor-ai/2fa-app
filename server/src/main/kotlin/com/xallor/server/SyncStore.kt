package com.xallor.server

import com.xallor.protocol.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import java.security.MessageDigest
import java.sql.Connection
import java.util.UUID

internal data class SyncPrincipal(val scope: AccountScope,val family: String)

internal object SyncSchema {
    const val VERSION=2
    fun migrate(db: Connection) {
        listOf(
            "CREATE TABLE sync_vaults (account_id TEXT PRIMARY KEY REFERENCES accounts(id) ON DELETE CASCADE, generation TEXT NOT NULL, epoch INTEGER NOT NULL CHECK(epoch>0), revision INTEGER NOT NULL CHECK(revision>=0), enabled INTEGER NOT NULL, confirmation INTEGER NOT NULL, ciphertext TEXT, CHECK((revision=0 AND ciphertext IS NULL) OR (revision>0 AND ciphertext IS NOT NULL)))",
            "CREATE TABLE sync_families (family_id TEXT PRIMARY KEY REFERENCES families(id) ON DELETE CASCADE, generation TEXT NOT NULL)",
            "CREATE TABLE sync_authorizations (family_id TEXT PRIMARY KEY REFERENCES families(id) ON DELETE CASCADE, generation TEXT NOT NULL)",
            "CREATE TABLE sync_receipts (account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE, operation_id TEXT NOT NULL, digest BLOB NOT NULL, reply TEXT NOT NULL, PRIMARY KEY(account_id,operation_id))",
        ).forEach { db.update(it) }
        val accounts=db.createStatement().use { s -> s.executeQuery("SELECT id FROM accounts").use { r -> buildList { while(r.next()) add(r.getString(1)) } } }
        accounts.forEach { ensureVault(db,it) }
        db.update("INSERT INTO sync_families SELECT f.id,v.generation FROM families f JOIN sync_vaults v ON f.account_id=v.account_id")
        db.update("PRAGMA user_version=2")
    }
    fun ensureVault(db: Connection,account: String) {
        db.update("INSERT OR IGNORE INTO sync_vaults VALUES (?,?,1,0,0,0,NULL)",account,UUID.randomUUID().toString())
    }
    fun restore(db: Connection) {
        val accounts=db.createStatement().use { s -> s.executeQuery("SELECT account_id FROM sync_vaults").use { r -> buildList { while(r.next()) add(r.getString(1)) } } }
        // Keep the original AEAD epoch/revision so backup ciphertext stays decryptable.
        // A new generation invalidates every old request without pretending we can re-encrypt it.
        accounts.forEach { db.update("UPDATE sync_vaults SET generation=?,enabled=0,confirmation=1 WHERE account_id=?",UUID.randomUUID().toString(),it) }
        db.update("DELETE FROM sync_authorizations"); db.update("DELETE FROM sync_receipts")
    }
}

/** All authorization, CAS, receipt and ciphertext changes share the account store's SQLite transaction. */
class SyncStore(private val accounts: AccountStore) {
    fun head(access: String,now: Long): SyncHead=accounts.syncTransaction(access,now) { db,p -> head(db,p.scope) }
    fun snapshot(access: String,now: Long): SyncSnapshot=accounts.syncTransaction(access,now) { db,p ->
        val current=head(db,p.scope)
        boundFamily(db,p,current)
        SyncSnapshot(current,db.one("SELECT ciphertext FROM sync_vaults WHERE account_id=?",p.scope.accountId) { it.getString(1) })
    }
    fun authorize(access: String,request: SyncAuthorize,now: Long): SyncHead=
        accounts.syncTransaction(access,now,request.managementProof,recent=true) { db,p ->
            val head=head(db,p.scope)
            checkEpoch(head.version,request.generation,request.epoch)
            boundFamily(db,p,head)
            if(head.requiresConfirmation && !request.recreate) throw ApiError(409,"sync_confirmation_required")
            db.update("UPDATE sync_vaults SET enabled=1,confirmation=0 WHERE account_id=?",p.scope.accountId)
            db.update("INSERT INTO sync_authorizations VALUES (?,?) ON CONFLICT(family_id) DO UPDATE SET generation=excluded.generation",p.family,request.generation)
            head(db,p.scope)
        }
    fun write(access: String,request: SyncWrite,now: Long): SyncReceipt=accounts.syncTransaction(access,now) { db,p ->
        val hash=digest("write",AuthJson.json.encodeToString(request))
        receipt(db,p.scope,request.operationId,hash)?.let { return@syncTransaction it }
        val current=head(db,p.scope)
        checkVersion(current.version,request.expected)
        boundFamily(db,p,current)
        if(!current.enabled || db.one("SELECT generation FROM sync_authorizations WHERE family_id=?",p.family) { it.getString(1) }!=current.version.generation)
            throw ApiError(403,"sync_not_authorized")
        db.update("UPDATE sync_vaults SET ciphertext=?,revision=revision+1 WHERE account_id=?",request.ciphertext,p.scope.accountId)
        saveReceipt(db,p.scope,request.operationId,hash)
    }
    fun clear(access: String,request: SyncClear,now: Long): SyncReceipt=
        accounts.syncTransaction(access,now,request.managementProof,recent=true) { db,p ->
            val hash=digest("clear",AuthJson.json.encodeToString(request))
            receipt(db,p.scope,request.operationId,hash)?.let { return@syncTransaction it }
            val current=head(db,p.scope)
            checkVersion(current.version,request.expected)
            boundFamily(db,p,current)
            db.update("UPDATE sync_vaults SET generation=?,epoch=epoch+1,revision=0,enabled=0,confirmation=1,ciphertext=NULL WHERE account_id=?",UUID.randomUUID().toString(),p.scope.accountId)
            db.update("DELETE FROM sync_authorizations WHERE family_id IN (SELECT id FROM families WHERE account_id=?)",p.scope.accountId)
            db.update("DELETE FROM sync_receipts WHERE account_id=?",p.scope.accountId)
            saveReceipt(db,p.scope,request.operationId,hash)
        }
    private fun boundFamily(db: Connection,p: SyncPrincipal,head: SyncHead) {
        if(db.one("SELECT generation FROM sync_families WHERE family_id=?",p.family) { it.getString(1) }!=head.version.generation)
            throw ApiError(403,"sync_reauthentication_required")
    }
    private fun checkEpoch(current: SyncVersion,generation: String,epoch: Long) {
        if(current.generation!=generation || current.epoch!=epoch) throw ApiError(409,"sync_epoch_conflict")
    }
    private fun checkVersion(current: SyncVersion,expected: SyncVersion) {
        checkEpoch(current,expected.generation,expected.epoch)
        if(current.revision!=expected.revision) throw ApiError(409,"revision_conflict")
    }
    private fun head(db: Connection,scope: AccountScope): SyncHead = checkNotNull(db.one("SELECT generation,epoch,revision,enabled,confirmation FROM sync_vaults WHERE account_id=?",scope.accountId) {
        SyncHead(scope,SyncVersion(it.getString(1),it.getLong(2),it.getLong(3)),it.getInt(4)==1,it.getInt(5)==1)
    })
    private fun digest(kind: String,request: String): ByteArray = MessageDigest.getInstance("SHA-256").digest("$kind:$request".toByteArray())
    private fun receipt(db: Connection,scope: AccountScope,id: String,hash: ByteArray): SyncReceipt? = db.one("SELECT digest,reply FROM sync_receipts WHERE account_id=? AND operation_id=?",scope.accountId,id) {
        if(!MessageDigest.isEqual(it.getBytes(1),hash)) throw ApiError(409,"idempotency_conflict")
        AuthJson.json.decodeFromString<SyncReceipt>(it.getString(2))
    }
    private fun saveReceipt(db: Connection,scope: AccountScope,id: String,hash: ByteArray): SyncReceipt {
        val result=SyncReceipt(head(db,scope),id)
        db.update("INSERT INTO sync_receipts VALUES (?,?,?,?)",scope.accountId,id,hash,AuthJson.json.encodeToString(result))
        // Bounded receipt history. Evicted old writes still fail CAS, never execute twice.
        db.update("DELETE FROM sync_receipts WHERE account_id=? AND rowid NOT IN (SELECT rowid FROM sync_receipts WHERE account_id=? ORDER BY rowid DESC LIMIT 256)",scope.accountId,scope.accountId)
        return result
    }
}
