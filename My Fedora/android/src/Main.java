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
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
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
                if(code==1){
                    File f=new File(getCacheDir(),"page.jpg");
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
    static String pin(X509Certificate cert)throws Exception{
        StringBuilder s=new StringBuilder();
        for(byte b:MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()))s.append(String.format(Locale.US,"%02x",b&255));
        return s.toString();
    }
    String remote(JSONObject q)throws Exception{
        String[] cfg=prefs.getString("pair","").split(" ");
        if(cfg.length!=3)throw new IOException();
        SSLContext ctx=SSLContext.getInstance("TLS");
        ctx.init(null,new TrustManager[]{new X509TrustManager(){
            public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
            public void checkClientTrusted(X509Certificate[] c,String a)throws java.security.cert.CertificateException{throw new java.security.cert.CertificateException();}
            public void checkServerTrusted(X509Certificate[] c,String a)throws java.security.cert.CertificateException{
                try{c[0].checkValidity();if(cfg[1].equals(pin(c[0])))return;}catch(Exception ignored){}
                throw new java.security.cert.CertificateException("Pin mismatch");
            }
        }},null);
        try(SSLSocket s=(SSLSocket)ctx.getSocketFactory().createSocket()){
            s.connect(new InetSocketAddress(cfg[0],48732),4500);s.setSoTimeout(105000);s.startHandshake();
            s.getOutputStream().write((cfg[2]+"\n"+q.toString()+"\n").getBytes("UTF-8"));
            String line=new BufferedReader(new InputStreamReader(s.getInputStream(),"UTF-8")).readLine();
            return new JSONObject(line).toString();
        }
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
                case "pair":
                    String value=q.getString("value").trim().replaceAll("\\s+"," ");
                    if(!value.matches("[0-9.]{7,15} [a-f0-9]{64} [a-f0-9]{48}") || !(value.startsWith("127.0.0.1 ") || InetAddress.getByName(value.split(" ")[0]).isSiteLocalAddress()))
                        return out.put("error","Нужен код из setup.sh");
                    prefs.edit().putString("pair",value).apply();break;
                case "archive":
                    String[] names=pages.list();Arrays.sort(names,Collections.reverseOrder());
                    return out.put("list",new JSONArray(Arrays.asList(names)));
                case "preview":
                    ByteArrayOutputStream buf=new ByteArrayOutputStream();
                    decode(page(q.getString("id")),1600).compress(Bitmap.CompressFormat.JPEG,85,buf);
                    return out.put("data",Base64.encodeToString(buf.toByteArray(),Base64.NO_WRAP));
                case "camera":runOnUiThread(Main.this::capture);break;
                case "export":
                    exportId=q.getString("id");
                    runOnUiThread(()->startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/pdf").putExtra(Intent.EXTRA_TITLE,"My Fedora.pdf"),2));break;
                case "viewer":
                    Intent i=getPackageManager().getLaunchIntentForPackage("com.carriez.flutter_hbb");
                    if(i==null)return out.put("error","Установи RustDesk для Android");
                    runOnUiThread(()->startActivity(i));break;
                case "chat":
                    if(q.has("scan"))q.put("image",Base64.encodeToString(java.nio.file.Files.readAllBytes(page(q.getString("scan")).toPath()),Base64.NO_WRAP));
                    return new JSONObject(remote(q));
                default:return new JSONObject(remote(q));
            }
            return out;
        }
    }
}
