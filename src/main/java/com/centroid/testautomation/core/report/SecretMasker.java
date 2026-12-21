package com.centroid.testautomation.core.report;

import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Masks registered secret values (passwords, tokens) in anything that may be logged or reported. */
public final class SecretMasker {

    private static final String MASK = "******";
    private static final Set<String> SECRETS = ConcurrentHashMap.newKeySet();

    private SecretMasker() {
    }

    public static void register(String secret) {
        if (secret != null && secret.length() >= 3) {
            SECRETS.add(secret);
        }
    }

    public static boolean isSecretKey(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        return k.contains("password") || k.contains("secret") || k.contains("token") || k.endsWith(".pwd");
    }

    public static String mask(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = text;
        for (String secret : SECRETS) {
            result = result.replace(secret, MASK);
        }
        return result;
    }
}
