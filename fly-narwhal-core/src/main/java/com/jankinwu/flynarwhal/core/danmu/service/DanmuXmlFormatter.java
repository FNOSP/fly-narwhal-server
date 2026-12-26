package com.jankinwu.flynarwhal.core.danmu.service;

import com.jankinwu.flynarwhal.core.danmu.model.DanmuModel;

import java.util.List;
import java.util.Map;

public final class DanmuXmlFormatter {
    private DanmuXmlFormatter() {
    }

    public static String toXml(List<DanmuModel> list) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        sb.append("<i>\n");
        for (DanmuModel d : list) {
            sb.append(list2Xml(d)).append("\n");
        }
        sb.append("</i>");
        return sb.toString();
    }

    private static String list2Xml(DanmuModel data) {
        String color = data.getColor();
        int colorInt;
        colorInt = parseColor(color);

        Map<String, Object> style = data.getStyle();
        int size = 25;
        if (style != null && style.get("size") != null) {
            Object v = style.get("size");
            if (v instanceof Number) {
                size = ((Number) v).intValue();
            } else {
                try {
                    size = Integer.parseInt(v.toString());
                } catch (Exception ignored) {
                }
            }
        }

        String text = escapeXml(data.getText());
        int time = (int) data.getTime();
        int mode = data.getMode();
        return "    <d p=\"" + time + "," + mode + "," + size + "," + colorInt + ",0,0,0,0\">" + text + "</d>";
    }

    private static int parseColor(String raw) {
        if (raw == null || raw.isBlank()) return 0xFFFFFF;
        String color = raw.trim();
        if (color.startsWith("#")) color = color.substring(1);
        if (color.length() == 3) {
            color = "" + color.charAt(0) + color.charAt(0)
                    + color.charAt(1) + color.charAt(1)
                    + color.charAt(2) + color.charAt(2);
        }
        if (color.length() == 8) color = color.substring(2);
        if (!color.matches("[0-9a-fA-F]{6}")) return 0xFFFFFF;
        try {
            return Integer.parseInt(color, 16) & 0xFFFFFF;
        } catch (NumberFormatException e) {
            return 0xFFFFFF;
        }
    }

    private static String escapeXml(String text) {
        if (text == null) return "";
        return text
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }
}

