package app.gsync;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.view.*;
import android.widget.*;
import androidx.work.*;
import com.google.android.gms.auth.api.identity.*;
import com.google.android.gms.common.api.Scope;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class MainActivity extends Activity {
    static final String DRIVE_SCOPE="https://www.googleapis.com/auth/drive.file";
    static final String FULL_DRIVE="https://www.googleapis.com/auth/drive";
    static final String PAIR_INPUT="pairId";
    private static final int PICK=42, AUTH=43;
    private static final String PERIODIC="gsync.periodic", NOW="gsync.now";
    private PairStore store;
    private String current, authPair;
    private List<String> shownIds=new ArrayList<>();
    private Spinner folders;
    private TextView status,picked,connected;
    private Button sync,connect,remove,logs,all,stop;
    private Switch twoWay,automatic,wifi,audio;
    private boolean rendering;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable tick=new Runnable() {
        @Override public void run(){ draw(); handler.postDelayed(this,1000); }
    };
    static AuthorizationRequest request(boolean twoWay) {
        return AuthorizationRequest.builder().setRequestedScopes(
            Collections.singletonList(new Scope(twoWay?FULL_DRIVE:DRIVE_SCOPE))).build();
    }
    private SharedPreferences prefs(){return current==null?null:store.pair(current);}
    private static String periodic(String id){return PERIODIC+"."+id;}
    private static String now(String id){return NOW+"."+id;}
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        store=new PairStore(this);
        if(store.migrate()) {
            WorkManager w=WorkManager.getInstance(this);
            w.cancelUniqueWork(NOW); w.cancelUniqueWork(PERIODIC);
        }
        authPair=saved==null?null:saved.getString("authPair");
        ScrollView outer=new ScrollView(this);
        outer.setFillViewport(true);
        outer.setBackgroundColor(Color.rgb(18,24,32));
        LinearLayout layout=new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad=dp(20);
        int top=getResources().getIdentifier("status_bar_height","dimen","android");
        int bottom=getResources().getIdentifier("navigation_bar_height","dimen","android");
        layout.setPadding(pad,pad+(top>0?getResources().getDimensionPixelSize(top):0),
            pad,pad+(bottom>0?getResources().getDimensionPixelSize(bottom):0));
        outer.addView(layout);
        text(layout,"GSync",32);
        text(layout,"Android folders → Google Drive",17);
        folders=new Spinner(this);
        folders.setContentDescription("Folder pair");
        layout.addView(folders,new LinearLayout.LayoutParams(-1,dp(48)));
        folders.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent){}
            @Override public void onItemSelected(android.widget.AdapterView<?> parent,View view,int position,long id){
                if(!rendering && position>=0 && position<shownIds.size()){
                    current=shownIds.get(position); store.select(current); draw();
                }
            }
        });
        button(layout,"Add Android folder").setOnClickListener(v->{
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i,PICK);
        });
        picked=text(layout,"",14);
        connected=text(layout,"",14);
        connect=button(layout,"Connect Google Drive");
        connect.setOnClickListener(v->authorize());
        twoWay=toggle(layout,"Two-Way","twoWay",false);
        text(layout,"Two-Way copies new files and edits both ways. It does not mirror deletions. Google asks for wider Drive access; the app only syncs its paired folder.",13);
        audio=toggle(layout,"Audio files only","audio",false);
        automatic=toggle(layout,"Automatic sync (about hourly)","automatic",false);
        wifi=toggle(layout,"Unmetered connections only","wifi",true);
        sync=button(layout,"Sync selected folder");
        sync.setOnClickListener(v->enqueue(current));
        all=button(layout,"Sync all folders");
        all.setOnClickListener(v->{for(String id:store.ids()) enqueue(id);});
        stop=button(layout,"Cancel current sync");
        stop.setOnClickListener(v->cancelCurrent());
        status=text(layout,"",16);
        status.setTextIsSelectable(true);
        logs=button(layout,"View sync log");
        logs.setOnClickListener(v->showLog());
        remove=button(layout,"Remove selected folder pair");
        remove.setOnClickListener(v->removePair());
        setContentView(outer);
        refreshList();
        for(String id:store.ids()) schedule(id);
    }
    @Override protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);b.putString("authPair",authPair);
    }
    @Override protected void onResume(){super.onResume();handler.post(tick);}
    @Override protected void onPause(){handler.removeCallbacks(tick);super.onPause();}
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView text(LinearLayout h,String s,int size){
        TextView t=new TextView(this);
        t.setText(s);t.setTextSize(size);t.setTextColor(Color.rgb(220,231,242));
        t.setPadding(0,dp(4),0,dp(6));h.addView(t);return t;
    }
    private Button button(LinearLayout h,String s){
        Button b=new Button(this);b.setText(s);b.setAllCaps(false);h.addView(b);return b;
    }
    private Switch toggle(LinearLayout h,String s,String key,boolean fallback){
        Switch w=new Switch(this);w.setText(s);w.setMinHeight(dp(44));w.setTextColor(Color.WHITE);h.addView(w);
        w.setOnCheckedChangeListener((v,on)->{
            SharedPreferences p=prefs();
            if(rendering || p==null) return;
            synchronized(SyncWorker.CONFIG_LOCK){
                if(SyncWorker.busy(current) && ("twoWay".equals(key)||"audio".equals(key))) { draw();return; }
                p.edit().putBoolean(key,on).apply();
                if("twoWay".equals(key)&&on) p.edit().putString("status","Connect Google Drive to approve Two-Way access.").apply();
            }
            schedule(current);draw();
        });return w;
    }
    private void refreshList(){
        rendering=true;
        try {
            shownIds=store.ids();
            current=store.selected();
            List<String> labels=new ArrayList<>();
            for(String id:shownIds) labels.add(store.pair(id).getString("label","Folder"));
            if(labels.isEmpty()) labels.add("No folder pairs");
            ArrayAdapter<String> a=new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,labels);
            a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            folders.setAdapter(a);
            if(current!=null) folders.setSelection(shownIds.indexOf(current));
        } finally { rendering=false; }
        draw();
    }
    private void draw(){
        SharedPreferences p=prefs();boolean has=p!=null, running=has&&SyncWorker.busy(current);
        rendering=true;
        try {
            picked.setText(has?"Phone: "+p.getString("label","Selected folder"):"Choose a phone folder to start.");
            connected.setText(has?(p.getBoolean("connected",false)?"Drive: My Drive / "+p.getString("driveLabel","GSync"):"Drive not connected"):"");
            status.setText(has?p.getString("status","Ready."):"");
            connect.setEnabled(has&&!running); sync.setEnabled(has&&p.getBoolean("connected",false)&&!running);
            stop.setEnabled(has);remove.setEnabled(has&&!running);logs.setEnabled(has);
            all.setEnabled(shownIds.stream().anyMatch(id->store.pair(id).getBoolean("connected",false)));
            twoWay.setEnabled(has&&!running);audio.setEnabled(has&&!running);automatic.setEnabled(has);wifi.setEnabled(has);
            twoWay.setChecked(has&&p.getBoolean("twoWay",false));audio.setChecked(has&&p.getBoolean("audio",false));
            automatic.setChecked(has&&p.getBoolean("automatic",false));wifi.setChecked(!has||p.getBoolean("wifi",true));
        } finally { rendering=false; }
    }
    private Constraints constraints(SharedPreferences p) {
        return new Constraints.Builder().setRequiredNetworkType(p.getBoolean("wifi",true)?
            NetworkType.UNMETERED:NetworkType.CONNECTED).build();
    }
    private Data input(String id){return new Data.Builder().putString(PAIR_INPUT,id).build();}
    private void schedule(String id) {
        if(!store.contains(id)) return;
        SharedPreferences p=store.pair(id); WorkManager w=WorkManager.getInstance(this);
        if(p.getBoolean("connected",false)&&p.getBoolean("automatic",false)){
            w.enqueueUniquePeriodicWork(periodic(id),ExistingPeriodicWorkPolicy.UPDATE,
                new PeriodicWorkRequest.Builder(SyncWorker.class,60,TimeUnit.MINUTES)
                    .setInputData(input(id)).setConstraints(constraints(p)).build());
        }else w.cancelUniqueWork(periodic(id));
    }
    private void enqueue(String id) {
        if(!store.contains(id)||SyncWorker.busy(id)) return;
        SharedPreferences p=store.pair(id);
        if(!p.getBoolean("connected",false))return;
        p.edit().putString("status","Queued. Waiting for the selected network…").apply();
        WorkManager.getInstance(this).enqueueUniqueWork(now(id),ExistingWorkPolicy.KEEP,
            new OneTimeWorkRequest.Builder(SyncWorker.class).setInputData(input(id)).setConstraints(constraints(p)).build());
        draw();
    }
    private void cancelCurrent(){
        if(current==null)return;
        SharedPreferences p=prefs(); WorkManager w=WorkManager.getInstance(this);
        p.edit().putBoolean("automatic",false).putString("status","Cancellation requested. Automatic sync is off.").apply();
        SyncLog.add(p,"Cancellation requested; automatic sync turned off.");
        w.cancelUniqueWork(now(current));w.cancelUniqueWork(periodic(current));draw();
    }
    private void removePair(){
        String id=current;
        if(id==null || SyncWorker.busy(id)) return;
        new AlertDialog.Builder(this).setTitle("Remove folder pair?")
            .setMessage("This stops syncing the pair. It does not delete phone files or the Drive backup.")
            .setNegativeButton("Keep",null).setPositiveButton("Remove",(d,w)->{
                synchronized(SyncWorker.CONFIG_LOCK){
                    if(!store.contains(id)||SyncWorker.busy(id))return;
                    WorkManager manager=WorkManager.getInstance(this);
                    manager.cancelUniqueWork(now(id));manager.cancelUniqueWork(periodic(id));
                    String old=store.remove(id);
                    if(old!=null) try {getContentResolver().releasePersistableUriPermission(Uri.parse(old),3);}
                    catch(SecurityException ignored){}
                }
                refreshList();
            }).show();
    }
    private void showLog(){
        SharedPreferences p=prefs();
        if(p==null)return;
        String log=p.getString("log","");
        ScrollView scroll=new ScrollView(this);
        TextView display=new TextView(this);
        display.setPadding(dp(18),dp(5),dp(18),dp(5));display.setTextIsSelectable(true);
        display.setText(log.isEmpty()?"No sync runs logged yet.":log);
        scroll.addView(display);
        AlertDialog.Builder b=new AlertDialog.Builder(this).setTitle("Sync log").setView(scroll).setNegativeButton("Close",null);
        if(!log.isEmpty())b.setPositiveButton("Copy log",(d,w)->{
            android.content.ClipboardManager clipboard=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            if(clipboard!=null)clipboard.setPrimaryClip(ClipData.newPlainText("GSync log",log));
        });
        b.show();
    }
    private void authorize(){
        final String id=current;
        if(id==null)return;authPair=id;
        Identity.getAuthorizationClient(this).authorize(request(store.pair(id).getBoolean("twoWay",false)))
            .addOnSuccessListener(this,r->{
                try{
                    if(r.hasResolution()&&r.getPendingIntent()!=null)
                        startIntentSenderForResult(r.getPendingIntent().getIntentSender(),AUTH,null,0,0,0);
                    else finishAuth(id,r);
                }catch(IntentSender.SendIntentException e){note(id,"Couldn't open Google consent.");}
            })
            .addOnFailureListener(this,e->note(id,"Google authorization failed. Check the Android OAuth client and try again."));
    }
    private void finishAuth(String id,AuthorizationResult r){
        if(!store.contains(id))return;
        if(r.getAccessToken()==null){note(id,"Google Drive permission wasn't granted.");return;}
        SharedPreferences p=store.pair(id);
        p.edit().putBoolean("connected",true).putString("status","Drive connected.").apply();
        SyncLog.add(p,"Google consent returned; sync will verify the Drive account.");
        schedule(id);draw();
    }
    @Override protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(result!=RESULT_OK || data==null)return;
        if(code==AUTH){
            try{finishAuth(authPair,Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data));}
            catch(Exception e){note(authPair,"Google Drive permission wasn't granted.");}
        }else if(code==PICK&&data.getData()!=null){
            Uri uri=data.getData();
            int flags=data.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            if((flags&3)!=3){Toast.makeText(this,"Select a readable and writable folder.",Toast.LENGTH_LONG).show();return;}
            try{
                getContentResolver().takePersistableUriPermission(uri,flags);
                store.add(uri.toString(),DocumentsContract.getTreeDocumentId(uri));
                refreshList();
            }catch(SecurityException e){Toast.makeText(this,"Android couldn't keep access to that folder.",Toast.LENGTH_LONG).show();}
        }
    }
    private void note(String id,String s){
        if(store.contains(id)){SharedPreferences p=store.pair(id);p.edit().putString("status",s).apply();SyncLog.add(p,s);}
        draw();
    }
}
