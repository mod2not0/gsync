package app.gsync;

import org.junit.Test;
import static org.junit.Assert.*;

public class SyncLogTest {
    @Test public void retainsRecentCompleteLinesWithinLimit(){
        String log="";
        for(int i=0;i<500;i++) log=SyncLog.append(log, "entry "+i+" with diagnostic information\n");
        assertTrue(log.length()<=12000);
        assertTrue(log.startsWith("entry "));
        assertTrue(log.endsWith("entry 499 with diagnostic information\n"));
        assertFalse(log.contains("entry 0 "));
    }
}
