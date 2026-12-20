package com.verimail.server.service.impl;

import com.verimail.server.config.VeriMailProperties;
import com.verimail.server.credentials.CredentialProvider;
import com.verimail.server.exception.MailboxMonitorException;
import com.verimail.server.mail.FriendlyErrors;
import com.verimail.server.mail.ImapConnectionFactory;
import com.verimail.server.mail.MailMessageParser;
import com.verimail.server.model.CodeEntry;
import com.verimail.server.model.ExtractedCode;
import com.verimail.server.model.ParsedMail;
import com.verimail.server.service.CodeExtractionService;
import com.verimail.server.service.CodeStorage;
import com.verimail.server.util.TimeFormat;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Store;
import jakarta.mail.UIDFolder;
import jakarta.mail.search.ComparisonTerm;
import jakarta.mail.search.ReceivedDateTerm;
import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Наблюдает за одной IMAP-папкой в отдельном виртуальном потоке:
 * стартовая синхронизация, затем цикл блокирующего IMAP IDLE
 * ({@code IMAPFolder.idle(true)}), переподключение при ошибках и по таймауту.
 */
final class ImapFolderWatcher {

    private static final Logger log = LoggerFactory.getLogger(ImapFolderWatcher.class);
    private static final int MAX_BOOTSTRAP_MESSAGES = 100;
    private static final long RETRY_DELAY_MS = 3_000L;
    private static final long MAX_RETRY_DELAY_MS = 30_000L;

    private final String folderName;
    private final VeriMailProperties properties;
    private final CredentialProvider credentialProvider;
    private final CodeExtractionService codeExtractionService;
    private final CodeStorage codeStorage;
    private final ImapConnectionFactory connectionFactory;
    private final Clock clock;
    private final FolderWatcherEvents events;

    private final AtomicBoolean active = new AtomicBoolean(true);
    private volatile Thread thread;
    private volatile String lastLoggedError;

    ImapFolderWatcher(
            String folderName,
            VeriMailProperties properties,
            CredentialProvider credentialProvider,
            CodeExtractionService codeExtractionService,
            CodeStorage codeStorage,
            ImapConnectionFactory connectionFactory,
            Clock clock,
            FolderWatcherEvents events
    ) {
        this.folderName = folderName;
        this.properties = properties;
        this.credentialProvider = credentialProvider;
        this.codeExtractionService = codeExtractionService;
        this.codeStorage = codeStorage;
        this.connectionFactory = connectionFactory;
        this.clock = clock;
        this.events = events;
    }

    void start() {
        thread = Thread.ofVirtual().name("mail-watch-" + folderName).start(this::run);
    }

    void stop() {
        active.set(false);
        Thread current = thread;
        if (current != null) current.interrupt();
    }

