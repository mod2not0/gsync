package app.gsync;

import java.util.Locale;
import java.util.Set;

final class FileFilter {
    private static final Set<String> AUDIO=new java.util.HashSet<>(java.util.Arrays.asList(
        "m4a","aac","amr","mp3","wav","flac","ogg","opus","3gp","aiff","wma","m4b","awb"));
    private FileFilter(){}
    static boolean hidden(String name){return name.startsWith(".");}
    static boolean audio(String name,String mime) {
        if(mime!=null && mime.toLowerCase(Locale.ROOT).startsWith("audio/")) return true;
        int dot=name.lastIndexOf('.');
        return dot>=0 && AUDIO.contains(name.substring(dot+1).toLowerCase(Locale.ROOT));
    }
}
