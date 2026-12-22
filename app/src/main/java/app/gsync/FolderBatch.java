package app.gsync;

import java.util.List;

final class FolderBatch {
    static final int SIZE=128;
    private FolderBatch(){}
    interface Reader { List<String> read(String after) throws Exception; }
    interface Consumer { void accept(List<String> names) throws Exception; }
    static void run(Reader reader,Consumer consumer) throws Exception {
        String after=null;
        while(true){
            List<String> names=reader.read(after);
            if(names.isEmpty())return;
            consumer.accept(names);
            after=names.get(names.size()-1);
        }
    }
}
