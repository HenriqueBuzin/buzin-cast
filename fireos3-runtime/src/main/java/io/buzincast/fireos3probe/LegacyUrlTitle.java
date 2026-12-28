package io.buzincast.fireos3probe;

/** Keep only bounded, single-line media metadata. Never fall back to a playback URI. */
final class LegacyUrlTitle {
    private LegacyUrlTitle() {}

    static String display(CharSequence raw) {
        if(raw==null || raw.length()>512)return "";
        StringBuilder text=new StringBuilder(raw.length());
        boolean space=false;
        for(int i=0;i<raw.length();i++) {
            char c=raw.charAt(i);
            if(Character.isWhitespace(c) || Character.isSpaceChar(c) || Character.isISOControl(c)) {
                space=text.length()>0;
                continue;
            }
            if(space) {text.append(' ');space=false;}
            text.append(c);
        }
        String value=text.toString();
        // Some senders use the media URL (including signed query parameters) as the title.
        if(value.contains("://") || value.startsWith("/") ||
                value.contains("?") && value.contains("="))return "";
        return value;
    }
}
