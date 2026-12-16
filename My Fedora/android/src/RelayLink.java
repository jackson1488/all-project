package dev.myfedora;

import com.jcraft.jsch.*;
import android.util.Base64;
import java.io.*;
import java.net.*;
import java.security.*;
import java.security.cert.*;
import java.util.Arrays;
import javax.net.ssl.*;
import org.json.JSONObject;

final class RelayLink implements SocketFactory {
    private final String host;
    private final int port;
    private final byte[] certificate;
    private final byte[] token;
    private final JSONObject config;
    private Session jump;
    private int tunnelPort;

    RelayLink(JSONObject input)throws Exception{
        config=input;host=input.getString("host");port=input.getInt("port");
        if(!host.matches("[A-Za-z0-9.-]{1,253}")||port<1||port>65535)throw new IOException("Неверный адрес туннеля");
        certificate=hex(input.getString("certificate"));token=hex(input.getString("token"));
    }
    private static byte[] hex(String value)throws IOException{
        if(!value.matches("[0-9a-f]{64}"))throw new IOException("Неверный ключ туннеля");
        byte[] result=new byte[32];
        for(int i=0;i<result.length;i++)result[i]=(byte)Integer.parseInt(value.substring(i*2,i*2+2),16);
        return result;
    }
    void clear(){Arrays.fill(token,(byte)0);}
    void close(){if(jump!=null){jump.disconnect();jump=null;}clear();}

    static Session openVps(JSONObject config,boolean console)throws Exception{
        String host=config.getString("host"),pin=config.getString("vpsPin");
        int port=config.getInt("port");
        if(!host.matches("[A-Za-z0-9.-]{1,253}")||port<1||port>65535||
           !pin.matches("SHA256:[A-Za-z0-9+/]{43}"))throw new IOException("Неверный профиль VPS");
        byte[] privateKey=config.getString(console?"consoleKey":"vpsKey").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        JSch client=new JSch();
        try{client.addIdentity("my-fedora-vps",privateKey,null,null);}
        finally{Arrays.fill(privateKey,(byte)0);}
        client.setHostKeyRepository(new HostKeyRepository(){
            public int check(String name,byte[] bytes){
                try{
                    String actual="SHA256:"+Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes),Base64.NO_WRAP|Base64.NO_PADDING);
                    if(pin.equals(actual))return OK;
                }catch(GeneralSecurityException ignored){}
                return CHANGED;
            }
            public void add(HostKey key,UserInfo ui){}
            public void remove(String name,String type){}
            public void remove(String name,String type,byte[] bytes){}
            public String getKnownHostsRepositoryID(){return "My Fedora VPS";}
            public HostKey[] getHostKey(){return new HostKey[0];}
            public HostKey[] getHostKey(String name,String type){return getHostKey();}
        });
        Session session=client.getSession(console?"myfedora-console":"myfedora-reader",host,port);
        session.setConfig("StrictHostKeyChecking","yes");
        session.setConfig("PreferredAuthentications","publickey");
        session.setConfig("server_host_key","ecdsa-sha2-nistp256");
        session.setConfig("kex","ecdh-sha2-nistp256,ecdh-sha2-nistp384,diffie-hellman-group14-sha256");
        session.setServerAliveInterval(5000);
        session.setServerAliveCountMax(2);
        try{session.connect(8000);return session;}
        catch(JSchException error){session.disconnect();throw error;}
        finally{client.removeAllIdentity();}
    }

    void connectJump()throws Exception{
        jump=openVps(config,false);
        try{tunnelPort=jump.setPortForwardingL("127.0.0.1",0,"127.0.0.1",48222);}
        catch(JSchException e){close();throw e;}
    }

    @Override public Socket createSocket(String ignored,int sshPort)throws IOException{
        Socket raw=new Socket();
        try{
            SSLContext ssl=SSLContext.getInstance("TLS");
            ssl.init(null,new TrustManager[]{new X509TrustManager(){
                public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
                public void checkClientTrusted(X509Certificate[] chain,String type)throws CertificateException{
                    throw new CertificateException("Unexpected client credentials");
                }
                public void checkServerTrusted(X509Certificate[] chain,String type)throws CertificateException{
                    try{
                        if(chain.length!=1)throw new CertificateException("Unexpected relay certificate chain");
                        chain[0].checkValidity();
                        if(!MessageDigest.isEqual(certificate,MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded())))
                            throw new CertificateException("Relay certificate changed");
                    }catch(GeneralSecurityException e){throw new CertificateException(e);}
                }
            }},null);
            if(tunnelPort<=0)throw new IOException("Шлюз VPS не подключён");
            raw.connect(new InetSocketAddress("127.0.0.1",tunnelPort),3000);
            SSLSocket secure=(SSLSocket)ssl.getSocketFactory().createSocket(raw,host,port,true);
            secure.setSoTimeout(6500);secure.startHandshake();
            OutputStream outgoing=secure.getOutputStream();outgoing.write(token);outgoing.flush();
            if(secure.getInputStream().read()!=1)throw new IOException("Туннель отклонил подключение");
            return secure;
        }catch(IOException e){try{raw.close();}catch(IOException ignoredClose){}throw e;}
        catch(GeneralSecurityException e){try{raw.close();}catch(IOException ignoredClose){}throw new IOException("Не удалось проверить туннель",e);}
    }
    @Override public InputStream getInputStream(Socket socket)throws IOException{return socket.getInputStream();}
    @Override public OutputStream getOutputStream(Socket socket)throws IOException{return socket.getOutputStream();}
}
