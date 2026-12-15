package dev.myfedora;
import android.hardware.Camera;
import android.widget.*;
import android.view.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import java.io.*;

@SuppressWarnings("deprecation")
final class Scanner extends FrameLayout implements TextureView.SurfaceTextureListener {
    final Main a;
    Camera camera;
    TextureView preview;
    FrameLayout sheet;
    boolean shooting, closing;
    int d(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    LayoutParams params(int width,int height,int gravity,int bottom){
        LayoutParams p=new LayoutParams(width,height,gravity);p.bottomMargin=d(bottom);return p;
    }
    GradientDrawable surface(int color,int r){
        GradientDrawable bg=new GradientDrawable();bg.setColor(color);bg.setCornerRadius(d(r));return bg;
    }
    Scanner(Main activity){
        super(activity);a=activity;
        setBackgroundColor(0x96000000);setOnClickListener(v->dismiss());
        sheet=new FrameLayout(a);sheet.setBackground(surface(0xff1d152b,30));sheet.setClipToOutline(true);
        sheet.setClickable(true);addView(sheet,params(-1,(int)(a.frame.getHeight()*.88f),Gravity.BOTTOM,0));
        TextView bar=new TextView(a);bar.setText("Сканирование");bar.setTextSize(18);bar.setGravity(Gravity.CENTER);
        bar.setTextColor(Color.WHITE);bar.setTypeface(Typeface.DEFAULT_BOLD);
        sheet.addView(bar,params(-1,d(68),Gravity.TOP,0));
        View handle=new View(a);handle.setBackground(surface(0xffaa91cf,5));
        LayoutParams hp=params(d(44),d(4),Gravity.TOP|Gravity.CENTER_HORIZONTAL,0);hp.topMargin=d(8);sheet.addView(handle,hp);
        bar.setOnTouchListener(new OnTouchListener(){
            float start;
            public boolean onTouch(View v,MotionEvent e){
                if(e.getAction()==0)start=e.getRawY();
                if(e.getAction()==2)sheet.setTranslationY(Math.max(0,e.getRawY()-start));
                if(e.getAction()==1||e.getAction()==3){
                    if(sheet.getTranslationY()>d(88))dismiss();else sheet.animate().translationY(0).setDuration(160).start();
                }
                return true;
            }
        });
        preview=new TextureView(a);LayoutParams lp=params(-1,-1,Gravity.CENTER,108);lp.topMargin=d(68);
        sheet.addView(preview,lp);preview.setSurfaceTextureListener(this);
        View shutter=new View(a);GradientDrawable circle=surface(Color.WHITE,40);circle.setStroke(d(5),0xffb476ff);
        shutter.setBackground(circle);shutter.setContentDescription("Снять страницу");
        sheet.addView(shutter,params(d(74),d(74),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL,17));
        shutter.setOnClickListener(v->shoot());
        TextView cancel=new TextView(a);cancel.setText("Закрыть");cancel.setGravity(Gravity.CENTER);cancel.setTextColor(0xffd5bdff);
        sheet.addView(cancel,params(d(106),d(60),Gravity.BOTTOM|Gravity.LEFT,24));cancel.setOnClickListener(v->dismiss());
        TextView gallery=new TextView(a);gallery.setText("Галерея");gallery.setGravity(Gravity.CENTER);gallery.setTextColor(0xffd5bdff);
        sheet.addView(gallery,params(d(106),d(60),Gravity.BOTTOM|Gravity.RIGHT,24));gallery.setOnClickListener(v->{dismiss();a.pick();});
        sheet.setTranslationY(a.frame.getHeight());sheet.animate().translationY(0).setDuration(310).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }
    public void onSurfaceTextureAvailable(SurfaceTexture texture,int w,int h){
        try{
            int id=0;Camera.CameraInfo info=new Camera.CameraInfo();
            for(int i=0;i<Camera.getNumberOfCameras();i++){Camera.getCameraInfo(i,info);if(info.facing==Camera.CameraInfo.CAMERA_FACING_BACK){id=i;break;}}
            Camera.getCameraInfo(id,info);camera=Camera.open(id);
            int rotation=a.getWindowManager().getDefaultDisplay().getRotation()*90;
            int angle=(info.orientation-rotation+360)%360;
            camera.setDisplayOrientation(angle);
            Camera.Parameters p=camera.getParameters();p.setRotation((info.orientation+rotation)%360);
            if(p.getSupportedFocusModes().contains("continuous-picture"))p.setFocusMode("continuous-picture");
            Camera.Size best=null;
            for(Camera.Size s:p.getSupportedPictureSizes()){
                if(s.width<=3200&&(best==null||s.width>best.width))best=s;
            }
            if(best!=null)p.setPictureSize(best.width,best.height);
            camera.setParameters(p);Camera.Size size=camera.getParameters().getPreviewSize();
            float ratio=angle%180==0?(float)size.width/size.height:(float)size.height/size.width;
            Matrix m=new Matrix();m.setScale(Math.max(1f,ratio*h/w),Math.max(1f,w/(ratio*h)),w/2f,h/2f);preview.setTransform(m);
            camera.setPreviewTexture(texture);camera.startPreview();
        }catch(Exception e){dismiss();a.notice("Камера недоступна");}
    }
    void shoot(){
        if(camera==null||shooting)return;
        shooting=true;
        try{camera.takePicture(null,null,(bytes,c)->{
            dismiss();
            a.pool.execute(()->{
                try{
                    try(OutputStream out=new FileOutputStream(new File(a.getCacheDir(),"page.jpg"))){out.write(bytes);}
                    a.processPage();
                }catch(Exception e){a.notice("Ошибка сохранения");}
            });
        });}catch(Exception e){shooting=false;a.notice("Попробуй ещё раз");}
    }
    void close(){if(camera!=null){camera.release();camera=null;}}
    void dismiss(){
        if(closing)return;
        closing=true;close();
        sheet.animate().translationY(getHeight()).setDuration(190).withEndAction(()->{
            a.frame.removeView(this);
            if(a.scanner==this){
                a.scanner=null;
                a.blurBehind(a.web,false);
            }
        }).start();
    }
    public boolean onSurfaceTextureDestroyed(SurfaceTexture s){close();return true;}
    public void onSurfaceTextureSizeChanged(SurfaceTexture t,int w,int h){}
    public void onSurfaceTextureUpdated(SurfaceTexture t){}
}
