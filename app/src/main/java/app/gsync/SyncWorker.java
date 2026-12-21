package app.gsync;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import androidx.annotation.NonNull;
import androidx.work.*;
import com.google.android.gms.auth.api.identity.*;
import com.google.android.gms.tasks.Tasks;
import java.io.*;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.*;

public final class SyncWorker extends Worker {
    static final Object CONFIG_LOCK = new Object();
    private static final AtomicBoolean BUSY=new AtomicBoolean();
    private static final String TEMP=".gsync-";
    private final Context app;
    private final SharedPreferences p;
    private final ContentResolver resolver;
    private volatile Drive drive;
    private String pair, account, rootId;
    private Uri tree;
    private JSONObject baseline;
    private boolean twoWay;
    private int up,down,hold,skip;
    private final LinkedHashSet<String> conflicts=new LinkedHashSet<>();
    private static final class Relink extends IOException {}
    private static final class Local {
        private final Uri uri; private final String name,mime; private final boolean folder;
        Local(Uri u,String n,String m,boolean d){uri=u;name=n;mime=m;folder=d;}
        Uri uri(){return uri;} String name(){return name;} String mime(){return mime;} boolean folder(){return folder;}
    }
    public SyncWorker(@NonNull Context context,@NonNull WorkerParameters params) {
        super(context,params);
        app=context.getApplicationContext();
        p=app.getSharedPreferences(MainActivity.PREFS,Context.MODE_PRIVATE);
        resolver=app.getContentResolver();
    }
    static boolean busy(){ return BUSY.get(); }
    @Override public void onStopped(){ Drive d=drive; if(d!=null) d.cancel(); }
    @NonNull @Override public Result doWork() {
        if(!BUSY.compareAndSet(false,true)) return Result.retry();
        try{
            synchronized(CONFIG_LOCK) {
                String t=p.getString("tree",null);
                pair=p.getString("pair",null);
                if(t==null || pair==null || !p.getBoolean("connected",false)) return Result.failure();
                tree=Uri.parse(t);
                twoWay=p.getBoolean("twoWay",false);
                baseline=new JSONObject(p.getString("baseline","{}"));
                rootId=p.getString("driveId",null);
            }
            note("Syncing…");
            AuthorizationResult grant=Tasks.await(Identity.getAuthorizationClient(app)
                .authorize(MainActivity.request(twoWay)),30,TimeUnit.SECONDS);
            if(grant.hasResolution() || grant.getAccessToken()==null) throw new Relink();
            drive=new Drive(grant.getAccessToken());
            account=drive.account();
            synchronized(CONFIG_LOCK) {
                check();
                String expected=p.getString("account",null);
                if(expected!=null && !expected.equals(account)) throw new Relink();
                if(!p.edit().putString("account",account).commit()) throw new IOException("Couldn't pin Drive account");
            }
            Uri root=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
            try(Cursor c=resolver.query(root,new String[]{Document.COLUMN_MIME_TYPE},null,null,null)) {
                if(c==null || !c.moveToFirst() || !Document.MIME_TYPE_DIR.equals(c.getString(0)))
                    throw new SecurityException("Folder missing");
            }
            if(rootId==null) {
                String id=drive.root(p.getString("driveLabel","GSync"),pair);
                synchronized(CONFIG_LOCK) {
                    check();
                    if(!p.edit().putString("driveId",id).commit()) throw new IOException("Couldn't save Drive folder");
                }
                rootId=id;
            } else {
                JSONObject r=drive.get(rootId);
                if(r.optBoolean("trashed") || !Drive.FOLDER.equals(r.optString("mimeType"))) {
                    note("The GSync Drive folder is missing or in Trash. Restore it before syncing.");
                    return Result.failure();
                }
            }
            reconcile(root,rootId,"",0);
            String when=LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd MMM, HH:mm"));
            note("Last sync: "+when+"\nUploaded "+up+"  ·  Downloaded "+down+"\nConflicts "
                +conflicts.size()+"  ·  Deletions held "+hold+"  ·  Unsupported "+skip+
                (conflicts.isEmpty() ? "" : "\nReview: "+String.join(", ",conflicts.stream().limit(6).toArray(String[]::new))));
            return Result.success();
        } catch(Relink e) {
            note("Reconnect Google Drive using the original account and approve the selected sync mode.");
            return Result.failure();
        } catch(SecurityException e) {
            note("Android folder access was lost. Choose the folder again.");
            return Result.failure();
        } catch(Drive.HttpError e) {
            if(e.code==401 || e.code==403) {
                note("Drive denied access (HTTP "+e.code+"). Check authorization, quota and Drive API setup.");
                return Result.failure();
            }
            if(e.code==404) {
                note("A Drive file or folder changed or is no longer available. Check Drive before retrying.");
                return Result.failure();
            }
            note("Drive returned HTTP "+e.code+". Completed copies are kept.");
            return e.code==429 || e.code>=500 ? Result.retry() : Result.failure();
        } catch(java.util.concurrent.ExecutionException e) {
            note("Google authorization failed. Reconnect Drive or check OAuth setup.");
            return Result.failure();
        } catch(Exception e) {
            if(!isStopped()) note("Sync interrupted. Completed copies are kept. Check the selected folders and try again.");
            return isStopped() || e instanceof JSONException ? Result.failure() : Result.retry();
        } finally { BUSY.set(false); }
    }
    private void check() throws IOException {
        if(isStopped() || Thread.currentThread().isInterrupted() || !Objects.equals(pair,p.getString("pair",null))
               || twoWay!=p.getBoolean("twoWay",false)) throw new InterruptedIOException();
    }
    private void note(String s){
        synchronized(CONFIG_LOCK){
            if(!isStopped() && Objects.equals(pair,p.getString("pair",null)))
                p.edit().putString("status",s).apply();
        }
    }
    private void remember(String path,String hash) throws IOException,JSONException {
        if(hash.equals(baseline.optString(path))) return;
        baseline.put(path,hash);
        synchronized(CONFIG_LOCK) {
            check();
            if(!p.edit().putString("baseline",baseline.toString()).commit()) throw new IOException("Couldn't save sync state");
        }
    }
    private boolean knownFolder(String path){
        if(baseline.has(path+"/")) return true;
        for(Iterator<String> i=baseline.keys();i.hasNext();) if(i.next().startsWith(path+"/")) return true;
        return false;
    }
    private static boolean safe(String name){
        return name!=null && !name.trim().isEmpty() && !name.equals(".") && !name.equals("..")
            && name.indexOf('/')<0 && name.indexOf((char)0)<0 && !name.startsWith(TEMP);
    }
    private Map<String,List<Local>> localChildren(Uri parent) throws IOException {
        Uri query=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getDocumentId(parent));
        Map<String,List<Local>> out=new TreeMap<>();
        try(Cursor c=resolver.query(query,new String[]{Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE},null,null,null)){
            if(c==null) throw new IOException("Couldn't list phone folder");
            while(c.moveToNext()){
                check();
                String id=c.getString(0),name=c.getString(1),type=c.getString(2);
                if(id==null || name==null || type==null) throw new IOException("Incomplete phone folder listing");
                Local f=new Local(DocumentsContract.buildDocumentUriUsingTree(tree,id),name,type,
                        Document.MIME_TYPE_DIR.equals(type));
                out.computeIfAbsent(name,x->new ArrayList<>()).add(f);
            }
        }
        return out;
    }
    private void reconcile(Uri localDir,String remoteDir,String prefix,int depth) throws Exception {
        check();
        if(depth>32){ skip++; return; }
        Map<String,List<Local>> allLocal=localChildren(localDir);
        Map<String,List<JSONObject>> allRemote=new TreeMap<>();
        for(JSONObject r:drive.children(remoteDir))
            allRemote.computeIfAbsent(r.getString("name"),x->new ArrayList<>()).add(r);
        TreeSet<String> names=new TreeSet<>(allLocal.keySet()); names.addAll(allRemote.keySet());
        for(String name:names){
            check();
            if(!safe(name)){skip++; continue;}
            String path=prefix+name;
            List<Local> l=allLocal.getOrDefault(name,Collections.emptyList());
            List<JSONObject> r=allRemote.getOrDefault(name,Collections.emptyList());
            if(l.size()>1 || r.size()>1){conflicts.add(path); continue;}
            Local lf=l.isEmpty()?null:l.get(0);
            JSONObject rf=r.isEmpty()?null:r.get(0);
            boolean dLocal=lf!=null && lf.folder(), dRemote=rf!=null && Drive.FOLDER.equals(rf.optString("mimeType"));
            if(dLocal || dRemote){
                if(lf!=null && rf!=null && dLocal!=dRemote) {conflicts.add(path);continue;}
                if(lf==null && !twoWay) continue;
                if((lf==null || rf==null) && twoWay && knownFolder(path)){hold++;continue;}
                Uri nextLocal=lf!=null ? lf.uri() : create(localDir,Document.MIME_TYPE_DIR,name);
                String nextRemote=rf!=null ? rf.getString("id") : drive.mkdir(remoteDir,name,null).getString("id");
                remember(path+"/","folder");
                reconcile(nextLocal,nextRemote,path+"/",depth+1);
                continue;
            }
            String remote=rf==null ? null : rf.optString("sha256Checksum","");
            if(remote!=null && (remote.length()!=64 || rf.optString("mimeType").startsWith("application/vnd.google-apps."))){
                if(lf!=null) conflicts.add(path); else if(twoWay) skip++;
                continue;
            }
            if(lf==null && !twoWay) continue;
            String local=lf==null ? null : digest(open(lf.uri()));
            String last=baseline.optString(path,null);
            switch(SyncPolicy.plan(local,remote,last,twoWay)){
                case SAME: remember(path,local); break;
                case CONFLICT: conflicts.add(path); break;
                case HOLD: hold++; break;
                case IGNORE: break;
                case UPLOAD:
                    if(!upload(lf,rf,local,remote,remoteDir)) {conflicts.add(path); break;}
                    remember(path,local);up++;break;
                case DOWNLOAD:
                    if(!download(localDir,name,lf,rf,local,remote)) {conflicts.add(path); break;}
                    remember(path,remote);down++;break;
            }
        }
    }
    private boolean upload(Local f,JSONObject r,String hash,String oldHash,String parent) throws Exception {
        File tmp=File.createTempFile("gsync-up-",".data",app.getCacheDir());
        try {
            try(InputStream in=open(f.uri()); OutputStream out=new FileOutputStream(tmp)){copy(in,out);}
            if(!hash.equals(digest(new FileInputStream(tmp)))) return false;
            check();
            if(r!=null) {
                JSONObject current=drive.get(r.getString("id"));
                if(current.optBoolean("trashed") || !f.name().equals(current.optString("name")) ||
                   !oldHash.equals(current.optString("sha256Checksum")) ||
                   !contains(current.optJSONArray("parents"),parent)) return false;
            }
            JSONObject saved=drive.upload(parent,f.name(),f.mime(),r==null ? null:r.getString("id"),tmp);
            if(!hash.equals(saved.optString("sha256Checksum"))) throw new IOException("Upload contents could not be verified");
            return true;
        } finally { tmp.delete(); }
    }
    private boolean download(Uri parent,String name,Local f,JSONObject r,String oldHash,String hash) throws Exception {
        File tmp=File.createTempFile("gsync-down-",".data",app.getCacheDir());
        Uri staged=null, backup=null;
        boolean keepBackup=false;
        try{
            drive.download(r.getString("id"),tmp);
            if(!hash.equals(digest(new FileInputStream(tmp)))) return false;
            check();
            String type=r.optString("mimeType","application/octet-stream");
            staged=create(parent,type,TEMP+UUID.randomUUID());
            try(InputStream in=new FileInputStream(tmp); OutputStream out=resolver.openOutputStream(staged,"wt")){
                if(out==null) throw new IOException("Couldn't write phone file");
                copy(in,out);
            }
            if(!hash.equals(digest(open(staged)))) throw new IOException("Phone copy couldn't be verified");
            check();
            List<Local> files=localChildren(parent).getOrDefault(name,Collections.emptyList());
            if(f==null ? !files.isEmpty() : files.size()!=1 || !files.get(0).uri().equals(f.uri()) ||
                    !oldHash.equals(digest(open(f.uri())))) return false;
            if(f!=null) {
                backup=DocumentsContract.renameDocument(resolver,f.uri(),TEMP+"recovery-"+UUID.randomUUID()+"-"+name);
                if(backup==null) throw new IOException("Couldn't protect original file");
            }
            Uri completed=DocumentsContract.renameDocument(resolver,staged,name);
            if(completed==null) throw new IOException("Couldn't move downloaded file into place");
            staged=null;
            if(!name.equals(displayName(completed))) {
                removeOwnedTemp(completed);
                throw new IOException("Phone provider changed the filename");
            }
            if(backup!=null){removeOwnedTemp(backup); backup=null;}
            return true;
        } finally {
            if(backup!=null) {
                try { keepBackup=DocumentsContract.renameDocument(resolver,backup,name)==null; }
                catch(Exception e){keepBackup=true;}
                if(keepBackup) note("A phone file could not be restored to its original name. Its .gsync-recovery copy remains in the selected folder.");
            }
            if(staged!=null) removeOwnedTemp(staged);
            tmp.delete();
        }
    }
    private Uri create(Uri folder,String type,String name) throws Exception {
        Uri x=DocumentsContract.createDocument(resolver,folder,type,name);
        if(x==null) throw new IOException("Couldn't create phone file or folder");
        String actual=displayName(x);
        if(!actual.equals(name) && !(name.startsWith(TEMP) && actual.startsWith(name))) {
            removeOwnedTemp(x);throw new IOException("Phone provider changed the name");
        }
        return x;
    }
    private String displayName(Uri x) throws IOException {
        try(Cursor c=resolver.query(x,new String[]{Document.COLUMN_DISPLAY_NAME},null,null,null)){
            if(c==null || !c.moveToFirst() || c.getString(0)==null) throw new IOException("Can't verify phone filename");
            return c.getString(0);
        }
    }
    private void removeOwnedTemp(Uri x){try{DocumentsContract.deleteDocument(resolver,x);}catch(Exception ignored){}}
    private static boolean contains(JSONArray a,String x) {
        if(a!=null) for(int i=0;i<a.length();i++) if(x.equals(a.optString(i))) return true;
        return false;
    }
    private InputStream open(Uri x) throws IOException {
        InputStream in=resolver.openInputStream(x);
        if(in==null) throw new IOException("Couldn't read phone file");
        return in;
    }
    private static void interrupt() throws IOException {
        if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
    }
    static void copy(InputStream in,OutputStream out) throws IOException {
        byte[] b=new byte[128*1024];int n;
        while((n=in.read(b))!=-1){interrupt();out.write(b,0,n);}
    }
    private static String digest(InputStream s) throws Exception {
        try(InputStream in=s) {
            MessageDigest md=MessageDigest.getInstance("SHA-256");
            byte[] b=new byte[128*1024];int n;
            while((n=in.read(b))!=-1){interrupt();md.update(b,0,n);}
            StringBuilder hex=new StringBuilder(64);
            for(byte x:md.digest()){int v=x&255;hex.append(Character.forDigit(v>>4,16)).append(Character.forDigit(v&15,16));}
            return hex.toString();
        }
    }
}
