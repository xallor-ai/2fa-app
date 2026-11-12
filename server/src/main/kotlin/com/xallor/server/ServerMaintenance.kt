package com.xallor.server

import org.sqlite.SQLiteConfig
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.sql.Connection
import java.sql.DriverManager

/** Local operator commands. No HTTP route, destination overwrite or implicit service restart. */
object ServerMaintenance {
    fun execute(args: Array<String>) {
        require(args.size == 4 && args[0] in setOf("--backup","--restore")) {
            "Usage: --backup|--restore source.db new-destination.db server.secret"
        }
        val secretFile = Path.of(args[3])
        require(Files.size(secretFile) == 32L) { "Invalid server secret file" }
        val raw = Files.readAllBytes(secretFile)
        val secrets = try { ServerSecrets(raw) } finally { raw.fill(0) }
        secrets.use { snapshot(Path.of(args[1]),Path.of(args[2]),it,restore=args[0] == "--restore") }
    }

    fun snapshot(source: Path, destination: Path, secrets: ServerSecrets, restore: Boolean = false) {
        require(Files.isRegularFile(source)) { "Source database is missing" }
        val input = source.toRealPath()
        val output = destination.toAbsolutePath().normalize()
        require(!Files.exists(output)) { "Destination already exists" }
        require(Files.isDirectory(output.parent)) { "Destination parent is missing" }
        Class.forName("org.sqlite.JDBC")
        val temp = Files.createTempFile(output.parent,".xallor-snapshot-",".db")
        try {
            readOnly(input).use { db ->
                validate(db,secrets)
                db.createStatement().use { it.execute("PRAGMA synchronous=FULL") }
                // SQLite produces a consistent snapshot including committed WAL content.
                db.prepareStatement("VACUUM INTO ?").use { it.setString(1,temp.toString()); it.execute() }
            }
            if (restore) DriverManager.getConnection("jdbc:sqlite:$temp").use { db ->
                db.createStatement().use { it.execute("PRAGMA foreign_keys=ON"); it.execute("PRAGMA synchronous=FULL") }
                db.autoCommit=false
                try {
                    db.createStatement().use { statement ->
                        // A backup may predate logout/password changes. Never revive its sessions,
                        // email codes or registration grants on an operator restore.
                        statement.executeUpdate("DELETE FROM families")
                        statement.executeUpdate("DELETE FROM challenges")
                        statement.executeUpdate("DELETE FROM grants")
                        // A restored password verifier may also predate a security reset.
                        // Require email sign-in and key-assisted password setup after restore.
                        statement.executeUpdate("UPDATE accounts SET auth_salt=randomblob(32),auth_hash=randomblob(32),auth_version=auth_version+1")
                    }
                    if(db.one("PRAGMA user_version") { it.getInt(1) }==SyncSchema.VERSION) SyncSchema.restore(db)
                    db.commit()
                } catch (failure: Throwable) { runCatching { db.rollback() }; throw failure }
            }
            readOnly(temp).use { validate(it,secrets) }
            FileChannel.open(temp,StandardOpenOption.WRITE).use { it.force(true) }
            // No REPLACE_EXISTING (ATOMIC_MOVE can replace on some providers).
            // Success is reported only after the validated snapshot has moved into place.
            Files.move(temp,output)
        } finally { Files.deleteIfExists(temp) }
    }

    private fun readOnly(file: Path): Connection = DriverManager.getConnection("jdbc:sqlite:$file",
        SQLiteConfig().apply { setReadOnly(true); setBusyTimeout(5_000) }.toProperties())

    private fun validate(db: Connection, secrets: ServerSecrets) {
        db.createStatement().use { statement ->
            statement.executeQuery("PRAGMA user_version").use { require(it.next() && it.getInt(1) in 1..SyncSchema.VERSION) { "Unsupported database schema" } }
            statement.executeQuery("PRAGMA quick_check").use { check(it.next() && it.getString(1)=="ok" && !it.next()) { "Database integrity check failed" } }
            statement.executeQuery("PRAGMA foreign_key_check").use { check(!it.next()) { "Database foreign keys are invalid" } }
            statement.executeQuery("SELECT value FROM metadata WHERE name='secret_fingerprint'").use {
                check(it.next() && MessageDigest.isEqual(it.getBytes(1),secrets.fingerprint())) { "Server secret does not match database" }
            }
        }
    }
}
