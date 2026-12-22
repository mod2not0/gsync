package app.gsync;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.*;
import org.json.*;

/** One private database per folder pair. Listings are discarded, verified state is durable. */
final class SyncIndex extends SQLiteOpenHelper {
    private final SQLiteDatabase db;
    static String fileName(String pair) { return "gsync-index-" + pair + ".db"; }
    SyncIndex(Context app, String pair, String legacy) throws JSONException {
        super(app, fileName(pair), null, 1);
        db=getWritableDatabase();
        try {
            db.beginTransaction();
            try {
                if(read("SELECT value FROM metadata WHERE name='imported'",null)==null) {
                    JSONObject old=new JSONObject(legacy);
                    for(Iterator<String> it=old.keys();it.hasNext();) {
                        String path=it.next();
                        remember(path,old.getString(path));
                    }
                    db.execSQL("INSERT INTO metadata VALUES ('imported','1')");
                }
                db.delete("entry",null,null);
                db.delete("name",null,null);
                db.setTransactionSuccessful();
            } finally { db.endTransaction(); }
        } catch(JSONException | RuntimeException e) { close(); throw e; }
    }
    @Override public void onCreate(SQLiteDatabase d) {
        d.execSQL("CREATE TABLE metadata(name TEXT PRIMARY KEY,value TEXT NOT NULL)");
        d.execSQL("CREATE TABLE baseline(path TEXT PRIMARY KEY,value TEXT NOT NULL)");
        d.execSQL("CREATE TABLE name(folder INTEGER,name TEXT, PRIMARY KEY(folder,name)) WITHOUT ROWID");
        d.execSQL("CREATE TABLE entry(folder INTEGER,name TEXT,side INTEGER,item TEXT,mime TEXT)");
        d.execSQL("CREATE INDEX by_name ON entry(folder,name,side)");
    }
    @Override public void onUpgrade(SQLiteDatabase d,int oldV,int newV) {
        throw new IllegalStateException("Unknown sync index version");
    }
    private String read(String query,String[] args) {
        try(Cursor c=db.rawQuery(query,args)){return c.moveToFirst()?c.getString(0):null;}
    }
    String last(String path){return read("SELECT value FROM baseline WHERE path=?",new String[]{path});}
    boolean knownFolder(String path){
        // Under SQLite's binary collation, all strings starting with path+'/' are in this interval.
        return read("SELECT path FROM baseline WHERE path>=? AND path<? LIMIT 1",
            new String[]{path+"/",path+"0"})!=null;
    }
    void remember(String path,String value) {
        if(value==null || value.equals(last(path)))return;
        ContentValues row=new ContentValues();
        row.put("path",path);row.put("value",value);
        db.replaceOrThrow("baseline",null,row);
    }
    void beginListing(){db.beginTransaction();}
    void completeListing(){db.setTransactionSuccessful();}
    void endListing(){db.endTransaction();}
    void clearListing(int folder) {
        db.beginTransaction();
        try {
            String[] arg={Integer.toString(folder)};
            db.delete("entry","folder=?",arg);db.delete("name","folder=?",arg);
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
    }
    void entry(int folder,String name,int side,String item,String mime){
        db.execSQL("INSERT OR IGNORE INTO name(folder,name) VALUES (?,?)",new Object[]{folder,name});
        db.execSQL("INSERT INTO entry(folder,name,side,item,mime) VALUES (?,?,?,?,?)",
            new Object[]{folder,name,side,item,mime});
    }
    static final class Entry {
        final int side;final String item,mime;
        Entry(int side,String item,String mime){this.side=side;this.item=item;this.mime=mime;}
    }
    List<Entry> entries(int folder,String name) {
        List<Entry> out=new ArrayList<>();
        // Two entries of a side suffice to spot a duplicate without loading all duplicates.
        for(int side=0;side<3;side++)
            try(Cursor c=db.rawQuery("SELECT item,mime FROM entry WHERE folder=? AND name=? AND side=? LIMIT 2",
                    new String[]{Integer.toString(folder),name,Integer.toString(side)})){
                while(c.moveToNext())out.add(new Entry(side,c.getString(0),c.getString(1)));
            }
        return out;
    }
    List<String> batch(int folder,String after){
        String limit=Integer.toString(FolderBatch.SIZE), f=Integer.toString(folder);
        boolean first=after==null;
        String[] args=first ? new String[]{f,limit} : new String[]{f,after,limit};
        List<String> out=new ArrayList<>(FolderBatch.SIZE);
        try(Cursor c=db.rawQuery("SELECT name FROM name WHERE folder=?"+(first?"":" AND name>?")+" ORDER BY name LIMIT ?",args)){
            while(c.moveToNext())out.add(c.getString(0));
        }
        return out;
    }
}
