package app.gsync;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.SystemClock;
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
import org.json.*;

public final class SyncWorker extends Worker {
    static final Object CONFIG_LOCK = new Object();
    private static volatile String activePair;
    private static final String TEMP=".gsync-";
    private final Context app;
    private final SharedPreferences p;
    private final PairStore store;
    private final ContentResolver resolver;
    private volatile Drive drive;
    private String pair, account, rootId;
    private Uri tree;
    private SyncIndex index;
    private volatile CancellationSignal phoneQuery;
    private int conflictCount;
    private boolean twoWay,audioOnly;
    private int up,down,hold,skip,hidden,filtered,localFiles,localAudio,remoteFiles,dirs;
    private String stage="setup";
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
        store=new PairStore(app);
        pair=getInputData().getString(MainActivity.PAIR_INPUT);
        p=store.contains(pair)?store.pair(pair):null;
        resolver=app.getContentResolver();
    }
    static boolean busy(String id){ return id!=null && id.equals(activePair); }
    @Override public void onStopped(){
        CancellationSignal query=phoneQuery;
        if(query!=null)query.cancel();
        Drive d=drive; if(d!=null)d.cancel();
    }
    @NonNull @Override public Result doWork() {
        synchronized(CONFIG_LOCK){
            if(p==null || !store.contains(pair)) return Result.failure();
            if(activePair!=null) return Result.retry();
            activePair=pair;
        }
        try{
            synchronized(CONFIG_LOCK) {
                String t=p.getString("tree",null);
                if(t==null || !p.getBoolean("connected",false)) return Result.failure();
                tree=Uri.parse(t);
                twoWay=p.getBoolean("twoWay",false);
                audioOnly=p.getBoolean("audio",false);
                rootId=p.getString("driveId",null);
            }
            log("Start • "+(twoWay?"Two-Way":"Upload Only")+(audioOnly?" • audio only":" • all visible files"));
            phase("Google authorization");
            AuthorizationResult grant=Tasks.await(Identity.getAuthorizationClient(app)
                .authorize(MainActivity.request(twoWay)),30,TimeUnit.SECONDS);
            if(grant.hasResolution() || grant.getAccessToken()==null) throw new Relink();
            drive=new Drive(grant.getAccessToken());
            phase("Checking Drive account");
            account=drive.account();
            synchronized(CONFIG_LOCK) {
                check();
                String expected=p.getString("account",null);
                if(expected!=null && !expected.equals(account)) throw new Relink();
                if(!p.edit().putString("account",account).commit()) throw new IOException("Couldn't pin Drive account");
            }
            phase("Opening Android folder");
            Uri root=DocumentsContract.buildDocumentUriUsingTree(tree,DocumentsContract.getTreeDocumentId(tree));
            try(Cursor c=resolver.query(root,new String[]{Document.COLUMN_MIME_TYPE},null,null,null)) {
                if(c==null || !c.moveToFirst() || !Document.MIME_TYPE_DIR.equals(c.getString(0)))
                    throw new SecurityException("Folder missing");
            }
            phase("Opening paired Drive folder");
            if(rootId==null) {
                Drive.Destination destination=drive.pairFolder(p.getString("label","Android folder"),pair);
                synchronized(CONFIG_LOCK) {
                    check();
                    if(!p.edit().putString("driveId",destination.id).putString("drivePath",destination.path).commit()) throw new IOException("Couldn't save Drive folder");
                }
                rootId=destination.id;
            } else {
                JSONObject r=drive.get(rootId);
                if(r.optBoolean("trashed") || !Drive.FOLDER.equals(r.optString("mimeType"))) {
                    log("Stopped: paired Drive folder is missing or in Trash.");
                    note("The GSync Drive folder is missing or in Trash. Restore it before syncing.");
                    return Result.failure();
                }
            }
            index=new SyncIndex(app,pair,p.getString("baseline","{}"));
            // Remove the legacy JSON from preferences only after the SQLite migration committed.
            synchronized(CONFIG_LOCK){
                check();
                if(p.contains("baseline")&&!p.edit().remove("baseline").commit())
                    throw new IOException("Couldn't finish importing sync state");
            }
            reconcile(root,rootId,"",0);
            String when=LocalDateTime.now().format(DateTimeFormatter.ofPattern("dd MMM, HH:mm"));
            String summary="Phone: "+localFiles+" visible files ("+localAudio+" audio) • Drive: "+remoteFiles+
                " visible files • Folders scanned: "+dirs+" • Hidden entries skipped: "+hidden+
                " • Filtered: "+filtered+" • Unsupported: "+skip;
            log(summary);
            log("Finished • uploaded "+up+" • downloaded "+down+" • conflicts "+conflictCount+" • deletions held "+hold);
            String emptyHint=localFiles==0?"\nNo visible phone files. If Recorder still plays them, export one to a shared folder and add it here."
                :localAudio==0?"\nNo audio files visible in this phone folder.":"";
            note("Last sync: "+when+"\nPhone files "+localFiles+" ("+localAudio+" audio)\nUploaded "+up+"  ·  Downloaded "+down+"\nConflicts "
                +conflictCount+"  ·  Deletions held "+hold+emptyHint+
                (conflicts.isEmpty() ? "" : "\nReview: "+String.join(", ",conflicts.stream().limit(6).toArray(String[]::new))));
            return Result.success();
        } catch(Drive.LayoutError e) {
            log("Stopped: Drive folder layout needs attention. No files were moved.");
            note(e.getMessage()); return Result.failure();
        } catch(Relink e) {
            log("Stopped in "+stage+": consent needed or different Google account.");
            note("Reconnect Google Drive using the original account and approve the selected sync mode.");
            return Result.failure();
        } catch(SecurityException e) {
            log("Stopped in "+stage+": Android denied access.");
            note("Android folder access was lost. Choose the folder again.");
            return Result.failure();
        } catch(Drive.HttpError e) {
            log("Drive error in "+stage+": HTTP "+e.code+(e.reason.isEmpty()?"":" ("+e.reason+")")+".");
            if(e.code==401 || e.code==403) {
                note("Drive denied access (HTTP "+e.code+"). Check authorization, quota and Drive API setup.");
                return Result.failure();
            }
            if(e.code==404) {
                note("A Drive file or folder changed or is no longer available. Check Drive before retrying.");
                return Result.failure();
            }
            note("Drive returned HTTP "+e.code+". Completed copies are kept.");
            return e.code==429 || e.code>=500 ? retry() : Result.failure();
        } catch(java.util.concurrent.ExecutionException e) {
            log("Stopped in "+stage+": Google Play services authorization failed.");
            note("Google authorization failed. Reconnect Drive or check OAuth setup.");
            return Result.failure();
        } catch(Exception e) {
            if(!isStopped()){
                log("Stopped in "+stage+": "+e.getClass().getSimpleName()+". Completed copies kept.");
                note("Stopped at: "+stage+". Open View sync log for details.");
            }
            return isStopped() || e instanceof JSONException ? Result.failure() : retry();
        } finally {
            try { if(index!=null)index.close(); }
            finally {
                synchronized(CONFIG_LOCK){
                    activePair=null;
                    if(!store.contains(pair))app.deleteDatabase(SyncIndex.fileName(pair));
                }
            }
        }
    }
    private Result retry(){return getRunAttemptCount()<4?Result.retry():Result.failure();}
    private void log(String s){
        synchronized(CONFIG_LOCK){
            if(!isStopped() && store.contains(pair)) SyncLog.add(p,s);
        }
    }
    private void phase(String s){
        stage=s;
        note(s+"…  ↑ "+up+"  ↓ "+down);
        log(s);
    }
    private void check() throws IOException {
        if(isStopped() || Thread.currentThread().isInterrupted() || !store.contains(pair)
               || twoWay!=p.getBoolean("twoWay",false) || audioOnly!=p.getBoolean("audio",false))
            throw new InterruptedIOException();
    }
    private void note(String s){
        synchronized(CONFIG_LOCK){
            if(!isStopped() && store.contains(pair))
                p.edit().putString("status",s).apply();
        }
    }
    private void remember(String path,String hash) throws IOException {
        check();
        index.remember(path,hash);
    }
    private void conflict(String path) {
        conflictCount++;
        if(conflicts.size()<6)conflicts.add(path);
    }
    private static boolean safe(String name){
        return name!=null && !name.trim().isEmpty() && !name.equals(".") && !name.equals("..")
            && name.indexOf('/')<0 && name.indexOf((char)0)<0 && !name.startsWith(TEMP);
    }
    @FunctionalInterface private interface LocalVisitor { void accept(Local file) throws IOException; }
    private void scanPhone(Uri parent,boolean report,LocalVisitor visitor) throws IOException {
        Uri query=DocumentsContract.buildChildDocumentsUriUsingTree(tree,DocumentsContract.getDocumentId(parent));
        CancellationSignal signal=new CancellationSignal();
        phoneQuery=signal;
        long start=SystemClock.elapsedRealtime();
        try{
            check();
            try(Cursor c=resolver.query(query,new String[]{Document.COLUMN_DOCUMENT_ID,
                    Document.COLUMN_DISPLAY_NAME,Document.COLUMN_MIME_TYPE},null,null,null,signal)){
                if(c==null)throw new IOException("Couldn't list phone folder");
                if(report)log("Android query returned in "+(SystemClock.elapsedRealtime()-start)+" ms.");
                int rows=0;
                while(c.moveToNext()){
                    check();
                    String id=c.getString(0),name=c.getString(1),type=c.getString(2);
                    if(id==null || name==null || type==null)throw new IOException("Incomplete phone folder listing");
                    visitor.accept(new Local(DocumentsContract.buildDocumentUriUsingTree(tree,id),name,type,
                            Document.MIME_TYPE_DIR.equals(type)));
                    rows++;
                    if(report && (rows==1 || rows%512==0))
                        log("Android read "+rows+" folder entries in "+(SystemClock.elapsedRealtime()-start)+" ms.");
                }
                Bundle extras=c.getExtras();
                if(extras.getBoolean(DocumentsContract.EXTRA_LOADING,false) ||
                        extras.getString(DocumentsContract.EXTRA_ERROR)!=null)
                    throw new IOException("Android did not finish listing this folder");
            }
        } finally { phoneQuery=null; }
    }
    private void reconcile(Uri localDir,String remoteDir,String prefix,int depth) throws Exception {
        check();
        if(depth>32){skip++;return;}
        int folder=++dirs;
        int beforeFiles=localFiles,beforeAudio=localAudio;
        try {
            phase("Reading phone folder #"+folder);
            index.beginListing();
            try {
                scanPhone(localDir,true,f->{
                    if(FileFilter.hidden(f.name())){hidden++;return;}
                    if(!safe(f.name())){skip++;return;}
                    if(!f.folder()){
                        localFiles++;
                        if(FileFilter.audio(f.name(),f.mime()))localAudio++;
                    }
                    index.entry(folder,f.name(),0,f.uri().toString(),f.mime());
                });
                index.completeListing();
            } finally { index.endListing(); }
            log("Android returned "+(localFiles-beforeFiles)+" visible files ("+(localAudio-beforeAudio)+" audio) at depth "+depth+".");
            phase("Listing Drive folder #"+folder);
            index.beginListing();
            try {
                drive.forEachChild(remoteDir,r->{
                    check();
                    String name=r.getString("name");
                    if(FileFilter.hidden(name)){hidden++;return;}
                    if(!safe(name)){skip++;return;}
                    if(Drive.isPairContainer(r)){index.entry(folder,name,2,"","");return;}
                    if(!Drive.FOLDER.equals(r.optString("mimeType")))remoteFiles++;
                    index.entry(folder,name,1,r.toString(),r.optString("mimeType"));
                });
                index.completeListing();
            } finally { index.endListing(); }
            int[] batch={0};
            FolderBatch.run(after->index.batch(folder,after),names->{
                check();
                stage="Syncing folder #"+folder+", batch "+(++batch[0]);
                note(stage+"… ↑ "+up+"  ↓ "+down);
                log(stage+" ("+names.size()+" names).");
                for(String name:names)reconcileName(localDir,remoteDir,prefix,depth,folder,name);
            });
        } finally { index.clearListing(folder); }
    }
    private void reconcileName(Uri localDir,String remoteDir,String prefix,int depth,int folder,String name) throws Exception {
            check();
            String path=prefix+name;
            Local lf=null;
            JSONObject rf=null;
            for(SyncIndex.Entry entry:index.entries(folder,name)){
                if(entry.side==2){if(lf!=null){conflict(path);log("A local name matches a reserved Drive folder; neither was changed.");}return;}
                if(entry.side==0){
                    if(lf!=null){conflict(path);return;}
                    lf=new Local(Uri.parse(entry.item),name,entry.mime,Document.MIME_TYPE_DIR.equals(entry.mime));
                } else {
                    if(rf!=null){conflict(path);return;}
                    rf=new JSONObject(entry.item);
                }
            }
            boolean dLocal=lf!=null && lf.folder(), dRemote=rf!=null && Drive.FOLDER.equals(rf.optString("mimeType"));
            if(dLocal || dRemote){
                if(lf!=null && rf!=null && dLocal!=dRemote) {conflict(path);return;}
                if(lf==null && !twoWay) return;
                if((lf==null || rf==null) && twoWay && index.knownFolder(path)){hold++;return;}
                Uri nextLocal=lf!=null ? lf.uri() : create(localDir,Document.MIME_TYPE_DIR,name);
                String nextRemote=rf!=null ? rf.getString("id") : drive.mkdir(remoteDir,name,null).getString("id");
                remember(path+"/","folder");
                reconcile(nextLocal,nextRemote,path+"/",depth+1);
                return;
            }
            if(audioOnly && !FileFilter.audio(name,lf!=null?lf.mime():rf.optString("mimeType"))){filtered++;return;}
            String remote=rf==null ? null : rf.optString("sha256Checksum","");
            if(remote!=null && (remote.length()!=64 || rf.optString("mimeType").startsWith("application/vnd.google-apps."))){
                if(lf!=null) conflict(path); else if(twoWay) skip++;
                return;
            }
            if(lf==null && !twoWay) return;
            stage="Reading phone file";
            String local=lf==null ? null : digest(open(lf.uri()));
            String last=index.last(path);
            switch(SyncPolicy.plan(local,remote,last,twoWay)){
                case SAME: remember(path,local); break;
                case CONFLICT: conflict(path); break;
                case HOLD: hold++; break;
                case IGNORE: break;
                case UPLOAD:
                    phase("Uploading file #"+(up+1));
                    if(!upload(lf,rf,local,remote,remoteDir)) {conflict(path);log("Upload skipped: source or destination changed.");break;}
                    remember(path,local);up++;log("Upload verified.");break;
                case DOWNLOAD:
                    phase("Downloading file #"+(down+1));
                    if(!download(localDir,name,lf,rf,local,remote)) {conflict(path);log("Download skipped: source or destination changed.");break;}
                    remember(path,remote);down++;log("Download verified.");break;
            }
    }
    private boolean upload(Local f,JSONObject r,String hash,String oldHash,String parent) throws Exception {
        File tmp=File.createTempFile("gsync-up-",".data",app.getCacheDir());
        try {
            stage="Staging phone file";
            try(InputStream in=open(f.uri()); OutputStream out=new FileOutputStream(tmp)){copy(in,out);}
            if(!hash.equals(digest(new FileInputStream(tmp)))) return false;
            check();
            if(r!=null) {
                JSONObject current=drive.get(r.getString("id"));
                if(current.optBoolean("trashed") || !f.name().equals(current.optString("name")) ||
                   !oldHash.equals(current.optString("sha256Checksum")) ||
                   !contains(current.optJSONArray("parents"),parent)) return false;
            }
            stage="Sending file to Drive";
            log("Staged "+tmp.length()+" bytes; starting Drive transfer.");
            JSONObject saved=drive.upload(parent,f.name(),f.mime(),r==null ? null:r.getString("id"),tmp, this::phase);
            if(!hash.equals(saved.optString("sha256Checksum"))) throw new IOException("Upload contents could not be verified");
            return true;
        } finally { tmp.delete(); }
    }
    private boolean download(Uri parent,String name,Local f,JSONObject r,String oldHash,String hash) throws Exception {
        File tmp=File.createTempFile("gsync-down-",".data",app.getCacheDir());
        Uri staged=null, backup=null;
        boolean keepBackup=false;
        try{
            stage="Retrieving Drive file";
            drive.download(r.getString("id"),tmp);
            log("Received "+tmp.length()+" bytes from Drive.");
            stage="Saving verified phone copy";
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
            List<Local> files=new ArrayList<>(2);
            stage="Verifying phone destination";
            scanPhone(parent,false,candidate->{
                if(name.equals(candidate.name()) && files.size()<2)files.add(candidate);
            });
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
