package app.gsync;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class PairStore {
    private final Context context;
    private final SharedPreferences index;
    PairStore(Context c) {
        context=c.getApplicationContext();
        index=context.getSharedPreferences("gsync.index.v2",Context.MODE_PRIVATE);
    }
    SharedPreferences pair(String id) {
        if(id==null || !id.matches("[0-9a-f-]{36}")) throw new IllegalArgumentException("Invalid folder pair");
        return context.getSharedPreferences("gsync.pair."+id,Context.MODE_PRIVATE);
    }
    List<String> ids() {
        ArrayList<String> out=new ArrayList<>();
        try {
            JSONArray a=new JSONArray(index.getString("pairs","[]"));
            for(int i=0;i<a.length();i++){
                String id=a.getString(i);
                if(id.matches("[0-9a-f-]{36}") && !out.contains(id)) out.add(id);
            }
        } catch(JSONException e) { throw new IllegalStateException("Invalid pair index",e); }
        return out;
    }
    boolean contains(String id) { return id!=null && ids().contains(id); }
    String selected() {
        List<String> pairs=ids();
        String id=index.getString("selected",null);
        return pairs.contains(id)? id : pairs.isEmpty()? null : pairs.get(0);
    }
    void select(String id){index.edit().putString("selected",id).apply();}
    private void save(List<String> ids,String selected){
        if(!index.edit().putString("pairs",new JSONArray(ids).toString()).putString("selected",selected).commit())
            throw new IllegalStateException("Couldn't save pair index");
    }
    boolean migrate() {
        synchronized(SyncWorker.CONFIG_LOCK) {
            if(index.getBoolean("migrationDone",false)) return false;
            SharedPreferences old=context.getSharedPreferences("gsync",Context.MODE_PRIVATE);
            String id=old.getString("pair",null);
            if(old.contains("tree") && id!=null && id.matches("[0-9a-f-]{36}")) {
                List<String> ids=ids();
                if(!ids.contains(id)) {
                    SharedPreferences.Editor ed=pair(id).edit();
                    for(Map.Entry<String,?> entry:old.getAll().entrySet()){
                        String k=entry.getKey(); Object v=entry.getValue();
                        if(v instanceof String) ed.putString(k,(String)v);
                        else if(v instanceof Boolean) ed.putBoolean(k,(Boolean)v);
                    }
                    if(!ed.commit()) throw new IllegalStateException("Couldn't migrate folder");
                    ids.add(id);save(ids,id);
                }
            }
            if(!index.edit().putBoolean("migrationDone",true).commit()) throw new IllegalStateException("Couldn't save migration");
            return true;
        }
    }
    String findTree(String uri){
        for(String id:ids()) if(uri.equals(pair(id).getString("tree",null))) return id;
        return null;
    }
    String add(String tree,String label) {
        synchronized(SyncWorker.CONFIG_LOCK){
            String existing=findTree(tree);
            if(existing!=null){select(existing);return existing;}
            List<String> ids=ids();
            String id=UUID.randomUUID().toString();
            String driveLabel=ids.isEmpty() && !oldGSyncUsed() ? "GSync" : "GSync "+id.substring(0,8);
            SharedPreferences.Editor edit=pair(id).edit().putString("tree",tree).putString("label",label)
                .putString("pair",id).putString("driveLabel",driveLabel).putString("status","Ready after Drive sign-in.");
            for(String existingId:ids){
                SharedPreferences existingPair=pair(existingId);
                String account=existingPair.getString("account",null);
                if(account!=null && existingPair.getBoolean("connected",false)){
                    edit.putString("account",account).putBoolean("connected",true)
                        .putString("status","Ready. GSync will verify the existing Drive session.");
                    break;
                }
            }
            if(!edit.commit()) throw new IllegalStateException("Couldn't save pair");
            ids.add(id);save(ids,id);return id;
        }
    }
    private boolean oldGSyncUsed(){return index.getBoolean("hadPairs",false);}
    String remove(String id){
        synchronized(SyncWorker.CONFIG_LOCK){
            List<String> ids=ids();
            ids.remove(id);
            if(!index.edit().putBoolean("hadPairs",true).commit()) throw new IllegalStateException("Couldn't save settings");
            save(ids,ids.isEmpty()?null:ids.get(0));
            String tree=pair(id).getString("tree",null);
            pair(id).edit().clear().commit();
            return tree;
        }
    }
}
