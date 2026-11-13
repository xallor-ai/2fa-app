package com.xallor.server

import com.xallor.protocol.AccountInput
import com.xallor.protocol.EmailPurpose
import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import java.util.Properties
import java.util.concurrent.Semaphore

interface MailSender { fun sendCode(email: String, code: String, purpose: EmailPurpose) }

class SmtpSettings(val host: String, val port: Int, val sender: String, val username: String? = null,
    val password: String? = null, val startTls: Boolean = true, val allowLocalPlaintext: Boolean = false) {
    init {
        require(host.isNotBlank() && host.length <= 253 && port in 1..65535) { "Invalid SMTP endpoint" }
        AccountInput.email(sender)
        require((username == null) == (password == null)) { "Incomplete SMTP credentials" }
        require(startTls || (allowLocalPlaintext && host in setOf("127.0.0.1","localhost","::1"))) { "SMTP requires TLS" }
    }
    override fun toString() = "SmtpSettings([REDACTED])"
}

/** Real Jakarta Mail/Angus SMTP adapter. No code, recipient, transport debug or body logs. */
class SmtpMailSender(private val config: SmtpSettings) : MailSender {
    private val permits = Semaphore(2)
    override fun sendCode(email: String, code: String, purpose: EmailPurpose) {
        if (!permits.tryAcquire()) throw ApiError(503,"mail_unavailable")
        try {
            val properties = Properties().apply {
                // Message-ID generation otherwise discovers a canonical local
                // host name before SMTP connect/read timeouts can apply.
                setProperty("mail.from",AccountInput.email(config.sender))
                setProperty("mail.smtp.localhost",AccountInput.email(config.sender).substringAfterLast('@'))
                setProperty("mail.smtp.host",config.host); setProperty("mail.smtp.port",config.port.toString())
                setProperty("mail.smtp.starttls.enable",config.startTls.toString())
                setProperty("mail.smtp.starttls.required",config.startTls.toString())
                setProperty("mail.smtp.ssl.checkserveridentity","true")
                setProperty("mail.smtp.auth",(config.username != null).toString())
                setProperty("mail.smtp.connectiontimeout","5000"); setProperty("mail.smtp.timeout","5000")
                setProperty("mail.smtp.writetimeout","5000")
            }
            val session = Session.getInstance(properties).apply { debug = false }
            val message = MimeMessage(session).apply {
                setFrom(InternetAddress(AccountInput.email(config.sender)))
                setRecipient(Message.RecipientType.TO,InternetAddress(AccountInput.email(email)))
                setSubject("Xallor verification", "UTF-8")
                setText("Your Xallor ${purpose.name.lowercase()} code: $code\nValid for 5 minutes. Do not share this code.\n", "UTF-8")
                saveChanges()
            }
            session.getTransport("smtp").use { transport ->
                transport.connect(config.host,config.port,config.username,config.password)
                transport.sendMessage(message,message.allRecipients)
            }
        } catch (_: Exception) { throw ApiError(503,"mail_unavailable") }
        finally { permits.release() }
    }
}
