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
    final Vault vault;
    final EditText local,repeat;
    final Button change;
    final TextView heading;
    final int setupStart,setupEnd;
    volatile int attempt;
    boolean setup;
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
        text(label,13,0xffc4b5db,13);
        EditText e=add(new EditText(a),5);e.setSingleLine();e.setSaveEnabled(false);
        e.setTextColor(Color.WHITE);e.setHintTextColor(0xff9183a7);e.setTextSize(16);
        e.setBackground(bg(0xff241b34,18));e.setPadding(d(16),d(13),d(16),d(13));
        e.setInputType(key==null?129:android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|1);
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if(key!=null)e.setText(a.prefs.getString(key,""));return e;
    }
    Button button(String s){
        Button b=add(new Button(a),12);b.setText(s);b.setAllCaps(false);b.setTextSize(16);
        b.setBackground(bg(0xffc9a7ff,26));b.setTextColor(0xff230e40);b.setMinHeight(d(52));return b;
    }
    Access(Main activity,FrameLayout root){
        a=activity;vault=new Vault(a.library.db);gate=new ScrollView(a);gate.setFillViewport(true);gate.setBackgroundColor(0xff100d19);
        stack=new LinearLayout(a);stack.setOrientation(LinearLayout.VERTICAL);stack.setPadding(d(26),d(30),d(26),d(36));
        gate.addView(stack);root.addView(gate);
        text("My Fedora",20,0xffc9a7ff,0).setGravity(Gravity.CENTER);
        heading=text("Вход на ноутбук",27,Color.WHITE,14);heading.setTypeface(Typeface.DEFAULT_BOLD);heading.setGravity(Gravity.CENTER);
        hint=text("Введи настройки SSH. Отпечаток покажет ssh/fingerprint.sh на ноутбуке.",14,0xffc4b6dc,7);
        unlock=button("Войти по биометрии");unlock.setOnClickListener(v->biometric(null));
        setupStart=stack.getChildCount();host=field("Адрес ноутбука","host");user=field("Имя пользователя","user");
        pin=field("Отпечаток ECDSA · SHA256","pin");password=field("Пароль SSH",null);
        setupEnd=stack.getChildCount();
        local=field("Пароль My Fedora",null);
        repeat=field("Повтори пароль My Fedora",null);
        remember=add(new CheckBox(a),12);remember.setText("Включить вход по биометрии");remember.setTextColor(Color.WHITE);
        text("Пароль SSH сохраняется в зашифрованном виде. Пароль My Fedora нужен только на телефоне.",13,0xffb4a3c8,2);
        submit=button("Подключиться");
        change=button("Настроить SSH заново");
        change.setBackgroundColor(Color.TRANSPARENT);change.setTextColor(0xffc9a7ff);
        change.setOnClickListener(v->mode(!setup));
        submit.setOnClickListener(v->{
            if(!setup){localLogin();return;}
            if(local.length()<6||!android.text.TextUtils.equals(local.getText(),repeat.getText())){
                error("Задай пароль My Fedora от 6 символов и повтори его.");return;
            }
            if(android.text.TextUtils.equals(local.getText(),password.getText())){
                error("Выбери для My Fedora отдельный пароль.");return;
            }
            String addr=value(host),name=value(user),fp=value(pin);
            if(!addr.matches("[a-zA-Z0-9.:-]{1,253}")||!name.matches("[a-zA-Z0-9_-]{1,64}")||!fp.matches("SHA256:[A-Za-z0-9+/]{43}")||password.length()==0){
                error("Проверь адрес, имя, отпечаток SHA256 и пароль.");return;
            }
            byte[] pass=password.getText().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            char[] app=readLocal();password.getText().clear();busy(true);
            int ticket=++attempt;
            boolean bio=remember.isChecked();
            a.pool.execute(()->a.connect(addr,name,fp,pass,bio,app,ticket));
        });
        lock();
    }
    char[] readLocal(){
        char[] chars=new char[local.length()];local.getText().getChars(0,chars.length,chars,0);
        local.getText().clear();repeat.getText().clear();return chars;
    }
    void localLogin(){
        if(local.length()==0)return;
        char[] chars=readLocal();int ticket=++attempt;busy(true);
        a.pool.execute(()->{
            try{
                String[] profile=vault.profile();
                byte[] pass=vault.open(chars,profile);
                if(ticket==attempt)a.connect(profile[0],profile[1],profile[2],pass,false,null,ticket);
                else Arrays.fill(pass,(byte)0);
            }catch(Exception e){
                a.runOnUiThread(()->{if(ticket==attempt)error("Пароль не подошёл или профиль недоступен.");});
            }finally{Arrays.fill(chars,(char)0);}
        });
    }
    void mode(boolean first){
        setup=first;
        String[] info=vault.profile();
        for(int i=setupStart;i<setupEnd;i++)stack.getChildAt(i).setVisibility(first?View.VISIBLE:View.GONE);
        for(int i=setupEnd+2;i<stack.indexOfChild(submit);i++)stack.getChildAt(i).setVisibility(first?View.VISIBLE:View.GONE);
        change.setVisibility(first&&info!=null?View.VISIBLE:View.GONE);
        change.setText(first?"Назад":"Настроить SSH заново");
        unlock.setVisibility(!first&&a.prefs.contains("sealed")?View.VISIBLE:View.GONE);
        heading.setText(first?"Настройка подключения":"С возвращением");
        hint.setText(first?"Введи данные ноутбука и создай отдельный пароль My Fedora. Отпечаток покажет ssh/fingerprint.sh.":info[1]+"@"+info[0]);
        password.getText().clear();local.getText().clear();repeat.getText().clear();
        busy(false);gate.scrollTo(0,0);
    }
    String value(EditText e){return e.getText().toString().trim();}
    void busy(boolean state){submit.setEnabled(!state);unlock.setEnabled(!state);change.setEnabled(!state);submit.setText(state?"Подключение…":setup?"Сохранить и войти":"Войти");}
    void error(String s){busy(false);hint.setText(s);gate.smoothScrollTo(0,0);}
    void lock(){
        enabled=false;attempt++;if(signal!=null)signal.cancel();
        a.web.setVisibility(View.INVISIBLE);gate.setVisibility(View.VISIBLE);password.getText().clear();
        remember.setChecked(false);busy(false);
        mode(vault.profile()==null);
    }
    void start(String addr,String name,String fp,byte[] pass,boolean enroll){
        busy(true);int ticket=++attempt;a.pool.execute(()->a.connect(addr,name,fp,pass,enroll,null,ticket));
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
