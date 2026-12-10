package top.niunaijun.blackbox.utils;

import java.io.File;

/**
 * Outbound log uploading is intentionally disabled in AntiGem Box for user privacy.
 */
public class LogSender {
    public static String send(String chatId, File logFile, String caption) {
        Slog.i("LogSender", "External log upload disabled in AntiGem Box");
        return "External log upload is disabled";
    }
}
