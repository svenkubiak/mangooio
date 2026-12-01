package io.mangoo.email;

import io.mangoo.constants.Default;
import io.mangoo.enums.MailDelivery;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;
import jakarta.mail.SendFailedException;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.channels.ServerSocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PostOfficeTest {
    private static final String CONFIGURED = "mangoo <noreply@mangoo.local>";
    private static final String MAILBOX = "noreply@mangoo.local";
    private static final String SECRET = "secret-password";
    private static final String HIDDEN = "hidden.person@example.com";
    private static final String BODY = "private message body";
    private static final String ATTACKER = "attacker@evil.example";
    private static final String REJECTED_SENDER = "Rejected mail because the sender address is not the configured sender";
    private static final String REJECTED_CONFIGURED_SENDER = "Rejected mail because the configured sender address is invalid";

    @Test
    void testMailboxAcceptsOneAddressAndRejectsTheRest() {
        assertEquals(MAILBOX, PostOffice.mailbox(CONFIGURED));
        assertEquals(MAILBOX, PostOffice.mailbox(MAILBOX));
        assertEquals("user@localhost", PostOffice.mailbox("user@localhost"));
        assertNull(PostOffice.mailbox(null));
        assertNull(PostOffice.mailbox(""));
        assertNull(PostOffice.mailbox("   "));
        assertNull(PostOffice.mailbox("not-an-email"));
        assertNull(PostOffice.mailbox("a@example.com, b@example.com"));
        assertNull(PostOffice.mailbox("undisclosed-recipients:;"));
    }

    @Test
    void testEnforcementDisabledSendsTheExplicitSender() throws Exception {
        try (var exchange = new Exchange("send")) {
            var postOffice = office(exchange.port(), Default.SMTP_PROTOCOL_CLEAR, CONFIGURED, false, false, null, null, 2000, 2000);
            assertCleartext(postOffice.mailProperties());

            var events = capture(() -> postOffice.send(Mail.newMail()
                    .from("Jon Snow", ATTACKER)
                    .to("sansa@westeros.example")
                    .subject("Lord of Light")
                    .textMessage("plain body")));

            exchange.await();
            assertTrue(events.isEmpty(), events.toString());
            assertTrue(command(exchange, "MAIL FROM").contains(ATTACKER), exchange.transcript.toString());
            assertTrue(header(exchange.data, "From").contains(ATTACKER), exchange.data.toString());
            assertTrue(header(exchange.data, "From").contains("Jon Snow"), exchange.data.toString());
            assertFalse(header(exchange.data, "From").contains(MAILBOX), exchange.data.toString());
        }
    }

    @Test
    void testEnforcementDisabledStillSendsWhenConfiguredSenderIsInvalid() throws Exception {
        try (var exchange = new Exchange("send")) {
            var postOffice = office(exchange.port(), Default.SMTP_PROTOCOL_CLEAR, "not-an-email", false, false, null, null, 2000, 2000);

            postOffice.send(Mail.newMail()
                    .from(ATTACKER)
                    .to("sansa@westeros.example")
                    .subject("Lord of Light")
                    .textMessage("plain body"));

            exchange.await();
            assertTrue(header(exchange.data, "From").contains(ATTACKER), exchange.data.toString());
        }
    }

    @Test
    void testEnforcementUsesConfiguredSenderWhenFromIsOmitted() throws Exception {
        try (var exchange = new Exchange("send")) {
            var postOffice = office(exchange.port(), Default.SMTP_PROTOCOL_CLEAR, CONFIGURED, true, false, null, null, 2000, 2000);

            var result = new MailDelivery[1];
            var events = capture(() -> result[0] = postOffice.deliver(Mail.newMail()
                    .to("sansa@westeros.example")
                    .subject("Lord of Light")
                    .textMessage("plain body")));

            exchange.await();
            assertEquals(MailDelivery.ACCEPTED, result[0]);
            assertTrue(events.isEmpty(), events.toString());
            assertTrue(header(exchange.data, "From").contains(MAILBOX), exchange.data.toString());
            assertTrue(header(exchange.data, "From").contains("mangoo"), exchange.data.toString());
            assertTrue(command(exchange, "MAIL FROM").contains(MAILBOX), exchange.transcript.toString());
            assertEquals(CONFIGURED, postOffice.mailProperties().getProperty("mail.from"));
        }
    }

    @Test
    void testEnforcementSendsAMatchingSenderWithoutRewritingIt() throws Exception {
        try (var exchange = new Exchange("send")) {
            var postOffice = office(exchange.port(), Default.SMTP_PROTOCOL_CLEAR, CONFIGURED, true, false, null, null, 2000, 2000);
            String spelled = "Noreply@Mangoo.Local";

            postOffice.send(Mail.newMail()
                    .from(spelled)
                    .to("sansa@westeros.example")
                    .subject("Lord of Light")
                    .textMessage("plain body"));

            exchange.await();
            String from = header(exchange.data, "From");
            assertTrue(from.contains(spelled), exchange.data.toString());
            assertFalse(from.contains("mangoo <"), exchange.data.toString());
        }
    }

    @Test
    void testEnforcementKeepsDisplayNameReplyToAndOrdinaryHeaders() throws Exception {
        try (var exchange = new Exchange("send")) {
            var postOffice = office(exchange.port(), Default.SMTP_PROTOCOL_CLEAR, CONFIGURED, true, false, null, null, 2000, 2000);

            var events = capture(() -> postOffice.send(Mail.newMail()
                    .from("Jon Snow", MAILBOX)
                    .to("sansa@westeros.example")
                    .replyTo("support@example.com")
                    .header("Reply-To", "also-support@example.com")
                    .header("From", "Evil <" + MAILBOX + ">")
                    .header("X-Campaign", "winter")
                    .subject("Lord of Light")
                    .textMessage("plain body")));

            exchange.await();
            assertTrue(events.isEmpty(), events.toString());
            String from = header(exchange.data, "From");
            assertTrue(from.contains("Jon Snow"), exchange.data.toString());
            assertTrue(from.contains(MAILBOX), exchange.data.toString());
            assertFalse(from.contains("Evil"), exchange.data.toString());
            assertTrue(exchange.data.toString().contains("support@example.com"), exchange.data.toString());
            assertTrue(exchange.data.toString().contains("also-support@example.com"), exchange.data.toString());
            assertTrue(header(exchange.data, "X-Campaign").contains("winter"), exchange.data.toString());
            assertTrue(command(exchange, "MAIL FROM").contains(MAILBOX), exchange.transcript.toString());
        }
    }

    @Test
    void testEnforcementRejectsADifferentSenderBeforeConnecting() throws Exception {
        for (Mail mail : List.of(
                Mail.newMail().from(ATTACKER),
                Mail.newMail().from("Jon Snow", ATTACKER),
                Mail.newMail().from("Jon Snow", "mangoo <" + MAILBOX + ">"),
                Mail.newMail().from("not-an-email"))) {
            mail.to(HIDDEN).subject(SECRET).textMessage(BODY);
            assertRejected(CONFIGURED, mail, REJECTED_SENDER);
        }
    }

    @Test
    void testEnforcementRejectsAnUnusableConfiguredSenderBeforeConnecting() throws Exception {
        for (String configured : List.of("", "   ", "not-an-email", "a@example.com, b@example.com", "undisclosed-recipients:;")) {
            assertRejected(configured, Mail.newMail().to(HIDDEN).subject(SECRET).textMessage(BODY), REJECTED_CONFIGURED_SENDER);
        }
    }

    @Test
    void testSenderHeadersCannotBypassEnforcement() throws Exception {
        for (String name : List.of("From", "FROM", "Sender", "Resent-From", "Resent-Sender", "Return-Path")) {
            assertRejected(CONFIGURED, Mail.newMail()
                    .from(MAILBOX)
                    .to(HIDDEN)
                    .subject(SECRET)
                    .textMessage(BODY)
                    .header(name, ATTACKER), REJECTED_SENDER);
            assertRejected(CONFIGURED, Mail.newMail()
                    .to(HIDDEN)
                    .subject(SECRET)
                    .textMessage(BODY)
                    .header(name, ATTACKER), REJECTED_SENDER);
        }
        assertRejected(CONFIGURED, Mail.newMail()
                .from(MAILBOX)
                .to(HIDDEN)
                .subject(SECRET)
                .textMessage(BODY)
                .header("From", MAILBOX + ", " + ATTACKER), REJECTED_SENDER);
    }

    @Test
    void testNestedCauseIsATimeoutWithoutDisclosure() {
        var postOffice = office(1, Default.SMTP_PROTOCOL_CLEAR, CONFIGURED, false, false, null, null, 1500, 2500);
        var timeout = new SocketTimeoutException("read timed out " + SECRET + " " + HIDDEN + " " + BODY);
        var inner = new MessagingException("421 SMTP response " + SECRET + " " + HIDDEN, timeout);
        var outer = new MessagingException("Could not connect " + SECRET, inner);

        var events = capture(() -> postOffice.logSendFailure(outer, 1500, 2500));

        assertTimeout(events, 1500, 2500);
    }

    @Test
    void testNextExceptionIsATimeoutWhenCauseIsHidden() {
        var postOffice = office(1, Default.SMTP_PROTOCOL_CLEAR, CONFIGURED, false, false, null, null, 1500, 2500);
        var timeout = new SocketTimeoutException("read timed out " + SECRET + " " + HIDDEN);
        var outer = new HiddenCause("421 SMTP response " + SECRET + " " + HIDDEN + " " + BODY);
        assertTrue(outer.setNextException(timeout));
        assertNull(outer.getCause());

        var events = capture(() -> postOffice.logSendFailure(outer, 1500, 2500));

        assertTimeout(events, 1500, 2500);
    }

    @Test
    void testTimeoutWinsOverAuthenticationFailure() {
        var postOffice = office(1, Default.SMTP_PROTOCOL_CLEAR, CONFIGURED, false, false, null, null, 1500, 2500);
        var timeout = new SocketTimeoutException("timed out " + SECRET);
        var authentication = new AuthenticationFailedException("535 " + SECRET + " " + HIDDEN);
        assertTrue(authentication.setNextException(timeout));

        var events = capture(() -> postOffice.logSendFailure(authentication, 1500, 2500));

        assertTimeout(events, 1500, 2500);
    }

    @Test
    void testFailureCategoriesOmitExceptionDetails() {
        var postOffice = office(1, Default.SMTP_PROTOCOL_CLEAR, CONFIGURED, false, false, null, null, 1000, 1000);
        var cases = new java.util.LinkedHashMap<Throwable, String>();
        cases.put(new AuthenticationFailedException("535 " + SECRET + " " + HIDDEN + " " + BODY), "authentication failure");
        cases.put(new SendFailedException("550 " + SECRET + " " + HIDDEN + " " + BODY), "SMTP rejection");
        cases.put(new MessagingException("Could not connect " + SECRET + " " + HIDDEN + " " + BODY), "messaging failure");
        cases.put(new IOException(BODY + " " + SECRET + " " + HIDDEN), "delivery failure");

        cases.forEach((failure, category) -> {
            var events = capture(() -> postOffice.logSendFailure(failure, 1000, 1000));
            assertEquals(List.of("Failed to send mail (" + category + ")"), messages(events));
            assertNoDisclosure(events);
        });
    }

    @Test
    void testLoggingAFailureDoesNotRecurse() throws Exception {
        int port;
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = server.getLocalPort();
        }
        var postOffice = office(port, Default.SMTP_PROTOCOL_CLEAR, CONFIGURED, false, false, null, null, 1000, 1000);
        var logger = (org.apache.logging.log4j.core.Logger) LogManager.getLogger(PostOffice.class);
        Level previous = logger.getLevel();
        var appender = new RecursingAppender(postOffice);
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.INFO);
        try {
            postOffice.logSendFailure(new MessagingException("535 " + SECRET + " " + HIDDEN + " " + BODY), 1500, 2500);
        } finally {
            logger.removeAppender(appender);
            logger.setLevel(previous);
            appender.stop();
        }

        assertEquals(1, appender.events.size(), messages(appender.events).toString());
        assertEquals("Failed to send mail (messaging failure)", appender.events.getFirst().getMessage().getFormattedMessage());
        assertNoDisclosure(appender.events);
    }

    @Test
    void testReadTimeoutIsLoggedWithTheConfiguredLimits() throws Exception {
        try (var exchange = new Exchange("hold")) {
            var postOffice = office(exchange.port(), Default.SMTP_PROTOCOL_CLEAR, CONFIGURED, false, false, null, null, 2500, 400);

            var result = new MailDelivery[1];
            var events = capture(() -> result[0] = postOffice.deliver(Mail.newMail()
                    .from(MAILBOX)
                    .to(HIDDEN)
                    .subject(SECRET)
                    .textMessage(BODY)));

            exchange.await();
            assertEquals(MailDelivery.TIMEOUT, result[0]);
            assertTimeout(events, 2500, 400);
        }
    }

    @Test
    void testSmtpRejectionIsLoggedWithoutTheServerResponse() throws Exception {
        try (var exchange = new Exchange("reject")) {
            var postOffice = office(exchange.port(), Default.SMTP_PROTOCOL_CLEAR, CONFIGURED, false, false, null, null, 2000, 2000);

            var result = new MailDelivery[1];
            var events = capture(() -> result[0] = postOffice.deliver(Mail.newMail()
                    .from(MAILBOX)
                    .to(HIDDEN)
                    .subject(SECRET)
                    .textMessage(BODY)));

            exchange.await();
            assertEquals(MailDelivery.REJECTED, result[0]);
            assertEquals(List.of("Failed to send mail (SMTP rejection)"), messages(events));
            assertNoDisclosure(events);
            assertTrue(exchange.replies.stream().anyMatch(line -> line.contains("550") && line.contains(SECRET) && line.contains(HIDDEN)), exchange.replies.toString());
        }
    }

    @Test
    void testAuthenticationFailureIsLoggedWithoutTheServerResponse() throws Exception {
        try (var exchange = new Exchange("auth")) {
            var postOffice = office(exchange.port(), Default.SMTP_PROTOCOL_CLEAR, CONFIGURED, false, true, HIDDEN, SECRET, 2000, 2000);

            var result = new MailDelivery[1];
            var events = capture(() -> result[0] = postOffice.deliver(Mail.newMail()
                    .from(MAILBOX)
                    .to("sansa@westeros.example")
                    .subject(SECRET)
                    .textMessage(BODY)));

            exchange.await();
            assertEquals(MailDelivery.AUTHENTICATION, result[0]);
            assertEquals(List.of("Failed to send mail (authentication failure)"), messages(events));
            assertNoDisclosure(events);
            assertTrue(exchange.transcript.stream().anyMatch(line -> line.toUpperCase(Locale.ROOT).startsWith("AUTH")), exchange.transcript.toString());
            assertTrue(exchange.replies.stream().anyMatch(line -> line.contains("535") && line.contains(SECRET) && line.contains(HIDDEN)), exchange.replies.toString());
        }
    }

    @Test
    void testSmtpsStartsTlsAndKeepsCertificateChecks() throws Exception {
        try (var exchange = new Exchange("tls")) {
            var postOffice = office(exchange.port(), Default.SMTP_PROTOCOL, CONFIGURED, false, false, null, null,
                    Default.SMTP_CONNECTION_TIMEOUT, Default.SMTP_READ_TIMEOUT);
            Properties properties = postOffice.mailProperties();

            postOffice.send(Mail.newMail().from(MAILBOX).to("sansa@westeros.example").subject("tls").textMessage("plain body"));
            exchange.await();

            assertEquals(0x16, exchange.firstByte);
            assertEquals("true", properties.getProperty("mail.smtp.ssl.enable"));
            assertEquals("true", properties.getProperty("mail.smtp.ssl.checkserveridentity"));
            assertNull(properties.getProperty("mail.smtp.starttls.enable"));
            assertNull(properties.getProperty("mail.smtp.starttls.required"));
            assertNull(properties.getProperty("mail.smtp.ssl.trust"));
            assertTimeouts(properties);
        }
    }

    @Test
    void testStartTlsIsRequiredBeforeTheMessage() throws Exception {
        try (var exchange = new Exchange("starttls")) {
            var postOffice = office(exchange.port(), Default.SMTP_PROTOCOL_STARTTLS, CONFIGURED, false, false, null, null, 2000, 2000);
            Properties properties = postOffice.mailProperties();

            postOffice.send(Mail.newMail().from(MAILBOX).to("sansa@westeros.example").subject("starttls").textMessage("plain body"));
            exchange.await();

            assertEquals("true", properties.getProperty("mail.smtp.starttls.enable"));
            assertEquals("true", properties.getProperty("mail.smtp.starttls.required"));
            assertEquals("true", properties.getProperty("mail.smtp.ssl.checkserveridentity"));
            assertNull(properties.getProperty("mail.smtp.ssl.enable"));
            assertNull(properties.getProperty("mail.smtp.ssl.trust"));
            assertTrue(exchange.transcript.stream().anyMatch(line -> line.toUpperCase(Locale.ROOT).startsWith("STARTTLS")), exchange.transcript.toString());
            assertTrue(exchange.transcript.stream().noneMatch(line -> line.toUpperCase(Locale.ROOT).startsWith("MAIL FROM")), exchange.transcript.toString());
        }
    }

    @Test
    void testAuthenticationDoesNotDisableCertificateChecks() {
        var postOffice = office(2525, Default.SMTP_PROTOCOL, CONFIGURED, false, true, "user", SECRET,
                Default.SMTP_CONNECTION_TIMEOUT, Default.SMTP_READ_TIMEOUT);
        Properties properties = postOffice.mailProperties();

        assertEquals("true", properties.getProperty("mail.smtp.auth"));
        assertEquals("true", properties.getProperty("mail.smtp.ssl.enable"));
        assertEquals("true", properties.getProperty("mail.smtp.ssl.checkserveridentity"));
        assertNull(properties.getProperty("mail.smtp.ssl.trust"));
        assertTimeouts(properties);
    }

    private static void assertRejected(String configured, Mail mail, String message) throws IOException {
        try (var channel = ServerSocketChannel.open()) {
            channel.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            channel.configureBlocking(false);
            int port = ((InetSocketAddress) channel.getLocalAddress()).getPort();
            var postOffice = office(port, Default.SMTP_PROTOCOL_CLEAR, configured, true, false, null, null, 10000, 10000);

            var result = new MailDelivery[1];
            var events = capture(() -> result[0] = postOffice.deliver(mail));

            assertNull(channel.accept());
            assertEquals(rejection(message), result[0]);
            assertEquals(List.of(message), messages(events));
            assertEquals(Level.WARN, events.getFirst().getLevel());
            assertNoDisclosure(events);
        }
    }

    private static MailDelivery rejection(String message) {
        if (REJECTED_CONFIGURED_SENDER.equals(message)) {
            return MailDelivery.INVALID_CONFIGURED_SENDER;
        }
        return MailDelivery.REJECTED_SENDER;
    }

    private static void assertTimeout(List<LogEvent> events, int connectionTimeout, int readTimeout) {
        assertEquals(List.of("SMTP connection or read timed out (connection timeout " + connectionTimeout + " ms, read timeout " + readTimeout + " ms)"), messages(events));
        assertEquals(Level.ERROR, events.getFirst().getLevel());
        assertNoDisclosure(events);
    }

    private static void assertNoDisclosure(List<LogEvent> events) {
        for (LogEvent event : events) {
            assertNull(event.getThrown());
            String text = event.getMessage().getFormattedMessage();
            assertFalse(text.contains(SECRET), text);
            assertFalse(text.contains(HIDDEN), text);
            assertFalse(text.contains(BODY), text);
            assertFalse(text.contains(ATTACKER), text);
            assertFalse(text.contains("550"), text);
            assertFalse(text.contains("535"), text);
            assertFalse(text.contains("421"), text);
        }
    }

    private static void assertCleartext(Properties properties) {
        assertNull(properties.getProperty("mail.smtp.ssl.enable"));
        assertNull(properties.getProperty("mail.smtp.starttls.enable"));
        assertNull(properties.getProperty("mail.smtp.starttls.required"));
        assertNull(properties.getProperty("mail.smtp.ssl.trust"));
        assertEquals("false", properties.getProperty("mail.smtp.auth"));
    }

    private static void assertTimeouts(Properties properties) {
        assertEquals(Integer.toString(Default.SMTP_CONNECTION_TIMEOUT), properties.getProperty("mail.smtp.connectiontimeout"));
        assertEquals(Integer.toString(Default.SMTP_READ_TIMEOUT), properties.getProperty("mail.smtp.timeout"));
    }

    private static PostOffice office(int port, String protocol, String from, boolean enforce, boolean authentication,
                                     String username, String password, int connectionTimeout, int readTimeout) {
        return new PostOffice("127.0.0.1", port, from, protocol, connectionTimeout, readTimeout,
                false, authentication, username, password, enforce);
    }

    private static String command(Exchange exchange, String prefix) {
        return exchange.transcript.stream()
                .filter(line -> line.toUpperCase(Locale.ROOT).startsWith(prefix))
                .findFirst()
                .orElse("");
    }

    private static String header(CharSequence data, String name) {
        String prefix = name + ":";
        for (String line : data.toString().split("\n")) {
            if (line.regionMatches(true, 0, prefix, 0, prefix.length())) {
                return line;
            }
        }
        return "";
    }

    private static List<String> messages(List<LogEvent> events) {
        return events.stream().map(event -> event.getMessage().getFormattedMessage()).toList();
    }

    private static List<LogEvent> capture(Runnable action) {
        var logger = (org.apache.logging.log4j.core.Logger) LogManager.getLogger(PostOffice.class);
        Level previous = logger.getLevel();
        var appender = new CapturingAppender();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.INFO);
        try {
            action.run();
            return List.copyOf(appender.events);
        } finally {
            logger.removeAppender(appender);
            logger.setLevel(previous);
            appender.stop();
        }
    }

    private static final class HiddenCause extends MessagingException {
        private HiddenCause(String message) {
            super(message);
        }

        @Override
        public synchronized Throwable getCause() {
            return null;
        }
    }

    private static final class CapturingAppender extends AbstractAppender {
        private final List<LogEvent> events = new ArrayList<>();

        private CapturingAppender() {
            super("postoffice-test", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            events.add(event.toImmutable());
        }
    }

    private static final class RecursingAppender extends AbstractAppender {
        private final List<LogEvent> events = new ArrayList<>();
        private final PostOffice postOffice;

        private RecursingAppender(PostOffice postOffice) {
            super("postoffice-recurse", null, null, true, Property.EMPTY_ARRAY);
            this.postOffice = postOffice;
        }

        @Override
        public void append(LogEvent event) {
            events.add(event.toImmutable());
            if (events.size() == 1) {
                postOffice.logSendFailure(new MessagingException("nested " + SECRET + " " + HIDDEN), 1500, 2500);
                postOffice.send(Mail.newMail().to(HIDDEN).subject(SECRET).textMessage(BODY));
            }
        }
    }

    private static final class Exchange implements AutoCloseable {
        private final ServerSocket server;
        private final Thread thread;
        private final List<String> transcript = java.util.Collections.synchronizedList(new ArrayList<>());
        private final List<String> replies = java.util.Collections.synchronizedList(new ArrayList<>());
        private final StringBuilder data = new StringBuilder();
        private final String mode;
        private volatile int firstByte = -1;

        private Exchange(String mode) throws IOException {
            this.mode = mode;
            this.server = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
            this.thread = Thread.ofVirtual().start(this::serve);
        }

        private int port() {
            return server.getLocalPort();
        }

        private void await() throws InterruptedException {
            thread.join(10000);
        }

        @Override
        public void close() throws IOException {
            server.close();
        }

        private void serve() {
            try (Socket socket = server.accept()) {
                socket.setSoTimeout(8000);
                if ("tls".equals(mode)) {
                    firstByte = socket.getInputStream().read();
                    return;
                }
                if ("hold".equals(mode)) {
                    socket.getInputStream().read();
                    return;
                }
                var input = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.ISO_8859_1));
                var output = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.ISO_8859_1));
                writeLine(output, "220 localhost ready");
                String line;
                while ((line = input.readLine()) != null) {
                    transcript.add(line);
                    String command = line.toUpperCase(Locale.ROOT);
                    if (command.startsWith("EHLO") || command.startsWith("HELO")) {
                        writeLine(output, "250-localhost");
                        if ("starttls".equals(mode)) {
                            writeLine(output, "250-STARTTLS");
                        }
                        if ("auth".equals(mode)) {
                            writeLine(output, "250-AUTH LOGIN PLAIN");
                        }
                        writeLine(output, "250 HELP");
                    } else if (command.startsWith("STARTTLS")) {
                        writeLine(output, "454 4.7.0 TLS not available");
                    } else if (command.startsWith("AUTH")) {
                        writeLine(output, "535 5.7.8 " + SECRET + " " + HIDDEN);
                    } else if (command.startsWith("MAIL FROM")) {
                        writeLine(output, "250 OK");
                    } else if (command.startsWith("RCPT TO")) {
                        if ("reject".equals(mode)) {
                            writeLine(output, "550 5.7.1 " + SECRET + " " + HIDDEN);
                        } else {
                            writeLine(output, "250 OK");
                        }
                    } else if ("DATA".equals(command)) {
                        writeLine(output, "354 Go ahead");
                        String dataLine;
                        while ((dataLine = input.readLine()) != null && !".".equals(dataLine)) {
                            if (dataLine.startsWith(".")) {
                                dataLine = dataLine.substring(1);
                            }
                            data.append(dataLine).append('\n');
                        }
                        writeLine(output, "250 OK");
                    } else if ("QUIT".equals(command)) {
                        writeLine(output, "221 Bye");
                        break;
                    } else {
                        writeLine(output, "250 OK");
                    }
                }
            } catch (IOException ignored) {
                // The client closes when TLS, STARTTLS, authentication or the read timeout fails.
            }
        }

        private void writeLine(BufferedWriter output, String line) throws IOException {
            replies.add(line);
            output.write(line);
            output.write("\r\n");
            output.flush();
        }
    }
}
