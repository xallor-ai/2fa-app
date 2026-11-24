package com.xallor.server

import com.xallor.protocol.*
import java.io.Closeable
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal class StoredAccount(val info: AccountInfo, val verifier: AuthVerifier, val managementHash: ByteArray,
    val bundle: AccountKeyBundle, val authVersion: Long) {
    override fun toString() = "StoredAccount([REDACTED])"
}
internal data class Limit(val key: String, val maximum: Int, val window: Long)
private class Verified(val result: EmailVerified? = null, val error: ApiError? = null)
private class Refreshed(val result: SessionReply? = null)
private class Principal(val account: StoredAccount, val family: String, val strongAt: Long)

/** Every write uses a real SQLite IMMEDIATE transaction; no in-memory auth state is authoritative. */
class AccountStore(path: Path, private val secrets: ServerSecrets) : Closeable {
    private val file = path.toAbsolutePath().normalize()
    private val closed = AtomicBoolean(false)
    init {
        Files.createDirectories(file.parent)
        Class.forName("org.sqlite.JDBC")
        connection().use { db -> db.createStatement().use { it.execute("PRAGMA journal_mode=WAL") } }
        transaction { db ->
            val version = db.one("PRAGMA user_version") { it.getInt(1) }!!
            require(version in 0..SyncSchema.VERSION) { "Unsupported database schema" }
            if (version == 0) {
                listOf(
                    "CREATE TABLE metadata (name TEXT PRIMARY KEY, value BLOB NOT NULL)",
                    "CREATE TABLE accounts (id TEXT PRIMARY KEY, email TEXT NOT NULL UNIQUE, vault_id TEXT NOT NULL UNIQUE, nickname TEXT NOT NULL, auth_salt BLOB NOT NULL, auth_hash BLOB NOT NULL, management_hash BLOB NOT NULL, key_bundle TEXT NOT NULL, key_revision INTEGER NOT NULL CHECK(key_revision>0), auth_version INTEGER NOT NULL CHECK(auth_version>0), created_at INTEGER NOT NULL)",
                    "CREATE TABLE challenges (id TEXT PRIMARY KEY, email TEXT NOT NULL, purpose TEXT NOT NULL, code_hash BLOB NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, delivered INTEGER NOT NULL DEFAULT 0, consumed_at INTEGER)",
                    "CREATE INDEX challenge_email ON challenges(email,purpose)",
                    "CREATE TABLE grants (hash BLOB PRIMARY KEY, email TEXT NOT NULL, account_id TEXT NOT NULL, vault_id TEXT NOT NULL, created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL)",
                    "CREATE TABLE families (id TEXT PRIMARY KEY, account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE, auth_version INTEGER NOT NULL, strong_at INTEGER NOT NULL, expires_at INTEGER NOT NULL)",
                    "CREATE INDEX family_account ON families(account_id)",
                    "CREATE TABLE access_tokens (hash BLOB PRIMARY KEY, family_id TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE, expires_at INTEGER NOT NULL)",
                    "CREATE TABLE refresh_tokens (hash BLOB PRIMARY KEY, family_id TEXT NOT NULL REFERENCES families(id) ON DELETE CASCADE, used_at INTEGER)",
                    "CREATE TABLE rate_limits (bucket TEXT PRIMARY KEY, started_at INTEGER NOT NULL, count INTEGER NOT NULL)",
                ).forEach { db.update(it) }
                db.update("INSERT INTO metadata VALUES ('secret_fingerprint',?)", secrets.fingerprint())
                db.update("PRAGMA user_version=1")
            }
            val fingerprint = db.one("SELECT value FROM metadata WHERE name='secret_fingerprint'") { it.getBytes(1) }
            check(fingerprint != null && MessageDigest.isEqual(fingerprint, secrets.fingerprint())) { "Server secret does not match database" }
            if(version<SyncSchema.VERSION) SyncSchema.migrate(db)
        }
    }

