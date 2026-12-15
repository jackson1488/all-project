package dev.myfedora;

import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.hardware.biometrics.BiometricPrompt;
import android.os.CancellationSignal;
import android.security.keystore.*;
import android.util.Base64;
import android.view.*;
import android.widget.*;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

final class Access {
    private static final String ALIAS="myfedora.login.v1";
    final Main a;
    final ScrollView gate;
    final LinearLayout stack;
    final EditText host,user,pin,password;
    final CheckBox remember;
    final TextView hint;
    final Button submit,unlock;
    CancellationSignal signal;
    volatile boolean enabled;
    int d(int n){return Math.round(a.getResources().getDisplayMetrics().density*n);}
    GradientDrawable bg(int color,int radius){
        GradientDrawable b=new GradientDrawable();b.setColor(color);b.setCornerRadius(d(radius));return b;
    }
    <T extends View> T add(T v,int top){
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=d(top);stack.addView(v,p);return v;
    }
    TextView text(String s,int size,int color,int top){
        TextView t=add(new TextView(a),top);t.setText(s);t.setTextSize(size);t.setTextColor(color);return t;
    }
    EditText field(String label,String key){
        text(label,13,0xffadbed6,13);
        EditText e=add(new EditText(a),5);e.setSingleLine();e.setSaveEnabled(false);
        e.setTextColor(Color.WHITE);e.setHintTextColor(0xff8194ae);e.setTextSize(16);
        e.setBackground(bg(0xff1a2941,18));e.setPadding(d(16),d(13),d(16),d(13));
        e.setInputType(key==null?129:android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|1);
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if(key!=null)e.setText(a.prefs.getString(key,""));return e;
    }
    Button button(String s){
        Button b=add(new Button(a),12);b.setText(s);b.setAllCaps(false);b.setTextSize(16);
        b.setBackground(bg(0xff8ecaff,26));b.setTextColor(0xff071b31);b.setMinHeight(d(52));return b;
    }
    Access(Main activity,FrameLayout root){
        a=activity;gate=new ScrollView(a);gate.setFillViewport(true);gate.setBackgroundColor(0xff0a1321);
        stack=new LinearLayout(a);stack.setOrientation(LinearLayout.VERTICAL);stack.setPadding(d(26),d(30),d(26),d(36));
        gate.addView(stack);root.addView(gate);
        text("MY FEDORA     /     SSH",12,0xff8ecaff,0).setLetterSpacing(.12f);
        text("Вход на ноутбук",29,Color.WHITE,14).setTypeface(Typeface.DEFAULT_BOLD);
        hint=text("Введи настройки SSH. Отпечаток покажет ssh/fingerprint.sh на ноутбуке.",14,0xffaec2da,7);
        unlock=button("Войти по биометрии");unlock.setOnClickListener(v->biometric(null));
        host=field("Адрес ноутбука","host");user=field("Имя пользователя","user");
        pin=field("Отпечаток ECDSA · SHA256","pin");password=field("Пароль SSH",null);
        remember=add(new CheckBox(a),12);remember.setText("Включить вход по биометрии");remember.setTextColor(Color.WHITE);
        text("При включении пароль хранится на телефоне в зашифрованном виде. Ключ защищён Android Keystore.",13,0xff9aafc9,2);
        submit=button("Подключиться");
        submit.setOnClickListener(v->{
            String addr=value(host),name=value(user),fp=value(pin);
            if(!addr.matches("[a-zA-Z0-9.:-]{1,253}")||!name.matches("[a-zA-Z0-9_-]{1,64}")||!fp.matches("SHA256:[A-Za-z0-9+/]{43}")||password.length()==0){
                error("Проверь адрес, имя, отпечаток SHA256 и пароль.");return;
            }
            byte[] pass=password.getText().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            password.getText().clear();start(addr,name,fp,pass,remember.isChecked());
        });
        lock();
    }
    String value(EditText e){return e.getText().toString().trim();}
    void busy(boolean state){submit.setEnabled(!state);unlock.setEnabled(!state);submit.setText(state?"Подключение…":"Подключиться");}
    void error(String s){busy(false);hint.setText(s);gate.smoothScrollTo(0,0);}
    void lock(){
        enabled=false;if(signal!=null)signal.cancel();
        a.web.setVisibility(View.INVISIBLE);gate.setVisibility(View.VISIBLE);password.getText().clear();
        remember.setChecked(false);busy(false);
        unlock.setVisibility(a.prefs.contains("sealed")?View.VISIBLE:View.GONE);
        hint.setText("Введи настройки SSH. Отпечаток покажет ssh/fingerprint.sh на ноутбуке.");
    }
    void start(String addr,String name,String fp,byte[] pass,boolean enroll){
        busy(true);a.pool.execute(()->a.connect(addr,name,fp,pass,enroll));
    }
    void opened(){
        if(!a.foreground)return;
        enabled=true;busy(false);gate.setVisibility(View.GONE);a.web.setVisibility(View.VISIBLE);
        ((android.view.inputmethod.InputMethodManager)a.getSystemService("input_method")).hideSoftInputFromWindow(gate.getWindowToken(),0);
        a.js("loggedIn()");
        if(a.pending!=null){a.js("showScan('"+a.pending+"')");a.pending=null;}
    }
    void clearBio(){
        a.prefs.edit().remove("sealed").remove("iv").apply();
        try{KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);ks.deleteEntry(ALIAS);}catch(Exception ignored){}
    }
    byte[] associated(){
        return (a.prefs.getString("host","")+"|"+a.prefs.getString("user","")+"|"+a.prefs.getString("pin","")).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
    void biometric(byte[] enroll){
        boolean setup=enroll!=null;
        try{
            KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            if(setup){
                KeyGenerator g=KeyGenerator.getInstance("AES","AndroidKeyStore");
                g.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes("GCM").setEncryptionPaddings("NoPadding")
                    .setUserAuthenticationRequired(true).setInvalidatedByBiometricEnrollment(true).build());
                c.init(Cipher.ENCRYPT_MODE,g.generateKey());
            }else{
                c.init(Cipher.DECRYPT_MODE,ks.getKey(ALIAS,null),new GCMParameterSpec(128,Base64.decode(a.prefs.getString("iv",""),0)));
            }
            busy(true);signal=new CancellationSignal();
            BiometricPrompt prompt=new BiometricPrompt.Builder(a).setTitle(setup?"Разрешить вход по биометрии":"Войти в My Fedora")
                .setSubtitle(a.prefs.getString("user","")+"  ·  "+a.prefs.getString("host",""))
                .setNegativeButton("Отмена",a.getMainExecutor(),(d,w)->failed(enroll)).build();
            prompt.authenticate(new BiometricPrompt.CryptoObject(c),signal,a.getMainExecutor(),new BiometricPrompt.AuthenticationCallback(){
                public void onAuthenticationError(int n,CharSequence reason){failed(enroll);}
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result){
                    try{
                        Cipher cipher=result.getCryptoObject().getCipher();cipher.updateAAD(associated());
                        if(setup){
                            byte[] data=cipher.doFinal(enroll);
                            a.prefs.edit().putString("sealed",Base64.encodeToString(data,2)).putString("iv",Base64.encodeToString(cipher.getIV(),2)).apply();
                            Arrays.fill(enroll,(byte)0);opened();
                        }else{
                            byte[] plain=cipher.doFinal(Base64.decode(a.prefs.getString("sealed",""),0));
                            start(a.prefs.getString("host",""),a.prefs.getString("user",""),a.prefs.getString("pin",""),plain,false);
                        }
                    }catch(Exception e){failed(enroll);}
                }
            });
        }catch(Exception e){failed(enroll);}
    }
    void failed(byte[] enroll){
        if(enroll!=null){Arrays.fill(enroll,(byte)0);clearBio();opened();a.notice("Биометрия не включена");}
        else error("Биометрия недоступна или отменена. Введи пароль.");
    }
}
