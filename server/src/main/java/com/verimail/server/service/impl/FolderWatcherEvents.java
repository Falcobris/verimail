package com.verimail.server.service.impl;

/**
 * События наблюдателя за одной IMAP-папкой для агрегации состояния монитора.
 */
interface FolderWatcherEvents {

    void onConnected(String folderName);

    void onDisconnected(String folderName);

    void onSync();

    void onError(String folderName, String message);
}