    private fun connection(): Connection {
        check(!closed.get()) { "Store is closed" }
        return configureAccountConnection(DriverManager.getConnection("jdbc:sqlite:$file"))
    }
    private fun <T> transaction(block: (Connection) -> T): T = connection().use { db ->
        db.update("BEGIN IMMEDIATE")
        try { block(db).also { db.update("COMMIT") } }
        catch (failure: Throwable) { runCatching { db.update("ROLLBACK") }; throw failure }
    }
    fun healthy(): Boolean = connection().use { it.one("SELECT 1") { row -> row.getInt(1) } == 1 }
    internal fun <T> syncTransaction(access: String,now: Long,proof: String?=null,recent: Boolean=false,
        action: (Connection,SyncPrincipal)->T): T = transaction { db ->
        val principal=db.principal(access,now)
        if(recent && now-principal.strongAt>=GRANT_TTL) throw ApiError(403,"reauthentication_required")
        if(proof!=null && !MessageDigest.isEqual(secrets.hashToken(proof),principal.account.managementHash)) invalid()
        action(db,SyncPrincipal(principal.account.info.scope,principal.family))
    }
    override fun close() { closed.set(true) }

    internal fun limit(limits: List<Limit>, now: Long) {
        val allowed = transaction { db ->
            db.update("DELETE FROM rate_limits WHERE started_at<?", now - DAY)
            val rows = limits.map { limit -> limit to db.one("SELECT started_at,count FROM rate_limits WHERE bucket=?", limit.key) {
                it.getLong(1) to it.getInt(2)
            } }
            if (rows.any { (limit, row) -> row != null && (now < row.first || (now - row.first < limit.window && row.second >= limit.maximum)) }) false
            else {
                rows.forEach { (limit, row) ->
                    val start = if (row == null || now - row.first >= limit.window) now else row.first
                    val count = if (row == null || start != row.first) 1 else row.second + 1
                    db.update("INSERT INTO rate_limits VALUES (?,?,?) ON CONFLICT(bucket) DO UPDATE SET started_at=excluded.started_at,count=excluded.count", limit.key, start, count)
                }
                true
            }
        }
        if (!allowed) throw ApiError(429, "rate_limited")
    }

    internal fun addChallenge(id: String, email: String, purpose: EmailPurpose, hash: ByteArray, now: Long) = transaction { db ->
        db.update("DELETE FROM challenges WHERE expires_at<?", now - DAY)
        db.update("UPDATE challenges SET consumed_at=? WHERE email=? AND purpose=? AND consumed_at IS NULL", now, email, purpose.name)
        db.update("INSERT INTO challenges(id,email,purpose,code_hash,created_at,expires_at) VALUES (?,?,?,?,?,?)", id,email,purpose.name,hash,now,now+CODE_TTL)
    }
    internal fun delivered(id: String, success: Boolean, now: Long) = transaction { db ->
        if (success) db.update("UPDATE challenges SET delivered=1 WHERE id=? AND consumed_at IS NULL", id)
        else db.update("UPDATE challenges SET consumed_at=? WHERE id=?", now, id)
    }
    internal fun verifyCode(id: String, code: String, now: Long): EmailVerified {
        val outcome = transaction { db ->
            val challenge = db.one("SELECT * FROM challenges WHERE id=?", id) { row ->
                arrayOf(row.getString("email"), row.getString("purpose"), row.getBytes("code_hash"),
                    row.getLong("created_at"), row.getLong("expires_at"), row.getInt("attempts"),
                    row.getInt("delivered"), row.getObject("consumed_at"))
            }
            if (challenge == null || challenge[6] != 1 || challenge[7] != null || challenge[5] as Int >= 5 ||
                now < challenge[3] as Long || now >= challenge[4] as Long) return@transaction Verified(error=ApiError(401,"invalid_credentials"))
            val email = challenge[0] as String
            val purpose = EmailPurpose.valueOf(challenge[1] as String)
            val expected = secrets.keyed("code:$id:${purpose.name}:$email:$code")
            if (!MessageDigest.isEqual(expected, challenge[2] as ByteArray)) {
                db.update("UPDATE challenges SET attempts=attempts+1 WHERE id=?", id)
                return@transaction Verified(error=ApiError(401,"invalid_credentials"))
            }
            // Consume first, and COMMIT even for an authenticated account-exists/not-found response.
            db.update("UPDATE challenges SET consumed_at=? WHERE id=?", now, id)
            val existing = db.accountByEmail(email)
            when (purpose) {
                EmailPurpose.REGISTER -> {
                    if (existing != null) Verified(error=ApiError(409,"account_exists"))
                    else {
                        val token = secrets.token()
                        val scope = AccountScope(UUID.randomUUID().toString(), UUID.randomUUID().toString())
                        db.update("DELETE FROM grants WHERE expires_at<=?", now)
                        db.update("INSERT INTO grants VALUES (?,?,?,?,?,?)", secrets.hashToken(token), email, scope.accountId,scope.vaultId,now,now+GRANT_TTL)
                        Verified(EmailVerified(registration=RegistrationAccess(token,scope,now+GRANT_TTL)))
                    }
                }
                EmailPurpose.LOGIN -> if (existing == null) Verified(error=ApiError(404,"account_not_found"))
                    else Verified(EmailVerified(session=db.newSession(existing,now)))
            }
        }
        outcome.error?.let { throw it }
        return checkNotNull(outcome.result)
    }

