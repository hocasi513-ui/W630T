package com.kangseongsig.w630t;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 1.0.3 — AI 회의록. Gemini 가 회의 녹음 오디오를 듣고 정리한 네 가지 내용을 담는다.
 *
 * <ul>
 *   <li>{@code summary} — ① 핵심 요약</li>
 *   <li>{@code decisions} — ② 주요 결정 사항</li>
 *   <li>{@code actionItems} — ③ 할 일(Action Items)</li>
 *   <li>{@code fullNotes} — ④ 전체 내용 정리</li>
 * </ul>
 *
 * 모델이 JSON 하나만 돌려주면 {@link #parseModelText(String)} 가 꺼내고, JSON 이 아니거나
 * 깨져 있으면 받은 글 전체를 ④ 전체 내용 정리에 넣어 회의록을 잃지 않는다.
 */
public final class MeetingMinutes {

    public static final String SECTION_SUMMARY = "① 핵심 요약";
    public static final String SECTION_DECISIONS = "② 주요 결정 사항";
    public static final String SECTION_ACTIONS = "③ 할 일 (Action Items)";
    public static final String SECTION_FULL = "④ 전체 내용 정리";

    public final String summary;
    public final List<String> decisions;
    public final List<String> actionItems;
    public final String fullNotes;

    public MeetingMinutes(String summary, List<String> decisions, List<String> actionItems,
                          String fullNotes) {
        this.summary = summary == null ? "" : summary.trim();
        this.decisions = cleanList(decisions);
        this.actionItems = cleanList(actionItems);
        this.fullNotes = fullNotes == null ? "" : fullNotes.trim();
    }

    private static List<String> cleanList(List<String> values) {
        List<String> out = new ArrayList<>();
        if (values == null) {
            return Collections.unmodifiableList(out);
        }
        for (String value : values) {
            if (value == null) {
                continue;
            }
            String trimmed = value.trim();
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** 네 항목이 모두 비어 있으면 빈 회의록. */
    public boolean isEmpty() {
        return summary.isEmpty() && decisions.isEmpty() && actionItems.isEmpty()
                && fullNotes.isEmpty();
    }

    /** JSONObject 로 바꾼다(회의록 저장용). */
    public JSONObject toJson() throws Exception {
        JSONObject root = new JSONObject();
        root.put("summary", summary);
        root.put("decisions", new JSONArray(decisions));
        root.put("action_items", new JSONArray(actionItems));
        root.put("full_notes", fullNotes);
        return root;
    }

    /** 저장된 JSONObject 에서 회의록을 꺼낸다. 없거나 깨졌으면 null. */
    public static MeetingMinutes fromJson(JSONObject root) {
        if (root == null) {
            return null;
        }
        MeetingMinutes minutes = new MeetingMinutes(
                root.optString("summary", ""),
                stringList(root.optJSONArray("decisions")),
                stringList(root.optJSONArray("action_items")),
                root.optString("full_notes", ""));
        return minutes.isEmpty() ? null : minutes;
    }

    private static List<String> stringList(JSONArray array) {
        List<String> out = new ArrayList<>();
        if (array == null) {
            return out;
        }
        for (int i = 0; i < array.length(); i++) {
            String value = array.optString(i, "");
            if (value != null && !value.trim().isEmpty()) {
                out.add(value.trim());
            }
        }
        return out;
    }

    /**
     * 화면·복사·공유·파일 저장에 쓰는 한국어 글. 네 절을 항상 같은 순서로 보여 준다.
     */
    public String toPlainText() {
        StringBuilder sb = new StringBuilder();
        sb.append(SECTION_SUMMARY).append('\n');
        sb.append(summary.isEmpty() ? "—" : summary).append("\n\n");

        sb.append(SECTION_DECISIONS).append('\n');
        appendBullets(sb, decisions);

        sb.append('\n').append(SECTION_ACTIONS).append('\n');
        appendBullets(sb, actionItems);

        sb.append('\n').append(SECTION_FULL).append('\n');
        sb.append(fullNotes.isEmpty() ? "—" : fullNotes);
        return sb.toString().trim();
    }

    private static void appendBullets(StringBuilder sb, List<String> items) {
        if (items.isEmpty()) {
            sb.append("— 없음\n");
            return;
        }
        for (String item : items) {
            sb.append("• ").append(item).append('\n');
        }
    }

    /**
     * Gemini 답변 글에서 회의록을 꺼낸다.
     *
     * <p>코드 블록(```json … ```)이나 앞뒤 설명이 섞여도 첫 '{' 부터 마지막 '}' 까지의
     * JSON 객체를 찾아 읽는다. 키 이름이 조금 달라도(decisions/decision_items,
     * action_items/actionItems/todos, full_notes/fullNotes/details) 받아 준다.
     * JSON 을 찾지 못하거나 항목이 모두 비면 받은 글 전체를 ④ 전체 내용 정리에 넣는다.
     */
    public static MeetingMinutes parseModelText(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) {
            return null;
        }
        String candidate = extractJsonObject(text);
        if (candidate != null) {
            try {
                JSONObject root = new JSONObject(candidate);
                String summary = firstString(root, "summary", "핵심 요약", "핵심요약");
                List<String> decisions = firstList(root,
                        "decisions", "decision_items", "decisionItems", "주요 결정 사항", "결정사항");
                List<String> actions = firstList(root,
                        "action_items", "actionItems", "todos", "to_dos", "todo", "할 일", "할일");
                String full = firstString(root, "full_notes", "fullNotes", "details", "content",
                        "전체 내용 정리", "전체내용", "notes");
                MeetingMinutes minutes = new MeetingMinutes(summary, decisions, actions, full);
                if (!minutes.isEmpty()) {
                    return minutes;
                }
            } catch (Exception ignored) {
                // JSON 이 깨졌으면 받은 글 전체를 아래에서 ④ 에 넣는다.
            }
        }
        return new MeetingMinutes("", Collections.<String>emptyList(),
                Collections.<String>emptyList(), text);
    }

    /** 글에서 첫 '{' 와 마지막 '}' 사이를 꺼낸다. 없으면 null. */
    static String extractJsonObject(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return text.substring(start, end + 1);
    }

    private static String firstString(JSONObject root, String... keys) {
        for (String key : keys) {
            if (!root.has(key) || root.isNull(key)) {
                continue;
            }
            Object value = root.opt(key);
            if (value instanceof JSONArray) {
                List<String> list = stringList((JSONArray) value);
                if (!list.isEmpty()) {
                    StringBuilder sb = new StringBuilder();
                    for (String item : list) {
                        if (sb.length() > 0) {
                            sb.append('\n');
                        }
                        sb.append(item);
                    }
                    return sb.toString();
                }
            } else if (value != null) {
                String s = String.valueOf(value).trim();
                if (!s.isEmpty()) {
                    return s;
                }
            }
        }
        return "";
    }

    private static List<String> firstList(JSONObject root, String... keys) {
        for (String key : keys) {
            if (!root.has(key) || root.isNull(key)) {
                continue;
            }
            Object value = root.opt(key);
            if (value instanceof JSONArray) {
                List<String> list = stringList((JSONArray) value);
                if (!list.isEmpty()) {
                    return list;
                }
            } else if (value != null) {
                List<String> list = splitLines(String.valueOf(value));
                if (!list.isEmpty()) {
                    return list;
                }
            }
        }
        return new ArrayList<>();
    }

    /** 문자열 하나를 줄 단위 목록으로 나눈다. 앞의 "- ", "• ", "1. " 표시는 뗀다. */
    static List<String> splitLines(String value) {
        List<String> out = new ArrayList<>();
        if (value == null) {
            return out;
        }
        for (String line : value.split("\\r?\\n")) {
            String item = line.trim();
            while (item.startsWith("-") || item.startsWith("•") || item.startsWith("*")) {
                item = item.substring(1).trim();
            }
            int dot = item.indexOf(". ");
            if (dot > 0 && dot <= 3 && item.substring(0, dot).matches("\\d+")) {
                item = item.substring(dot + 2).trim();
            }
            if (!item.isEmpty()) {
                out.add(item);
            }
        }
        return out;
    }
}
