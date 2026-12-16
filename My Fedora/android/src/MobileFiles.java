package dev.myfedora;

import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.graphics.Bitmap;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Locale;
import org.json.*;

final class MobileFiles {
    private static final long IMAGE_LIMIT=24L*1024*1024, VIDEO_LIMIT=128L*1024*1024, TEXT_LIMIT=1024*1024;
    private final Main activity;
    private final File root;
    private File prepared;
    private String preparedId;

    MobileFiles(Main owner){
        activity=owner;
        root=new File(owner.getFilesDir(),"my-files");
        new File(root,"Screenshots").mkdirs();
        File[] leftovers=owner.getCacheDir().listFiles((dir,name)->name.startsWith("mf-preview-"));
        if(leftovers!=null)for(File leftover:leftovers)leftover.delete();
    }
    String name(String value)throws IOException{
        if(value.isEmpty()||value.startsWith(".")||value.contains("/")||value.indexOf(0)>=0||value.getBytes(StandardCharsets.UTF_8).length>250)
            throw new IOException("Недопустимое имя файла");
        return value;
    }
    File dir(JSONArray path)throws Exception{
        if(path.length()>40)throw new IOException("Слишком глубокая папка");
        File result=root;
        for(int i=0;i<path.length();i++){
            result=new File(result,name(path.getString(i)));
            if(Files.isSymbolicLink(result.toPath())||!result.isDirectory())throw new IOException("Папка недоступна");
        }
        return result;
    }
    File localFile(JSONArray path,String name)throws Exception{
        File file=new File(dir(path),name(name));
        if(!file.isFile()||Files.isSymbolicLink(file.toPath()))throw new IOException("Файл недоступен");
        return file;
    }
    String version(File file)throws IOException{
        return file.length()+":"+Files.getLastModifiedTime(file.toPath()).toString();
    }
    void importFile(Uri uri,JSONArray path)throws Exception{
        String filename=null;
        try(Cursor c=activity.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(c!=null&&c.moveToFirst())filename=c.getString(0);
        }
        if(filename==null)throw new IOException("Не удалось получить имя файла");
        File parent=dir(path);
        File target=new File(parent,name(filename));
        File draft=File.createTempFile(".import-",".part",parent);
        try(InputStream in=activity.getContentResolver().openInputStream(uri);OutputStream out=new FileOutputStream(draft)){
            if(in==null)throw new IOException("Файл недоступен");
            byte[] bytes=new byte[65536];int n;long total=0;
            while((n=in.read(bytes))!=-1){
                total+=n;if(total>VIDEO_LIMIT)throw new IOException("Импорт файлов до 128 МБ");
                out.write(bytes,0,n);
            }
        }catch(Exception e){draft.delete();throw e;}
        try{Files.move(draft.toPath(),target.toPath());}
        catch(FileAlreadyExistsException e){throw new IOException("Файл с таким именем уже есть");}
        finally{draft.delete();}
    }
    JSONObject local(JSONObject q)throws Exception{
        JSONArray path=q.getJSONArray("path");
        String action=q.getString("action");
        if(action.equals("files")){
            JSONArray items=new JSONArray();
            File[] entries=dir(path).listFiles();
            if(entries==null)throw new IOException("Не удалось прочитать папку");
            java.util.Arrays.sort(entries,java.util.Comparator.comparing(File::getName,String.CASE_INSENSITIVE_ORDER));
            for(File item:entries){
                if(item.getName().startsWith(".")||Files.isSymbolicLink(item.toPath()))continue;
                items.put(new JSONObject().put("name",item.getName()).put("folder",item.isDirectory()).put("bytes",item.length()));
            }
            return new JSONObject().put("items",items);
        }
        if(action.equals("mkdir")){
            Files.createDirectory(new File(dir(path),name(q.getString("name"))).toPath());
            return new JSONObject().put("created",true);
        }
        File source=localFile(path,q.getString("name"));
        if(action.equals("move_file")){
            File destination=new File(dir(q.getJSONArray("destination")),name(q.optString("newName",source.getName())));
            try{Files.move(source.toPath(),destination.toPath());}
            catch(FileAlreadyExistsException error){throw new IOException("Файл с таким именем уже есть");}
            return new JSONObject().put("moved",true);
        }
        if(action.equals("edit_file")){
            byte[] value=q.getString("text").getBytes(StandardCharsets.UTF_8);
            if(value.length>TEXT_LIMIT||source.length()>TEXT_LIMIT)throw new IOException("Текст превышает 1 МБ");
            if(!version(source).equals(q.getString("version")))throw new IOException("Файл изменился. Открой его снова.");
            readText(source);
            File draft=File.createTempFile(".edit-",".part",source.getParentFile());
            try{
                Files.write(draft.toPath(),value);
                if(!version(source).equals(q.getString("version")))throw new IOException("Файл изменился. Открой его снова.");
                Files.move(draft.toPath(),source.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                return new JSONObject().put("saved",true).put("version",version(source));
            }finally{draft.delete();}
        }
        throw new IOException("Действие недоступно");
    }
    private static String readText(File file)throws IOException{
        byte[] data=Files.readAllBytes(file.toPath());
        for(byte value:data)if(value==0)throw new IOException("Этот формат нельзя редактировать как текст");
        try{return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();}
        catch(java.nio.charset.CharacterCodingException invalid){throw new IOException("Поддерживается текст в UTF-8");}
    }
    JSONObject preview(JSONObject q)throws Exception{
        String name=q.getString("name");
        String lower=name.toLowerCase(Locale.ROOT);
        boolean photo=lower.matches(".*\\.(png|jpe?g|gif|bmp|webp|heic|avif)$");
        boolean video=lower.matches(".*\\.(mp4|m4v|webm|3gp|mkv|mov)$");
        long limit=photo?IMAGE_LIMIT:video?VIDEO_LIMIT:TEXT_LIMIT;
        File file;
        String version;
        boolean remote=!q.optBoolean("local");
        if(remote){
            file=File.createTempFile("mf-preview-",".tmp",activity.getCacheDir());
            try{version=download(q,file,limit);}
            catch(Exception e){file.delete();throw e;}
        }else{
            file=localFile(q.getJSONArray("path"),name);
            if(file.length()>limit)throw new IOException("Файл слишком большой для просмотра");
            version=version(file);
        }
        boolean keep=false;
        try{
            if(video){
                String id=java.util.UUID.randomUUID().toString();
                synchronized(this){
                    clearPreview();
                    prepared=file;preparedId=id;
                }
                keep=true;
                return new JSONObject().put("kind","video").put("id",id);
            }
            if(photo){
                Bitmap bitmap=activity.decode(file,1800);
                try(ByteArrayOutputStream bytes=new ByteArrayOutputStream()){
                    bitmap.compress(Bitmap.CompressFormat.JPEG,86,bytes);
                    return new JSONObject().put("kind","photo").put("image",Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP));
                }finally{bitmap.recycle();}
            }
            return new JSONObject().put("kind","text").put("text",readText(file)).put("version",version);
        }finally{if(remote&&!keep)file.delete();}
    }
    private String download(JSONObject q,File destination,long limit)throws Exception{
        String version=null;
        long offset=0,total;
        try(OutputStream output=new FileOutputStream(destination)){
            do{
                if(!activity.access.enabled)throw new IOException("Просмотр прерван");
                JSONObject read=new JSONObject().put("action","read_file").put("path",q.getJSONArray("path"))
                    .put("name",q.getString("name")).put("offset",offset);
                if(version!=null)read.put("version",version);
                JSONObject response=new JSONObject(activity.remote(read));
                if(response.has("error"))throw new IOException(response.getString("error"));
                total=response.getLong("size");
                if(total<offset||total>limit)throw new IOException("Файл слишком большой для просмотра");
                version=response.getString("version");
                byte[] chunk=Base64.decode(response.getString("chunk"),Base64.NO_WRAP);
                if(chunk.length==0&&offset<total||chunk.length>total-offset)throw new IOException("Не удалось прочитать файл полностью");
                output.write(chunk);
                offset+=chunk.length;
            }while(offset<total);
        }
        return version;
    }
    synchronized File video(String id){return id.equals(preparedId)?prepared:null;}
    synchronized void clearPreview(){
        if(prepared!=null&&prepared.getParentFile().equals(activity.getCacheDir()))prepared.delete();
        prepared=null;preparedId=null;
    }
}
