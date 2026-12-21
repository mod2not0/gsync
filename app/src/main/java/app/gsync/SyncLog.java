package app.gsync;

import android.content.SharedPreferences;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

final class SyncLog {
    private static final DateTimeFormatter FORMAT=DateTimeFormatter.ofPattern("MM-dd HH:mm:ss");
    private static final int MAX=12000;
    private SyncLog(){}
    static synchronized void add(SharedPreferences p,String message) {
        String line=LocalDateTime.now().format(FORMAT)+"  "+message+"\n";
        p.edit().putString("log",append(p.getString("log",""),line)).apply();
    }
    static String append(String current,String line){
        String result=current+line.replace("\r","").replace("\u0000","");
        if(result.length()<=MAX) return result;
        int cut=result.indexOf('\n',result.length()-MAX);
        return cut>=0?result.substring(cut+1):result.substring(result.length()-MAX);
    }
}
