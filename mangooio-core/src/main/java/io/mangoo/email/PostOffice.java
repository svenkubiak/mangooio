package io.mangoo.email;

import io.mangoo.constants.Default;
import io.mangoo.constants.Required;
import io.mangoo.core.Config;
import io.mangoo.enums.MailDelivery;
import jakarta.activation.DataHandler;
import jakarta.activation.FileDataSource;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.mail.*;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.SocketTimeoutException;
import java.nio.file.Path;
import java.util.*;
import java.util.Map.Entry;

@Singleton
public class PostOffice {
    private static final Logger LOG = LogManager.getLogger(PostOffice.class);
    private static final String REJECTED_SENDER = "Rejected mail because the sender address is not the configured sender";
    private static final String REJECTED_CONFIGURED_SENDER = "Rejected mail because the configured sender address is invalid";
    private static final String FAILURE_TIMEOUT = "connection or read timeout";
    private static final String FAILURE_AUTHENTICATION = "authentication failure";
    private static final String FAILURE_REJECTION = "SMTP rejection";
    private static final String FAILURE_MESSAGING = "messaging failure";
    private static final String FAILURE_DELIVERY = "delivery failure";
    private static final Set<String> SENDER_HEADERS = Set.of("from", "sender", "resent-from", "resent-sender", "return-path");
    // Per sending thread, so a failure log cannot re-enter through an SMTP appender on the same thread.
    private static final ThreadLocal<Boolean> REPORTING_FAILURE = new ThreadLocal<>();
    private final Session session;
    private final String defaultFrom;
    private final int connectionTimeout;
    private final int readTimeout;
    private final boolean enforceConfiguredFrom;

    @Inject
    public PostOffice(Config config) {
        Objects.requireNonNull(config, Required.CONFIG);
        this.defaultFrom = config.getSmtpFrom();
        this.connectionTimeout = config.getSmtpConnectionTimeout();
        this.readTimeout = config.getSmtpReadTimeout();
        this.enforceConfiguredFrom = config.isSmtpEnforceConfiguredFrom();
        this.session = openSession(config.getSmtpHost(), config.getSmtpPort(), config.getSmtpFrom(), config.getSmtpProtocol(),
                connectionTimeout, readTimeout, config.isSmtpDebug(), config.isSmtpAuthentication(),
                config.getSmtpUsername(), config.getSmtpPassword());
    }

    PostOffice(String host, int port, String from, String protocol, int connectionTimeout, int readTimeout,
               boolean debug, boolean authentication, String username, String password, boolean enforceConfiguredFrom) {
        this.defaultFrom = from;
        this.connectionTimeout = connectionTimeout;
        this.readTimeout = readTimeout;
        this.enforceConfiguredFrom = enforceConfiguredFrom;
        this.session = openSession(host, port, from, protocol, connectionTimeout, readTimeout, debug, authentication, username, password);
    }

    public void send(Mail mail) {
        deliver(mail);
    }

    /**
     * Sends the message on the calling thread.
     * {@link MailDelivery#ACCEPTED} means the SMTP server accepted it.
     * Every other result is also written to the log and contains no addresses, credentials or message content.
     */
    public MailDelivery deliver(Mail mail) {
        Objects.requireNonNull(mail, Required.MAIL);
        MailDelivery rejection = senderRejection(mail);
        if (rejection != null) {
            return rejection;
        }

        try {
            var mimeMessage = new MimeMessage(session);
            mimeMessage.setSentDate(new Date());
            mimeMessage.setSubject(mail.getMailSubject());

            setReplyTo(mail, mimeMessage);
            setHeaders(mail, mimeMessage);
            setRecipients(mail, mimeMessage);
            setCcs(mail, mimeMessage);
            setBccs(mail, mimeMessage);
            setFrom(mail, mimeMessage);
            setContent(mail, mimeMessage);
            setAttachments(mail, mimeMessage);

            Transport.send(mimeMessage);
            return MailDelivery.ACCEPTED;
        } catch (IOException | MessagingException | RuntimeException e) {
            logSendFailure(e, connectionTimeout, readTimeout);
            return deliveryFailure(failureCategory(e));
        }
    }

    private static MailDelivery deliveryFailure(String category) {
        return switch (category) {
            case FAILURE_TIMEOUT -> MailDelivery.TIMEOUT;
            case FAILURE_AUTHENTICATION -> MailDelivery.AUTHENTICATION;
            case FAILURE_REJECTION -> MailDelivery.REJECTED;
            case FAILURE_MESSAGING -> MailDelivery.MESSAGING;
            default -> MailDelivery.FAILURE;
        };
    }

