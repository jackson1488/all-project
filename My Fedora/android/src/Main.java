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
    File pages;
    SharedPreferences prefs;
    ExecutorService pool=Executors.newFixedThreadPool(2);
    String exportId;
    final Uri cameraUri=Uri.parse("content://dev.myfedora.capture/page");

    public void onCreate(Bundle b){
        super.onCreate(b);
        pages=new File(getFilesDir(),"scans"); pages.mkdirs();
        prefs=getSharedPreferences("local",MODE_PRIVATE);
        if(b!=null)exportId=b.getString("pdf");
        web=new WebView(this);
        web.setBackgroundColor(0xff0a101b);
        FrameLayout frame=new FrameLayout(this);
        frame.setBackgroundColor(0xff0a101b);
        frame.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            return i.consumeSystemWindowInsets();
        });
        frame.addView(web);setContentView(frame);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient(){
            public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r){return true;}
            public WebResourceResponse shouldInterceptRequest(WebView w,WebResourceRequest r){
                String url=r.getUrl().toString();
                try{
                    if(url.matches("https://myfedora.invalid/(index.html|ui.js|style.css)"))
                        return new WebResourceResponse(url.endsWith("js")?"application/javascript":url.endsWith("css")?"text/css":"text/html","UTF-8",getAssets().open(r.getUrl().getLastPathSegment()));
                }catch(Exception ignored){}
                return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));
            }
        });
        web.addJavascriptInterface(new Bridge(),"Phone");
        web.loadUrl("https://myfedora.invalid/index.html");
    }
    protected void onSaveInstanceState(Bundle b){super.onSaveInstanceState(b);b.putString("pdf",exportId);}
    protected void onDestroy(){pool.shutdownNow();web.destroy();super.onDestroy();}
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
    void capture(){
        try{
            new File(getCacheDir(),"page.jpg").delete();
            Intent i=new Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT,cameraUri);
            i.setClipData(ClipData.newRawUri("scan",cameraUri));i.addFlags(3);
            startActivityForResult(i,1);
        }catch(Exception e){notice("Камера недоступна");}
    }
    protected void onActivityResult(int code,int result,Intent data){
        super.onActivityResult(code,result,data);
        if(code==1)revokeUriPermission(cameraUri,3);
        if(result!=RESULT_OK)return;
        pool.execute(()->{
            try{
                if(code==1 || code==3){
                    File f=new File(getCacheDir(),"page.jpg");
                    if(code==3){
                        try(InputStream source=getContentResolver().openInputStream(data.getData()); OutputStream dest=new FileOutputStream(f)){
                            byte[] block=new byte[16384];int n,total=0;
                            while((n=source.read(block))!=-1){total+=n;if(total>32000000)throw new IOException();dest.write(block,0,n);}
                        }
                    }
                    Bitmap b=decode(f,2600);
                    int rot=new android.media.ExifInterface(f.getPath()).getAttributeInt("Orientation",1); int angle=rot==6?90:rot==8?270:rot==3?180:0;
                    if(angle!=0){
                        Matrix m=new Matrix();m.postRotate(angle);b=Bitmap.createBitmap(b,0,0,b.getWidth(),b.getHeight(),m,true);
                    }
                    File dst=page(System.currentTimeMillis()+".jpg");
                    try(OutputStream out=new FileOutputStream(dst)){b.compress(Bitmap.CompressFormat.JPEG,90,out);}
                    f.delete();js("showScan('"+dst.getName()+"')");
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
            }catch(Exception e){notice("Не удалось сохранить документ");}
        });
    }
    volatile com.jcraft.jsch.Session ssh;
    void logout(){
        com.jcraft.jsch.Session old=ssh;ssh=null;
        if(old!=null)old.disconnect();
    }
    protected void onStop(){super.onStop();foreground=false;logout();}
    protected void onRestart(){
        super.onRestart();
        js("if(['home','apps','tasks','files'].includes(screen))go(screen)");
    }
    void login(){
        android.widget.LinearLayout form=new android.widget.LinearLayout(this);
        form.setOrientation(1);form.setPadding(46,26,46,10);
        android.widget.EditText host=new android.widget.EditText(this),user=new android.widget.EditText(this),
            fingerprint=new android.widget.EditText(this),password=new android.widget.EditText(this);
        host.setHint("Адрес ноутбука");host.setText(prefs.getString("host",""));
        user.setHint("Пользователь Fedora");user.setText(prefs.getString("user",""));
        fingerprint.setHint("SHA256 из ssh/fingerprint.sh");fingerprint.setText(prefs.getString("pin",""));
        password.setHint("Пароль SSH");password.setInputType(129);
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        for(android.widget.EditText field:new android.widget.EditText[]{host,user,fingerprint,password}){
            field.setSingleLine(true);field.setSaveEnabled(false);form.addView(field);
        }
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Войти по SSH").setView(form)
          .setNegativeButton("Отмена",null).setPositiveButton("Войти",(d,w)->{
            String address=host.getText().toString().trim(),name=user.getText().toString().trim(),pin=fingerprint.getText().toString().trim();
            byte[] pass=password.getText().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            password.getText().clear();
            if(!address.matches("[a-zA-Z0-9.:-]{1,253}") || !name.matches("[a-zA-Z0-9_-]{1,64}") || !pin.matches("SHA256:[A-Za-z0-9+/]{43}") || pass.length==0){
                Arrays.fill(pass,(byte)0);notice("Проверь адрес, имя, отпечаток SHA256 и пароль");return;
            }
            logout();notice("Подключение по SSH…");
            pool.execute(()->connect(address,name,pin,pass));
          }).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
    }
    void connect(String address,String name,String pin,byte[] password){
        com.jcraft.jsch.Session session=null;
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
            session=client.getSession(name,address,22);
            session.setConfig("server_host_key","ecdsa-sha2-nistp256");
            session.setConfig("kex","ecdh-sha2-nistp256,ecdh-sha2-nistp384,diffie-hellman-group14-sha256");
            session.setConfig("StrictHostKeyChecking","yes");
            session.setConfig("PreferredAuthentications","password");
            session.setPassword(password);
            session.connect(12000);
            
            final com.jcraft.jsch.Session live=session;
            runOnUiThread(()->{
                if(isDestroyed()||!foreground){live.disconnect();return;}
                logout();ssh=live;
                prefs.edit().clear().putString("host",address).putString("user",name).putString("pin",pin).apply();
                js("loggedIn()");
            });
        }catch(Exception e){
            if(session!=null)session.disconnect();
            notice("Не удалось войти. Проверь адрес, отпечаток и пароль SSH.");
        }finally{Arrays.fill(password,(byte)0);}
    }
    boolean foreground;
    protected void onStart(){super.onStart();foreground=true;}
    String remote(JSONObject q)throws Exception{
        com.jcraft.jsch.Session session=ssh;
        if(session==null||!session.isConnected())return new JSONObject().put("error","Сначала войди по SSH").toString();
        com.jcraft.jsch.ChannelExec ch=(com.jcraft.jsch.ChannelExec)session.openChannel("exec");
        try{
            ch.setCommand("python3 -B \"$HOME/My Fedora/linux/bridge.py\"");
            ch.setInputStream(new ByteArrayInputStream((q.toString()+"\n").getBytes("UTF-8")));
            InputStream in=ch.getInputStream();ch.connect(8000);
            String line=new BufferedReader(new InputStreamReader(in,"UTF-8")).readLine();
            return new JSONObject(line).toString();
        }finally{ch.disconnect();}
    }
    class Bridge {
        @JavascriptInterface public void call(int id,String input){
            pool.execute(()->{
                String response;
                try{response=handle(new JSONObject(input)).toString();}
                catch(Exception e){response="{\"error\":\"Нет соединения или запрос отклонён. Проверь код и сеть.\"}";}
                js("reply("+id+","+JSONObject.quote(response)+")");
            });
        }
        JSONObject handle(JSONObject q)throws Exception{
            JSONObject out=new JSONObject();
            switch(q.getString("action")){
                case "login":runOnUiThread(Main.this::login);break;
                case "logout":logout();break;
                case "archive":
                    String[] names=pages.list();Arrays.sort(names,Collections.reverseOrder());
                    return out.put("list",new JSONArray(Arrays.asList(names)));
                case "preview":
                    ByteArrayOutputStream buf=new ByteArrayOutputStream();
                    decode(page(q.getString("id")),1600).compress(Bitmap.CompressFormat.JPEG,85,buf);
                    return out.put("data",Base64.encodeToString(buf.toByteArray(),Base64.NO_WRAP));
                case "photo":runOnUiThread(()->startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),3));break;
                case "camera":runOnUiThread(Main.this::capture);break;
                case "export":
                    exportId=q.getString("id");
                    runOnUiThread(()->startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/pdf").putExtra(Intent.EXTRA_TITLE,"My Fedora.pdf"),2));break;
                case "viewer":
                    Intent i=getPackageManager().getLaunchIntentForPackage("com.carriez.flutter_hbb");
                    if(i==null)return out.put("error","Установи RustDesk для Android");
                    runOnUiThread(()->startActivity(i));break;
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
