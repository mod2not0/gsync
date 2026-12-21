package app.gsync;
import org.junit.Test;
import static org.junit.Assert.*;

public class FileFilterTest {
    @Test public void keepsRecordingsEvenIfProviderUsesGenericMime(){
        assertTrue(FileFilter.audio("c.M4A","application/octet-stream"));
        assertTrue(FileFilter.audio("rec","audio/ogg"));
        assertTrue(FileFilter.audio("rec.amr",null));
        assertFalse(FileFilter.audio("Recording.pdf","application/pdf"));
    }
    @Test public void hiddenMarkersAreIgnored(){
        assertTrue(FileFilter.hidden(".nomedia"));
        assertFalse(FileFilter.hidden("call_rec"));
    }
}
