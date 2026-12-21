package app.gsync;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.content.res.ColorStateList;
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
    private LinearLayout folders, details, settingsPanel, settingsActions;
    private Button settingsToggle;
    private final List<LinearLayout> folderCards=new ArrayList<>();
    private final List<TextView> folderBadges=new ArrayList<>();
    private boolean settingsOpen;
    private static final int BG=0xff111820, CARD=0xff1D2833, ACTIVE=0xff253B45,
        TEXT=0xffE6EEF5, SUB=0xffAEC2D0, ACCENT=0xff95F3DB;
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
        outer.setFillViewport(true);outer.setBackgroundColor(BG);
        LinearLayout layout=column();
        int pad=dp(20);
        int top=getResources().getIdentifier("status_bar_height","dimen","android");
        int bottom=getResources().getIdentifier("navigation_bar_height","dimen","android");
        layout.setPadding(pad,pad+(top>0?getResources().getDimensionPixelSize(top):0),
            pad,pad+(bottom>0?getResources().getDimensionPixelSize(bottom):0));
        outer.addView(layout);

        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon=new ImageView(this);icon.setImageResource(R.mipmap.ic_launcher);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(icon,new LinearLayout.LayoutParams(dp(54),dp(54)));
        LinearLayout wordmark=column();wordmark.setPadding(dp(12),0,0,0);header.addView(wordmark);
        TextView title=text(wordmark,"GSync",29);title.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        TextView sub=text(wordmark,"Folder backup for Google Drive",13);sub.setTextColor(SUB);
        layout.addView(header);
        space(layout,18);

        TextView foldersHeading=text(layout,"FOLDER PAIRS",13);
        foldersHeading.setLetterSpacing(0.11f);foldersHeading.setTextColor(SUB);
        folders=column();layout.addView(folders);
        LinearLayout toolbar=new LinearLayout(this);layout.addView(toolbar);
        Button add=action(toolbar,"＋ Add folder",false);add.setOnClickListener(v->chooseFolder());
        all=action(toolbar,"Sync all",false);
        all.setOnClickListener(v->{for(String id:store.ids())enqueue(id);});

        details=panel(layout);details.setPadding(dp(16),dp(12),dp(16),dp(10));
        picked=text(details,"",19);picked.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        connected=text(details,"",13);connected.setTextColor(SUB);
        status=text(details,"",15);status.setTextIsSelectable(true);
        sync=action(details,"Sync now",true);
        sync.setOnClickListener(v->{SharedPreferences p=prefs();if(p==null)return;
            if(p.getBoolean("connected",false))enqueue(current);else authorize();});
        settingsActions=new LinearLayout(this);details.addView(settingsActions);
        logs=action(settingsActions,"View log",false);logs.setOnClickListener(v->showLog());
        settingsToggle=action(settingsActions,"Pair settings",false);
        settingsToggle.setOnClickListener(v->{settingsOpen=!settingsOpen;draw();});

        settingsPanel=panel(layout);settingsPanel.setPadding(dp(16),dp(8),dp(16),dp(12));
        connect=action(settingsPanel,"Reconnect Google Drive",false);connect.setOnClickListener(v->authorize());
        twoWay=toggle(settingsPanel,"Two-way sync","twoWay",false);
        TextView info=text(settingsPanel,"Copies new files and one-sided edits both ways. Does not mirror deletions.",13);info.setTextColor(SUB);
        audio=toggle(settingsPanel,"Audio files only","audio",false);
        automatic=toggle(settingsPanel,"Automatic sync","automatic",false);
        wifi=toggle(settingsPanel,"Unmetered connections only","wifi",true);
        stop=action(settingsPanel,"Cancel sync and pause this pair",false);stop.setOnClickListener(v->cancelCurrent());
        remove=action(settingsPanel,"Remove folder pair",false);remove.setOnClickListener(v->removePair());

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
    private void chooseFolder(){
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i,PICK);
    }
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private void space(LinearLayout parent,int n){parent.addView(new View(this),new LinearLayout.LayoutParams(1,dp(n)));}
    private GradientDrawable rounded(int color,int stroke){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(16));
        if(stroke!=0)d.setStroke(dp(1),stroke);return d;
    }
    private LinearLayout panel(LinearLayout parent){
        LinearLayout child=column();child.setBackground(rounded(CARD,0));
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(12);parent.addView(child,p);
        return child;
    }
    private TextView text(LinearLayout h,String s,int size){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(TEXT);
        t.setPadding(0,dp(4),0,dp(6));h.addView(t);return t;
    }
    private Button action(LinearLayout h,String label,boolean primary){
        Button b=new Button(this);b.setText(label);b.setAllCaps(false);b.setTextSize(14);b.setMinHeight(dp(48));
        int[][] states={{-android.R.attr.state_enabled},{}};
        b.setTextColor(new ColorStateList(states,new int[]{0xff8798A4,primary?0xff0E2621:ACCENT}));
        GradientDrawable face=rounded(primary?ACCENT:Color.TRANSPARENT,0);
        b.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x258AE9D0),face,rounded(Color.WHITE,0)));
        b.setPadding(dp(8),0,dp(8),0);
        LinearLayout.LayoutParams lp=h.getOrientation()==LinearLayout.HORIZONTAL?
            new LinearLayout.LayoutParams(0,dp(48),1):new LinearLayout.LayoutParams(-1,dp(48));
        lp.topMargin=dp(4);h.addView(b,lp);return b;
    }
    private String label(SharedPreferences p){
        String path=p.getString("label","Folder");
        int i=Math.max(path.lastIndexOf('/'),path.lastIndexOf(':'));
        String name=path.substring(i+1);
        return name.isEmpty()?"Phone storage":name;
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
        shownIds=store.ids();current=store.selected();settingsOpen=false;
        folders.removeAllViews();folderCards.clear();folderBadges.clear();
        if(shownIds.isEmpty()){
            LinearLayout empty=panel(folders);empty.setPadding(dp(14),dp(10),dp(14),dp(10));
            text(empty,"No folders added yet",16);
            text(empty,"Choose a folder on your phone to start a backup.",14).setTextColor(SUB);
        }
        for(String id:shownIds){
            SharedPreferences p=store.pair(id);
            LinearLayout row=panel(folders);
            row.setPadding(dp(14),dp(8),dp(14),dp(8));row.setFocusable(true);
            row.setOnClickListener(v->{current=id;store.select(id);settingsOpen=false;draw();});
            TextView name=text(row,label(p),17);name.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
            TextView sub=text(row,"",13);sub.setTextColor(SUB);
            folderCards.add(row);folderBadges.add(sub);
        }
        draw();
    }
    private void draw(){
        SharedPreferences p=prefs();
        boolean has=p!=null,running=has&&SyncWorker.busy(current),linked=has&&p.getBoolean("connected",false);
        rendering=true;
        try{
            for(int i=0;i<shownIds.size();i++){
                String id=shownIds.get(i);SharedPreferences item=store.pair(id);boolean selected=id.equals(current);
                LinearLayout card=folderCards.get(i);card.setSelected(selected);
                if(!Boolean.valueOf(selected).equals(card.getTag())){
                    GradientDrawable d=rounded(selected?ACTIVE:CARD,selected?0xff4E9F8C:0);
                    card.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x478AE9D0),d,rounded(Color.WHITE,0)));
                    card.setTag(selected);
                }
                folderBadges.get(i).setText(SyncWorker.busy(id)?"Syncing…":!item.getBoolean("connected",false)?"Drive not connected":
                    (item.getBoolean("twoWay",false)?"Two-way sync":"Upload only")+
                    (item.getBoolean("automatic",false)?"  •  Automatic":"  •  Manual"));
            }
            details.setVisibility(has?View.VISIBLE:View.GONE);
            all.setVisibility(shownIds.size()>1?View.VISIBLE:View.GONE);
            all.setEnabled(shownIds.stream().anyMatch(id->store.pair(id).getBoolean("connected",false)));
            settingsPanel.setVisibility(has&&settingsOpen?View.VISIBLE:View.GONE);
            settingsToggle.setText(settingsOpen?"Hide settings":"Pair settings");
            picked.setText(has?label(p):"");
            connected.setText(!has?"":!linked?"Google Drive not connected":
                "Drive: "+p.getString("drivePath",p.contains("driveId")?
                    p.getString("driveLabel","GSync"):"GSync / Folder backups"));
            status.setText(has?p.getString("status","Ready."):"");
            sync.setText(linked?(running?"Syncing…":"Sync now"):"Connect Google Drive");
            sync.setEnabled(has&&!running);
            connect.setEnabled(has&&!running);stop.setEnabled(has);remove.setEnabled(has&&!running);logs.setEnabled(has);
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
