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

import java.util.ArrayList;
import java.util.List;

/** Native Stremio protocol browser: manifest -> catalog/search -> meta -> streams -> StreamHub player. */
public final class AddonActivity extends Activity {
    final int BG=0xFF08111F, CARD=0xFF111E31, TEXT=0xFFF2F7FF, MUTED=0xFF9AAAC0, ACCENT=0xFF28B8FF;
    LinearLayout list;
    ScrollView scroll;
    EditText query;
    boolean busy;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG); getWindow().setNavigationBarColor(BG);
        scroll=new ScrollView(this); scroll.setBackgroundColor(BG);
        list=new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL);
        int pad=dp(14); list.setPadding(pad,pad,pad,pad); scroll.addView(list); setContentView(scroll);
        header("STREMIO ADD-ONS");
        query=new EditText(this); query.setSingleLine(true); query.setTextColor(TEXT); query.setHintTextColor(MUTED);
        query.setHint("Cari film / serial di add-on aktif"); query.setPadding(pad,pad,pad,pad);
        list.addView(query,new LinearLayout.LayoutParams(-1,-2));
        action("CARI",()->searchAll(query.getText().toString().trim()));
        action("+ TAMBAH ADD-ON",()->{
            EditText input=new EditText(this); input.setSingleLine(true); input.setTextColor(TEXT);
            input.setHint("https://server/manifest.json");
            new AlertDialog.Builder(this).setTitle("Tambah Stremio Add-on").setView(input)
                .setNegativeButton("Batal",null).setPositiveButton("Tambah",(d,w)->{
                    String u=input.getText().toString().trim(); if(u.isEmpty()) return;
                    loading("Memeriksa manifest...");
                    App.io.execute(()->{String err=Addons.add(this,u); runOnUiThread(()->{if(isFinishing())return; if(err!=null) toast(err); load();});});
                }).show();
        });
        load();
    }
    int dp(float v){return Math.round(v*getResources().getDisplayMetrics().density);}
    TextView text(String s,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);
        if(bold)t.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD);
        t.setPadding(dp(12),dp(10),dp(12),dp(10));return t;
    }
    void header(String s){list.addView(text(s,21,TEXT,true));}
    void action(String s,Runnable r){
        TextView t=text(s,14,Color.WHITE,true);t.setGravity(Gravity.CENTER);t.setBackgroundColor(0xFF174A72);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(8);list.addView(t,p);
        t.setFocusable(true);t.setOnClickListener(v->r.run());
    }
    void loading(String s){list.removeAllViews();header("STREMIO");list.addView(text(s,14,MUTED,false));}
    void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    void load(){
        loading("Memuat katalog add-on...");
        App.io.execute(()->{
            List<Addons.Entry> entries=Addons.list(this); List<Object[]> sections=new ArrayList<>();
            for(Addons.Entry e:entries) if(e.enabled) try {
                JSONObject m=Addons.manifest(e.url); JSONArray cats=m.optJSONArray("catalogs");
                if(cats==null)continue;
                for(int i=0;i<cats.length();i++){JSONObject c=cats.optJSONObject(i);if(c!=null)sections.add(new Object[]{e,c});}
            }catch(Exception ignored){}
            runOnUiThread(()->{
                if(isFinishing())return; list.removeAllViews();header("STREMIO ADD-ONS");
                list.addView(query,new LinearLayout.LayoutParams(-1,-2));
                action("CARI",()->searchAll(query.getText().toString().trim()));
                action("+ TAMBAH ADD-ON",()->{
                    EditText input=new EditText(this);input.setSingleLine(true);input.setTextColor(TEXT);
                    input.setHint("https://server/manifest.json");
                    new AlertDialog.Builder(this).setTitle("Tambah Stremio Add-on").setView(input).setNegativeButton("Batal",null)
                        .setPositiveButton("Tambah",(d,w)->{String u=input.getText().toString().trim();if(u.isEmpty())return;
                            loading("Memeriksa manifest...");
                            App.io.execute(()->{String err=Addons.add(this,u);runOnUiThread(()->{if(err!=null)toast(err);load();});});}).show();
                });
                if(sections.isEmpty())list.addView(text("Belum ada katalog aktif. Tambahkan manifest Stremio yang menyediakan katalog.",14,MUTED,false));
                for(Object[] sec:sections){Addons.Entry e=(Addons.Entry)sec[0];JSONObject c=(JSONObject)sec[1];
                    String type=c.optString("type","movie"), id=c.optString("id","");
                    String title=e.name+" · "+c.optString("name",id);
                    action(title,()->loadCatalog(e,type,id,""));
                }
                for(Addons.Entry e:entries){
                    TextView toggle=text((e.enabled?"● AKTIF · ":"○ NONAKTIF · ")+e.name+" (ketuk untuk "+(e.enabled?"menonaktifkan":"mengaktifkan")+")",12,e.enabled?0xFF8DE0B0:0xFFFFC078,false);
                    toggle.setFocusable(true);
                    toggle.setOnClickListener(v->{
                        Addons.setEnabled(this,e.url,!e.enabled);
                        toast(e.name+(e.enabled?" dinonaktifkan":" diaktifkan"));
                        load();
                    });
                    list.addView(toggle);
                    TextView remove=text("Hapus "+e.name,12,0xFFFF9A9A,false);
                    remove.setOnClickListener(v->new AlertDialog.Builder(this).setMessage("Hapus add-on "+e.name+"?")
                        .setNegativeButton("Batal",null).setPositiveButton("Hapus",(d,w)->{Addons.remove(this,e.url);load();}).show());
                    list.addView(remove);
                }
            });
        });
    }
    void searchAll(String q){
        if(q.isEmpty()){toast("Masukkan judul yang dicari");return;}
        loading("Mencari: "+q);
        App.io.execute(()->{
            List<Object[]> found=new ArrayList<>();
            int searched=0;
            for(Addons.Entry e:Addons.list(this))if(e.enabled)try{
                JSONObject manifest=Addons.manifest(e.url);
                JSONArray cats=manifest.optJSONArray("catalogs");
                if(cats==null)continue;
                for(int i=0;i<cats.length();i++){
                    JSONObject c=cats.optJSONObject(i);if(c==null)continue;
                    if(!catalogSupportsSearch(c))continue;
                    String type=c.optString("type","movie"),id=c.optString("id","");
                    if(id.isEmpty())continue;
                    searched++;
                    JSONArray a=Addons.metas(e,type,id,"search="+q);
                    for(int j=0;j<a.length();j++){
                        JSONObject m=a.optJSONObject(j);
                        if(m!=null)found.add(new Object[]{e,type,m});
                    }
                }
            }catch(Exception ignored){}
            final int count=searched;
            runOnUiThread(()->{
                if(isFinishing())return;
                renderResults("Hasil pencarian: "+q,found);
                if(found.isEmpty())list.addView(text(count==0
                    ?"Add-on aktif belum menyediakan katalog dengan fitur search. Tambahkan Cinemeta untuk pencarian film."
                    :"Tidak ditemukan hasil. Periksa koneksi atau coba judul lain.",14,MUTED,false));
            });
        });
    }
    boolean catalogSupportsSearch(JSONObject catalog){
        JSONArray extra=catalog.optJSONArray("extra");
        if(extra==null)return false;
        for(int i=0;i<extra.length();i++){
            JSONObject item=extra.optJSONObject(i);
            if(item!=null&&"search".equalsIgnoreCase(item.optString("name","")))return true;
        }
        return false;
    }
    void loadCatalog(Addons.Entry e,String type,String id,String extra){
        loading("Mengambil katalog "+e.name+"...");
        App.io.execute(()->{List<Object[]> found=new ArrayList<>();String err=null;
            try{JSONArray a=Addons.metas(e,type,id,extra);for(int i=0;i<a.length();i++){JSONObject m=a.optJSONObject(i);if(m!=null)found.add(new Object[]{e,type,m});}}
            catch(Exception x){err=x.getMessage();}
            final String error=err;runOnUiThread(()->{if(error!=null)toast("Katalog gagal: "+error);renderResults(e.name+" · "+id,found);});
        });
    }
    void showResults(String title,List<Object[]> found){runOnUiThread(()->renderResults(title,found));}
    void renderResults(String title,List<Object[]> found){
        if(isFinishing())return;list.removeAllViews();header(title);
        action("← SEMUA KATALOG",this::load);
        if(found.isEmpty())list.addView(text("Tidak ada hasil atau add-on tidak menyediakan katalog/search.",14,MUTED,false));
        for(Object[] row:found){Addons.Entry e=(Addons.Entry)row[0];String type=(String)row[1];JSONObject m=(JSONObject)row[2];
            String name=m.optString("name",m.optString("id","Tanpa judul"));
            String year=m.optString("releaseInfo","");String id=m.optString("id","");
            action(name+(year.isEmpty()?"":" · "+year),()->openTitle(e,type,id,name,m));
        }
    }
    void openTitle(Addons.Entry e,String type,String id,String name,JSONObject preview){
        loading("Mengambil detail: "+name);
        App.io.execute(()->{
            JSONObject meta=null; String error=null;
            try{meta=Addons.meta(e,type,id);}catch(Exception x){error=x.getMessage();}
            final JSONObject detail=meta;final String err=error;
            runOnUiThread(()->{
                if(err!=null)toast("Detail gagal: "+err);
                list.removeAllViews();header(name);action("← KEMBALI",this::load);
                JSONArray videos=detail==null?null:detail.optJSONArray("videos");
                if(videos!=null&&videos.length()>0){
                    list.addView(text("PILIH EPISODE",14,MUTED,true));
                    for(int i=0;i<videos.length();i++){
                        JSONObject ep=videos.optJSONObject(i);if(ep==null)continue;
                        String epId=ep.optString("id","");String epName=ep.optString("title",ep.optString("name","Episode "+(i+1)));
                        String epType=ep.optString("type",type);
                        action(epName,()->fetchStreams(e,epType,epId,epName));
                    }
                }else fetchStreams(e,type,id,name);
            });
        });
    }
    boolean addonSupportsStream(Addons.Entry addon,String type,String id){
        try{
            JSONObject manifest=Addons.manifest(addon.url);
            JSONArray resources=manifest.optJSONArray("resources");
            JSONObject streamResource=null;
            boolean streamDeclared=false;
            if(resources!=null){
                for(int i=0;i<resources.length();i++){
                    Object item=resources.opt(i);
                    if(item instanceof String){
                        if("stream".equalsIgnoreCase((String)item)){streamDeclared=true;break;}
                    }else if(item instanceof JSONObject){
                        JSONObject resource=(JSONObject)item;
                        if("stream".equalsIgnoreCase(resource.optString("name",""))){
                            streamDeclared=true;streamResource=resource;break;
                        }
                    }
                }
                if(!streamDeclared)return false;
            }
            JSONArray types=streamResource==null?null:streamResource.optJSONArray("types");
            if(types==null)types=manifest.optJSONArray("types");
            if(types!=null&&types.length()>0){
                boolean match=false;
                for(int i=0;i<types.length();i++)if(type.equalsIgnoreCase(types.optString(i))){match=true;break;}
                if(!match)return false;
            }
            JSONArray prefixes=streamResource==null?null:streamResource.optJSONArray("idPrefixes");
            if(prefixes==null)prefixes=manifest.optJSONArray("idPrefixes");
            if(prefixes!=null&&prefixes.length()>0){
                boolean match=false;
                for(int i=0;i<prefixes.length();i++){
                    String prefix=prefixes.optString(i,"");
                    if(!prefix.isEmpty()&&id.startsWith(prefix)){match=true;break;}
                }
                if(!match)return false;
            }
            return true;
        }catch(Exception ignored){return false;}
    }
    void fetchStreams(Addons.Entry e,String type,String id,String name){
        loading("Mencari sumber dari semua add-on aktif: "+name);
        App.io.execute(()->{
            List<JSONObject> streams=new ArrayList<>();
            List<String> providers=new ArrayList<>();
            for(Addons.Entry provider:Addons.list(this)){
                if(!provider.enabled||!addonSupportsStream(provider,type,id))continue;
                try{
                    JSONArray a=Addons.streams(provider,type,id);
                    for(int i=0;i<a.length();i++){
                        JSONObject value=a.optJSONObject(i);
                        if(value!=null){
                            JSONObject item=new JSONObject(value.toString());
                            item.put("_streamHubProvider",provider.name);
                            streams.add(item);
                            if(!providers.contains(provider.name))providers.add(provider.name);
                        }
                    }
                }catch(Exception ignored){}
            }
            runOnUiThread(()->{
                if(isFinishing())return;
                list.removeAllViews();header(name);
                action("← KEMBALI",()->openTitle(e,type,id,name,new JSONObject()));
                if(streams.isEmpty())list.addView(text("Tidak ada sumber streaming yang cocok. Pastikan Torrentio aktif dan ID film didukung. Add-on katalog seperti Cinemeta biasanya tidak menyediakan stream.",14,MUTED,false));
                for(JSONObject st:streams){
                    String url=st.optString("url","");String external=st.optString("externalUrl","");
                    String label=st.optString("name",st.optString("title","Sumber streaming"));
                    String provider=st.optString("_streamHubProvider","");
                    if(!provider.isEmpty())label=provider+" · "+label;
                    if(url.isEmpty()&&!external.isEmpty()){final String target=external;final String title=label;action(title+" (buka tautan)",()->openExternal(target));continue;}
                    if(url.isEmpty())continue;
                    final String playUrl=url;final String playLabel=label;final JSONObject selected=st;
                    action(playLabel,()->{
                        android.content.Intent in=new android.content.Intent(this,PlayerActivity.class);
                        in.putExtra("url",playUrl);in.putExtra("title",name);
                        if(playUrl.toLowerCase().contains(".mpd"))in.putExtra("mime","application/dash+xml");
                        else if(playUrl.toLowerCase().contains(".mp4"))in.putExtra("mime","video/mp4");
                        else if(playUrl.toLowerCase().contains(".m3u8"))in.putExtra("mime","application/x-mpegURL");
                        JSONObject hints=selected.optJSONObject("behaviorHints");
                        JSONObject proxy=hints==null?null:hints.optJSONObject("proxyHeaders");
                        JSONObject request=proxy==null?null:proxy.optJSONObject("request");
                        if(request!=null)in.putExtra("headers",request.toString());
                        startActivity(in);
                    });
                }
            });
        });
    }
    void openExternal(String u){try{startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(u)));}catch(Exception e){toast("Tautan tidak dapat dibuka");}}
}
