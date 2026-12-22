package app.gsync;

import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class FolderBatchTest {
    @Test public void largeSortedFolderVisitsEachNameExactlyOnce() throws Exception {
        List<String> source=new ArrayList<>();
        for(int i=0;i<10003;i++)source.add(String.format(Locale.ROOT,"recording-%05d.m4a",i));
        List<String> visited=new ArrayList<>();
        int[] batches={0};
        FolderBatch.run(after->{
            int first=after==null?0:Collections.binarySearch(source,after)+1;
            return source.subList(first,Math.min(first+FolderBatch.SIZE,source.size()));
        },batch->{
            assertTrue(batch.size()<=128);
            batches[0]++;
            visited.addAll(batch);
        });
        assertEquals(79,batches[0]);
        assertEquals(source,visited);
    }
    @Test public void incompleteBatchStopsProcessing() {
        int[] requests={0};
        assertThrows(java.io.IOException.class,()->FolderBatch.run(
            after->{requests[0]++;return Collections.singletonList("recording.m4a");},
            names->{throw new java.io.IOException("interrupted");}));
        assertEquals(1,requests[0]);
    }
    @Test public void emptyFolderDoesNotStartABatch() throws Exception {
        FolderBatch.run(after->Collections.emptyList(),names->fail("empty listing was processed"));
    }
}
