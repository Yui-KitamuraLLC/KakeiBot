package pro.eng.yui.app.kakeibot.domain.model;

import java.net.URI;
import java.util.regex.Pattern;

public final class SpreadsheetId {
    private static final String ID = "[A-Za-z0-9_-]{1,256}";
    private static final Pattern SHEETS_PATH = Pattern.compile(
            "/spreadsheets/(?:u/[0-9]+/)?d/(" + ID + ")(?:/(?:edit|view|preview|copy))?/?");

    private SpreadsheetId() {
    }

    public static String parse(String input) {
        String value = input.strip();
        if (isValid(value)) {
            return value;
        }
        URI url = URI.create(value);
        if (!"https".equalsIgnoreCase(url.getScheme())
                || !"docs.google.com".equalsIgnoreCase(url.getRawAuthority())) {
            throw new IllegalArgumentException("Invalid Google Sheets URL.");
        }
        var path = SHEETS_PATH.matcher(url.getRawPath());
        if (!path.matches()) {
            throw new IllegalArgumentException("Invalid Google Sheets URL.");
        }
        return path.group(1);
    }

    public static boolean isValid(String value) {
        return value.matches(ID);
    }
}