    internal fun grantScope(grant: String, now: Long): AccountScope = connection().use { db ->
        db.one("SELECT account_id,vault_id FROM grants WHERE hash=? AND created_at<=? AND expires_at>?", secrets.hashToken(grant),now,now) {
            AccountScope(it.getString(1),it.getString(2))
        } ?: invalid()
    }
    internal fun register(request: RegisterRequest, verifier: AuthVerifier, now: Long): SessionReply = transaction { db ->
        val grantHash = secrets.hashToken(request.grant)
        val email = db.one("SELECT email FROM grants WHERE hash=? AND account_id=? AND vault_id=? AND created_at<=? AND expires_at>?",
            grantHash,request.bundle.scope.accountId,request.bundle.scope.vaultId,now,now) { it.getString(1) } ?: invalid()
        if (db.accountByEmail(email) != null) throw ApiError(409,"account_exists")
        db.update("INSERT INTO accounts VALUES (?,?,?,?,?,?,?,?,1,1,?)", request.bundle.scope.accountId,email,request.bundle.scope.vaultId,
            AccountInput.nickname(request.nickname),verifier.salt,verifier.digest,secrets.hashToken(request.managementProof),
            AccountKeyCodec.encode(request.bundle).toString(Charsets.UTF_8),now)
        db.update("DELETE FROM grants WHERE hash=?", grantHash)
        db.newSession(checkNotNull(db.accountByEmail(email)),now)
    }
    internal fun accountForLogin(email: String): StoredAccount? = connection().use { it.accountByEmail(email) }
    internal fun login(accountId: String, expectedAuthVersion: Long, now: Long): SessionReply = transaction { db ->
        val account = db.accountById(accountId) ?: invalid()
        if (account.authVersion != expectedAuthVersion) invalid()
        db.newSession(account,now)
    }
    fun account(access: String, now: Long): AccountInfo = transaction { it.principal(access,now).account.info }
    fun keys(access: String, now: Long): KeyBundleReply = transaction {
        it.principal(access,now).account.let { account -> KeyBundleReply(account.info.keyRevision,account.bundle) }
    }
    fun nickname(access: String, value: String, now: Long): AccountInfo = transaction { db ->
        val principal = db.principal(access,now)
        db.update("UPDATE accounts SET nickname=? WHERE id=?", AccountInput.nickname(value),principal.account.info.scope.accountId)
        checkNotNull(db.accountById(principal.account.info.scope.accountId)).info
    }
    fun logout(access: String, now: Long) = transaction { db ->
        db.update("DELETE FROM families WHERE id=?", db.principal(access,now).family)
    }
    fun refresh(token: String, now: Long): SessionReply {
        val hash = secrets.hashToken(token)
        val result = transaction { db ->
            val row = db.one("SELECT f.id,f.account_id,f.auth_version,f.strong_at,f.expires_at,r.used_at FROM refresh_tokens r JOIN families f ON r.family_id=f.id WHERE r.hash=?",hash) {
                arrayOf(it.getString(1),it.getString(2),it.getLong(3),it.getLong(4),it.getLong(5),it.getObject(6))
            } ?: return@transaction Refreshed()
            val family = row[0] as String
            if (row[5] != null || now < row[3] as Long || now >= row[4] as Long) {
                db.update("DELETE FROM families WHERE id=?",family)
                return@transaction Refreshed()
            }
            val account = db.accountById(row[1] as String) ?: return@transaction Refreshed()
            if (account.authVersion != row[2] as Long || (db.one("SELECT count(*) FROM refresh_tokens WHERE family_id=?",family) { it.getInt(1) } ?: 0) >= 1024) {
                db.update("DELETE FROM families WHERE id=?",family)
                return@transaction Refreshed()
            }
            db.update("UPDATE refresh_tokens SET used_at=? WHERE hash=?",now,hash)
            Refreshed(db.tokens(account,family,row[4] as Long,now))
        }
        return result.result ?: invalid()
    }

