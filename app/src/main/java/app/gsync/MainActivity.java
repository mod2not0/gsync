package app.gsync;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import androidx.work.*;
import com.google.android.gms.auth.api.identity.*;
import com.google.android.gms.common.api.Scope;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

public final class MainActivity extends Activity {
    static final String PREFS = "gsync";
    static final String DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file";
    static final String FULL_DRIVE = "https://www.googleapis.com/auth/drive";
    static final int PICK = 42, AUTH = 43;
    static final String PERIODIC = "gsync.periodic", NOW = "gsync.now";
    private SharedPreferences p;
    private TextView status, picked, connected;
    private Button sync, folder, connect;
    private Switch twoWay, automatic, wifi;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() { draw(); handler.postDelayed(this, 1250); }
    };
    static AuthorizationRequest request(boolean twoWay) {
        return AuthorizationRequest.builder()
                .setRequestedScopes(Collections.singletonList(new Scope(twoWay ? FULL_DRIVE : DRIVE_SCOPE))).build();
    }
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        p = getSharedPreferences(PREFS, MODE_PRIVATE);
        ScrollView outer = new ScrollView(this);
        outer.setFillViewport(true);
        outer.setBackgroundColor(Color.rgb(18,24,32));
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(24 * getResources().getDisplayMetrics().density);
        int top = getResources().getIdentifier("status_bar_height","dimen","android");
        int bottom = getResources().getIdentifier("navigation_bar_height","dimen","android");
        layout.setPadding(pad, pad + (top > 0 ? getResources().getDimensionPixelSize(top) : 0),
                pad, pad + (bottom > 0 ? getResources().getDimensionPixelSize(bottom) : 0));
        outer.addView(layout);
        title(layout,"GSync",32);
        title(layout,"Sync one folder with Google Drive",17);
        connect = button(layout,"Connect Google Drive");
        connect.setOnClickListener(v -> authorize());
        connected = title(layout,"",14);
        folder = button(layout,"Choose Android folder");
        folder.setOnClickListener(v -> {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i,PICK);
        });
        picked = title(layout,"",14);
        twoWay = toggle(layout,"Two-Way",p.getBoolean("twoWay",false));
        title(layout,"Off: back up to Drive. On: copy new files and one-sided edits in either direction. Conflicts and deletions aren't applied. Two-Way asks Google for wider access, but GSync works only in its own folder.",14);
        twoWay.setOnCheckedChangeListener((v,on) -> {
            p.edit().putBoolean("twoWay",on).apply();
            if(on) note("Two-Way needs Google Drive consent again. Tap Connect Google Drive.");
        });
        automatic = toggle(layout,"Automatic sync",p.getBoolean("automatic",false));
        automatic.setOnCheckedChangeListener((v,on)->{
            p.edit().putBoolean("automatic",on).apply();
            schedule();
        });
        wifi = toggle(layout,"Unmetered connections only",p.getBoolean("wifi",true));
        wifi.setOnCheckedChangeListener((v,on)->{
            p.edit().putBoolean("wifi",on).apply();
            schedule();
        });
        sync = button(layout,"Sync now");
        sync.setOnClickListener(v-> {
            p.edit().putString("status","Queued. Waiting for the selected network…").apply();
            WorkManager.getInstance(this).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP,
                   new OneTimeWorkRequest.Builder(SyncWorker.class).setConstraints(constraints()).build());
            draw();
        });
        Button stop = button(layout,"Cancel queued or running sync");
        stop.setOnClickListener(v->{
            automatic.setChecked(false);
            WorkManager manager = WorkManager.getInstance(this);
            manager.cancelUniqueWork(NOW); manager.cancelUniqueWork(PERIODIC);
            p.edit().putString("status","Cancellation requested. Files already copied are kept.").apply();
            draw();
        });
        status = title(layout,"",16);
        status.setTextIsSelectable(true);
        setContentView(outer);
        draw();
    }
    private TextView title(LinearLayout host,String s,int size) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(Color.rgb(220,231,242));
        t.setPadding(0,8,0,10); host.addView(t);
        return t;
    }
    private Button button(LinearLayout host,String s) {
        Button b = new Button(this); b.setText(s); b.setAllCaps(false); host.addView(b); return b;
    }
    private Switch toggle(LinearLayout host,String s,boolean on) {
        Switch w = new Switch(this); w.setText(s); w.setMinHeight(60);
        w.setTextColor(Color.WHITE); w.setChecked(on); host.addView(w); return w;
    }
    @Override protected void onResume() { super.onResume(); handler.post(tick); }
    @Override protected void onPause() { handler.removeCallbacks(tick); super.onPause(); }
    private boolean ready() { return p.getBoolean("connected",false) && p.contains("tree"); }
    private void draw() {
        boolean busy = SyncWorker.busy();
        picked.setText(p.getString("label","No phone folder selected"));
        connected.setText(p.getBoolean("connected",false) ? "Drive: My Drive / " +
                p.getString("driveLabel","GSync") : "Not connected");
        status.setText(p.getString("status","Pick a phone folder and connect Drive to begin."));
        sync.setEnabled(ready() && !busy); folder.setEnabled(!busy); connect.setEnabled(!busy);
        twoWay.setEnabled(!busy);
    }
    private Constraints constraints() {
        return new Constraints.Builder().setRequiredNetworkType(p.getBoolean("wifi",true)
                ? NetworkType.UNMETERED : NetworkType.CONNECTED).build();
    }
    private void schedule() {
        WorkManager w=WorkManager.getInstance(this);
        if(ready() && p.getBoolean("automatic",false)) {
            w.enqueueUniquePeriodicWork(PERIODIC,ExistingPeriodicWorkPolicy.UPDATE,
                new PeriodicWorkRequest.Builder(SyncWorker.class, 60, TimeUnit.MINUTES)
                .setConstraints(constraints()).build());
        } else w.cancelUniqueWork(PERIODIC);
    }
    private void authorize() {
        Identity.getAuthorizationClient(this).authorize(request(p.getBoolean("twoWay",false)))
            .addOnSuccessListener(this,r->{
                try {
                    if(r.hasResolution() && r.getPendingIntent()!=null)
                        startIntentSenderForResult(r.getPendingIntent().getIntentSender(),AUTH,null,0,0,0);
                    else finishAuth(r);
                } catch(IntentSender.SendIntentException e){ note("Couldn't open Google consent."); }
            })
            .addOnFailureListener(this,e->note("Google authorization failed. Check the Android OAuth client setup and try again."));
    }
    private void finishAuth(AuthorizationResult r) {
        if(r.getAccessToken()==null) { note("Google Drive permission wasn't granted."); return; }
        p.edit().putBoolean("connected",true).putString("status","Drive connected.").apply();
        schedule();
        draw();
    }
    @Override protected void onActivityResult(int code,int result,Intent data) {
        super.onActivityResult(code,result,data);
        if(result!=RESULT_OK || data==null) return;
        if(code==AUTH) {
            try { finishAuth(Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(data)); }
            catch (Exception e) { note("Google Drive permission wasn't granted."); }
        } else if(code==PICK && data.getData()!=null) {
            Uri uri=data.getData();
            int flags=data.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            try {
                if((flags & 3)!=3) { note("Choose a folder with both read and write access."); return; }
                getContentResolver().takePersistableUriPermission(uri,flags);
                String old=p.getString("tree","");
                boolean changed=!uri.toString().equals(old);
                if(changed) WorkManager.getInstance(this).cancelUniqueWork(NOW);
                synchronized (SyncWorker.CONFIG_LOCK) {
                    SharedPreferences.Editor edit=p.edit().putString("tree",uri.toString())
                        .putString("label",android.provider.DocumentsContract.getTreeDocumentId(uri))
                        .putString("status","Folder selected. Ready when Drive is connected.");
                    if(changed) {
                        edit.remove("driveId").remove("baseline").putString("pair",java.util.UUID.randomUUID().toString())
                            .putString("driveLabel",old.isEmpty() ? "GSync" : "GSync " + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")));
                    }
                    edit.apply();
                }
                if(changed && !old.isEmpty()) try {
                    getContentResolver().releasePersistableUriPermission(Uri.parse(old),3);
                } catch(SecurityException ignored) {}
                schedule(); draw();
            } catch(SecurityException e) { note("Android couldn't keep access to that folder."); }
        }
    }
    private void note(String msg) { p.edit().putString("status",msg).apply(); draw(); }
}
