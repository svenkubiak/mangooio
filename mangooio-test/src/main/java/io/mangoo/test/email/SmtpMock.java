package io.mangoo.test.email;

import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import io.mangoo.constants.Required;
import io.mangoo.core.Application;
import io.mangoo.core.Config;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.Objects;

@Singleton
public class SmtpMock {
    private static final String SMTP_SERVER_NAME = "smtp";
    private final Config config;
    private GreenMail greenMail;


    @Inject
    public SmtpMock(Config config) {
        this.config = Objects.requireNonNull(config, Required.CONFIG);
    }

    public synchronized void start() {
        if (this.greenMail != null && this.greenMail.isRunning()) {
            return;
        }
        if (Application.inDevMode() || Application.inTestMode()) {
            this.greenMail = new GreenMail(new ServerSetup(this.config.getSmtpPort(), this.config.getSmtpHost(), SMTP_SERVER_NAME));
            this.greenMail.start();
        }
    }

    public void stop() {
        if (this.greenMail != null) {
            this.greenMail.stop();
        }
    }

    public GreenMail getGreenMail() {
        return this.greenMail;
    }
}