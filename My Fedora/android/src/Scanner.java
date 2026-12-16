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
        sheet=new FrameLayout(a);
        sheet.setBackground(surface(0xff100d15,26));sheet.setClipToOutline(true);
        sheet.setClickable(true);
        addView(sheet,params(-1,-1,Gravity.BOTTOM,0));

        preview=new TextureView(a);
        sheet.addView(preview,params(-1,-1,Gravity.FILL,0));
        preview.setSurfaceTextureListener(this);
        View shade=new View(a);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,new int[]{0xe6100d15,0x00100d15}));
        sheet.addView(shade,params(-1,d(150),Gravity.BOTTOM,0));

        View shutter=new View(a);
        GradientDrawable circle=surface(Color.WHITE,44);circle.setStroke(d(5),0xffd3a7ff);
        shutter.setBackground(circle);shutter.setContentDescription("Снять страницу");
        sheet.addView(shutter,params(d(78),d(78),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL,25));
        shutter.setOnClickListener(v->shoot());

        control("scan_close","Закрыть",Gravity.TOP|Gravity.LEFT,16,16,0,this::dismiss);
        control("scan_gallery","Открыть галерею",Gravity.TOP|Gravity.RIGHT,16,16,0,()->{
            if(shooting)return;
            dismiss();a.pick();
        });
        flash=control("scan_flash","Вспышка",Gravity.BOTTOM|Gravity.LEFT,26,0,38,this::toggleFlash);
        flip=control("scan_flip","Сменить камеру",Gravity.BOTTOM|Gravity.RIGHT,26,0,38,this::switchCamera);
        flash.setEnabled(false);flip.setEnabled(Camera.getNumberOfCameras()>1);
        sheet.setTranslationY(a.frame.getHeight());sheet.animate().translationY(0).setDuration(310).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }
    ImageButton flash,flip;
    int cameraId;
    boolean flashOn;
    ImageButton control(String icon,String label,int gravity,int side,int top,int bottom,Runnable action){
        ImageButton button=new ImageButton(a);
        button.setImageResource(getResources().getIdentifier(icon,"drawable",a.getPackageName()));button.setContentDescription(label);
        button.setBackground(surface(0x66151020,25));
        button.setOnClickListener(v->action.run());
        LayoutParams layout=params(d(50),d(50),gravity,bottom);
        layout.leftMargin=d(side);layout.rightMargin=d(side);layout.topMargin=d(top);
        sheet.addView(button,layout);
        return button;
    }
    void toggleFlash(){
        if(camera==null||closing||shooting)return;
        try{
            Camera.Parameters parameters=camera.getParameters();
            java.util.List<String> modes=parameters.getSupportedFlashModes();
            if(modes==null||!modes.contains(Camera.Parameters.FLASH_MODE_ON))return;
            boolean on=!flashOn;
            parameters.setFlashMode(on?Camera.Parameters.FLASH_MODE_ON:Camera.Parameters.FLASH_MODE_OFF);
            camera.setParameters(parameters);
            flashOn=on;flash.setColorFilter(on?0xffffdc85:Color.WHITE);
            flash.setContentDescription(on?"Вспышка включена":"Вспышка выключена");
        }catch(RuntimeException e){a.notice("Не удалось переключить вспышку");}
    }
    void switchCamera(){
        int cameras=Camera.getNumberOfCameras();
        if(shooting||closing||camera==null||cameras<2||!preview.isAvailable())return;
        int previous=cameraId;
        close();
        try{openCamera((previous+1)%cameras,preview.getSurfaceTexture(),preview.getWidth(),preview.getHeight());}
        catch(Exception e){
            close();
            try{openCamera(previous,preview.getSurfaceTexture(),preview.getWidth(),preview.getHeight());}
            catch(Exception failure){dismiss();}
            a.notice("Не удалось сменить камеру");
        }
    }
    public void onSurfaceTextureAvailable(SurfaceTexture texture,int w,int h){
        if(closing)return;
        try{
            int id=0;
            Camera.CameraInfo info=new Camera.CameraInfo();
            for(int i=0;i<Camera.getNumberOfCameras();i++){
                Camera.getCameraInfo(i,info);
                if(info.facing==Camera.CameraInfo.CAMERA_FACING_BACK){id=i;break;}
            }
            openCamera(id,texture,w,h);
        }catch(Exception e){dismiss();a.notice("Камера недоступна");}
    }
    void openCamera(int id,SurfaceTexture texture,int w,int h)throws IOException{
            Camera.CameraInfo info=new Camera.CameraInfo();
            Camera.getCameraInfo(id,info);camera=Camera.open(id);
            boolean front=info.facing==Camera.CameraInfo.CAMERA_FACING_FRONT;
            int rotation=a.getWindowManager().getDefaultDisplay().getRotation()*90;
            int angle=front?(360-(info.orientation+rotation)%360)%360:(info.orientation-rotation+360)%360;
            camera.setDisplayOrientation(angle);
            Camera.Parameters p=camera.getParameters();
            p.setRotation(front?(info.orientation-rotation+360)%360:(info.orientation+rotation)%360);
            java.util.List<String> focus=p.getSupportedFocusModes();
            if(focus!=null&&focus.contains("continuous-picture"))p.setFocusMode("continuous-picture");
            java.util.List<String> flashModes=p.getSupportedFlashModes();
            boolean canFlash=flashModes!=null&&flashModes.contains(Camera.Parameters.FLASH_MODE_ON);
            if(canFlash)p.setFlashMode(Camera.Parameters.FLASH_MODE_OFF);
            flash.setEnabled(canFlash);flash.setAlpha(canFlash?1f:.32f);flash.setColorFilter(Color.WHITE);
            flash.setContentDescription(canFlash?"Вспышка выключена":"Вспышка недоступна");
            flashOn=false;
            Camera.Size best=null;
            for(Camera.Size size:p.getSupportedPictureSizes()){
                if(size.width<=3200&&(best==null||size.width>best.width))best=size;
            }
            if(best!=null)p.setPictureSize(best.width,best.height);
            camera.setParameters(p);Camera.Size size=camera.getParameters().getPreviewSize();
            float ratio=angle%180==0?(float)size.width/size.height:(float)size.height/size.width;
            Matrix m=new Matrix();m.setScale(Math.max(1f,ratio*h/w),Math.max(1f,w/(ratio*h)),w/2f,h/2f);preview.setTransform(m);
            camera.setPreviewTexture(texture);camera.startPreview();cameraId=id;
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
