package io.mangoo.email;

import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import org.apache.commons.lang3.StringUtils;

/** One RFC 822 mailbox. The display name is not part of the address. */
public record Mailbox(String address) {
    public Mailbox {
        if (StringUtils.isBlank(address)) {
            throw new IllegalArgumentException("mailbox address is missing");
        }
    }

    public static Mailbox parse(String value) {
        if (StringUtils.isBlank(value)) {
            return null;
        }
        try {
            InternetAddress[] parsed = InternetAddress.parse(value, true);
            if (parsed.length != 1 || parsed[0].isGroup()) {
                return null;
            }
            parsed[0].validate();
            String address = parsed[0].getAddress();
            if (StringUtils.isBlank(address)) {
                return null;
            }
            return new Mailbox(address);
        } catch (AddressException e) {
            return null;
        }
    }

    public boolean matches(Mailbox other) {
        return other != null && address.equalsIgnoreCase(other.address);
    }
}