    internal fun checkChange(access: String, request: PasswordChangeRequest, now: Long) = transaction {
        it.authorizeChange(access,request,now)
    }
    internal fun change(access: String, request: PasswordChangeRequest, verifier: AuthVerifier, now: Long): SessionReply = transaction { db ->
        val account = db.authorizeChange(access,request,now)
        db.update("UPDATE accounts SET auth_salt=?,auth_hash=?,key_bundle=?,key_revision=key_revision+1,auth_version=auth_version+1 WHERE id=?",
            verifier.salt,verifier.digest,AccountKeyCodec.encode(request.bundle).toString(Charsets.UTF_8),account.info.scope.accountId)
        db.update("DELETE FROM families WHERE account_id=?",account.info.scope.accountId)
        db.newSession(checkNotNull(db.accountById(account.info.scope.accountId)),now)
    }
    private fun Connection.authorizeChange(access: String, request: PasswordChangeRequest, now: Long): StoredAccount {
        val principal = principal(access,now)
        val account = principal.account
        if (now - principal.strongAt >= GRANT_TTL) throw ApiError(403,"reauthentication_required")
        if (!MessageDigest.isEqual(secrets.hashToken(request.managementProof),account.managementHash)) invalid()
        if (request.expectedRevision != account.info.keyRevision) conflict()
        if (request.bundle.scope != account.info.scope || request.bundle.recoveryId != account.bundle.recoveryId ||
            request.bundle.recoveryWrap != account.bundle.recoveryWrap || request.bundle.password.salt == account.bundle.password.salt)
            throw ApiError(400,"invalid_key_change")
        return account
    }
    private fun Connection.principal(access: String, now: Long): Principal {
        val row = one("SELECT f.id,f.account_id,f.auth_version,f.strong_at FROM access_tokens a JOIN families f ON a.family_id=f.id WHERE a.hash=? AND a.expires_at>? AND f.expires_at>? AND f.strong_at<=?",
            secrets.hashToken(access),now,now,now) { arrayOf(it.getString(1),it.getString(2),it.getLong(3),it.getLong(4)) } ?: invalid()
        val account = accountById(row[1] as String) ?: invalid()
        if (account.authVersion != row[2] as Long) invalid()
        return Principal(account,row[0] as String,row[3] as Long)
    }
    private fun Connection.newSession(account: StoredAccount, now: Long): SessionReply {
        update("DELETE FROM families WHERE expires_at<=?",now)
        val count = one("SELECT count(*) FROM families WHERE account_id=?",account.info.scope.accountId) { it.getInt(1) }!!
        if (count >= 20) update("DELETE FROM families WHERE id=(SELECT id FROM families WHERE account_id=? ORDER BY strong_at,id LIMIT 1)",account.info.scope.accountId)
        val family = UUID.randomUUID().toString()
        update("INSERT INTO families VALUES (?,?,?,?,?)",family,account.info.scope.accountId,account.authVersion,now,now+FAMILY_TTL)
        SyncSchema.ensureVault(this,account.info.scope.accountId)
        update("INSERT INTO sync_families SELECT ?,generation FROM sync_vaults WHERE account_id=?",family,account.info.scope.accountId)
        return tokens(account,family,now+FAMILY_TTL,now)
    }
    private fun Connection.tokens(account: StoredAccount, family: String, expires: Long, now: Long): SessionReply {
        update("DELETE FROM access_tokens WHERE expires_at<=?",now)
        val access = secrets.token()
        val refresh = secrets.token()
        val accessExpires = minOf(now+ACCESS_TTL,expires)
        update("INSERT INTO access_tokens VALUES (?,?,?)",secrets.hashToken(access),family,accessExpires)
        update("INSERT INTO refresh_tokens VALUES (?,?,NULL)",secrets.hashToken(refresh),family)
        return SessionReply(access,refresh,accessExpires,expires,account.info)
    }
    private fun Connection.accountByEmail(email: String) = one("SELECT * FROM accounts WHERE email=?",email, map=::accountRow)
    private fun Connection.accountById(id: String) = one("SELECT * FROM accounts WHERE id=?",id, map=::accountRow)
    private fun accountRow(row: ResultSet): StoredAccount = StoredAccount(
        AccountInfo(AccountScope(row.getString("id"),row.getString("vault_id")),row.getString("email"),row.getString("nickname"),row.getLong("key_revision")),
        AuthVerifier(row.getBytes("auth_salt"),row.getBytes("auth_hash")),row.getBytes("management_hash"),
        AccountKeyCodec.decode(row.getString("key_bundle").toByteArray()),row.getLong("auth_version"))

