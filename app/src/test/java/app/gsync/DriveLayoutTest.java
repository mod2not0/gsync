package app.gsync;
import org.junit.Test;
import static org.junit.Assert.*;

public class DriveLayoutTest {
    @Test public void reusesOnlyManagedRootOrOriginalLegacyBackup(){
        assertTrue(DriveLayout.canReuseRoot("Renamed","root",null));
        assertTrue(DriveLayout.canReuseRoot("GSync",null,"deadbeef-aaaa-bbbb-cccc-001122334455"));
        assertFalse(DriveLayout.canReuseRoot("GSync",null,null));
        assertFalse(DriveLayout.canReuseRoot("GSync aabbccdd",null,"deadbeef-aaaa-bbbb-cccc-001122334455"));
        assertTrue(DriveLayout.isContainer("pair-container"));
        assertFalse(DriveLayout.isContainer(""));
    }
    @Test public void picksReadableUniqueNamesWithoutLocalFullPath(){
        assertEquals("Recordings (deadbeef)",DriveLayout.pairLabel("primary:Documents/Recordings","deadbeef-aaaa-bbbb-cccc-001122334455"));
        assertEquals("Android folder (deadbeef)",DriveLayout.pairLabel("primary:","deadbeef-aaaa-bbbb-cccc-001122334455"));
    }
}
