package com.jankinwu.flynarwhal.core.danmu.model;

import lombok.Data;
import lombok.experimental.Accessors;

import java.util.HashMap;
import java.util.Map;

@Data
@Accessors(chain = true)
public class DanmuModel {
    private String text = "";
    private double time = 0;
    private int mode = 0;
    private String color = "#FFFFFF";
    private boolean border = false;
    private Map<String, Object> style = new HashMap<>();
    private Map<String, Object> other = new HashMap<>();

    public Map<String, Object> toDict() {
        String normalizedColor = normalizeColor(color);
        String cleanText = text == null ? "" : text.replace("&#", "").replaceAll("[\\p{Cntrl}&&[^\\t\\n\\r]]", "");
        Map<String, Object> dict = new HashMap<>();
        dict.put("text", cleanText);
        dict.put("time", Double.isFinite(time) ? Math.max(0, (int) time) : 0);
        dict.put("mode", mode <= 0 ? 1 : mode);
        dict.put("color", normalizedColor);
        dict.put("border", border);
        dict.put("style", style);
        return dict;
    }

    private static String normalizeColor(String raw) {
        if (raw == null || raw.isBlank()) return "#FFFFFF";
        String value = raw.trim();
        if (value.startsWith("#")) value = value.substring(1);
        if (value.length() == 3) {
            value = "" + value.charAt(0) + value.charAt(0)
                    + value.charAt(1) + value.charAt(1)
                    + value.charAt(2) + value.charAt(2);
        }
        try {
            int colorInt = Integer.parseInt(value, 16) & 0xFFFFFF;
            return String.format("#%06X", colorInt);
        } catch (NumberFormatException e) {
            return "#FFFFFF";
        }
    }
}