    private Session openSession(String host, int port, String from, String protocol, int connectionTimeout, int readTimeout,
                                boolean debug, boolean authentication, String username, String password) {
        var properties = new Properties();
        properties.put("mail.smtp.host", host);
        properties.put("mail.smtp.port", String.valueOf(port));
        properties.put("mail.from", from);
        properties.put("mail.debug", String.valueOf(debug));
        applyTransport(properties, protocol, connectionTimeout, readTimeout);

        Authenticator authenticator = null;
        if (authentication) {
            properties.put("mail.smtp.auth", "true");
            authenticator = new Authenticator() {
                @Override
                protected PasswordAuthentication getPasswordAuthentication() {
                    return new PasswordAuthentication(username, password);
                }
            };
        } else {
            properties.put("mail.smtp.auth", "false");
        }

        return Session.getInstance(properties, authenticator);
    }

    private void applyTransport(Properties properties, String protocol, int connectionTimeout, int readTimeout) {
        String normalized = protocol == null ? "" : protocol.trim().toLowerCase(Locale.ENGLISH);
        switch (normalized) {
            case Default.SMTP_PROTOCOL -> {
                properties.put("mail.smtp.ssl.enable", "true");
                properties.put("mail.smtp.ssl.checkserveridentity", "true");
            }
            case Default.SMTP_PROTOCOL_STARTTLS -> {
                properties.put("mail.smtp.starttls.enable", "true");
                properties.put("mail.smtp.starttls.required", "true");
                properties.put("mail.smtp.ssl.checkserveridentity", "true");
            }
            case Default.SMTP_PROTOCOL_CLEAR -> {} // accepted in dev and test only; Config.validate rejects it in prod
            default -> throw new IllegalArgumentException("smtp.protocol must be smtps, smtptls or smtp");
        }

        properties.put("mail.smtp.connectiontimeout", Integer.toString(connectionTimeout));
        properties.put("mail.smtp.timeout", Integer.toString(readTimeout));
        LOG.info("SMTP connection timeout is {} ms and read timeout is {} ms", connectionTimeout, readTimeout);
    }

    Properties mailProperties() {
        return session.getProperties();
    }

    // Keep aligned with Config.smtpMailbox: one RFC 822 address, display name ignored.
    static String mailbox(String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        try {
            InternetAddress[] parsed = InternetAddress.parse(value, true);
            if (parsed.length != 1 || parsed[0].isGroup()) {
                return null;
            }
            parsed[0].validate();
            return parsed[0].getAddress();
        } catch (AddressException e) {
            return null;
        }
    }

    private MailDelivery senderRejection(Mail mail) {
        if (!enforceConfiguredFrom) {
            return null;
        }
        String configured = mailbox(defaultFrom);
        if (configured == null) {
            logSenderRejection(REJECTED_CONFIGURED_SENDER);
            return MailDelivery.INVALID_CONFIGURED_SENDER;
        }
        if (StringUtils.isNotBlank(mail.getMailFromAddress()) && !sameMailbox(explicitMailbox(mail), configured)) {
            logSenderRejection(REJECTED_SENDER);
            return MailDelivery.REJECTED_SENDER;
        }
        if (senderHeaderRejected(mail, configured)) {
            logSenderRejection(REJECTED_SENDER);
            return MailDelivery.REJECTED_SENDER;
        }
        return null;
    }

    // Two-argument from() stores the address literally, so a phrase in that argument would not be the mailbox that is sent.
    private static String explicitMailbox(Mail mail) {
        String raw = mail.getMailFromAddress();
        if (StringUtils.isNotBlank(mail.getMailFromName())) {
            String parsed = mailbox(raw);
            if (parsed == null || !parsed.equalsIgnoreCase(raw)) {
                return null;
            }
            return parsed;
        }
        return mailbox(raw);
    }

