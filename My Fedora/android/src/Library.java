package dev.myfedora;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.content.ContentValues;
import org.json.*;
import java.io.File;

final class Library {
    final SQLiteDatabase db;
    Library(Main a){
        db=a.openOrCreateDatabase("library.sqlite",0,null);
        db.execSQL("CREATE TABLE IF NOT EXISTS pages(id TEXT PRIMARY KEY, size INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE IF NOT EXISTS threads(id INTEGER PRIMARY KEY,title TEXT,body TEXT,updated INTEGER)");
        db.execSQL("CREATE TABLE IF NOT EXISTS app_icons(profile TEXT, id TEXT, png TEXT, PRIMARY KEY(profile,id))");
        File[] files=a.pages.listFiles();
        if(files!=null)for(File f:files)if(f.getName().matches("[0-9]{13}\\.jpg"))register(f);
    }
    void register(File file){
        db.execSQL("INSERT OR REPLACE INTO pages VALUES (?,?)",new Object[]{file.getName(),file.length()});
    }
    JSONObject icons(String profile)throws JSONException{
        JSONObject result=new JSONObject();
        try(Cursor c=db.rawQuery("SELECT id,png FROM app_icons WHERE profile=?",new String[]{profile})){
            while(c.moveToNext())result.put(c.getString(0),c.getString(1));
        }
        return result;
    }
    void storeIcons(String profile,JSONObject icons)throws JSONException{
        java.util.Iterator<String> keys=icons.keys();
        db.beginTransaction();
        try{
            while(keys.hasNext()){
                String id=keys.next(),png=icons.getString(id);
                if(id.length()<=300&&png.startsWith("iVBORw0KGgo")&&png.length()<=44000)
                    db.execSQL("INSERT OR REPLACE INTO app_icons VALUES (?,?,?)",new Object[]{profile,id,png});
            }
            db.setTransactionSuccessful();
        }finally{db.endTransaction();}
    }
    void pruneIcons(String profile,JSONArray catalog)throws JSONException{
        java.util.HashSet<String> installed=new java.util.HashSet<>();
        for(int i=0;i<catalog.length();i++)installed.add(catalog.getJSONObject(i).getString("id"));
        try(Cursor c=db.rawQuery("SELECT id FROM app_icons WHERE profile=?",new String[]{profile})){
            java.util.ArrayList<String> removed=new java.util.ArrayList<>();
            while(c.moveToNext())if(!installed.contains(c.getString(0)))removed.add(c.getString(0));
            for(String id:removed)db.delete("app_icons","profile=? AND id=?",new String[]{profile,id});
        }
    }
    JSONObject query(JSONObject q)throws Exception{
        JSONObject out=new JSONObject();JSONArray list=new JSONArray();
        switch(q.getString("action")){
            case "archive":
                try(Cursor c=db.rawQuery("SELECT id FROM pages ORDER BY id DESC",null)){while(c.moveToNext())list.put(c.getString(0));}break;
            case "threads":
                try(Cursor c=db.rawQuery("SELECT id,title FROM threads ORDER BY updated DESC",null)){
                    while(c.moveToNext())list.put(new JSONObject().put("id",c.getLong(0)).put("title",c.getString(1)));
                }break;
            case "openThread":
                try(Cursor c=db.rawQuery("SELECT body FROM threads WHERE id=?",new String[]{q.getString("id")})){
                    if(c.moveToFirst())list=new JSONArray(c.getString(0));
                }break;
            case "saveThread":
                JSONArray messages=q.getJSONArray("messages");
                String title=messages.getJSONObject(0).getString("text");
                ContentValues v=new ContentValues();v.put("id",q.getLong("id"));v.put("title",title.substring(0,Math.min(60,title.length())));
                v.put("body",messages.toString());v.put("updated",System.currentTimeMillis());
                db.insertWithOnConflict("threads",null,v,SQLiteDatabase.CONFLICT_REPLACE);break;
        }
        return out.put("list",list);
    }
}
