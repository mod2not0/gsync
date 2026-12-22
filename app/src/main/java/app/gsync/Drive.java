package app.gsync;

import java.io.*;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import okhttp3.*;
import org.json.*;

final class Drive {
    static final String FOLDER="application/vnd.google-apps.folder";
    static final String FILE_FIELDS="id,name,mimeType,sha256Checksum,trashed,parents,appProperties";
    private static final String API="https://www.googleapis.com/drive/v3/";
    private static final MediaType JSON=MediaType.get("application/json; charset=utf-8");
    private final OkHttpClient http = new OkHttpClient.Builder()
        .connectTimeout(20,TimeUnit.SECONDS).readTimeout(45,TimeUnit.SECONDS)
        .writeTimeout(45,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).build();
    private final String token;
    static final class HttpError extends IOException {
        final int code;
        final String reason;
        HttpError(int c,String r) { super("Google Drive HTTP "+c);code=c;reason=r; }
    }
    private static HttpError error(Response r){
        String reason="";
        try{
            JSONObject error=new JSONObject(r.peekBody(4096).string()).optJSONObject("error");
            JSONArray entries=error==null?null:error.optJSONArray("errors");
            if(entries!=null&&entries.length()>0){
                String value=entries.getJSONObject(0).optString("reason");
                if(value.matches("[A-Za-z][A-Za-z0-9_]{0,50}"))reason=value;
            }
        }catch(Exception ignored){}
        return new HttpError(r.code(),reason);
    }
    Drive(String token) { this.token=token; }
    void cancel() { http.dispatcher().cancelAll(); }
    private static String q(String s) { try { return URLEncoder.encode(s,"UTF-8"); } catch(Exception e) { throw new IllegalStateException(e); } }
    private Request.Builder request(String url) {
        HttpUrl u=HttpUrl.parse(url);
        if(u==null || !u.isHttps() || !u.host().equals("www.googleapis.com") || u.port()!=443)
            throw new IllegalArgumentException("Unexpected Drive URL");
        return new Request.Builder().url(u).header("Authorization","Bearer "+token);
    }
    private JSONObject data(Request req) throws IOException, JSONException {
        try(Response r=http.newCall(req).execute()){
            if(!r.isSuccessful()) throw error(r);
            if(r.body()==null) throw new IOException("Drive returned no data");
            return new JSONObject(r.body().string());
        }
    }
    private static RequestBody json(JSONObject o) { return RequestBody.create(o.toString(),JSON); }
    String account() throws IOException,JSONException {
        return data(request(API+"about?fields=user(permissionId)").build()).getJSONObject("user").getString("permissionId");
    }
    JSONObject get(String id) throws IOException,JSONException {
        return data(request(API+"files/"+q(id)+"?fields="+q(FILE_FIELDS)).build());
    }
    @FunctionalInterface interface ListedFile {
        void accept(JSONObject file) throws IOException,JSONException;
    }
    List<JSONObject> list(String expression) throws IOException,JSONException {
        ArrayList<JSONObject> items=new ArrayList<>();
        forEachFile(expression,items::add);
        return items;
    }
    private void forEachFile(String expression,ListedFile receive) throws IOException,JSONException {
        String page="";
        do {
            JSONObject o=data(request(API+"files?spaces=drive&pageSize=1000&fields="+
               q("nextPageToken,incompleteSearch,files("+FILE_FIELDS+")")+"&q="+q(expression)+
               (page.isEmpty() ? "" : "&pageToken="+q(page))).build());
            if(o.optBoolean("incompleteSearch",false)) throw new IOException("Incomplete Drive listing");
            JSONArray a=o.getJSONArray("files");
            for(int i=0;i<a.length();i++) receive.accept(a.getJSONObject(i));
            page=o.optString("nextPageToken","");
        } while(!page.isEmpty());
    }
    void forEachChild(String parent,ListedFile receive) throws IOException,JSONException {
        forEachFile("trashed = false and "+quote(parent)+" in parents",receive);
    }
    List<JSONObject> children(String parent) throws IOException, JSONException {
        return list("trashed = false and '"+parent+"' in parents");
    }
    static final class LayoutError extends IOException {
        LayoutError(String message){super(message);}
    }
    static final class Destination {
        final String id,path;
        Destination(String i,String p){id=i;path=p;}
    }
    private static String marker(JSONObject folder,String key) {
        JSONObject properties=folder.optJSONObject("appProperties");
        return properties==null?"":properties.optString(key,"");
    }
    static boolean isPairContainer(JSONObject f) {
        return FOLDER.equals(f.optString("mimeType")) && DriveLayout.isContainer(marker(f,DriveLayout.ROLE_KEY));
    }
    private static String quote(String s) {
        return "'"+s.replace("\\","\\\\").replace("'","\\'")+"'";
    }
    private static String has(String key,String value){
        return "appProperties has { key="+quote(key)+" and value="+quote(value)+" }";
    }
    private List<JSONObject> folders(String parent,String filter) throws IOException,JSONException {
        return list("trashed = false and "+quote(parent)+" in parents and mimeType = "+quote(FOLDER)
            +(filter.isEmpty()?"":" and "+filter));
    }
    JSONObject mkdir(String parent,String name,String pair) throws IOException,JSONException {
        return mkdir(parent,name,pair,null);
    }
    private JSONObject mkdir(String parent,String name,String pair,String role) throws IOException,JSONException {
        JSONObject o=new JSONObject().put("name",name).put("mimeType",FOLDER);
        if(parent!=null) o.put("parents",new JSONArray().put(parent));
        JSONObject props=new JSONObject();
        if(pair!=null) props.put(DriveLayout.PAIR_KEY,pair);
        if(role!=null) props.put(DriveLayout.ROLE_KEY,role);
        if(props.length()>0) o.put("appProperties",props);
        return data(request(API+"files?fields="+q(FILE_FIELDS)).post(json(o)).build());
    }
    private JSONObject single(List<JSONObject> folders,String message) throws LayoutError {
        if(folders.size()>1)throw new LayoutError(message);
        return folders.isEmpty()?null:folders.get(0);
    }
    private JSONObject anchor() throws IOException,JSONException {
        JSONObject generated=single(folders("root",has(DriveLayout.ROLE_KEY,DriveLayout.ROLE_ROOT)),
            "More than one managed GSync root exists. Check Drive before adding a pair.");
        if(generated!=null)return generated;
        List<JSONObject> named=folders("root","name = "+quote(DriveLayout.ROOT_NAME));
        List<JSONObject> appOwned=new ArrayList<>();
        for(JSONObject f:named)if(DriveLayout.canReuseRoot(f.optString("name"),
            marker(f,DriveLayout.ROLE_KEY),marker(f,DriveLayout.PAIR_KEY)))appOwned.add(f);
        JSONObject legacy=single(appOwned,"More than one original GSync root exists. Check Drive before adding a pair.");
        if(legacy!=null)return legacy;
        if(!named.isEmpty())throw new LayoutError("A different folder named GSync already exists. No backup folder was created.");
        return mkdir("root",DriveLayout.ROOT_NAME,null,DriveLayout.ROLE_ROOT);
    }
    Destination pairFolder(String localLabel,String pair) throws IOException,JSONException {
        String pairFilter=has(DriveLayout.PAIR_KEY,pair);
        JSONObject old=single(folders("root",pairFilter),"More than one previous Drive folder matches this pair.");
        if(old!=null)return new Destination(old.getString("id"),old.getString("name"));
        JSONObject root=anchor();
        String rootId=root.getString("id");
        JSONObject backup=single(folders(rootId,has(DriveLayout.ROLE_KEY,DriveLayout.ROLE_CONTAINER)),
            "More than one managed backup container exists. Check Drive before adding a pair.");
        if(backup==null){
            Set<String> names=new HashSet<>();
            for(JSONObject child:children(rootId))names.add(child.getString("name"));
            String candidate=DriveLayout.PREFERRED_CONTAINER;
            if(names.contains(candidate))candidate=DriveLayout.FALLBACK_CONTAINER;
            if(names.contains(candidate))throw new LayoutError("Both GSync backup container names are in use. No files were moved.");
            backup=mkdir(rootId,candidate,null,DriveLayout.ROLE_CONTAINER);
        }
        String containerId=backup.getString("id");
        JSONObject destination=single(folders(containerId,pairFilter),"More than one Drive folder matches this pair.");
        if(destination==null)destination=mkdir(containerId,DriveLayout.pairLabel(localLabel,pair),pair);
        return new Destination(destination.getString("id"),root.getString("name")+" / "+backup.getString("name")+" / "+destination.getString("name"));
    }
    JSONObject upload(String parent,String name,String type,String old,File source,java.util.function.Consumer<String> progress) throws IOException,JSONException {
        if(type==null || !type.matches("[A-Za-z0-9.+_-]+/[A-Za-z0-9.+_-]+")) type="application/octet-stream";
        JSONObject meta=new JSONObject();
        if(old==null) meta.put("name",name).put("parents",new JSONArray().put(parent));
        byte[] mime=type.getBytes(StandardCharsets.US_ASCII);
        String url="https://www.googleapis.com/upload/drive/v3/files"+(old==null ? "" : "/"+q(old))
            +"?uploadType=resumable&fields="+q(FILE_FIELDS);
        Request init=request(url).header("X-Upload-Content-Type",new String(mime,StandardCharsets.US_ASCII))
            .header("X-Upload-Content-Length",Long.toString(source.length()))
            .method(old==null ? "POST" : "PATCH",json(meta)).build();
        String session;
        progress.accept("Opening Drive upload session");
        try(Response r=http.newCall(init).execute()){
            if(!r.isSuccessful()) throw error(r);
            session=r.header("Location");
            if(session==null) throw new IOException("Drive didn't return an upload session");
        }
        progress.accept("Uploading bytes to Drive");
        return data(request(session).put(RequestBody.create(source,MediaType.get(type))).build());
    }
    void download(String id,File to) throws IOException {
        try(Response r=http.newCall(request(API+"files/"+q(id)+"?alt=media").build()).execute()){
            if(!r.isSuccessful()) throw error(r);
            if(r.body()==null) throw new IOException("Drive returned no file");
            try(InputStream in=r.body().byteStream(); OutputStream out=new FileOutputStream(to)){
                SyncWorker.copy(in,out);
            }
        }
    }
}
