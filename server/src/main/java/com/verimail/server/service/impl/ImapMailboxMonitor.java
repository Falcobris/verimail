package com.verimail.server.service.impl;

import com.verimail.server.config.VeriMailProperties;
import com.verimail.server.credentials.CredentialProvider;
import com.verimail.server.exception.MailboxMonitorException;
import com.verimail.server.mail.FriendlyErrors;
import com.verimail.server.mail.ImapConnectionFactory;
import com.verimail.server.model.MailboxStatus;
import com.verimail.server.service.CodeExtractionService;
import com.verimail.server.service.CodeStorage;
import com.verimail.server.service.MailboxMonitor;
import com.verimail.server.util.TimeFormat;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.mail.Folder;
import jakarta.mail.MessagingException;
import jakarta.mail.Store;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Читает почтовый ящик по IMAP: находит папки (INBOX и папку спама),
 * запускает для каждой отдельный {@link ImapFolderWatcher} и собирает
 * общее состояние для HTTP API.
 */
@Service
public class ImapMailboxMonitor implements MailboxMonitor {

    private static final Logger log = LoggerFactory.getLogger(ImapMailboxMonitor.class);
    private static final Pattern JUNK_FOLDER_NAME =
            Pattern.compile("^(?:spam|junk|спам)$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final long RETRY_DELAY_MS = 3_000L;
    private static final long MAX_RETRY_DELAY_MS = 30_000L;

    private final VeriMailProperties properties;
    private final CredentialProvider credentialProvider;
    private final CodeExtractionService codeExtractionService;
    private final CodeStorage codeStorage;
    private final ImapConnectionFactory connectionFactory;
    private final Clock clock;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final CopyOnWriteArrayList<String> activeFolders = new CopyOnWriteArrayList<>();
    private final Set<String> connectedFolders = ConcurrentHashMap.newKeySet();
    private final Map<String, String> folderErrors = new ConcurrentHashMap<>();
    private final Map<String, ImapFolderWatcher> watchers = new ConcurrentHashMap<>();
    private final Object supervisorLock = new Object();
    private final Object stateLock = new Object();

    private volatile Thread supervisor;
    private volatile String supervisorError;
    private volatile Instant lastSyncAt;

    public ImapMailboxMonitor(
            VeriMailProperties properties,
            CredentialProvider credentialProvider,
            CodeExtractionService codeExtractionService,
            CodeStorage codeStorage,
            ImapConnectionFactory connectionFactory,
            Clock clock
    ) {
        this.properties = properties;
        this.credentialProvider = credentialProvider;
        this.codeExtractionService = codeExtractionService;
        this.codeStorage = codeStorage;
        this.connectionFactory = connectionFactory;
        this.clock = clock;
    }

    @PostConstruct
    public void start() {
        if (!properties.monitor().enabled()) {
            log.info("[imap] мониторинг почты отключён (verimail.monitor.enabled=false)");
            return;
        }
        if (!running.compareAndSet(false, true)) return;
        supervisor = Thread.ofVirtual().name("mail-supervisor").start(this::supervise);
    }

    @PreDestroy
    public void stop() {
        if (!running.compareAndSet(true, false)) return;
        synchronized (supervisorLock) {
            supervisorLock.notifyAll();
        }
        Thread supervisorThread = supervisor;
        if (supervisorThread != null) supervisorThread.interrupt();
        stopWatchers();
        try {
            if (supervisorThread != null) supervisorThread.join(2000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        activeFolders.clear();
        connectedFolders.clear();
        folderErrors.clear();
        supervisorError = null;
    }

    @Override
    public MailboxStatus getStatus() {
        List<String> folders = List.copyOf(activeFolders);
        String error = supervisorError;
        if (error == null) {
            error = folderErrors.values().stream().findFirst().orElse(null);
        }
        boolean connected = !folders.isEmpty() && folders.stream().allMatch(connectedFolders::contains);

        return new MailboxStatus(
                connected,
                properties.account(),
                lastSyncAt == null ? null : TimeFormat.iso(lastSyncAt),
                error,
                folders
        );
    }

    // -------------------------------------------------------------------------
    // Supervisor: находит папки и запускает наблюдателей
    // -------------------------------------------------------------------------

    private void supervise() {
        int failureStreak = 0;
        String lastLoggedError = null;

        try {
            while (running.get()) {
                try {
                    List<String> folders = discoverFolders();
                    ensureWatchers(folders);

                    supervisorError = null;
                    failureStreak = 0;
                    lastLoggedError = null;

                    synchronized (supervisorLock) {
                        while (running.get()) {
                            supervisorLock.wait(1000);
                        }
                    }
                } catch (InterruptedException e) {
                    if (!running.get()) break;
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception error) {
                    if (!running.get()) break;
                    failureStreak++;
                    String message = FriendlyErrors.message(error);
                    supervisorError = message;
                    if (!message.equals(lastLoggedError)) {
                        log.error("[imap] {}", message);
                        lastLoggedError = message;
                    }
                    sleepQuietly(retryDelayMs(failureStreak));
                }
            }
        } finally {
            stopWatchers();
        }
    }

    private void ensureWatchers(List<String> folders) {
        if (folders.isEmpty()) {
            throw new MailboxMonitorException("В ящике не найдено ни одной папки для чтения.");
        }

        synchronized (stateLock) {
            if (folders.equals(new ArrayList<>(activeFolders))) return;

            stopWatchers();
            activeFolders.clear();
            activeFolders.addAll(folders);
            connectedFolders.clear();
            folderErrors.clear();

            for (String folderName : folders) {
                ImapFolderWatcher watcher = createWatcher(folderName);
                watchers.put(folderName, watcher);
                watcher.start();
            }
        }
    }

    private ImapFolderWatcher createWatcher(String folderName) {
        FolderWatcherEvents events = new FolderWatcherEvents() {
            @Override
            public void onConnected(String folder) {
                handleFolderConnected(folder);
            }

            @Override
            public void onDisconnected(String folder) {
                handleFolderDisconnected(folder);
            }

            @Override
            public void onSync() {
                handleSync();
            }

            @Override
            public void onError(String folder, String message) {
                handleFolderError(folder, message);
            }
        };

        return new ImapFolderWatcher(
                folderName,
                properties,
                credentialProvider,
                codeExtractionService,
                codeStorage,
                connectionFactory,
                clock,
                events
        );
    }

    private List<String> discoverFolders() throws MessagingException {
        String password = credentialProvider.getPassword();
        Store store = connectionFactory.connect(password);

        try {
            List<String> configuredFolders = properties.imap().folders();
            if (configuredFolders != null && !configuredFolders.isEmpty()) {
                return resolveConfiguredFolders(store, configuredFolders);
            }
            return resolveDefaultFolders(store);
        } finally {
            closeQuietly(store);
        }
    }

    private List<String> resolveConfiguredFolders(Store store, List<String> configuredFolders)
            throws MessagingException {
        List<String> folders = new ArrayList<>();
        for (String wanted : configuredFolders) {
            if (wanted == null || wanted.isBlank()) continue;
            Folder folder = store.getFolder(wanted.trim());
            if (folder.exists()) {
                folders.add(folder.getFullName());
            } else {
                log.warn("[imap] папка «{}» не найдена в ящике, пропускаю", wanted);
            }
        }
        return folders;
    }

    private List<String> resolveDefaultFolders(Store store) throws MessagingException {
        List<String> folders = new ArrayList<>();
        Folder inbox = store.getFolder("INBOX");
        folders.add(inbox.exists() ? inbox.getFullName() : "INBOX");

        Folder junkFolder = findJunkFolder(store);
        if (junkFolder != null && !folders.contains(junkFolder.getFullName())) {
            folders.add(junkFolder.getFullName());
        }
        return folders;
    }

    private Folder findJunkFolder(Store store) {
        try {
            Folder[] allFolders = store.getDefaultFolder().list("*");
            for (Folder folder : allFolders) {
                if (isJunkFolder(folder)) return folder;
            }
        } catch (Exception error) {
            log.debug("[imap] не удалось получить список папок: {}", error.getMessage());
        }
        return null;
    }

    private boolean isJunkFolder(Folder folder) {
        if (JUNK_FOLDER_NAME.matcher(folder.getName()).matches()
                || JUNK_FOLDER_NAME.matcher(folder.getFullName()).matches()) {
            return true;
        }
        if (folder instanceof IMAPFolder imapFolder) {
            try {
                String[] attributes = imapFolder.getAttributes();
                if (attributes != null) {
                    for (String attribute : attributes) {
                        if ("\\junk".equalsIgnoreCase(attribute)) return true;
                    }
                }
            } catch (Exception ignored) {
                // атрибуты недоступны — ориентируемся на имя
            }
        }
        return false;
    }

    private void stopWatchers() {
        List<ImapFolderWatcher> watchersToStop;
        synchronized (stateLock) {
            watchersToStop = new ArrayList<>(watchers.values());
            watchers.clear();
        }
        for (ImapFolderWatcher watcher : watchersToStop) watcher.stop();
        for (ImapFolderWatcher watcher : watchersToStop) watcher.join(3000);
        connectedFolders.clear();
    }

    // -------------------------------------------------------------------------
    // Обновление агрегированного состояния
    // -------------------------------------------------------------------------

    private void handleFolderConnected(String folderName) {
        folderErrors.remove(folderName);
        connectedFolders.add(folderName);
        lastSyncAt = clock.instant();
    }

    private void handleFolderDisconnected(String folderName) {
        connectedFolders.remove(folderName);
    }

    private void handleFolderError(String folderName, String message) {
        connectedFolders.remove(folderName);
        folderErrors.put(folderName, message);
    }

    private void handleSync() {
        lastSyncAt = clock.instant();
    }

    private void closeQuietly(Store store) {
        if (store == null || !store.isConnected()) return;
        try {
            store.close();
        } catch (Exception ignored) {
            // соединение уже могло закрыться
        }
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
}
