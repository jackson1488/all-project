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
    final View spacer,topSpace;
    int pinLength;
    boolean autoPrompted;
    final TextView hint,heading;
    final CodeDots dots;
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
        a=activity;vault=new Vault(a.library.db);gate=new ScrollView(a);gate.setFillViewport(true);
        GradientDrawable background=new GradientDrawable();
        background.setColors(new int[]{0xff27163b,0xff140a21,0xff07050b});
        background.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        background.setGradientCenter(.51f,.35f);
        background.setGradientRadius(d(365));
        gate.setBackground(background);
        stack=new LinearLayout(a);stack.setOrientation(LinearLayout.VERTICAL);stack.setPadding(d(12),d(33),d(12),d(20));
        gate.addView(stack);root.addView(gate);
        topSpace=new View(a);
        stack.addView(topSpace,new LinearLayout.LayoutParams(1,0,.55f));
        ImageView icon=new ImageView(a);
        icon.setImageDrawable(a.getApplicationInfo().loadIcon(a.getPackageManager()));
        icon.setBackground(bg(0xff382256,22));icon.setClipToOutline(true);
        LinearLayout.LayoutParams image=new LinearLayout.LayoutParams(d(72),d(72));
        image.gravity=Gravity.CENTER_HORIZONTAL;image.bottomMargin=d(13);stack.addView(icon,image);
        TextView brand=text("My Fedora",24,Color.WHITE,0);
        brand.setGravity(Gravity.CENTER);brand.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        heading=text("Введите код-пароль",21,Color.WHITE,16);
        heading.setGravity(Gravity.CENTER);
        hint=text("",14,0xffc4b6dc,8);hint.setGravity(Gravity.CENTER);
        setupForm=add(new LinearLayout(a),0);setupForm.setOrientation(LinearLayout.VERTICAL);
        host=profileField("Адрес ноутбука","host");user=profileField("Имя пользователя","user");
        pin=profileField("Отпечаток ECDSA · SHA256","pin");password=profileField("Пароль SSH",null);
        host.setEnabled(false);user.setEnabled(false);pin.setEnabled(false);
        Button importProfile=button("Импорт профиля VPS");
        stack.removeView(importProfile);setupForm.addView(importProfile,0);
        importProfile.setOnClickListener(v->a.pickRelayProfile());
        next=button("Продолжить");next.setOnClickListener(v->configNext());
        legacy=add(edit(null),10);legacy.setHint("Пароль My Fedora");
        legacySubmit=button("Войти");legacySubmit.setOnClickListener(v->{
            char[] old=new char[legacy.length()];
            legacy.getText().getChars(0,old.length,old,0);legacy.getText().clear();
            if(old.length>0)localLogin(old);
        });
        spacer=new View(a);
        stack.addView(spacer,new LinearLayout.LayoutParams(1,0,.45f));
        dots=add(new CodeDots(a),8);
        keypad=add(new LinearLayout(a),2);keypad.setOrientation(LinearLayout.VERTICAL);
        keypad.setPadding(0,0,0,d(23));
        android.content.res.Configuration layout=a.getResources().getConfiguration();
        int diameter=Math.max(54,Math.min(86,Math.min((layout.screenWidthDp-70)/3,(layout.screenHeightDp-270)/4)));

        String[] labels={"1","2","3","4","5","6","7","8","9","⌫","0","✓"};
        for(int row=0;row<4;row++){
            LinearLayout line=new LinearLayout(a);line.setGravity(Gravity.CENTER);
            keypad.addView(line,new LinearLayout.LayoutParams(-1,-2));
            for(int col=0;col<3;col++){
                int k=row*3+col;
                Button key=new Button(a);key.setAllCaps(false);key.setText(labels[k]);
                key.setTextSize(30);key.setTextColor(Color.WHITE);
                android.graphics.drawable.RippleDrawable ripple=new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(0x559d65ed),matteKey(false),null);
                key.setBackground(ripple);
                LinearLayout.LayoutParams size=new LinearLayout.LayoutParams(d(diameter),d(diameter));
                size.setMargins(d(9),d(6),d(9),d(6));line.addView(key,size);
                keys[k]=key;key.setOnClickListener(v->press(k));
                if(k==9)key.setContentDescription("Стереть цифру");
            }
        }
        back=button("Назад");
        back.setBackgroundColor(Color.TRANSPARENT);back.setTextColor(0xffc9a7ff);
        back.setOnClickListener(v->{if(stage==4){opened();return;}clearPending();show(vault.profile()==null?1:0);});
        lock();
    }
    GradientDrawable matteKey(boolean highlighted){
        GradientDrawable fill=new GradientDrawable();
        fill.setShape(GradientDrawable.OVAL);
        fill.setColor(highlighted?0xffa14aeb:0xff16111e);
        if(!highlighted)fill.setStroke(d(1),0xff463258);
        return fill;
    }
    EditText profileField(String label,String key){
        TextView title=new TextView(a);title.setText(label);title.setTextColor(0xffc4b5db);
        title.setPadding(0,d(14),0,d(5));setupForm.addView(title);
        EditText field=edit(key);setupForm.addView(field);return field;
    }
    void clearDigits(){
        for(int i=0;i<digits.length();i++)digits.setCharAt(i,'\0');
        digits.setLength(0);dots.setCount(0);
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
        if(vault.relay(fp)==null){error("Сначала импортируй профиль VPS.");return;}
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
            if(stage==4){if(digits.length()>0)verifyForBio(takeDigits());return;}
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
        dots.setCount(digits.length());
        if(digits.length()==pinLength){
            if(stage==0)localLogin(copyDigits());
            else if(stage==4)verifyForBio(copyDigits());
        }
    }
    char[] copyDigits(){
        char[] code=new char[digits.length()];
        digits.getChars(0,code.length,code,0);
        return code;
    }
    char[] takeDigits(){
        char[] code=copyDigits();
        clearDigits();
        return code;
    }
    void localLogin(char[] code){
        int ticket=++attempt;busy(true);
        a.unlockWorker.execute(()->{
            try{
                String[] profile=vault.profile();
                byte[] pass=vault.open(code,profile);
                a.runOnUiThread(()->{
                    if(ticket!=attempt||!a.foreground){Arrays.fill(pass,(byte)0);return;}
                    failures=0;a.rememberConnection(profile[0],profile[1],profile[2],pass);opened();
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
        pinLength=vault.codeLength();
        boolean old=screen==0&&pinLength==0;
        boolean code=screen!=1&&!old;
        spacer.setVisibility(code?View.VISIBLE:View.GONE);
        topSpace.setVisibility(code?View.VISIBLE:View.GONE);
        setupForm.setVisibility(screen==1?View.VISIBLE:View.GONE);
        next.setVisibility(screen==1?View.VISIBLE:View.GONE);
        dots.setVisibility(code?View.VISIBLE:View.GONE);
        keypad.setVisibility(code?View.VISIBLE:View.GONE);
        legacy.setVisibility(old?View.VISIBLE:View.GONE);
        legacySubmit.setVisibility(old?View.VISIBLE:View.GONE);
        back.setVisibility((screen>=2)||(screen==1&&vault.profile()!=null)?View.VISIBLE:View.GONE);
        heading.setText(new String[]{"Введите код-пароль","Фёдор","Создайте код-пароль","Повторите код-пароль","Введите код-пароль"}[screen]);
        if(screen==1)hint.setText("Подключение через VPS");
        if(screen==4)hint.setText("Подтвердите код, чтобы включить отпечаток.");
        Button right=(Button)keys[11];
        boolean bio=a.prefs.contains("sealed");
        right.setVisibility((screen==0&&bio)||screen==2||screen==3?View.VISIBLE:View.INVISIBLE);
        right.setText(screen==0?"":"✓");
        right.setCompoundDrawablesWithIntrinsicBounds(0,0,0,0);
        if(screen==0&&bio)right.setBackground(new Fingerprint(a,matteKey(true)));
        else right.setBackground(matteKey(true));
        right.setContentDescription(screen==0?"Войти по отпечатку":"Подтвердить код");
        busy(false);gate.scrollTo(0,0);
    }
    void mode(boolean first){clearPending();show(first?1:0);}
    void busy(boolean state){
        next.setEnabled(!state);back.setEnabled(!state);legacySubmit.setEnabled(!state);
        for(View key:keys)if(key!=null)key.setEnabled(!state);
    }
    void error(String message){clearDigits();busy(false);hint.setText(message);}
    void lock(){
        enabled=false;attempt++;autoPrompted=false;if(signal!=null)signal.cancel();
        a.protectScreen(true);
        a.web.setVisibility(View.INVISIBLE);gate.setVisibility(View.VISIBLE);password.getText().clear();legacy.getText().clear();
        String[] profile=vault.profile();mode(profile==null||vault.relay(profile[2])==null);
    }
    void start(String addr,String name,String fp,byte[] pass,boolean enroll){
        ++attempt;a.rememberConnection(addr,name,fp,pass);opened();
    }
    void enableBio(){
        if(vault.codeLength()==0){
            a.notice("Сначала создай цифровой код в настройках подключения");
            return;
        }
        enabled=false;
        a.protectScreen(true);
        a.web.setVisibility(View.INVISIBLE);
        gate.setVisibility(View.VISIBLE);
        show(4);
    }
    void verifyForBio(char[] code){
        int ticket=attempt;
        busy(true);
        a.unlockWorker.execute(()->{
            try{
                byte[] secret=vault.open(code,vault.profile());
                a.runOnUiThread(()->{
                    if(ticket==attempt&&a.foreground)biometric(secret);
                    else Arrays.fill(secret,(byte)0);
                });
            }catch(Exception e){
                a.runOnUiThread(()->{if(ticket==attempt)error("Неверный пароль");});
            }finally{Arrays.fill(code,(char)0);}
        });
    }
    void promptOnResume(){
        if(!enabled&&stage==0&&!autoPrompted&&a.prefs.contains("sealed")){
            autoPrompted=true;
            biometric(null);
        }
    }
    void relayImported(String address,String login,String fingerprint){
        host.setText(address);user.setText(login);pin.setText(fingerprint);
        hint.setText("Профиль VPS загружен. Введи пароль Фёдора.");
        password.requestFocus();
    }
    void setupFailed(String message){show(1);error(message);}
    void opened(){
        if(!a.foreground)return;
        clearDigits();enabled=true;busy(false);gate.setVisibility(View.GONE);a.web.setVisibility(View.VISIBLE);a.protectScreen(false);
        ((android.view.inputmethod.InputMethodManager)a.getSystemService("input_method")).hideSoftInputFromWindow(gate.getWindowToken(),0);
        a.js("loggedIn()");
        a.checkConnection();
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
        autoPrompted=true;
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
