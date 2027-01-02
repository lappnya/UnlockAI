package com.lapp.unlockai;

import java.util.ArrayList;
import java.util.List;

/**
 * Puts the outline of a text ("分段小结") into the form that the Samsung Keyboard for China can read.
 *
 * The reply is JSON with a title and a list of sections, each with a heading and a list of points.
 * The keyboard reads it piece by piece and makes mistakes that the China server does not trigger:
 * it shows the headings in the order of the text, and it takes a field name for a point if the end
 * of a list and that name come in one piece. Outside China the points come before their heading,
 * the pieces are longer, and invisible characters can split a field name.
 *
 * So this class hands over the title first and then one whole section at a time, heading first. It
 * goes by the kind of value and not by the field names. Text inside the values stays as it is,
 * including the invisible characters. A reply of any other form is passed on unchanged.
 */
final class TextAiOutline {
    static final String STREAM_END = "<STREAM_REQUEST_END>";
    private static final int MAX_HELD_CHARS = 20000;

    /** Thrown when more text is needed. */
    private static final class Incomplete extends Exception {
        Incomplete() {
            super(null, null, false, false);
        }
    }

    /** Thrown when the reply is not an outline. */
    private static final class Unknown extends Exception {
        Unknown() {
            super(null, null, false, false);
        }
    }

    private enum State { START, SECTIONS, DONE, UNCHANGED }

    private final StringBuilder held = new StringBuilder();
    private State state = State.START;
    private int at;

    /** Takes the next piece of the reply and returns the pieces that the keyboard should get. */
    List<String> next(String piece) {
        List<String> out = new ArrayList<>();
        if (piece == null) {
            out.add("");
            return out;
        }
        if (state == State.UNCHANGED) {
            out.add(piece);
            return out;
        }
        held.append(piece);
        int end = held.indexOf(STREAM_END);
        String tail = null;
        if (end >= 0) {
            tail = held.substring(end);
            held.setLength(end);
        }
        if (state != State.DONE) {
            try {
                read(out);
            } catch (Incomplete e) {
                if (held.length() > MAX_HELD_CHARS) {
                    giveUp(out);
                }
            } catch (Unknown e) {
                giveUp(out);
            }
        }
        if (end >= 0) {
            giveUp(out);
            out.add(tail);
        } else if (state == State.DONE && held.length() > MAX_HELD_CHARS) {
            int keep = STREAM_END.length() - 1;
            held.delete(0, held.length() - keep);
        }
        if (out.isEmpty()) {
            out.add("");
        }
        return out;
    }

    /** Hands over what is left as it came. */
    private void giveUp(List<String> out) {
        if (state != State.DONE && held.length() > 0) {
            out.add(held.toString());
        }
        held.setLength(0);
        state = State.UNCHANGED;
    }

    private void read(List<String> out) throws Incomplete, Unknown {
        if (state == State.START) {
            at = 0;
            expect('{');
            string();
            expect(':');
            String title = string();
            expect(',');
            string();
            expect(':');
            expect('[');
            if (peek() != '{') {
                throw new Unknown();
            }
            out.add("{\"title\":\"" + title + "\",\"contents\":[");
            state = State.SECTIONS;
            held.delete(0, at);
        }
        while (state == State.SECTIONS) {
            at = 0;
            if (peek() == ',') {
                at++;
            }
            if (peek() == ']') {
                at++;
                held.delete(0, at);
                state = State.DONE;
                break;
            }
            String section = section();
            out.add(section);
            held.delete(0, at);
        }
    }

    private String section() throws Incomplete, Unknown {
        String heading = null;
        List<String> points = null;
        expect('{');
        while (true) {
            string();
            expect(':');
            char kind = peek();
            if (kind == '"' && heading == null) {
                heading = string();
            } else if (kind == '[' && points == null) {
                points = strings();
            } else {
                throw new Unknown();
            }
            if (peek() == '}') {
                at++;
                break;
            }
            expect(',');
        }
        StringBuilder section = new StringBuilder("{");
        if (heading != null && !isEmpty(heading)) {
            // The keyboard stops reading at an empty heading.
            section.append("\"subheading\":\"").append(heading).append("\",");
        }
        section.append("\"details\":[");
        if (points != null) {
            for (int i = 0; i < points.size(); i++) {
                section.append(i == 0 ? "\"" : ",\"").append(points.get(i)).append('"');
            }
        }
        return section.append("]},").toString();
    }

    private List<String> strings() throws Incomplete, Unknown {
        List<String> list = new ArrayList<>();
        expect('[');
        if (peek() == ']') {
            at++;
            return list;
        }
        while (true) {
            list.add(string());
            if (peek() == ']') {
                at++;
                return list;
            }
            expect(',');
        }
    }

    /** The text between two quotes, still escaped. A quote inside the text gets its escape. */
    private String string() throws Incomplete, Unknown {
        expect('"');
        StringBuilder text = new StringBuilder();
        while (true) {
            if (at >= held.length()) {
                throw new Incomplete();
            }
            char c = held.charAt(at++);
            if (c == '\\') {
                // Invisible characters can also come between the two parts of an escape.
                while (at < held.length() && isInvisible(held.charAt(at))) {
                    text.append(held.charAt(at++));
                }
                if (at >= held.length()) {
                    throw new Incomplete();
                }
                text.append(c).append(held.charAt(at++));
            } else if (c != '"') {
                text.append(c);
            } else if (",:]}".indexOf(peek()) >= 0) {
                return text.toString();
            } else {
                text.append("\\\"");
            }
        }
    }

    private void expect(char wanted) throws Incomplete, Unknown {
        if (peek() != wanted) {
            throw new Unknown();
        }
        at++;
    }

    /** The next character that is neither a space nor invisible. */
    private char peek() throws Incomplete {
        while (at < held.length()) {
            char c = held.charAt(at);
            if (!Character.isWhitespace(c) && !isInvisible(c)) {
                return c;
            }
            at++;
        }
        throw new Incomplete();
    }

    private static boolean isInvisible(char c) {
        return Character.getType(c) == Character.FORMAT;
    }

    private static boolean isEmpty(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isWhitespace(text.charAt(i)) && !isInvisible(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }
}
