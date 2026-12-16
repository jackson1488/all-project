package dev.myfedora;

import android.util.Base64;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.Session;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

final class LaptopCamera {
    private final Main app;
    private volatile int requestId;
    private volatile ChannelExec channel;

    LaptopCamera(Main app){this.app=app;}

    synchronized void start(int id,boolean record){
        stop();
        requestId=id;
        new Thread(()->receive(id,record),"myfedora-laptop-camera").start();
    }

    synchronized void stop(){
        requestId=0;
        ChannelExec previous=channel;
        channel=null;
        if(previous!=null)new Thread(()->{
            try{java.io.OutputStream out=previous.getOutputStream();out.write(1);out.flush();}catch(Exception ignored){}
            finally{previous.disconnect();}
        },"myfedora-camera-stop").start();
    }

    private void update(int id,String text){app.js("laptopCameraStatus("+id+","+JSONObject.quote(text)+")");}

    private void receive(int id,boolean record){
        ChannelExec opened=null;
        boolean frames=false;
        try{
            Session ssh=app.ssh;
            if(ssh==null||!ssh.isConnected())throw new IllegalStateException("Нет связи с Фёдором");
            opened=(ChannelExec)ssh.openChannel("exec");
            opened.setCommand("python3 -B \"$HOME/My Fedora/linux/camera_stream.py\""+(record?" record":" preview"));
            InputStream input=opened.getInputStream();
            InputStream errors=opened.getErrStream();
            opened.connect(6000);
            synchronized(this){
                if(requestId!=id||!app.access.enabled)return;
                channel=opened;
            }
            ByteArrayOutputStream frame=new ByteArrayOutputStream();
            AtomicBoolean busy=new AtomicBoolean();
            byte[] block=new byte[8192];
            int previous=-1,count;
            while(requestId==id&&(count=input.read(block))>=0){
                for(int i=0;i<count;i++){
                    int value=block[i]&255;
                    if(frame.size()==0){
                        if(previous==255&&value==216){frame.write(255);frame.write(216);}
                    }else{
                        frame.write(value);
                        if(previous==255&&value==217){
                            frames=true;
                            if(busy.compareAndSet(false,true)){
                                String data=Base64.encodeToString(frame.toByteArray(),Base64.NO_WRAP);
                                app.runOnUiThread(()->{
                                    if(requestId!=id||app.isDestroyed()){busy.set(false);return;}
                                    app.web.evaluateJavascript("laptopCameraFrame("+id+","+JSONObject.quote(data)+")",v->busy.set(false));
                                });
                            }
                            frame.reset();
                        }else if(frame.size()>1048576)frame.reset();
                    }
                    previous=value;
                }
            }
            if(requestId==id){
                byte[] error=new byte[Math.min(600,errors.available())];
                if(error.length>0)errors.read(error);
                String reason=new String(error,java.nio.charset.StandardCharsets.UTF_8).trim();
                update(id,frames?"Трансляция завершена":reason.isEmpty()?"Не удалось читать камеру":reason);
            }
        }catch(Exception error){
            if(requestId==id)update(id,"Не удалось подключить камеру Фёдора");
        }finally{
            if(opened!=null)opened.disconnect();
            synchronized(this){if(channel==opened)channel=null;}
        }
    }
}