    void join(long millis) {
        Thread current = thread;
        if (current == null) return;
        try {
            current.join(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void run() {
        int failureStreak = 0;

        while (isActive()) {
            try {
                watchFolder();
                failureStreak = 0;
            } catch (Exception error) {
                if (isActive()) {
                    failureStreak++;
                    reportFailure(error);
                }
            } finally {
                events.onDisconnected(folderName);
            }

            if (!isActive()) break;
            sleepQuietly(retryDelayMs(failureStreak));
        }
    }

    private void watchFolder() throws Exception {
        String password = credentialProvider.getPassword();
        Store store = connectionFactory.connect(password);
        Folder folder = null;

        try {
            folder = store.getFolder(folderName);
            folder.open(Folder.READ_ONLY);

            if (!(folder instanceof IMAPFolder imapFolder) || !(folder instanceof UIDFolder uidFolder)) {
                throw new MailboxMonitorException("Папка " + folderName + " не поддерживает IMAP UID.");
            }

            long lastUid = bootstrap(imapFolder, uidFolder);
            lastLoggedError = null;
            events.onConnected(folderName);
            log.info("[imap] подключено к {} как {} (папка {})",
                    properties.imap().host(),
                    properties.account(),
                    folderName);

            idleLoop(imapFolder, uidFolder, lastUid);
        } finally {
            closeQuietly(folder, store);
        }
    }

    /**
     * Блокирующий цикл IDLE: каждое уведомление сервера (EXISTS) завершает
     * idle(true), после чего забираем новые письма и снова встаём в IDLE.
     */
    private void idleLoop(IMAPFolder imapFolder, UIDFolder uidFolder, long lastUid)
            throws MessagingException {
        long currentUid = lastUid;

        while (isActive()) {
            currentUid = processNewMessages(uidFolder, currentUid);
            events.onSync();
            try {
                imapFolder.idle(true);
            } catch (MessagingException error) {
                if (isTimeout(error)) {
                    log.debug("[imap] {}: перезапуск IDLE по таймауту", folderName);
                    return;
                }
                throw error;
            }
        }
    }

    private long bootstrap(IMAPFolder imapFolder, UIDFolder uidFolder) throws MessagingException {
        long uidNext = safeUidNext(imapFolder);
        long cutoffMs = clock.millis()
                - Duration.ofMinutes(properties.imap().initialLookbackMinutes()).toMillis();
        Set<Long> processedUids = new HashSet<>();

        int totalMessages = imapFolder.getMessageCount();
        if (totalMessages > 0) {
            Message[] messages = searchRecentMessages(imapFolder, cutoffMs, totalMessages);
            if (messages.length > MAX_BOOTSTRAP_MESSAGES) {
                messages = Arrays.copyOfRange(
                        messages,
                        messages.length - MAX_BOOTSTRAP_MESSAGES,
                        messages.length);
            }
            processedUids.addAll(processMessages(uidFolder, messages, cutoffMs));
        }

        long lastUid = uidNext > 0 ? uidNext - 1 : 0;
        for (long uid : processedUids) {
            lastUid = Math.max(lastUid, uid);
        }
        events.onSync();
        log.debug("[imap] {}: стартовая синхронизация завершена, lastUid={}", folderName, lastUid);
        return lastUid;
    }

    private Message[] searchRecentMessages(IMAPFolder imapFolder, long cutoffMs, int totalMessages)
            throws MessagingException {
        try {
            // IMAP SEARCH по дате: сервер сам отдаёт только письма за нужный день.
            return imapFolder.search(new ReceivedDateTerm(ComparisonTerm.GE, new Date(cutoffMs)));
        } catch (Exception searchUnsupported) {
            // Если SEARCH не поддерживается — берём последние 100 писем.
            int start = Math.max(1, totalMessages - (MAX_BOOTSTRAP_MESSAGES - 1));
            return imapFolder.getMessages(start, totalMessages);
        }
    }

    private Set<Long> processMessages(UIDFolder uidFolder, Message[] messages, long cutoffMs) {
        Set<Long> processedUids = new HashSet<>();
        for (Message message : messages) {
            try {
                if (receivedAtMs(message) < cutoffMs) continue;
                long uid = uidFolder.getUID(message);
                if (uid <= 0) continue;
                processMessage(uid, message);
                processedUids.add(uid);
            } catch (Exception error) {
                log.debug("[imap] {}: пропускаю письмо при стартовой синхронизации: {}",
                        folderName, error.getMessage());
            }
        }
        return processedUids;
    }

    private long processNewMessages(UIDFolder uidFolder, long lastUid) throws MessagingException {
        long currentUid = lastUid;
        Message[] messages = uidFolder.getMessagesByUID(currentUid + 1, UIDFolder.LASTUID);
        if (messages == null || messages.length == 0) return currentUid;

        Arrays.sort(messages, Comparator.comparingLong(message -> uidOf(uidFolder, message)));

        for (Message message : messages) {
            long uid = uidFolder.getUID(message);
            if (uid <= 0 || uid <= currentUid) continue;
            processMessage(uid, message);
            currentUid = Math.max(currentUid, uid);
        }
        return currentUid;
    }

    private static long uidOf(UIDFolder uidFolder, Message message) {
        try {
            return uidFolder.getUID(message);
        } catch (Exception error) {
            return Long.MAX_VALUE;
        }
    }

    private void processMessage(long uid, Message message) {
        try {
            ParsedMail parsedMail = MailMessageParser.parse(message);
            ExtractedCode extractedCode = codeExtractionService.extract(
                    parsedMail.subject(),
                    parsedMail.text(),
                    parsedMail.html());
            if (extractedCode == null) {
                log.debug("[imap] {}: в письме uid={} код не найден", folderName, uid);
                return;
            }

            List<String> addresses = new ArrayList<>();
            if (!parsedMail.fromAddress().isBlank()) addresses.add(parsedMail.fromAddress());
            addresses.addAll(parsedMail.replyAddresses());

            List<String> domains = codeExtractionService.extractDomains(
                    addresses,
                    parsedMail.text(),
                    parsedMail.html());

            String fromAddress = parsedMail.fromAddress();
            String fromDomain = fromAddress.contains("@")
                    ? fromAddress.substring(fromAddress.indexOf('@') + 1)
                    : "";
            long receivedAtMs = receivedAtMs(message);

            CodeEntry entry = new CodeEntry(
                    folderName + ":" + uid,
                    extractedCode.code(),
                    extractedCode.confidence(),
                    parsedMail.subject(),
                    parsedMail.fromName(),
                    fromAddress,
                    fromDomain,
                    domains,
                    receivedAtMs,
                    TimeFormat.iso(receivedAtMs),
                    folderName,
                    uid
            );

            CodeEntry stored = codeStorage.add(entry);
            if (stored != null) logCode(stored);
        } catch (Exception error) {
            log.warn("[imap] не удалось обработать письмо uid={} в {}: {}",
                    uid, folderName, error.getMessage());
        }
    }

    private void logCode(CodeEntry stored) {
        String sender = !stored.fromAddress().isBlank()
                ? stored.fromAddress()
                : (stored.fromDomain().isBlank() ? "неизвестный отправитель" : stored.fromDomain());
        String confidence = "high".equals(stored.confidence()) ? "" : " [" + stored.confidence() + "]";
        String subject = stored.subject().isBlank() ? "без темы" : stored.subject();
        log.info("[код] {}{} — {} ({})", stored.code(), confidence, subject, sender);
    }

    private void reportFailure(Exception error) {
        String message = FriendlyErrors.message(error);
        events.onError(folderName, message);
        if (!message.equals(lastLoggedError)) {
            log.error("[imap] {}: {}", folderName, message);
            lastLoggedError = message;
        }
    }

    private long receivedAtMs(Message message) {
        try {
            Date received = message.getReceivedDate();
            if (received != null) return received.getTime();
        } catch (Exception ignored) {
            // попробуем дату отправки
        }
        try {
            Date sent = message.getSentDate();
            if (sent != null) return sent.getTime();
        } catch (Exception ignored) {
            // используем текущее время
        }
        return clock.millis();
    }

    private long safeUidNext(IMAPFolder folder) {
        try {
            return folder.getUIDNext();
        } catch (Exception error) {
            return 0;
        }
    }

    private void closeQuietly(Folder folder, Store store) {
        if (folder != null && folder.isOpen()) {
            try {
                folder.close(false);
            } catch (Exception ignored) {
                // соединение уже могло закрыться
            }
        }
        if (store != null && store.isConnected()) {
            try {
                store.close();
            } catch (Exception ignored) {
                // соединение уже могло закрыться
            }
        }
    }

    private boolean isActive() {
        return active.get();
    }

    private long retryDelayMs(int failureStreak) {
        long delay = RETRY_DELAY_MS * Math.max(1, Math.min(failureStreak, 10));
        return Math.min(delay, MAX_RETRY_DELAY_MS);
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static boolean isTimeout(Throwable error) {
        Throwable current = error;
        int depth = 0;
        while (current != null && depth < 8) {
            if (current instanceof SocketTimeoutException) return true;
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("timeout") || lower.contains("timed out")) return true;
            }
            current = current.getCause();
            depth++;
        }
        return false;
    }
}
