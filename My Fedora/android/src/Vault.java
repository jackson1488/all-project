package dev.myfedora;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.*;

final class Vault {
    private static final String ALIAS="myfedora.profile.1";
    private final SQLiteDatabase db;
    Vault(SQLiteDatabase storage){
        db=storage;
        db.execSQL("CREATE TABLE IF NOT EXISTS profile(id INTEGER PRIMARY KEY, host TEXT, user TEXT, pin TEXT, salt BLOB, sealed BLOB)");
        db.execSQL("CREATE TABLE IF NOT EXISTS secure_profile(id INTEGER PRIMARY KEY, config BLOB, salt BLOB, sealed BLOB, digits INTEGER)");
    }
    void storeRelay(String pin,org.json.JSONObject profile)throws Exception{
        byte[] value=profile.toString().getBytes(StandardCharsets.UTF_8);
        try{
            byte[] encrypted=box(true,device(true),value,pin.getBytes(StandardCharsets.UTF_8));
            db.execSQL("CREATE TABLE IF NOT EXISTS relay (id INTEGER PRIMARY KEY, sealed BLOB)");
            db.execSQL("INSERT OR REPLACE INTO relay VALUES (1,?)",new Object[]{encrypted});
        }finally{Arrays.fill(value,(byte)0);}
    }
    org.json.JSONObject relay(String pin){
        db.execSQL("CREATE TABLE IF NOT EXISTS relay (id INTEGER PRIMARY KEY, sealed BLOB)");
        try(Cursor c=db.rawQuery("SELECT sealed FROM relay WHERE id=1",null)){
            if(!c.moveToFirst())return null;
            byte[] value=box(false,device(false),c.getBlob(0),pin.getBytes(StandardCharsets.UTF_8));
            try{return new org.json.JSONObject(new String(value,StandardCharsets.UTF_8));}
            finally{Arrays.fill(value,(byte)0);}
        }catch(Exception e){return null;}
    }
    void removeRelay(){
        db.execSQL("CREATE TABLE IF NOT EXISTS relay (id INTEGER PRIMARY KEY, sealed BLOB)");
        db.execSQL("DELETE FROM relay WHERE id=1");
    }
    private SecretKey device(boolean create)throws Exception{
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);
        if(store.containsAlias(ALIAS))return (SecretKey)store.getKey(ALIAS,null);
        if(!create)throw new java.security.KeyException();
        KeyGenerator gen=KeyGenerator.getInstance("AES","AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes("GCM").setEncryptionPaddings("NoPadding").build());
        return gen.generateKey();
    }
    private SecretKey derive(char[] input,byte[] salt)throws Exception{
        PBEKeySpec spec=new PBEKeySpec(input,salt,600000,256);
        try{
            byte[] key=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            try{return new SecretKeySpec(key,"AES");}finally{Arrays.fill(key,(byte)0);}
        }finally{spec.clearPassword();Arrays.fill(input,'\0');}
    }
    private byte[] box(boolean encrypt,SecretKey key,byte[] data,byte[] context)throws Exception{
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        if(encrypt){
            c.init(Cipher.ENCRYPT_MODE,key);c.updateAAD(context);
            byte[] result=c.doFinal(data);
            return ByteBuffer.allocate(12+result.length).put(c.getIV()).put(result).array();
        }
        c.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,data,0,12));c.updateAAD(context);
        return c.doFinal(data,12,data.length-12);
    }
    void save(String host,String user,String pin,byte[] password,char[] app)throws Exception{
        byte[] salt=new byte[24];new SecureRandom().nextBytes(salt);
        int digits=app.length;
        byte[] ctx=(host+"|"+user+"|"+pin).getBytes(StandardCharsets.UTF_8);
        byte[] config=box(true,device(true),ctx,new byte[0]);
        byte[] data=box(true,device(true),box(true,derive(app,salt),password,ctx),ctx);
        db.beginTransaction();
        try{
            db.execSQL("INSERT OR REPLACE INTO secure_profile VALUES (1,?,?,?,?)",new Object[]{config,salt,data,digits});
            db.execSQL("DELETE FROM profile WHERE id=1");
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    int codeLength(){
        try(Cursor c=db.rawQuery("SELECT digits FROM secure_profile WHERE id=1",null)){
            return c.moveToFirst()?c.getInt(0):0;
        }
    }
    String[] profile(){
        try(Cursor c=db.rawQuery("SELECT config FROM secure_profile WHERE id=1",null)){
            if(c.moveToFirst()){
                byte[] config=box(false,device(false),c.getBlob(0),new byte[0]);
                try{return new String(config,StandardCharsets.UTF_8).split("\\|",-1);}
                finally{Arrays.fill(config,(byte)0);}
            }
        }catch(Exception e){return null;}
        try(Cursor c=db.rawQuery("SELECT host,user,pin FROM profile WHERE id=1",null)){
            return c.moveToFirst()?new String[]{c.getString(0),c.getString(1),c.getString(2)}:null;
        }
    }
    byte[] open(char[] app,String[] profile)throws Exception{
        String table=codeLength()>0?"secure_profile":"profile";
        try(Cursor c=db.rawQuery("SELECT salt,sealed FROM "+table+" WHERE id=1",null)){
            if(!c.moveToFirst())throw new java.security.KeyException();
            byte[] ctx=String.join("|",profile).getBytes(StandardCharsets.UTF_8);
            return box(false,derive(app,c.getBlob(0)),box(false,device(false),c.getBlob(1),ctx),ctx);
        }
    }
}
