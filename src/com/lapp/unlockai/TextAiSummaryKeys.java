package com.lapp.unlockai;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Gives a web page summary the key names that the Samsung Browser for China looks for.
 *
 * The reply is JSON with a title and a list of sentences. Outside China the model sometimes makes up
 * its own name for the list, mostly for long pages. The browser shows an error unless it finds
 * "title" and "summary". So this class goes by the position: the first text is the title, and the
 * list right after it is the summary. The browser does not allow a space before the colon either.
 */
final class TextAiSummaryKeys {
    static final String STREAM_END = "<STREAM_REQUEST_END>";
    private static final int MAX_START_CHARS = 4000;

    private static final Pattern START = Pattern.compile(
            "\\{\\s*\"([^\"]{1,60})\"\\s*:\\s*\"(.*?)\"\\s*,\\s*\"([^\"]{1,60})\"\\s*:\\s*\\[",
            Pattern.DOTALL);

    private final boolean streaming;
    private final StringBuilder held = new StringBuilder();
    private boolean done;

    TextAiSummaryKeys(boolean streaming) {
        this.streaming = streaming;
    }

    /**
     * Takes the next piece of the reply and returns what the browser should get instead. The start
     * is held back until both names are known. That is empty at first, which the browser skips.
     */
    String next(String piece) {
        if (piece == null) {
            return "";
        }
        if (done) {
            return piece;
        }
        held.append(piece);
        Matcher start = START.matcher(held);
        boolean found = start.find();
        if (!found && streaming && !piece.contains(STREAM_END)
                && held.length() < MAX_START_CHARS) {
            return "";
        }
        done = true;
        if (found && !"queries".equals(start.group(3))) {
            held.replace(start.start(), start.end(),
                    "{ \"title\": \"" + start.group(2) + "\", \"summary\": [");
        }
        return held.toString();
    }
}
