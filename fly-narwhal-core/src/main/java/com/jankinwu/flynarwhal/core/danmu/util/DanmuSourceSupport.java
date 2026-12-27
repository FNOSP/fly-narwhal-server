package com.jankinwu.flynarwhal.core.danmu.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.jankinwu.flynarwhal.core.danmu.model.DanmuModel;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Base64;
import java.security.SecureRandom;
import javax.crypto.Mac;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * Shared parsing and encoding helpers for the HTTP-backed danmu sources.
 * Keeping this in the danmu package avoids leaking source-specific quirks into
 * the search service while still giving every fetcher the same color, mode,
 * HTML and episode-ordinal conventions as the existing platform fetchers.
 */
public final class DanmuSourceSupport {

    private static final char[] BASE64_URL_SAFE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();

    private DanmuSourceSupport() {
    }

    public static String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    public static String urlDecode(String value) {
        try {
            return URLDecoder.decode(value == null ? "" : value, StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return value == null ? "" : value;
        }
    }

    /** Stable, deterministic episode keys sorted numerically and then by title. */
    public static List<Map.Entry<String, String>> sortedEpisodes(Map<String, String> episodeMap) {
        List<Map.Entry<String, String>> entries = new ArrayList<>(episodeMap.entrySet());
        entries.sort(Comparator
                .comparingInt((Map.Entry<String, String> e) -> episodeOrder(e.getKey(), Integer.MAX_VALUE))
                .thenComparing(e -> Objects.toString(e.getKey(), "")));
        return entries;
    }

    private static int episodeOrder(String key, int fallback) {
        int parsed = EpisodeTitleParser.extractEpisodeNumber(key);
        if (parsed > 0) return parsed;
        try {
            return Integer.parseInt(key);
        } catch (Exception ignored) {
            return fallback;
        }
    }

    public static String firstNonBlank(JsonNode node, String... fields) {
        if (node == null || node.isMissingNode() || node.isNull()) return "";
        for (String field : fields) {
            JsonNode value = node.get(field);
            if (value == null || value.isNull()) continue;
            String text = value.asText("");
            if (!text.isBlank()) return text.trim();
        }
        return "";
    }

    public static String htmlText(String value) {
        if (value == null) return "";
        String text = value
                .replaceAll("<[^>]*>", " ")
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'");
        return text.replaceAll("\\s+", " ").trim();
    }

    public static int modeFromPosition(String value, int fallback) {
        if (value == null) return fallback;
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "top", "1", "5" -> 5;
            case "bottom", "2", "4" -> 4;
            case "normal", "right", "scroll", "0" -> 1;
            default -> fallback;
        };
    }

    public static int modeFromPosition(JsonNode value, int fallback) {
        if (value == null || value.isNull()) return fallback;
        if (value.isNumber()) {
            int n = value.asInt();
            return switch (n) {
                case 0 -> 1;
                case 1 -> 5;
                case 2 -> 4;
                case 4 -> 4;
                case 5 -> 5;
                default -> fallback;
            };
        }
        return modeFromPosition(value.asText(""), fallback);
    }

    public static String normalizeColor(JsonNode value) {
        if (value == null || value.isNull()) return "#FFFFFF";
        if (value.isNumber()) return normalizeColor(value.asLong());
        return normalizeColor(value.asText(""));
    }

    public static String normalizeColor(Object value) {
        if (value == null) return "#FFFFFF";
        if (value instanceof Number number) return normalizeColor(number.longValue());
        return normalizeColor(String.valueOf(value));
    }

    public static String normalizeColor(long value) {
        return String.format(Locale.ROOT, "#%06X", value & 0xFFFFFFL);
    }

