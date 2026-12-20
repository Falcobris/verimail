package com.verimail.server.mail;

import com.verimail.server.model.ParsedMail;
import jakarta.mail.Address;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeUtility;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Достаёт из MIME-письма тему, отправителя и текстовые части (plain + html).
 */
public final class MailMessageParser {

    private static final int MAX_DEPTH = 8;

    private MailMessageParser() {
    }

    public static ParsedMail parse(Message message) throws MessagingException {
        String subject = decodeHeader(message.getSubject());
        String fromName = "";
        String fromAddress = "";

        Address[] from = message.getFrom();
        if (from != null) {
            for (Address address : from) {
                if (address instanceof InternetAddress internetAddress) {
                    fromName = decodeHeader(internetAddress.getPersonal());
                    fromAddress = normalizeAddress(internetAddress.getAddress());
                    break;
                }
            }
        }

        List<String> replyAddresses = new ArrayList<>();
        Address[] replyTo = message.getReplyTo();
        if (replyTo != null) {
            for (Address address : replyTo) {
                if (address instanceof InternetAddress internetAddress) {
                    String normalized = normalizeAddress(internetAddress.getAddress());
                    if (!normalized.isEmpty()) replyAddresses.add(normalized);
                }
            }
        }

        StringBuilder text = new StringBuilder();
        StringBuilder html = new StringBuilder();
        collect(message, text, html, 0);

        return new ParsedMail(
                subject == null ? "" : subject,
                fromName == null ? "" : fromName,
                fromAddress,
                List.copyOf(replyAddresses),
                text.toString(),
                html.toString()
        );
    }

    private static String normalizeAddress(String address) {
        return address == null ? "" : address.trim().toLowerCase(Locale.ROOT);
    }

    private static String decodeHeader(String value) {
        if (value == null) return "";
        try {
            return MimeUtility.decodeText(value);
        } catch (Exception e) {
            return value;
        }
    }

    private static void collect(Part part, StringBuilder text, StringBuilder html, int depth) {
        if (depth > MAX_DEPTH) return;
        try {
            String disposition = part.getDisposition();
            if (disposition != null && Part.ATTACHMENT.equalsIgnoreCase(disposition)) return;

            if (part.isMimeType("text/plain")) {
                text.append(readText(part));
                return;
            }
            if (part.isMimeType("text/html")) {
                html.append(readText(part));
                return;
            }
            if (part.isMimeType("multipart/*")) {
                Object content = part.getContent();
                if (content instanceof Multipart multipart) {
                    int count = multipart.getCount();
                    for (int i = 0; i < count; i++) {
                        try {
                            collect(multipart.getBodyPart(i), text, html, depth + 1);
                        } catch (Exception ignored) {
                            // битая часть письма — пропускаем
                        }
                    }
                }
                return;
            }
            if (part.isMimeType("message/rfc822")) {
                Object content = part.getContent();
                if (content instanceof Part nested) {
                    collect(nested, text, html, depth + 1);
                }
            }
        } catch (Exception ignored) {
            // нечитаемая часть письма — пропускаем
        }
    }

    private static String readText(Part part) {
        try {
            Object content = part.getContent();
            if (content instanceof String value) return value;
            if (content instanceof InputStream stream) {
                return new String(stream.readAllBytes(), charsetOf(part));
            }
        } catch (Exception ignored) {
            // попробуем через InputStream ниже
        }
        try (InputStream stream = part.getInputStream()) {
            return new String(stream.readAllBytes(), charsetOf(part));
        } catch (Exception e) {
            return "";
        }
    }

    private static Charset charsetOf(Part part) {
        try {
            String charset = MimeUtility.javaCharset(part.getContentType());
            if (charset != null && Charset.isSupported(charset)) {
                return Charset.forName(charset);
            }
        } catch (Exception ignored) {
            // используем UTF-8
        }
        return StandardCharsets.UTF_8;
    }
}