    companion object {
        const val CODE_TTL = 5*60_000L
        const val GRANT_TTL = 10*60_000L
        const val ACCESS_TTL = 15*60_000L
        const val DAY = 86_400_000L
        const val FAMILY_TTL = 30*DAY
    }
}

/** Transfers the connection to the caller only after all SQLite settings succeed. */
internal fun configureAccountConnection(db: Connection): Connection {
    try {
        db.createStatement().use {
            it.execute("PRAGMA foreign_keys=ON")
            it.execute("PRAGMA busy_timeout=5000")
            it.execute("PRAGMA synchronous=FULL")
        }
        return db
    } catch (failure: Throwable) {
        try { db.close() }
        catch (closeFailure: Throwable) { if (closeFailure !== failure) failure.addSuppressed(closeFailure) }
        throw failure
    }
}

internal fun Connection.update(sql: String, vararg values: Any?): Int = prepareStatement(sql).use { statement ->
    values.forEachIndexed { i, value -> if (value is ByteArray) statement.setBytes(i+1,value) else statement.setObject(i+1,value) }
    statement.executeUpdate()
}
internal fun <T> Connection.one(sql: String, vararg values: Any?, map: (ResultSet) -> T): T? = prepareStatement(sql).use { statement ->
    values.forEachIndexed { i, value -> if (value is ByteArray) statement.setBytes(i+1,value) else statement.setObject(i+1,value) }
    statement.executeQuery().use { rows -> if (rows.next()) map(rows) else null }
}