    private static boolean senderHeaderRejected(Mail mail, String configured) {
        for (Entry<String, String> entry : mail.getMailHeaders().entrySet()) {
            if (isSenderHeader(entry.getKey()) && !sameMailbox(mailbox(entry.getValue()), configured)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSenderHeader(String name) {
        return name != null && SENDER_HEADERS.contains(name.toLowerCase(Locale.ROOT));
    }

    private static boolean sameMailbox(String candidate, String configured) {
        return candidate != null && candidate.equalsIgnoreCase(configured);
    }

    private void logSenderRejection(String message) {
        if (!beginReport()) {
            return;
        }
        try {
            LOG.warn(message);
        } finally {
            endReport();
        }
    }

    void logSendFailure(Throwable throwable, int connectionTimeout, int readTimeout) {
        if (!beginReport()) {
            return;
        }
        try {
            String category = failureCategory(throwable);
            if (FAILURE_TIMEOUT.equals(category)) {
                LOG.error("SMTP connection or read timed out (connection timeout {} ms, read timeout {} ms)",
                        connectionTimeout, readTimeout);
            } else {
                LOG.error("Failed to send mail ({})", category);
            }
        } finally {
            endReport();
        }
    }

    private static boolean beginReport() {
        if (Boolean.TRUE.equals(REPORTING_FAILURE.get())) {
            return false;
        }
        REPORTING_FAILURE.set(Boolean.TRUE);
        return true;
    }

    private static void endReport() {
        REPORTING_FAILURE.remove();
    }

    private static String failureCategory(Throwable throwable) {
        boolean authentication = false;
        boolean rejection = false;
        boolean messaging = false;
        var seen = new HashSet<Throwable>();
        var pending = new ArrayDeque<Throwable>();
        if (throwable != null) {
            pending.add(throwable);
        }
        while (!pending.isEmpty()) {
            Throwable current = pending.remove();
            if (!seen.add(current)) {
                continue;
            }
            if (current instanceof SocketTimeoutException) {
                return FAILURE_TIMEOUT;
            }
            if (current instanceof AuthenticationFailedException) {
                authentication = true;
            } else if (current instanceof SendFailedException) {
                rejection = true;
            } else if (current instanceof MessagingException) {
                messaging = true;
            }
            if (current.getCause() != null) {
                pending.add(current.getCause());
            }
            if (current instanceof MessagingException messagingException && messagingException.getNextException() != null) {
                pending.add(messagingException.getNextException());
            }
        }
        if (authentication) {
            return FAILURE_AUTHENTICATION;
        }
        if (rejection) {
            return FAILURE_REJECTION;
        }
        if (messaging) {
            return FAILURE_MESSAGING;
        }
        return FAILURE_DELIVERY;
    }

    private void setAttachments(Mail mail, Part part) throws MessagingException {
        Objects.requireNonNull(mail, Required.MAIL);
        Objects.requireNonNull(part, Required.PART);

        if (mail.hasAttachments()) {
            var messageBodyPart = new MimeBodyPart();
            setContent(mail, messageBodyPart);

            Multipart multipart = new MimeMultipart();
            multipart.addBodyPart(messageBodyPart);

            for (Path path : mail.getMailAttachments()) {
                var fileName = path.getFileName();
                if (fileName == null || StringUtils.isBlank(fileName.toString())) {
                    throw new MessagingException("Attachment has no file name: " + path);
                }

                var attachmentPart = new MimeBodyPart();
                attachmentPart.setDataHandler(new DataHandler(new FileDataSource(path.toFile())));
                attachmentPart.setFileName(fileName.toString());
                multipart.addBodyPart(attachmentPart);
            }

            part.setContent(multipart);
        }
    }

    private void setContent(Mail mail, Part part) throws MessagingException {
        Objects.requireNonNull(mail, Required.MAIL);
        Objects.requireNonNull(part, Required.PART);

        if (mail.isMailHtml()) {
            part.setContent(mail.getMailText(), "text/html; charset=utf-8");
        } else {
            part.setText(mail.getMailText());
        }
    }

    private void setFrom(Mail mail, MimeMessage mimeMessage) throws MessagingException, UnsupportedEncodingException {
        Objects.requireNonNull(mail, Required.MAIL);
        Objects.requireNonNull(mimeMessage, Required.MIME_MESSAGE);

        String messageFromName = mail.getMailFromName();
        String messageFromAddress = mail.getMailFromAddress();

        if (StringUtils.isNotBlank(messageFromAddress)) {
            mimeMessage.setFrom(StringUtils.isNotBlank(messageFromName)
                    ? new InternetAddress(messageFromAddress, messageFromName)
                    : new InternetAddress(messageFromAddress));
        } else if (StringUtils.isNotBlank(defaultFrom)) {
            mimeMessage.setFrom(new InternetAddress(defaultFrom));
        } else {
            throw new MessagingException("Mail has no sender, set from() or smtp.from");
        }
    }

    private void setBccs(Mail mail, MimeMessage mimeMessage) throws MessagingException {
        for (String recipient : mail.getMailBccs()) {
            mimeMessage.addRecipients(Message.RecipientType.BCC, recipient);
        }
    }

    private void setCcs(Mail mail, MimeMessage mimeMessage) throws MessagingException {
        for (String recipient : mail.getMailCcs()) {
            mimeMessage.addRecipients(Message.RecipientType.CC, recipient);
        }
    }

    private void setRecipients(Mail mail, MimeMessage mimeMessage) throws MessagingException { //NOSONAR
        for (String recipient : mail.getMailTos()) {
            mimeMessage.addRecipients(Message.RecipientType.TO, recipient);
        }
    }

    private void setHeaders(Mail mail, Part mimeMessage) throws MessagingException {
        for (Entry<String, String> entry : mail.getMailHeaders().entrySet()) {
            // setFrom writes the sender. A matching header must not add a second From, Sender or Return-Path.
            if (enforceConfiguredFrom && isSenderHeader(entry.getKey())) {
                continue;
            }
            mimeMessage.addHeader(entry.getKey(), entry.getValue());
        }
    }

    private void setReplyTo(Mail mail, MimeMessage mimeMessage) throws MessagingException {
        String replyTo = mail.getMailReplyTo();
        if (StringUtils.isNotBlank(replyTo)) {
            InternetAddress[] replyToAddress = {new InternetAddress(replyTo)};
            mimeMessage.setReplyTo(replyToAddress);
        }
    }
}
