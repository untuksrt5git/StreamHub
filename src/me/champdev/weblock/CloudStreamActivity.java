package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Isolated CloudStream repository browser.
 * This screen reads plugin manifests only; it deliberately does not load or execute .cs3 code.
 */
public final class CloudStreamActivity extends Activity {
    private static final String DEFAULT_REPO = "https://raw.githubusercontent.com/phisher98/cloudstream-extensions-phisher/builds/plugins.json";
    private static final String PREF_REPO = "cloudstream_repo_url";
    private static final String PREF_CACHE = "cloudstream_plugins_cache";
    private static final int BG=0xFF08111F, CARD=0xFF111E31, TEXT=0xFFF2F7FF, MUTED=0xFF9AAAC0, ACCENT=0xFF28B8FF;
    private LinearLayout list;
    private EditText search;
    private TextView status;
    private boolean busy;
    private JSONArray plugins = new JSONArray();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int pad=dp(14);
        list.setPadding(pad,pad,pad,pad);
        scroll.addView(list);
        setContentView(scroll);
        String cached=App.prefs.getString(PREF_CACHE,"[]");
        try { plugins=new JSONArray(cached); } catch(Exception ignored) { plugins=new JSONArray(); }
        render();
        if(plugins.length()==0) sync();
    }

    private int dp(float v){return Math.round(v*getResources().getDisplayMetrics().density);}
    private TextView text(String s,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);
        if(bold)t.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD);
        t.setPadding(dp(12),dp(10),dp(12),dp(10));return t;
    }
    private void action(String s,Runnable r,int color){
        TextView t=text(s,14,Color.WHITE,true);t.setGravity(Gravity.CENTER);t.setBackgroundColor(color);
        t.setFocusable(true);t.setOnClickListener(v->r.run());
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(8);list.addView(t,p);
    }
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}

    private void render(){
        list.removeAllViews();
        list.addView(text("CLOUDSTREAM · REPOSITORY",20,TEXT,true));
        list.addView(text("Daftar plugin CloudStream dipisahkan dari Stremio, Nuvio, website, dan player StreamHub.",13,MUTED,false));
        status=text("Repository: "+repo()+"\n"+plugins.length()+" plugin tersimpan",11,MUTED,false);
        list.addView(status);
        action(busy?"MENYINKRONKAN...":"↻ SINKRONKAN PLUGINS.JSON",this::sync,0xFF18553B);
        action("GANTI URL REPOSITORY",this::editRepo,0xFF234A70);
        search=new EditText(this);search.setSingleLine(true);search.setTextColor(TEXT);search.setHintTextColor(MUTED);
        search.setHint("Cari nama plugin, author, atau kategori");
        list.addView(search,new LinearLayout.LayoutParams(-1,-2));
        search.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int st,int c,int a){}
            public void onTextChanged(CharSequence s,int st,int before,int count){renderRows(s.toString());}
            public void afterTextChanged(android.text.Editable e){}
        });
        list.addView(text("DAFTAR PLUGIN",14,ACCENT,true));
        renderRows("");
        list.addView(text("STATUS KOMPATIBILITAS",14,ACCENT,true));
        list.addView(text("Tahap ini baru membaca manifest plugins.json dan metadata plugin. File .cs3 belum dieksekusi. Dibutuhkan runtime CloudStream yang kompatibel dengan API plugin, dependensi, extractor, dan versi Android StreamHub sebelum provider dapat mencari link video.",12,MUTED,false));
        list.addView(text("Keamanan: plugin adalah kode pihak ketiga. StreamHub tidak mengunduh atau menjalankan kode plugin pada tahap ini.",12,MUTED,false));
    }

    private void renderRows(String query){
        int start=-1;
        for(int i=0;i<list.getChildCount();i++)if(list.getChildAt(i) instanceof TextView && "DAFTAR PLUGIN".contentEquals(((TextView)list.getChildAt(i)).getText())){start=i+1;break;}
        if(start<0)return;
        while(list.getChildCount()>start){
            View v=list.getChildAt(start);
            if(v instanceof TextView && "STATUS KOMPATIBILITAS".contentEquals(((TextView)v).getText()))break;
            list.removeViewAt(start);
        }
        String q=query==null?"":query.trim().toLowerCase(java.util.Locale.ROOT);
        int shown=0;
        for(int i=0;i<plugins.length();i++){
            JSONObject p=plugins.optJSONObject(i);if(p==null)continue;
            String name=p.optString("name",p.optString("internalName","Plugin"));
            String author=join(p.optJSONArray("authors"));
            String types=join(p.optJSONArray("tvTypes"));
            String desc=p.optString("description","");
            String hay=(name+" "+author+" "+types+" "+desc).toLowerCase(java.util.Locale.ROOT);
            if(!q.isEmpty()&&!hay.contains(q))continue;
            String rowText=name+"  ·  v"+p.optInt("version",0)+"\n"+(author.isEmpty()?"Unknown author":author)+" · "+(types.isEmpty()?"Unclassified":types)+"\n"+desc;
            TextView row=text(rowText,12,TEXT,false);row.setBackgroundColor(CARD);row.setFocusable(true);
            row.setOnClickListener(v->showDetails(p));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(6);list.addView(row,lp);shown++;
        }
        if(shown==0)list.addView(text("Tidak ada plugin yang cocok.",12,MUTED,false));
    }

    private void showDetails(JSONObject p){
        String name=p.optString("name","Plugin");
        StringBuilder b=new StringBuilder();
        b.append("Nama: ").append(name);
        b.append("\nVersi: ").append(p.optInt("version",0));
        b.append("\nAuthor: ").append(join(p.optJSONArray("authors")));
        b.append("\nBahasa: ").append(p.optString("language",""));
        b.append("\nKategori CloudStream: ").append(join(p.optJSONArray("tvTypes")));
        b.append("\nUkuran: ").append(p.optLong("fileSize",0)).append(" byte");
        b.append("\nAPI: ").append(p.optInt("apiVersion",0));
        b.append("\n\n").append(p.optString("description",""));
        b.append("\n\nURL paket: ").append(p.optString("url",""));
        b.append("\n\nHash: ").append(p.optString("fileHash","tidak tersedia"));
        b.append("\n\nStatus: metadata berhasil dibaca; provider belum dijalankan oleh StreamHub.");
        new AlertDialog.Builder(this).setTitle(name).setMessage(b.toString()).setPositiveButton("Tutup",null).show();
    }

    private String repo(){return App.prefs.getString(PREF_REPO,DEFAULT_REPO);}
    private void editRepo(){
        EditText input=new EditText(this);input.setSingleLine(true);input.setTextColor(TEXT);input.setText(repo());
        new AlertDialog.Builder(this).setTitle("URL plugins.json CloudStream").setView(input)
            .setNegativeButton("Batal",null).setPositiveButton("Simpan",(d,w)->{
                String u=input.getText().toString().trim();
                if(!u.startsWith("https://")||!u.toLowerCase(java.util.Locale.ROOT).endsWith(".json")){toast("Masukkan URL HTTPS ke file plugins.json.");return;}
                App.prefs.edit().putString(PREF_REPO,u).apply();sync();
            }).show();
    }

    private void sync(){
        if(busy)return;busy=true;
        if(status!=null)status.setText("Mengunduh manifest CloudStream...");
        App.io.execute(()->{
            JSONArray result=null;String error=null;
            HttpURLConnection c=null;
            try{
                c=(HttpURLConnection)new URL(repo()).openConnection();
                c.setConnectTimeout(15000);c.setReadTimeout(20000);
                c.setRequestProperty("User-Agent","StreamHub/CloudStreamRepository");
                c.setRequestProperty("Accept","application/json");
                int code=c.getResponseCode();
                if(code<200||code>=300)throw new Exception("HTTP "+code);
                try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                    byte[] buf=new byte[8192];int n,total=0;
                    while((n=in.read(buf))!=-1){total+=n;if(total>8*1024*1024)throw new Exception("Manifest lebih besar dari 8 MB");out.write(buf,0,n);}
                    String raw=new String(out.toByteArray(),java.nio.charset.StandardCharsets.UTF_8);
                    result=new JSONArray(raw);
                }
            }catch(Exception e){error=e.getMessage()==null?"Gagal membaca manifest":e.getMessage();}
            finally{if(c!=null)c.disconnect();}
            final JSONArray parsed=result;final String err=error;
            runOnUiThread(()->{
                busy=false;if(isFinishing())return;
                if(parsed!=null){
                    plugins=parsed;App.prefs.edit().putString(PREF_CACHE,parsed.toString()).apply();
                    toast("CloudStream: "+parsed.length()+" metadata plugin dimuat.");
                }else toast("Sinkronisasi gagal: "+err);
                render();
            });
        });
    }

    private static String join(JSONArray a){
        if(a==null)return "";
        ArrayList<String> values=new ArrayList<>();
        for(int i=0;i<a.length();i++){String s=a.optString(i,"").trim();if(!s.isEmpty())values.add(s);}
        return android.text.TextUtils.join(", ",values);
    }
}
