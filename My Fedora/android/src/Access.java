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
    final EditText host,user,pin,password,legacy;
    final Vault vault;
    final LinearLayout setupForm,keypad;
    final TextView hint,heading,dots;
    final Button next,legacySubmit,back;
    final View[] keys=new View[12];
    final StringBuilder digits=new StringBuilder();
    char[] firstCode;
    byte[] pendingPassword;
    String[] pendingProfile;
    volatile int attempt;
    int stage, failures;
    long retryAfter;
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
    EditText edit(String key){
        EditText e=new EditText(a);e.setSingleLine();e.setSaveEnabled(false);
        e.setTextColor(Color.WHITE);e.setHintTextColor(0xff9183a7);e.setTextSize(16);
        e.setBackground(bg(0xff241b34,18));e.setPadding(d(16),d(13),d(16),d(13));
        e.setInputType(key==null?129:android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|1);
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if(key!=null)e.setText(profileValue(key));return e;
    }
    String profileValue(String key){
        String[] profile=vault.profile();
        if(profile==null)return a.prefs.getString(key,"");
        return profile[key.equals("host")?0:key.equals("user")?1:2];
    }
    Button button(String s){
        Button b=add(new Button(a),12);b.setText(s);b.setAllCaps(false);b.setTextSize(16);
        b.setBackground(bg(0xffc9a7ff,26));b.setTextColor(0xff230e40);b.setMinHeight(d(52));return b;
    }
    Access(Main activity,FrameLayout root){
        a=activity;vault=new Vault(a.library.db);gate=new ScrollView(a);gate.setFillViewport(true);gate.setBackgroundColor(0xff100d19);
        stack=new LinearLayout(a);stack.setOrientation(LinearLayout.VERTICAL);stack.setPadding(d(26),d(30),d(26),d(36));
        gate.addView(stack);root.addView(gate);
        ImageView icon=new ImageView(a);
        icon.setImageDrawable(a.getApplicationInfo().loadIcon(a.getPackageManager()));
        icon.setBackground(bg(0xff382256,22));icon.setClipToOutline(true);
        LinearLayout.LayoutParams image=new LinearLayout.LayoutParams(d(76),d(76));
        image.gravity=Gravity.CENTER_HORIZONTAL;image.bottomMargin=d(16);stack.addView(icon,image);
        heading=text("Введите пароль",26,Color.WHITE,0);
        heading.setGravity(Gravity.CENTER);
        hint=text("",14,0xffc4b6dc,8);hint.setGravity(Gravity.CENTER);
        setupForm=add(new LinearLayout(a),0);setupForm.setOrientation(LinearLayout.VERTICAL);
        host=profileField("Адрес ноутбука","host");user=profileField("Имя пользователя","user");
        pin=profileField("Отпечаток ECDSA · SHA256","pin");password=profileField("Пароль SSH",null);
        next=button("Продолжить");next.setOnClickListener(v->configNext());
        legacy=add(edit(null),10);legacy.setHint("Пароль My Fedora");
        legacySubmit=button("Войти");legacySubmit.setOnClickListener(v->{
            char[] old=new char[legacy.length()];
            legacy.getText().getChars(0,old.length,old,0);legacy.getText().clear();
            if(old.length>0)localLogin(old);
        });
        dots=text("",23,0xffc9a7ff,8);dots.setGravity(Gravity.CENTER);
        dots.setMinHeight(d(39));dots.setMaxLines(1);
        keypad=add(new LinearLayout(a),2);keypad.setOrientation(LinearLayout.VERTICAL);
        String[] labels={"1","2","3","4","5","6","7","8","9","⌫","0","✓"};
        for(int row=0;row<4;row++){
            LinearLayout line=new LinearLayout(a);line.setGravity(Gravity.CENTER);
            keypad.addView(line);
            for(int col=0;col<3;col++){
                int k=row*3+col;
                Button key=new Button(a);key.setAllCaps(false);key.setText(labels[k]);
                key.setTextSize(25);key.setTextColor(Color.WHITE);
                android.graphics.drawable.RippleDrawable ripple=new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(0x559d65ed),bg(0xff241b34,40),null);
                key.setBackground(ripple);
                LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(d(68),d(56));
                size.setMargins(d(7),d(5),d(7),d(5));line.addView(key,size);
                keys[k]=key;key.setOnClickListener(v->press(k));
                if(k==9)key.setContentDescription("Стереть цифру");
            }
        }
        back=button("Назад");
        back.setBackgroundColor(Color.TRANSPARENT);back.setTextColor(0xffc9a7ff);
        back.setOnClickListener(v->{clearPending();show(vault.profile()==null?1:0);});
        lock();
    }
    EditText profileField(String label,String key){
        TextView title=new TextView(a);title.setText(label);title.setTextColor(0xffc4b5db);
        title.setPadding(0,d(14),0,d(5));setupForm.addView(title);
        EditText field=edit(key);setupForm.addView(field);return field;
    }
    void clearDigits(){
        for(int i=0;i<digits.length();i++)digits.setCharAt(i,'\0');
        digits.setLength(0);dots.setText("");
    }
    void clearPending(){
        if(firstCode!=null)Arrays.fill(firstCode,(char)0);
        if(pendingPassword!=null)Arrays.fill(pendingPassword,(byte)0);
        firstCode=null;pendingPassword=null;pendingProfile=null;clearDigits();
    }
    void configNext(){
        String addr=host.getText().toString().trim(),name=user.getText().toString().trim(),fp=pin.getText().toString().trim();
        if(!addr.matches("[a-zA-Z0-9.:-]{1,253}")||!name.matches("[a-zA-Z0-9_-]{1,64}")||
           !fp.matches("SHA256:[A-Za-z0-9+/]{43}")||password.length()==0){
            error("Проверь адрес, имя, отпечаток SHA256 и пароль SSH.");return;
        }
        clearPending();
        pendingProfile=new String[]{addr,name,fp};
        pendingPassword=password.getText().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        password.getText().clear();
        ((android.view.inputmethod.InputMethodManager)a.getSystemService("input_method")).hideSoftInputFromWindow(gate.getWindowToken(),0);
        show(2);
    }
    void press(int key){
        if(stage==0&&android.os.SystemClock.elapsedRealtime()<retryAfter){
            hint.setText("Подожди перед следующей попыткой");return;
        }
        if(key==11){
            if(stage==0){biometric(null);return;}
            if(digits.length()==0)return;
            char[] code=takeDigits();
            if(stage==2){firstCode=code;show(3);return;}
            boolean same=Arrays.equals(firstCode,code);
            Arrays.fill(code,(char)0);
            if(!same){Arrays.fill(firstCode,(char)0);firstCode=null;show(2);error("Коды отличаются. Создай код ещё раз.");return;}
            byte[] pass=pendingPassword;String[] profile=pendingProfile;char[] app=firstCode;
            pendingPassword=null;pendingProfile=null;firstCode=null;
            int ticket=++attempt;busy(true);
            a.pool.execute(()->a.connect(profile[0],profile[1],profile[2],pass,true,app,ticket));
            return;
        }
        if(key==9){
            if(digits.length()>0){int end=digits.length()-1;digits.setCharAt(end,(char)0);digits.setLength(end);}
        }else digits.append(key==10?'0':(char)('1'+key));
        hint.setText("");
        int visible=Math.min(digits.length(),Math.max(8,(stack.getWidth()-d(52))/d(17)));
        dots.setText(new String(new char[visible]).replace((char)0,'•'));
        if(stage==0&&digits.length()==vault.codeLength())localLogin(takeDigits());
    }
    char[] takeDigits(){
        char[] code=new char[digits.length()];digits.getChars(0,code.length,code,0);clearDigits();return code;
    }
    void localLogin(char[] code){
        int ticket=++attempt;busy(true);
        a.pool.execute(()->{
            try{
                String[] profile=vault.profile();
                byte[] pass=vault.open(code,profile);
                a.runOnUiThread(()->{
                    if(ticket!=attempt||!a.foreground){Arrays.fill(pass,(byte)0);return;}
                    failures=0;opened();
                    a.pool.execute(()->a.connect(profile[0],profile[1],profile[2],pass,false,null,ticket));
                });
            }catch(Exception e){
                a.runOnUiThread(()->{
                    if(ticket!=attempt)return;
                    if(++failures>=3)retryAfter=android.os.SystemClock.elapsedRealtime()+Math.min(30000,2000L*(failures-2));
                    error("Неверный пароль");
                });
            }finally{Arrays.fill(code,(char)0);}
        });
    }
    void show(int screen){
        stage=screen;clearDigits();hint.setText("");
        boolean old=screen==0&&vault.codeLength()==0;
        setupForm.setVisibility(screen==1?View.VISIBLE:View.GONE);
        next.setVisibility(screen==1?View.VISIBLE:View.GONE);
        dots.setVisibility(screen!=1&&!old?View.VISIBLE:View.GONE);
        keypad.setVisibility(screen!=1&&!old?View.VISIBLE:View.GONE);
        legacy.setVisibility(old?View.VISIBLE:View.GONE);
        legacySubmit.setVisibility(old?View.VISIBLE:View.GONE);
        back.setVisibility(screen>=2||(screen==1&&vault.profile()!=null)?View.VISIBLE:View.GONE);
        heading.setText(new String[]{"Введите пароль","Фёдор","Создайте код","Повторите код"}[screen]);
        if(screen==1)hint.setText("Настройка SSH");
        Button right=(Button)keys[11];
        boolean bio=a.prefs.contains("sealed");
        right.setVisibility(screen!=0||bio?View.VISIBLE:View.INVISIBLE);
        right.setText(screen==0?"":"✓");
        right.setCompoundDrawablesWithIntrinsicBounds(0,0,0,0);
        if(screen==0&&bio)right.setBackground(new Fingerprint(a,bg(0xff241b34,40)));
        else right.setBackground(bg(0xff382256,40));
        right.setContentDescription(screen==0?"Войти по отпечатку":"Подтвердить код");
        busy(false);gate.scrollTo(0,0);
    }
    void mode(boolean first){clearPending();show(first?1:0);}
    void busy(boolean state){
        next.setEnabled(!state);back.setEnabled(!state);legacySubmit.setEnabled(!state);
        for(View key:keys)if(key!=null)key.setEnabled(!state);
    }
    void error(String message){busy(false);hint.setText(message);}
    void lock(){
        enabled=false;attempt++;if(signal!=null)signal.cancel();
        a.web.setVisibility(View.INVISIBLE);gate.setVisibility(View.VISIBLE);password.getText().clear();legacy.getText().clear();
        mode(vault.profile()==null);
    }
    void start(String addr,String name,String fp,byte[] pass,boolean enroll){
        int ticket=++attempt;opened();
        a.pool.execute(()->a.connect(addr,name,fp,pass,enroll,null,ticket));
    }
    void offerBiometrics(byte[] secret){
        android.app.AlertDialog dialog=new android.app.AlertDialog.Builder(a)
            .setTitle("Разрешить вход по отпечатку?")
            .setMessage("Для входа в My Fedora можно использовать отпечаток пальца.")
            .setPositiveButton("Разрешить",(d,w)->biometric(secret))
            .setNegativeButton("Позже",(d,w)->skipBiometrics(secret))
            .create();
        dialog.setOnCancelListener(d->skipBiometrics(secret));
        dialog.setOnDismissListener(d->a.blurBehind(gate,false));
        a.blurBehind(gate,true);
        dialog.show();
        if(android.os.Build.VERSION.SDK_INT>=31){
            Window window=dialog.getWindow();
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            WindowManager.LayoutParams attributes=window.getAttributes();
            attributes.setBlurBehindRadius(d(14));
            window.setAttributes(attributes);
        }
    }
    void setupFailed(String message){show(1);error(message);}
    void skipBiometrics(byte[] secret){Arrays.fill(secret,(byte)0);opened();}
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
        return (profileValue("host")+"|"+profileValue("user")+"|"+profileValue("pin")).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
    void biometric(byte[] enroll){
        boolean setup=enroll!=null;
        int ticket=attempt;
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
            BiometricPrompt.Builder builder=new BiometricPrompt.Builder(a)
                .setTitle("Вход в My Fedora").setSubtitle("Приложите палец к датчику")
                .setNegativeButton("Отмена",a.getMainExecutor(),(d,w)->{});
            if(android.os.Build.VERSION.SDK_INT>=29)builder.setConfirmationRequired(false);
            BiometricPrompt prompt=builder.build();
            prompt.authenticate(new BiometricPrompt.CryptoObject(c),signal,a.getMainExecutor(),new BiometricPrompt.AuthenticationCallback(){
                public void onAuthenticationError(int n,CharSequence reason){
                    if(ticket==attempt)failed(enroll);
                    else if(enroll!=null)Arrays.fill(enroll,(byte)0);
                }
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result){
                    if(ticket!=attempt){if(enroll!=null)Arrays.fill(enroll,(byte)0);return;}
                    try{
                        Cipher cipher=result.getCryptoObject().getCipher();cipher.updateAAD(associated());
                        if(setup){
                            byte[] data=cipher.doFinal(enroll);
                            a.prefs.edit().putString("sealed",Base64.encodeToString(data,2)).putString("iv",Base64.encodeToString(cipher.getIV(),2)).apply();
                            Arrays.fill(enroll,(byte)0);opened();
                        }else{
                            byte[] plain=cipher.doFinal(Base64.decode(a.prefs.getString("sealed",""),0));
                            start(profileValue("host"),profileValue("user"),profileValue("pin"),plain,false);
                        }
                    }catch(Exception e){failed(enroll);}
                }
            });
        }catch(Exception e){failed(enroll);}
    }
    void failed(byte[] enroll){
        if(enroll!=null){Arrays.fill(enroll,(byte)0);clearBio();opened();a.notice("Биометрия не включена");}
        else error("Введите пароль");
    }
}
