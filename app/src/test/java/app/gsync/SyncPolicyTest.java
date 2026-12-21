package app.gsync;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static app.gsync.SyncPolicy.Action.*;

public class SyncPolicyTest {
    @Test public void uploadOnlyNeverPullsOrOverwritesADriveEdit() {
        assertEquals(UPLOAD, SyncPolicy.plan("a", null, null, false));
        assertEquals(IGNORE, SyncPolicy.plan(null, "a", "a", false));
        assertEquals(UPLOAD, SyncPolicy.plan("b", "a", "a", false));
        assertEquals(CONFLICT, SyncPolicy.plan("a", "b", "a", false));
    }
    @Test public void twoWayCopiesNewFilesAndAppliesSingleSidedEdits() {
        assertEquals(DOWNLOAD, SyncPolicy.plan(null, "a", null, true));
        assertEquals(UPLOAD, SyncPolicy.plan("a", null, null, true));
        assertEquals(DOWNLOAD, SyncPolicy.plan("a", "b", "a", true));
        assertEquals(UPLOAD, SyncPolicy.plan("b", "a", "a", true));
    }
    @Test public void twoWayProtectsIndependentEditsAndDeletions() {
        assertEquals(SAME, SyncPolicy.plan("a", "a", null, true));
        assertEquals(CONFLICT, SyncPolicy.plan("a", "b", null, true));
        assertEquals(CONFLICT, SyncPolicy.plan("b", "c", "a", true));
        assertEquals(HOLD, SyncPolicy.plan(null, "a", "a", true));
        assertEquals(HOLD, SyncPolicy.plan("a", null, "a", true));
    }
}
