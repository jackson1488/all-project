package dev.myfedora;
import android.widget.FrameLayout;
import android.app.*;
import android.os.*;
import android.content.*;
import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import android.net.Uri;
import android.view.*;
import android.webkit.*;
import android.provider.MediaStore;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.security.*;

import java.util.*;
import java.util.concurrent.*;

import org.json.*;

public class Main extends Activity {
    WebView web;
    final SshTerminal terminal=new SshTerminal(this);
    final LaptopCamera laptopCamera=new LaptopCamera(this);
    private String rustdeskTicket,rustdeskPeer;
    private long rustdeskExpiry;

    private Intent rustdeskIntent(String peer){
        Uri uri=new Uri.Builder().scheme("rustdesk").authority("connect").appendPath(peer).build();
        return new Intent(Intent.ACTION_VIEW,uri)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .setPackage("com.carriez.flutter_hbb")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
    synchronized String issueRustdeskTicket(String peer){
        rustdeskTicket=UUID.randomUUID().toString();
        rustdeskPeer=peer;rustdeskExpiry=SystemClock.elapsedRealtime()+30000;
        return rustdeskTicket;
    }
    synchronized String useRustdeskTicket(String ticket){
        if(!ticket.equals(rustdeskTicket)||SystemClock.elapsedRealtime()>rustdeskExpiry)return null;
        String peer=rustdeskPeer;
        rustdeskTicket=null;rustdeskPeer=null;
        return peer;
    }
    File pages;
    SharedPreferences prefs;
    ExecutorService pool=Executors.newFixedThreadPool(2);
    final ExecutorService unlockWorker=Executors.newSingleThreadExecutor();
    final ExecutorService connectionWorker=Executors.newSingleThreadExecutor();
    final Handler reconnectHandler=new Handler(Looper.getMainLooper());
    final Runnable reconnectCheck=this::checkConnection;
    volatile String[] activeProfile;
    byte[] activePassword;
    boolean connecting,authBlocked;
    int reconnectDelay=1000;
    volatile boolean viaRelay;
    RelayLink activeTunnel;
    volatile String iconScope="";
    volatile String connectionState="connecting";
    String exportId;
    Access access;
    Library library;
    MobileFiles mobileFiles;
    FrameLayout movieOverlay;
    JSONArray importPath;
    android.widget.VideoView moviePlayer;
    FrameLayout frame;
    Scanner scanner;
    String pending;
    boolean picking;

    public void onCreate(Bundle b){
        super.onCreate(b);
        if(Build.VERSION.SDK_INT>=33)setRecentsScreenshotEnabled(false);
        setTaskDescription(new ActivityManager.TaskDescription("My Fedora",null,0xff211431));
        pages=new File(getFilesDir(),"scans"); pages.mkdirs();
        prefs=getSharedPreferences("local",MODE_PRIVATE);
        if(b!=null)exportId=b.getString("pdf");
        web=new WebView(this);
        web.setBackgroundColor(0xff100d19);
        frame=new FrameLayout(this);
        frame.setBackgroundColor(0xff100d19);
        frame.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            return i.consumeSystemWindowInsets();
        });
        frame.addView(web);setContentView(frame);
        library=new Library(this);mobileFiles=new MobileFiles(this);access=new Access(this,frame);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient(){
            public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r){return true;}
            public WebResourceResponse shouldInterceptRequest(WebView w,WebResourceRequest r){
                String url=r.getUrl().toString();
                try{
                    if(url.matches("https://myfedora.invalid/(index[.]html|ui[.]js|style[.]css|vendor/(xterm[.]js|xterm[.]css|addon-fit[.]js))"))
                        return new WebResourceResponse(url.endsWith("js")?"application/javascript":url.endsWith("css")?"text/css":"text/html","UTF-8",getAssets().open(r.getUrl().getPath().substring(1)));
                }catch(Exception ignored){}
                return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));
            }
        });
        web.addJavascriptInterface(new Bridge(),"Phone");
        web.loadUrl("https://myfedora.invalid/index.html");
    }
    protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);b.putString("pdf",exportId);}
    protected void onDestroy(){forgetConnection();logout();connectionWorker.shutdown();terminal.destroy();unlockWorker.shutdown();pool.shutdownNow();web.destroy();super.onDestroy();}
    void js(String s){runOnUiThread(()->{if(!isDestroyed())web.evaluateJavascript(s,null);});}
    void notice(String s){js("note("+JSONObject.quote(s)+")");}
    File page(String id)throws IOException{
        if(!id.matches("[0-9]{13}.jpg") || !id.endsWith(".jpg"))throw new IOException();
        return new File(pages,id);
    }
    Bitmap decode(File f,int max)throws IOException{
        BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
        BitmapFactory.decodeFile(f.getPath(),o);
        o.inJustDecodeBounds=false;o.inSampleSize=1;
        while(Math.max(o.outWidth,o.outHeight)/o.inSampleSize>max)o.inSampleSize*=2;
        Bitmap b=BitmapFactory.decodeFile(f.getPath(),o);
        if(b==null)throw new IOException();
        return b;
    }
    void pickRelayProfile(){
        picking=true;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType("application/octet-stream"),8);
    }

    private void readRelayPackage(Uri uri){
        android.widget.EditText code=new android.widget.EditText(this);
        code.setSingleLine(true);
        code.setInputType(129);
        code.setHint("Код файла привязки");
        code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Импорт профиля VPS")
            .setView(code).setNegativeButton("Отмена",null).setPositiveButton("Импорт",(d,w)->{
                String entered=code.getText().toString().trim();code.getText().clear();
                unlockWorker.execute(()->importRelayPackage(uri,entered));
            }).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }

    private void importRelayPackage(Uri uri,String code){
        try(InputStream stream=getContentResolver().openInputStream(uri)){
            if(!code.matches("[0-9a-fA-F]{64}")||stream==null)throw new IOException();
            byte[] key=new byte[32];
            for(int i=0;i<key.length;i++)key[i]=(byte)Integer.parseInt(code.substring(i*2,i*2+2),16);
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            byte[] block=new byte[4096];
            for(int n;(n=stream.read(block))!=-1;){
                bytes.write(block,0,n);if(bytes.size()>32768)throw new IOException();
            }
            byte[] data=bytes.toByteArray();
            if(data.length<28)throw new IOException();
            javax.crypto.Cipher cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            try{cipher.init(javax.crypto.Cipher.DECRYPT_MODE,new javax.crypto.spec.SecretKeySpec(key,"AES"),
                new javax.crypto.spec.GCMParameterSpec(128,data,0,12));}finally{Arrays.fill(key,(byte)0);}
            byte[] plain=cipher.doFinal(data,12,data.length-12);
            JSONObject profile;
            try{profile=new JSONObject(new String(plain,java.nio.charset.StandardCharsets.UTF_8));}
            finally{Arrays.fill(plain,(byte)0);}
            String address=profile.getString("host"),login=profile.getString("fedoraUser"),pin=profile.getString("fedoraPin");
            if(!login.matches("[a-zA-Z0-9_-]{1,64}")||!pin.matches("SHA256:[A-Za-z0-9+/]{43}"))throw new IOException();
            RelayLink link=new RelayLink(profile);
            try{link.connectJump();}finally{link.close();}
            access.vault.storeRelay(pin,profile);
            runOnUiThread(()->{if(!isDestroyed()&&!access.enabled)access.relayImported(address,login,pin);});
        }catch(Exception e){runOnUiThread(()->access.error("Проверь файл привязки, код и доступность VPS."));}
    }

    void importLocal(boolean screenshots,JSONArray path){
        importPath=path;
        picking=true;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(screenshots?"image/*":"*/*"),screenshots?7:6);
    }
    void playVideo(String id){
        File path=mobileFiles.video(id);
        if(path==null||!access.enabled)return;
        movieOverlay=new FrameLayout(this);movieOverlay.setBackgroundColor(Color.BLACK);
        moviePlayer=new android.widget.VideoView(this);
        movieOverlay.addView(moviePlayer,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
        android.widget.MediaController controller=new android.widget.MediaController(this);
        controller.setAnchorView(movieOverlay);moviePlayer.setMediaController(controller);
        moviePlayer.setVideoURI(Uri.fromFile(path));
        android.widget.Button close=new android.widget.Button(this);
        close.setText("×");close.setContentDescription("Закрыть видео");
        close.setOnClickListener(v->stopVideo());
        movieOverlay.addView(close,new FrameLayout.LayoutParams(135,120,Gravity.TOP|Gravity.LEFT));
        frame.addView(movieOverlay);moviePlayer.start();
    }
    void stopVideo(){
        if(movieOverlay==null)return;
        moviePlayer.stopPlayback();frame.removeView(movieOverlay);
        movieOverlay=null;moviePlayer=null;
    }
    void pick(){
        picking=true;
        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),3);
    }
    void blurBehind(View view,boolean show){
        if(Build.VERSION.SDK_INT<31)return;
        float radius=12*getResources().getDisplayMetrics().density;
        view.setRenderEffect(show?RenderEffect.createBlurEffect(radius,radius,Shader.TileMode.CLAMP):null);
    }
    void capture(){
        if(!access.enabled||scanner!=null)return;
        if(checkSelfPermission(android.Manifest.permission.CAMERA)!=0){requestPermissions(new String[]{android.Manifest.permission.CAMERA},4);return;}
        scanner=new Scanner(this);frame.addView(scanner);blurBehind(web,true);
    }
    public void onRequestPermissionsResult(int code,String[] permissions,int[] result){
        super.onRequestPermissionsResult(code,permissions,result);
        if(code==4&&result.length>0&&result[0]==0)capture();else notice("Для съёмки разреши доступ к камере");
    }
    public void onBackPressed(){
        if(movieOverlay!=null)stopVideo();else if(scanner!=null)scanner.dismiss();else if(!access.enabled)super.onBackPressed();else js("backPage()");
    }
    void processPage()throws Exception{
        File f=new File(getCacheDir(),"page.jpg");
                    Bitmap b=decode(f,2600);
                    int rot=new android.media.ExifInterface(f.getPath()).getAttributeInt("Orientation",1); int angle=rot==6?90:rot==8?270:rot==3?180:0;
                    if(angle!=0){
                        Matrix m=new Matrix();m.postRotate(angle);b=Bitmap.createBitmap(b,0,0,b.getWidth(),b.getHeight(),m,true);
                    }
                    File dst=page(System.currentTimeMillis()+".jpg");
                    try(OutputStream out=new FileOutputStream(dst)){b.compress(Bitmap.CompressFormat.JPEG,90,out);}
        library.register(dst);f.delete();
        runOnUiThread(()->{if(access.enabled)js("showScan('"+dst.getName()+"')");else pending=dst.getName();});
    }
    protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        picking=false;
        if(result!=RESULT_OK)return;
        if(code==8&&data!=null){readRelayPackage(data.getData());return;}
        pool.execute(()->{
            try{
                if(code==6||code==7){
                    mobileFiles.importFile(data.getData(),importPath==null?new JSONArray():importPath);
                    js("refreshFiles()");
                }else if(code==1 || code==3){
                    File f=new File(getCacheDir(),"page.jpg");
                    if(code==3){
                        try(InputStream source=getContentResolver().openInputStream(data.getData()); OutputStream dest=new FileOutputStream(f)){
                            byte[] block=new byte[16384];int n,total=0;
                            while((n=source.read(block))!=-1){total+=n;if(total>32000000)throw new IOException();dest.write(block,0,n);}
                        }
                    }
                    processPage();
                }else if(code==2){
                    PdfDocument pdf=new PdfDocument();try(OutputStream out=getContentResolver().openOutputStream(data.getData())){
                        int n=0;
                        for(String id:exportId.split(",")){
                            Bitmap b=decode(page(id),2600);
                            PdfDocument.Page p=pdf.startPage(new PdfDocument.PageInfo.Builder(595,842,++n).create());
                            Matrix m=new Matrix();m.setRectToRect(new RectF(0,0,b.getWidth(),b.getHeight()),new RectF(16,16,579,826),Matrix.ScaleToFit.CENTER);
                            p.getCanvas().drawBitmap(b,m,new Paint(Paint.FILTER_BITMAP_FLAG));pdf.finishPage(p);b.recycle();
                        }
                        pdf.writeTo(out);
                    }
                    finally{pdf.close();} notice("PDF сохранён");
                }
            }catch(Exception e){notice(e instanceof IOException&&e.getMessage()!=null?e.getMessage():"Не удалось сохранить документ");}
        });
    }
    volatile com.jcraft.jsch.Session ssh;
    void logout(){
        terminal.close();
        dropFedora();
    }
    void dropFedora(){
        laptopCamera.stop();
        terminal.closeFedora();
        com.jcraft.jsch.Session old=ssh;ssh=null;
        if(old!=null)old.disconnect();
        if(activeTunnel!=null){activeTunnel.close();activeTunnel=null;}
    }
    void rememberConnection(String address,String name,String pin,byte[] password){
        forgetConnection();
        activeProfile=new String[]{address,name,pin};
        try{
            byte[] profileKey=MessageDigest.getInstance("SHA-256").digest((name+"|"+pin).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            iconScope=Base64.encodeToString(profileKey,Base64.NO_WRAP);
        }catch(java.security.NoSuchAlgorithmException ignored){iconScope="";}
        activePassword=password;
    }
    void forgetConnection(){
        reconnectHandler.removeCallbacks(reconnectCheck);
        if(activePassword!=null)Arrays.fill(activePassword,(byte)0);
        activePassword=null;activeProfile=null;iconScope="";connecting=false;authBlocked=false;viaRelay=false;
        reconnectDelay=1000;
        connectionState="connecting";
    }
    void scheduleConnection(long delay){
        reconnectHandler.removeCallbacks(reconnectCheck);
        if(activeProfile!=null&&!isDestroyed())reconnectHandler.postDelayed(reconnectCheck,delay);
    }
    void connectionState(String state){
        if(!state.equals(connectionState)){
            connectionState=state;
            js("connectionChanged("+JSONObject.quote(state)+")");
        }
    }
    void checkConnection(){
        if(!foreground||!access.enabled||activeProfile==null||connecting||authBlocked)return;
        com.jcraft.jsch.Session current=ssh;
        if(current!=null&&current.isConnected()){
            if(!viaRelay&&activeProfile!=null&&access.vault.relay(activeProfile[2])!=null){
                reconnectNow();
                return;
            }
            connectionState(viaRelay?"relayed":"online");scheduleConnection(2500);return;
        }
        if(current!=null)dropFedora();
        connectionState("connecting");
        connecting=true;
        int ticket=access.attempt;
        String[] profile=activeProfile;
        byte[] password=activePassword.clone();
        connectionWorker.execute(()->connect(profile[0],profile[1],profile[2],password,false,null,ticket));
    }
    void recoverConnection(com.jcraft.jsch.Session failed){
        runOnUiThread(()->{
            if(ssh==failed&&failed!=null)dropFedora();
            if(activeProfile!=null&&!authBlocked&&!connecting)scheduleConnection(0);
        });
    }
    JSONObject disconnected()throws JSONException{
        String state=connectionState;
        return new JSONObject().put("error",state.equals("credentials")
            ?"Проверь пароль SSH в настройках":state.equals("hostkey")
            ?"Отпечаток SSH изменился":"Ждём подключения к Фёдору").put("connection",state);
    }
    protected void onStop(){
        super.onStop();foreground=false;laptopCamera.stop();stopVideo();mobileFiles.clearPreview();
        if(scanner!=null)scanner.dismiss();
        if(!picking)lock();
    }
    void protectScreen(boolean locked){
        if(locked)getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }
    @Override protected void onResume(){
        super.onResume();
        frame.post(()->{if(foreground&&!isFinishing()){access.promptOnResume();if(access.enabled)checkConnection();}});
    }
    void lock(){access.lock();forgetConnection();logout();js("lockUI()");}
    void connect(String address,String name,String pin,byte[] password,boolean enroll,char[] app,int ticket){
        com.jcraft.jsch.Session session=null;
        RelayLink tunnel=null;
        try{
            com.jcraft.jsch.JSch client=new com.jcraft.jsch.JSch();
            client.setHostKeyRepository(new com.jcraft.jsch.HostKeyRepository(){
                public int check(String host,byte[] bytes){
                    try{
                        String real="SHA256:"+Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes),Base64.NO_WRAP|Base64.NO_PADDING);
                        if(pin.equals(real))return OK;
                    }catch(Exception ignored){}
                    return CHANGED;
                }
                public void add(com.jcraft.jsch.HostKey key,com.jcraft.jsch.UserInfo ui){}
                public void remove(String h,String t){}
                public void remove(String h,String t,byte[] k){}
                public String getKnownHostsRepositoryID(){return "My Fedora";}
                public com.jcraft.jsch.HostKey[] getHostKey(){return new com.jcraft.jsch.HostKey[0];}
                public com.jcraft.jsch.HostKey[] getHostKey(String h,String t){return getHostKey();}
            });
            JSONObject relayJson=access.vault.relay(pin);
            if(relayJson!=null){
                tunnel=new RelayLink(relayJson);
                tunnel.connectJump();
                session=configuredSession(client,name,address,password);
                session.setSocketFactory(tunnel);
                try{session.connect(12000);}finally{tunnel.clear();}
            }else{
                throw new IOException("Нет профиля VPS");
            }
            if(ticket!=access.attempt){session.disconnect();if(tunnel!=null)tunnel.close();return;}
            if(app!=null)access.vault.save(address,name,pin,password,app);
            
            final com.jcraft.jsch.Session live=session;
            final boolean relayUsed=tunnel!=null;
            final RelayLink establishedTunnel=tunnel;
            byte[] profilePassword=app!=null?password.clone():null;
            byte[] secret=enroll?password.clone():null;
            runOnUiThread(()->{
                if(isDestroyed()||!foreground||ticket!=access.attempt){live.disconnect();if(secret!=null)Arrays.fill(secret,(byte)0);if(profilePassword!=null)Arrays.fill(profilePassword,(byte)0);if(establishedTunnel!=null)establishedTunnel.close();return;}
                dropFedora();ssh=live;viaRelay=relayUsed;activeTunnel=establishedTunnel;
                if(app!=null){
                    rememberConnection(address,name,pin,profilePassword);
                    access.clearBio();
                    prefs.edit().remove("host").remove("user").remove("pin").apply();
                }
                connecting=false;reconnectDelay=1000;
                connectionState(viaRelay?"relayed":"online");scheduleConnection(2500);
                if(enroll)access.biometric(secret);
                else if(!access.enabled)access.opened();


            });
        }catch(Exception e){
            if(session!=null)session.disconnect();
            if(tunnel!=null)tunnel.close();
            String cause=String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
            boolean credentials=cause.contains("auth fail")||cause.contains("auth cancel");
            boolean hostKey=cause.contains("hostkey")||cause.contains("host key");
            String msg=credentials?"Проверь пароль и имя пользователя.":hostKey?"Отпечаток не совпадает. Проверь ноутбук.":"Нет подключения. Проверь адрес и сеть.";
            runOnUiThread(()->{
                if(ticket!=access.attempt)return;
                if(app!=null){access.setupFailed(msg);return;}
                connecting=false;
                authBlocked=credentials||hostKey;
                connectionState(credentials?"credentials":hostKey?"hostkey":"offline");
                if(!authBlocked){
                    scheduleConnection(reconnectDelay);
                    reconnectDelay=Math.min(15000,reconnectDelay*2);
                }
            });
        }finally{Arrays.fill(password,(byte)0);if(app!=null)Arrays.fill(app,(char)0);}
    }
    private void reconnectNow(){
        dropFedora();connectionState("connecting");scheduleConnection(0);
    }
    private com.jcraft.jsch.Session configuredSession(com.jcraft.jsch.JSch client,String user,String address,byte[] password)
            throws com.jcraft.jsch.JSchException{
        com.jcraft.jsch.Session session=client.getSession(user,address,22);
        session.setConfig("server_host_key","ecdsa-sha2-nistp256");
        session.setConfig("kex","ecdh-sha2-nistp256,ecdh-sha2-nistp384,diffie-hellman-group14-sha256");
        session.setConfig("StrictHostKeyChecking","yes");
        session.setConfig("PreferredAuthentications","password");
        session.setServerAliveInterval(5000);
        session.setServerAliveCountMax(2);
        session.setPassword(password);
        return session;
    }
    com.jcraft.jsch.Session openVpsConsole()throws Exception{
        String[] profile=activeProfile;
        if(profile==null)throw new IOException("Включи профиль VPS в настройках");
        JSONObject route=access.vault.relay(profile[2]);
        if(route==null)throw new IOException("Включи профиль VPS в настройках");
        return RelayLink.openVps(route,true);
    }
    boolean foreground;
    protected void onStart(){super.onStart();foreground=true;}
    String remote(JSONObject q)throws Exception{return remote(ssh,q);}
    private String remote(com.jcraft.jsch.Session session,JSONObject q)throws Exception{
        if(session==null||!session.isConnected()){
            if(session!=null)recoverConnection(session);
            return disconnected().toString();
        }
        com.jcraft.jsch.ChannelExec ch=null;
        try{
            ch=(com.jcraft.jsch.ChannelExec)session.openChannel("exec");
            ch.setCommand("python3 -B \"$HOME/My Fedora/linux/bridge.py\"");
            ch.setInputStream(new ByteArrayInputStream((q.toString()+"\n").getBytes("UTF-8")));
            InputStream in=ch.getInputStream();ch.connect(8000);
            String line=new BufferedReader(new InputStreamReader(in,"UTF-8")).readLine();
            if(line==null&&!session.isConnected()){recoverConnection(session);return disconnected().toString();}
            if(line==null)return new JSONObject().put("error","Фёдор не вернул ответ. Проверь linux/bridge.py.").toString();
            return new JSONObject(line).toString();
        }catch(com.jcraft.jsch.JSchException e){
            recoverConnection(session);return disconnected().toString();
        }finally{if(ch!=null)ch.disconnect();}
    }
    class Bridge {
        @JavascriptInterface public void laptopCameraStart(int id,boolean recording){
            if(access.enabled&&id>0)laptopCamera.start(id,recording);
        }
        @JavascriptInterface public void laptopCameraStop(){laptopCamera.stop();}
        @JavascriptInterface public String connectionStatus(){return connectionState;}
        @JavascriptInterface public void terminalOpen(int id,int cols,int rows,boolean opencode,boolean vps){
            if(access.enabled)terminal.open(id,cols,rows,opencode,vps);
        }
        @JavascriptInterface public void terminalInput(int id,String data){
            if(access.enabled)terminal.input(id,data);
        }
        @JavascriptInterface public void terminalResize(int id,int cols,int rows){
            if(access.enabled)terminal.resize(id,cols,rows);
        }
        @JavascriptInterface public void terminalAck(int id){terminal.acknowledge(id);}
        @JavascriptInterface public void terminalClose(int id){terminal.close(id);}
        @JavascriptInterface public void call(int id,String input){
            if(!access.enabled)return;
            pool.execute(()->{
                String response;
                try{response=handle(new JSONObject(input)).toString();}
                catch(IOException e){response="{\"error\":"+JSONObject.quote(String.valueOf(e.getMessage()))+"}";}
                catch(Exception e){response="{\"error\":\"Нет соединения или запрос отклонён. Проверь код и сеть.\"}";}
                js("reply("+id+","+JSONObject.quote(response)+")");
            });
        }
        JSONObject handle(JSONObject q)throws Exception{
            JSONObject out=new JSONObject();
            switch(q.getString("action")){
                case "quit":runOnUiThread(()->moveTaskToBack(true));break;
                case "logout":runOnUiThread(Main.this::lock);break;
                case "configure":runOnUiThread(()->{lock();access.mode(true);});break;
                case "forgetBio":access.clearBio();break;
                case "enableBio":runOnUiThread(access::enableBio);break;
                case "profile":
                    String[] current=activeProfile;
                    return out.put("bio",prefs.contains("sealed")).put("relay",current!=null&&access.vault.relay(current[2])!=null);
                case "relay_profile":return out.put("error","Настрой туннель через экран настроек");
                case "cachedIcons":
                    String scope=iconScope;
                    return out.put("icons",scope.isEmpty()?new JSONObject():library.icons(scope));
                case "icons":case "apps":
                    String catalogScope=iconScope;
                    JSONObject data=new JSONObject(remote(q));
                    if(!catalogScope.isEmpty()&&catalogScope.equals(iconScope)){
                        if(data.has("icons"))library.storeIcons(catalogScope,data.getJSONObject("icons"));
                        if(data.has("apps"))library.pruneIcons(catalogScope,data.getJSONArray("apps"));
                    }
                    return data;
                case "importLocal":
                    JSONArray selected=q.getJSONArray("path");
                    runOnUiThread(()->importLocal(q.optBoolean("screenshots"),selected));break;
                case "previewFile":return mobileFiles.preview(q);
                case "playVideo":
                    String videoId=q.getString("id");runOnUiThread(()->playVideo(videoId));break;
                case "clearPreview":mobileFiles.clearPreview();break;
                case "files":case "edit_file":case "move_file":case "mkdir":
                    return q.optBoolean("local")?mobileFiles.local(q):new JSONObject(remote(q));
                case "archive":case "threads":case "openThread":case "saveThread":return library.query(q);
                case "preview":
                    ByteArrayOutputStream buf=new ByteArrayOutputStream();
                    decode(page(q.getString("id")),1600).compress(Bitmap.CompressFormat.JPEG,85,buf);
                    return out.put("data",Base64.encodeToString(buf.toByteArray(),Base64.NO_WRAP));
                case "photo":runOnUiThread(Main.this::pick);break;
                case "camera":runOnUiThread(Main.this::capture);break;
                case "export":
                    exportId=q.getString("id");
                    picking=true;runOnUiThread(()->startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/pdf").putExtra(Intent.EXTRA_TITLE,"My Fedora.pdf"),2));break;
                case "rustdesk_start":
                    if(rustdeskIntent("123456").resolveActivity(getPackageManager())==null)
                        return out.put("error","Установи RustDesk для Android с поддержкой ссылок");
                    JSONObject started=new JSONObject(remote(q));
                    if(!started.has("peer"))return started;
                    String peer=started.getString("peer");
                    if(!peer.matches("[A-Za-z0-9_-]{3,64}"))return out.put("error","RustDesk вернул неверный ID");
                    return out.put("ticket",issueRustdeskTicket(peer));
                case "rustdesk_open":
                    String target=useRustdeskTicket(q.getString("ticket"));
                    if(target==null)return out.put("error","Ссылка устарела. Подключись снова.");
                    runOnUiThread(()->{
                        if(!access.enabled||!foreground)return;
                        try{startActivity(rustdeskIntent(target));}
                        catch(ActivityNotFoundException error){notice("RustDesk не смог открыть ссылку");}
                    });
                    break;
                case "save":
                case "chat":
                    if(q.has("scan"))q.put("image",Base64.encodeToString(java.nio.file.Files.readAllBytes(page(q.getString("scan")).toPath()),Base64.NO_WRAP));
                    return new JSONObject(remote(q));
                default:return new JSONObject(remote(q));
            }
            return out;
        }
    }
}
