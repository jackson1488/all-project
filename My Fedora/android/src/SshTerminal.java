package dev.myfedora;

import android.util.Base64;
import com.jcraft.jsch.Channel;
import com.jcraft.jsch.ChannelShell;
import com.jcraft.jsch.ChannelExec;
import com.jcraft.jsch.Session;
import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import org.json.JSONObject;

final class SshTerminal {
    private final Main activity;
    private final ThreadPoolExecutor controls=new ThreadPoolExecutor(
        1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(128));
    private volatile Channel shell;
    private volatile Session ownedSession;
    private volatile boolean vpsTerminal;
    private volatile int terminalId;
    private volatile boolean destroyed;
    private volatile Semaphore outputSlots;

    SshTerminal(Main owner){activity=owner;}

    private void enqueue(Runnable operation){
        try{controls.execute(operation);}catch(RejectedExecutionException ignored){}
    }

    void open(int id,int columns,int rows,boolean opencode,boolean vps){
        terminalId=id;vpsTerminal=vps;
        enqueue(()->{
            if(terminalId!=id||destroyed)return;
            closeShell();
            Session ssh=activity.ssh;
            if(vps){
                try{
                    ssh=activity.openVpsConsole();
                    if(terminalId!=id||destroyed){ssh.disconnect();return;}
                    ownedSession=ssh;
                }catch(Exception error){
                    emit(id,"terminalStatus",error instanceof IOException?error.getMessage():"Не удалось подключиться к VPS");
                    return;
                }
            }
            if(ssh==null||!ssh.isConnected()){
                if(ssh!=null)activity.recoverConnection(ssh);
                emit(id,"terminalStatus","Ждём подключения к Фёдору");
                return;
            }
            Channel channel=null;
            try{
                int cols=bound(columns,20,240),lines=bound(rows,5,120);
                if(opencode){
                    ChannelExec exec=(ChannelExec)ssh.openChannel("exec");
                    channel=exec;
                    exec.setCommand("if [ -x \"$HOME/.local/bin/opencode\" ]; then exec \"$HOME/.local/bin/opencode\"; fi; exec opencode");
                    exec.setPty(true);exec.setPtyType("xterm-256color",cols,lines,0,0);
                }else{
                    ChannelShell interactive=(ChannelShell)ssh.openChannel("shell");
                    channel=interactive;
                    interactive.setPty(true);interactive.setPtyType("xterm-256color",cols,lines,0,0);
                }
                InputStream incoming=channel.getInputStream();
                channel.connect(5000);
                if(terminalId!=id||destroyed){channel.disconnect();return;}
                shell=channel;
                emit(id,"terminalStatus","");
                Channel current=channel;
                Semaphore slots=new Semaphore(8);outputSlots=slots;
                new Thread(()->stream(id,current,incoming,slots),"myfedora-ssh-terminal").start();
            }catch(Exception error){
                if(channel!=null)channel.disconnect();
                if(vps&&ssh!=null)ssh.disconnect();
                emit(id,"terminalStatus","Не удалось открыть терминал");
            }
        });
    }

    void input(int id,String data){
        if(data.length()>16384)return;
        enqueue(()->{
            Channel channel=shell;
            if(terminalId!=id||channel==null||!channel.isConnected())return;
            try{
                OutputStream outgoing=channel.getOutputStream();
                outgoing.write(data.getBytes(StandardCharsets.UTF_8));outgoing.flush();
            }catch(Exception error){channel.disconnect();}
        });
    }

    void resize(int id,int columns,int rows){
        enqueue(()->{
            Channel channel=shell;
            if(terminalId!=id||channel==null||!channel.isConnected())return;
            int cols=bound(columns,20,240),lines=bound(rows,5,120);
            if(channel instanceof ChannelExec)((ChannelExec)channel).setPtySize(cols,lines,0,0);
            else if(channel instanceof ChannelShell)((ChannelShell)channel).setPtySize(cols,lines,0,0);
        });
    }

    private int bound(int value,int min,int max){return Math.max(min,Math.min(max,value));}
    private void emit(int id,String event,String value){activity.js(event+"("+id+","+JSONObject.quote(value)+")");}

    void acknowledge(int id){
        Semaphore slots=outputSlots;
        if(terminalId==id&&slots!=null)slots.release();
    }

    private void stream(int id,Channel channel,InputStream incoming,Semaphore slots){
        byte[] buffer=new byte[8192];
        try{
            int n;
            while(terminalId==id&&!destroyed&&(n=incoming.read(buffer))>=0){
                if(n==0)continue;
                while(!slots.tryAcquire(1,TimeUnit.SECONDS)){if(terminalId!=id||destroyed)return;}
                if(terminalId!=id||destroyed)return;
                emit(id,"terminalOutput",Base64.encodeToString(buffer,0,n,Base64.NO_WRAP));
            }
        }catch(Exception ignored){}
        finally{
            channel.disconnect();
            if(terminalId==id&&!destroyed){
                Session current=activity.ssh;
                if(current!=null&&!current.isConnected())activity.recoverConnection(current);
                emit(id,"terminalStatus","Сеанс завершён");
            }
        }
    }

    void close(int id){
        if(terminalId!=id)return;
        close();
    }
    void closeFedora(){if(!vpsTerminal)close();}
    void close(){
        terminalId=0;vpsTerminal=false;
        Channel current=shell;
        if(current!=null)current.disconnect();
        Session vps=ownedSession;ownedSession=null;if(vps!=null)vps.disconnect();
    }
    private void closeShell(){
        Channel current=shell;shell=null;
        if(current!=null)current.disconnect();
        Session vps=ownedSession;ownedSession=null;if(vps!=null)vps.disconnect();
    }
    void destroy(){
        destroyed=true;close();controls.shutdownNow();
    }
}