    public static String normalizeColor(String raw) {
        if (raw == null || raw.isBlank()) return "#FFFFFF";
        String text = raw.trim();
        if (text.startsWith("rgb")) {
            int open = text.indexOf('(');
            int close = text.indexOf(')', Math.max(0, open));
            if (open >= 0 && close > open) {
                String[] parts = text.substring(open + 1, close).split(",");
                if (parts.length >= 3) {
                    try {
                        int r = clamp(Integer.parseInt(parts[0].trim()));
                        int g = clamp(Integer.parseInt(parts[1].trim()));
                        int b = clamp(Integer.parseInt(parts[2].trim()));
                        return normalizeColor((r << 16) | (g << 8) | b);
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        String hex = text.startsWith("#") ? text.substring(1) : text;
        if (hex.length() == 3 && hex.matches("[0-9a-fA-F]{3}")) {
            hex = "" + hex.charAt(0) + hex.charAt(0)
                    + hex.charAt(1) + hex.charAt(1)
                    + hex.charAt(2) + hex.charAt(2);
        }
        if (hex.length() == 8) hex = hex.substring(2);
        if (hex.length() == 6 && hex.matches("[0-9a-fA-F]{6}")) {
            try {
                return normalizeColor(Long.parseLong(hex, 16));
            } catch (NumberFormatException ignored) {
            }
        }
        try {
            return normalizeColor(Long.parseLong(text));
        } catch (NumberFormatException ignored) {
            return "#FFFFFF";
        }
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }

    public static int clampInt(Object value, int fallback, int min, int max) {
        if (value == null) return fallback;
        try {
            long parsed = value instanceof Number n ? n.longValue() : Long.parseLong(String.valueOf(value).trim());
            if (parsed < min) return min;
            if (parsed > max) return max;
            return (int) parsed;
        } catch (Exception ignored) {
            return fallback;
        }
    }

    public static double parseDouble(Object value, double fallback) {
        if (value == null) return fallback;
        try {
            if (value instanceof Number number) {
                double v = number.doubleValue();
                return Double.isFinite(v) ? v : fallback;
            }
            double v = Double.parseDouble(String.valueOf(value).trim());
            return Double.isFinite(v) ? v : fallback;
        } catch (Exception ignored) {
            return fallback;
        }
    }

    public static DanmuModel danmu(String text, double time, int mode, String color) {
        DanmuModel model = new DanmuModel();
        model.setText(text == null ? "" : text.trim());
        model.setTime(Math.max(0, time));
        model.setMode(mode <= 0 ? 1 : mode);
        model.setColor(normalizeColor(color));
        return model;
    }

    public static boolean hasText(DanmuModel model) {
        return model != null && model.getText() != null && !model.getText().isBlank();
    }

    public static String hmacSha256Base64(String key, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getEncoder().encodeToString(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC SHA256 unavailable", e);
        }
    }

    public static String md5Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte b : digest) out.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException("MD5 unavailable", e);
        }
    }

    public static byte[] aesEcbDecrypt(byte[] cipher, byte[] key) {
        try {
            Cipher c = Cipher.getInstance("AES/ECB/PKCS5Padding");
            c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
            return c.doFinal(cipher);
        } catch (Exception e) {
            throw new IllegalStateException("AES ECB decrypt failed", e);
        }
    }

    public static byte[] decodeLanercBase64(String value) {
        String text = value == null ? "" : value.replaceAll("\\s+", "");
        text = text
                .replace('1', '!').replace('5', '@').replace('9', '#')
                .replace('/', '*').replace('-', '&')
                .replace('!', '9').replace('@', '1').replace('#', '5')
                .replace('*', '+').replace('&', '/');
        while (text.length() % 4 != 0) text += "=";
        return Base64.getDecoder().decode(text);
    }

    public static String randomNonce(int length) {
        String alphabet = "abcdefghijklmnopqrstuvwxyz0123456789";
        SecureRandom random = new SecureRandom();
        StringBuilder out = new StringBuilder(length);
        for (int i = 0; i < length; i++) out.append(alphabet.charAt(random.nextInt(alphabet.length())));
        return out.toString();
    }

    public static String trimTrailingSlash(String value) {
        if (value == null) return "";
        String v = value.trim();
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    public static Map<String, String> linkedMap() {
        return new LinkedHashMap<>();
    }
}
