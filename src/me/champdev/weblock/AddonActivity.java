package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Switch;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.net.HttpURLConnection;
import java.net.URL;

/** Native Stremio protocol browser: manifest -> catalog/search -> meta -> streams -> StreamHub player. */
public final class AddonActivity extends Activity {
    final int BG=0xFF08111F, CARD=0xFF111E31, TEXT=0xFFF2F7FF, MUTED=0xFF9AAAC0, ACCENT=0xFF28B8FF;
    LinearLayout list;
    ScrollView scroll;
    EditText query;
    boolean busy;
    String activeAddonTab="FILM";
    String selectedCatalogAddonUrl="";
    final java.util.Map<String,String> addonHealth = new java.util.LinkedHashMap<>();
    static final String[] COUNTRY_CODES={"AUTO","ID","KR","JP","CN","TH","TW","US","GB","IN","PH","MY","SG"};
    static final String[] COUNTRY_NAMES={"Default add-on","Indonesia","Korea Selatan","Jepang","China","Thailand","Taiwan","Amerika Serikat","Inggris","India","Filipina","Malaysia","Singapura"};
    TextView scrollTopButton;
    // Keep detached view trees so Back restores the exact previous screen without refetching.
    final ArrayList<ArrayList<View>> pageStack = new ArrayList<>();
    final ArrayList<Integer> pageScrollStack = new ArrayList<>();
    final Handler torrentProgressHandler = new Handler(Looper.getMainLooper());
    Runnable torrentProgressRunnable;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG); getWindow().setNavigationBarColor(BG);
        scroll=new ScrollView(this); scroll.setBackgroundColor(BG);
        list=new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL);
        int pad=dp(14); list.setPadding(pad,pad,pad,pad); scroll.addView(list);
        FrameLayout root=new FrameLayout(this);root.addView(scroll,new FrameLayout.LayoutParams(-1,-1));
        scrollTopButton=text("↑",22,Color.WHITE,true);scrollTopButton.setGravity(Gravity.CENTER);
        scrollTopButton.setBackgroundColor(0xFF17618C);scrollTopButton.setVisibility(View.GONE);
        FrameLayout.LayoutParams topParams=new FrameLayout.LayoutParams(dp(52),dp(52),Gravity.BOTTOM|Gravity.RIGHT);
        topParams.setMargins(0,0,dp(18),dp(22));root.addView(scrollTopButton,topParams);
        scrollTopButton.setOnClickListener(v->scroll.smoothScrollTo(0,0));
        scroll.getViewTreeObserver().addOnScrollChangedListener(()->{
            if(scrollTopButton!=null)scrollTopButton.setVisibility(scroll.getScrollY()>dp(260)?View.VISIBLE:View.GONE);
        });
        setContentView(root);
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
        Addons.ensureDefaults(this);
        load();
    }

    static final int REQ_EXPORT_ADDONS = 7101;
    static final int REQ_IMPORT_ADDONS = 7102;

    void exportAddonBackup() {
        android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(android.content.Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(android.content.Intent.EXTRA_TITLE, "StreamHub-Stremio-Addons.json");
        try { startActivityForResult(intent, REQ_EXPORT_ADDONS); }
        catch (Exception e) { toast("Pemilih lokasi simpan tidak tersedia."); }
    }

    void importAddonBackup() {
        android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(android.content.Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivityForResult(intent, REQ_IMPORT_ADDONS); }
        catch (Exception e) { toast("Pemilih file tidak tersedia."); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode == REQ_EXPORT_ADDONS) {
            try (java.io.OutputStream out = getContentResolver().openOutputStream(data.getData())) {
                if (out == null) throw new java.io.IOException("File tidak dapat dibuka untuk ditulis");
                out.write(Addons.exportBackup(this).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.flush();
                toast("Backup add-on berhasil disimpan.");
            } catch (Exception e) { toast("Ekspor gagal: " + (e.getMessage() == null ? "gagal menulis file" : e.getMessage())); }
        } else if (requestCode == REQ_IMPORT_ADDONS) {
            App.io.execute(() -> {
                String result;
                try (java.io.InputStream in = getContentResolver().openInputStream(data.getData());
                     java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream()) {
                    if (in == null) throw new java.io.IOException("File backup tidak dapat dibaca");
                    byte[] buffer = new byte[8192]; int n; int total = 0;
                    while ((n = in.read(buffer)) != -1) {
                        total += n;
                        if (total > 1024 * 1024) throw new java.io.IOException("File backup lebih besar dari 1 MB");
                        bytes.write(buffer, 0, n);
                    }
                    result = Addons.importBackup(this, new String(bytes.toByteArray(), java.nio.charset.StandardCharsets.UTF_8));
                } catch (Exception e) { result = "Impor gagal: " + (e.getMessage() == null ? "file tidak dapat dibaca" : e.getMessage()); }
                final String message = result;
                runOnUiThread(() -> { if (!isFinishing()) { toast(message); load(); } });
            });
        }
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
    void saveCurrentPage(){
        // Capture the position before detaching the children: ScrollView may reset scrollY to zero
        // as soon as its content is removed. Back should restore the exact prior catalog/detail page.
        int savedY=scroll.getScrollY();
        ArrayList<View> views=new ArrayList<>();
        while(list.getChildCount()>0){
            View child=list.getChildAt(0);
            list.removeViewAt(0);
            views.add(child);
        }
        pageStack.add(views);
        pageScrollStack.add(savedY);
    }
    boolean restorePreviousPage(){
        if(pageStack.isEmpty())return false;
        list.removeAllViews();
        ArrayList<View> views=pageStack.remove(pageStack.size()-1);
        int savedY=pageScrollStack.remove(pageScrollStack.size()-1);
        for(View child:views){
            if(child.getParent() instanceof android.view.ViewGroup)
                ((android.view.ViewGroup)child.getParent()).removeView(child);
            list.addView(child);
        }
        scroll.post(()->scroll.scrollTo(0,savedY));
        return true;
    }
    @Override public void onBackPressed(){
        if(!restorePreviousPage())super.onBackPressed();
    }
    void loading(String s){list.removeAllViews();header("STREMIO");list.addView(text(s,14,MUTED,false));}
    void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    void sectionTitle(String title){
        TextView t=text(title,15,ACCENT,true);
        t.setBackgroundColor(0xFF0D1A2A);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
        p.topMargin=dp(12);p.bottomMargin=dp(5);list.addView(t,p);
    }
    boolean hasResource(JSONObject manifest,String wanted){
        JSONArray resources=manifest.optJSONArray("resources");
        if(resources==null)return false;
        for(int i=0;i<resources.length();i++){
            Object item=resources.opt(i);
            if(item instanceof String && wanted.equalsIgnoreCase((String)item))return true;
            if(item instanceof JSONObject && wanted.equalsIgnoreCase(((JSONObject)item).optString("name","")))return true;
        }
        return false;
    }
    boolean supportsChannel(JSONObject manifest){
        JSONArray types=manifest.optJSONArray("types");
        if(types!=null)for(int i=0;i<types.length();i++)if("channel".equalsIgnoreCase(types.optString(i)))return true;
        JSONArray catalogs=manifest.optJSONArray("catalogs");
        if(catalogs!=null)for(int i=0;i<catalogs.length();i++){
            JSONObject c=catalogs.optJSONObject(i);if(c==null)continue;
            String v=(c.optString("type","")+" "+c.optString("id","")+" "+c.optString("name","")).toLowerCase(java.util.Locale.ROOT);
            if(v.contains("channel")||v.contains("live")||v.contains("iptv"))return true;
        }
        return false;
    }
    // Compact display label: hide verbose manifest marketing text without changing its URL or identity.
    String shortAddonName(String raw){
        String name=raw==null?"":raw.trim();
        int cut=name.indexOf(" - ");
        if(cut>0)name=name.substring(0,cut).trim();
        if(name.isEmpty())name="Add-on";
        return name;
    }
    boolean torrentAddon(Addons.Entry e){
        String v=(e.name+" "+e.description+" "+e.url).toLowerCase(java.util.Locale.ROOT);
        return v.contains("torrent")||v.contains("debrid")||v.contains("p2p")||v.contains("peerflix")||v.contains("comet");
    }
    void load(){
        loading("Memuat Add-on Center...");
        App.io.execute(()->{
            List<Addons.Entry> entries=Addons.list(this);
            java.util.Map<String,JSONObject> manifests=new java.util.LinkedHashMap<>();
            java.util.Map<String,JSONArray> catalogsByAddon=new java.util.LinkedHashMap<>();
            addonHealth.clear();
            for(Addons.Entry e:entries){
                if(!e.enabled){addonHealth.put(e.url,"NONAKTIF · dilewati");continue;}
                try{
                    JSONObject m=Addons.manifest(e.url);
                    if(m==null||m.optString("id","").trim().isEmpty())
                        throw new Exception("Manifest tidak memiliki ID");
                    manifests.put(e.url,m);
                    JSONArray cats=m.optJSONArray("catalogs");if(cats!=null)catalogsByAddon.put(e.url,cats);
                    addonHealth.put(e.url,"SEHAT · manifest terbaca");
                }catch(Exception error){
                    String message=error.getMessage();
                    addonHealth.put(e.url,"GAGAL · "+(message==null?error.getClass().getSimpleName():message));
                }
            }
            runOnUiThread(()->{
                if(isFinishing())return;
                renderAddonCenter(entries,manifests,catalogsByAddon,activeAddonTab);
            });
        });
    }
    void renderAddonCenter(List<Addons.Entry> entries,
            java.util.Map<String,JSONObject> manifests,
            java.util.Map<String,JSONArray> catalogsByAddon,String selectedTab){
        activeAddonTab=selectedTab;
        list.removeAllViews();header("ADD-ON CENTER");
        list.addView(text("Pilih tab kategori agar daftar add-on lebih rapi dan mudah dijelajahi.",12,MUTED,false));
        list.addView(query,new LinearLayout.LayoutParams(-1,-2));
        action("CARI FILM / SERIAL",()->searchAll(query.getText().toString().trim()));
        action("⬇ EKSPOR ADD-ON (JSON)",()->exportAddonBackup());
        action("⬆ IMPOR ADD-ON (JSON)",()->importAddonBackup());
        action("🌐 ATUR NEGARA KATALOG PER ADD-ON",()->chooseCountryForAnyAddon(entries));
        action("+ TAMBAH ADD-ON MANIFEST",()->{
            EditText input=new EditText(this);input.setSingleLine(true);input.setTextColor(TEXT);
            input.setHint("https://server/manifest.json");
            new AlertDialog.Builder(this).setTitle("Tambah Add-on").setView(input)
                .setNegativeButton("Batal",null).setPositiveButton("Tambah",(d,w)->{
                    String u=input.getText().toString().trim();if(u.isEmpty())return;
                    loading("Memeriksa manifest...");
                    App.io.execute(()->{String err=Addons.add(this,u);runOnUiThread(()->{
                        if(isFinishing())return;if(err!=null)toast(err);else toast("Add-on berhasil ditambahkan");load();
                    });});
                }).show();
        });
        HorizontalScrollView tabsScroll=new HorizontalScrollView(this);
        tabsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout tabs=new LinearLayout(this);tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabsScroll.addView(tabs);list.addView(tabsScroll);
        String[][] tabDefs={{"FILM","Film & Serial"},{"STREAM","Streaming"},{"SUB","Subtitle"},{"P2P","Torrent / Debrid"},{"LIVE","Live TV / IPTV"},{"MANAGE","Kelola Add-on"}};
        for(String[] def:tabDefs){
            TextView chip=text(def[1],12,selectedTab.equals(def[0])?Color.WHITE:MUTED,true);
            chip.setGravity(Gravity.CENTER);chip.setBackgroundColor(selectedTab.equals(def[0])?0xFF17618C:0xFF142338);
            LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-2,-2);cp.rightMargin=dp(6);tabs.addView(chip,cp);
            chip.setFocusable(true);chip.setOnClickListener(v->{
                scroll.scrollTo(0,0);
                renderAddonCenter(entries,manifests,catalogsByAddon,def[0]);
            });
        }
        if("FILM".equals(selectedTab)){
            sectionTitle("KATALOG PER ADD-ON");
            // Outer tabs are add-on names (Cinemeta, Nuvo, YouTube, etc.).
            List<Addons.Entry> catalogAddons=new ArrayList<>();
            for(Addons.Entry e:entries)if(e.enabled){
                JSONArray cats=catalogsByAddon.get(e.url);
                boolean hasMovieCatalog=false;
                if(cats!=null)for(int i=0;i<cats.length();i++){
                    JSONObject c=cats.optJSONObject(i);
                    if(c==null)continue;
                    String id=c.optString("id","").trim();
                    String type=c.optString("type","movie");
                    if(!id.isEmpty()&&!"channel".equalsIgnoreCase(type)){hasMovieCatalog=true;break;}
                }
                if(hasMovieCatalog)catalogAddons.add(e);
            }
            if(catalogAddons.isEmpty()){
                list.addView(text("Belum ada add-on yang menyediakan katalog film/serial aktif.",12,MUTED,false));
            }else{
                if(selectedCatalogAddonUrl==null||selectedCatalogAddonUrl.isEmpty()){
                    selectedCatalogAddonUrl=catalogAddons.get(0).url;
                }
                boolean selectedExists=false;
                for(Addons.Entry e:catalogAddons)if(e.url.equals(selectedCatalogAddonUrl))selectedExists=true;
                if(!selectedExists)selectedCatalogAddonUrl=catalogAddons.get(0).url;

                list.addView(text("Pilih add-on. Katalog dari add-on lain tidak akan dicampur.",11,MUTED,false));
                HorizontalScrollView addonScroll=new HorizontalScrollView(this);
                addonScroll.setHorizontalScrollBarEnabled(false);
                LinearLayout addonTabs=new LinearLayout(this);addonTabs.setOrientation(LinearLayout.HORIZONTAL);
                addonScroll.addView(addonTabs);list.addView(addonScroll);
                for(Addons.Entry addon:catalogAddons){
                    final String addonUrl=addon.url;
                    boolean chosen=addonUrl.equals(selectedCatalogAddonUrl);
                    TextView chip=text(shortAddonName(addon.name),13,chosen?Color.WHITE:MUTED,true);
                    chip.setGravity(Gravity.CENTER);
                    chip.setBackgroundColor(chosen?0xFF17618C:0xFF142338);
                    LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,-2);p.rightMargin=dp(6);
                    addonTabs.addView(chip,p);
                    chip.setFocusable(true);
                    chip.setOnClickListener(v->{
                        selectedCatalogAddonUrl=addonUrl;
                        scroll.scrollTo(0,0);
                        renderAddonCenter(entries,manifests,catalogsByAddon,"FILM");
                    });
                }

                Addons.Entry selectedAddon=null;
                for(Addons.Entry e:catalogAddons)if(e.url.equals(selectedCatalogAddonUrl)){selectedAddon=e;break;}
                JSONArray selectedCatalogs=selectedAddon==null?null:catalogsByAddon.get(selectedAddon.url);
                sectionTitle(selectedAddon==null?"KATALOG":("KATALOG "+shortAddonName(selectedAddon.name).toUpperCase(java.util.Locale.ROOT)));
                if(selectedAddon!=null){
                    final Addons.Entry countryAddon=selectedAddon;
                    String countryLabel=countryName(countryAddon.countryCode);
                    action("🌐 NEGARA KATALOG: "+countryLabel+" · UBAH",()->chooseAddonCountry(countryAddon,()->load()));
                    list.addView(text("Negara dikirim sebagai countryCode pada permintaan katalog. Pengaruhnya bergantung dukungan server add-on; jika tidak didukung, hasilnya dapat tetap sama.",11,MUTED,false));
                }
                List<Object[]> catalogs=new ArrayList<>();
                if(selectedCatalogs!=null)for(int i=0;i<selectedCatalogs.length();i++){
                    JSONObject c=selectedCatalogs.optJSONObject(i);if(c==null)continue;
                    String type=c.optString("type","movie"),id=c.optString("id","").trim();
                    if(id.isEmpty()||"channel".equalsIgnoreCase(type))continue;
                    String name=c.optString("name",id);
                    catalogs.add(new Object[]{type,id,name});
                }
                if(catalogs.isEmpty()){
                    list.addView(text("Add-on ini belum menyediakan katalog film/serial.",12,MUTED,false));
                }else{
                    HorizontalScrollView catalogScroll=new HorizontalScrollView(this);
                    catalogScroll.setHorizontalScrollBarEnabled(false);
                    LinearLayout catalogTabs=new LinearLayout(this);catalogTabs.setOrientation(LinearLayout.HORIZONTAL);
                    catalogScroll.addView(catalogTabs);list.addView(catalogScroll);
                    for(Object[] item:catalogs){
                        String type=(String)item[0],id=(String)item[1],name=(String)item[2];
                        String lowerCatalog=(name+" "+id).toLowerCase(java.util.Locale.ROOT);
                        String catalogLabel=(lowerCatalog.contains("trend")||lowerCatalog.contains("popular")||lowerCatalog.contains("top")||lowerCatalog.contains("mostview"))
                                ?"🔥 "+name
                                :(lowerCatalog.contains("latest")||lowerCatalog.contains("new")||lowerCatalog.contains("recent"))
                                ?"🆕 "+name:"🎬 "+name;
                        TextView chip=text(catalogLabel,12,Color.WHITE,true);
                        chip.setGravity(Gravity.CENTER);chip.setBackgroundColor(0xFF174A72);
                        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-2,-2);p.rightMargin=dp(6);
                        catalogTabs.addView(chip,p);
                        chip.setFocusable(true);
                        Addons.Entry owner=selectedAddon;
                        chip.setOnClickListener(v->loadCatalog(owner,type,id,""));
                    }
                    list.addView(text("Pilih kategori katalog di atas untuk memuat daftar film/serial dari "+shortAddonName(selectedAddon.name)+".",12,MUTED,false));
                }
            }
        }else if("STREAM".equals(selectedTab)){
            sectionTitle("PROVIDER STREAM LANGSUNG (HTTP / HLS / DASH)");int count=0;
            for(Addons.Entry e:entries)if(e.enabled){JSONObject m=manifests.get(e.url);
                if(m==null||!hasResource(m,"stream")||torrentAddon(e)||supportsChannel(m))continue;
                count++;action("▶ "+shortAddonName(e.name)+" · Provider stream",()->toast("Provider dipanggil otomatis saat membuka judul yang kompatibel."));
            }
            if(count==0)list.addView(text("Belum ada provider stream langsung aktif.",12,MUTED,false));
        }else if("SUB".equals(selectedTab)){
            sectionTitle("SUBTITLE");int count=0;
            java.util.HashSet<String> shownSubtitleNames=new java.util.HashSet<>();
            for(Addons.Entry e:entries)if(e.enabled){JSONObject m=manifests.get(e.url);
                if(m==null||!hasResource(m,"subtitles"))continue;
                String compactName=shortAddonName(e.name);
                if(!shownSubtitleNames.add(compactName.toLowerCase(java.util.Locale.ROOT)))continue;
                count++;action("CC  "+compactName,()->toast("Subtitle provider dipanggil otomatis saat sumber video ditemukan."));
            }
            if(count==0)list.addView(text("Belum ada add-on subtitle aktif.",12,MUTED,false));
        }else if("P2P".equals(selectedTab)){
            sectionTitle("TORRENT & DEBRID (OPSIONAL)");int count=0;
            for(Addons.Entry e:entries)if(e.enabled&&torrentAddon(e)){
                count++;action("P2P  "+shortAddonName(e.name)+" · Opsional",()->toast("Torrent/P2P tetap opsional; URL HTTP langsung diprioritaskan."));
            }
            if(count==0)list.addView(text("Tidak ada provider torrent/debrid aktif. Kategori ini tidak wajib untuk streaming langsung.",12,MUTED,false));
        }else if("LIVE".equals(selectedTab)){
            sectionTitle("LIVE TV & IPTV");int count=0;
            for(Addons.Entry e:entries)if(e.enabled){JSONObject m=manifests.get(e.url);if(m==null||!supportsChannel(m))continue;
                count++;action("TV  "+shortAddonName(e.name)+" · Live TV/IPTV",()->toast("Dukungan pemutaran bergantung format stream yang dikembalikan."));
            }
            if(count==0)list.addView(text("Belum ada add-on Live TV/IPTV aktif.",12,MUTED,false));
        }else if("MANAGE".equals(selectedTab)){
            sectionTitle("KELOLA ADD-ON");
            list.addView(text("Gunakan sakelar di samping nama add-on untuk mengaktifkan atau menonaktifkannya. Add-on nonaktif tidak digunakan saat pencarian, katalog, maupun pengambilan sumber video.",12,MUTED,false));
            for(Addons.Entry e:entries){
                LinearLayout row=new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(8),dp(5),dp(8),dp(5));
                row.setBackgroundColor(CARD);
                LinearLayout info=new LinearLayout(this);
                info.setOrientation(LinearLayout.VERTICAL);
                TextView name=text(shortAddonName(e.name),14,TEXT,true);
                name.setPadding(dp(4),dp(5),dp(4),dp(2));
                TextView state=text(e.enabled?"AKTIF":"NONAKTIF",11,e.enabled?0xFF8DE0B0:0xFFFFC078,false);
                String health=addonHealth.get(e.url);
                if(health==null)health=e.enabled?"BELUM DIPERIKSA":"NONAKTIF · dilewati";
                int healthColor=health.startsWith("SEHAT")?0xFF8DE0B0:health.startsWith("GAGAL")?0xFFFF8D8D:MUTED;
                TextView healthView=text("Pemeriksaan: "+health,10,healthColor,false);
                healthView.setPadding(dp(4),0,dp(4),dp(5));
                TextView country=text("Negara katalog: "+countryName(e.countryCode)+" · UBAH",11,ACCENT,true);
                country.setPadding(dp(4),dp(2),dp(4),dp(5));
                country.setOnClickListener(v->chooseAddonCountry(e,()->load()));
                state.setPadding(dp(4),0,dp(4),dp(5));
                info.addView(name);info.addView(state);info.addView(healthView);info.addView(country);
                row.addView(info,new LinearLayout.LayoutParams(0,-2,1));
                Switch toggle=new Switch(this);
                toggle.setTextOn("AKTIF");toggle.setTextOff("NONAKTIF");
                toggle.setShowText(true);toggle.setChecked(e.enabled);
                toggle.setContentDescription("Aktifkan atau nonaktifkan "+shortAddonName(e.name));
                toggle.setOnCheckedChangeListener((button,checked)->{
                    Addons.setEnabled(this,e.url,checked);
                    toast(shortAddonName(e.name)+(checked?" diaktifkan":" dinonaktifkan"));
                    load();
                });
                row.addView(toggle,new LinearLayout.LayoutParams(-2,-2));
                LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,-2);
                rp.bottomMargin=dp(6);list.addView(row,rp);
                TextView remove=text("Hapus "+shortAddonName(e.name),12,0xFFFF9A9A,false);
                remove.setOnClickListener(v->new AlertDialog.Builder(this).setMessage("Hapus add-on "+shortAddonName(e.name)+"?")
                    .setNegativeButton("Batal",null).setPositiveButton("Hapus",(d,w)->{Addons.remove(this,e.url);load();}).show());
                list.addView(remove);
            }
            if(entries.isEmpty())list.addView(text("Belum ada add-on yang ditambahkan.",12,MUTED,false));
        }
    }
    void searchAll(String q){
        if(q.isEmpty()){toast("Masukkan judul yang dicari");return;}
        loading("Mencari: "+q);
        App.io.execute(()->{
            // Search independent catalog providers concurrently; one slow server must not
            // hold up every other provider. Keep concurrency modest for older Android devices.
            final java.util.concurrent.ExecutorService workers=java.util.concurrent.Executors.newFixedThreadPool(4);
            try{
                List<Addons.Entry> providers=Addons.list(this);
                List<java.util.concurrent.Future<List<Object[]>>> tasks=new ArrayList<>();
                for(Addons.Entry provider:providers)if(provider.enabled){
                    tasks.add(workers.submit(()->{
                        List<Object[]> local=new ArrayList<>();
                        try{
                            JSONObject manifest=Addons.manifest(provider.url);
                            JSONArray cats=manifest.optJSONArray("catalogs");
                            if(cats==null)return local;
                            for(int i=0;i<cats.length();i++){
                                JSONObject c=cats.optJSONObject(i);if(c==null||!catalogSupportsSearch(c))continue;
                                String type=c.optString("type","movie"),catalogId=c.optString("id","");
                                if(catalogId.isEmpty())continue;
                                JSONArray metas=Addons.metas(provider,type,catalogId,"search="+q,provider.countryCode);
                                for(int j=0;j<metas.length();j++){
                                    JSONObject m=metas.optJSONObject(j);
                                    if(m!=null)local.add(new Object[]{provider,type,m});
                                }
                            }
                        }catch(Exception ignored){}
                        return local;
                    }));
                }
                java.util.LinkedHashMap<String,Object[]> unique=new java.util.LinkedHashMap<>();
                int completed=0;
                for(java.util.concurrent.Future<List<Object[]>> task:tasks){
                    try{
                        for(Object[] row:task.get()){
                            JSONObject meta=(JSONObject)row[2];
                            String type=(String)row[1],id=meta.optString("id","");
                            String key=type+":"+id;
                            if(!id.isEmpty()&&!unique.containsKey(key))unique.put(key,row);
                        }
                    }catch(Exception ignored){}
                    completed++;
                }
                List<Object[]> found=new ArrayList<>(unique.values());
                final int count=tasks.size();
                runOnUiThread(()->{
                    if(isFinishing())return;
                    renderResults("Hasil pencarian: "+q,found);
                    if(found.isEmpty())list.addView(text(count==0
                        ?"Add-on aktif belum menyediakan katalog dengan fitur search. Tambahkan Cinemeta untuk pencarian film."
                        :"Tidak ditemukan hasil. Periksa koneksi atau coba judul lain.",14,MUTED,false));
                });
            }finally{workers.shutdownNow();}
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
    String countryName(String code){
        if(code==null||code.isEmpty())code="AUTO";
        for(int i=0;i<COUNTRY_CODES.length;i++)if(COUNTRY_CODES[i].equalsIgnoreCase(code))return COUNTRY_NAMES[i];
        return code;
    }
    void chooseCountryForAnyAddon(List<Addons.Entry> entries){
        if(entries==null||entries.isEmpty()){toast("Belum ada add-on.");return;}
        String[] names=new String[entries.size()];
        for(int i=0;i<entries.size();i++)names[i]=shortAddonName(entries.get(i).name)+" · "+countryName(entries.get(i).countryCode);
        new AlertDialog.Builder(this).setTitle("Pilih add-on").setItems(names,(d,which)->chooseAddonCountry(entries.get(which),()->load())).show();
    }
    void chooseAddonCountry(Addons.Entry addon,Runnable after){
        if(addon==null)return;
        new AlertDialog.Builder(this).setTitle("Negara katalog · "+shortAddonName(addon.name))
            .setItems(COUNTRY_NAMES,(d,which)->{
                Addons.setCountry(this,addon.url,COUNTRY_CODES[which]);
                toast("Negara "+shortAddonName(addon.name)+": "+COUNTRY_NAMES[which]);
                if(after!=null)after.run();
            }).show();
    }
    void loadCatalog(Addons.Entry e,String type,String id,String extra){
        loading("Mengambil katalog "+shortAddonName(e.name)+"...");
        App.io.execute(()->{List<Object[]> found=new ArrayList<>();String err=null;
            try{JSONArray a=Addons.metas(e,type,id,extra);for(int i=0;i<a.length();i++){JSONObject m=a.optJSONObject(i);if(m!=null)found.add(new Object[]{e,type,m});}}
            catch(Exception x){err=x.getMessage();}
            final String error=err;runOnUiThread(()->{if(error!=null)toast("Katalog gagal: "+error);renderResults(shortAddonName(e.name)+" · "+id,found);});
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
            String poster=m.optString("poster","").trim();
            if(poster.isEmpty() && id.matches("tt[0-9]+")) poster="https://images.metahub.space/poster/medium/"+id+"/img";
            LinearLayout card=new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(6),dp(6),dp(6),dp(6));card.setBackgroundColor(CARD);
            LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,-2);cp.bottomMargin=dp(7);
            ImageView image=new ImageView(this);image.setScaleType(ImageView.ScaleType.CENTER_CROP);image.setBackgroundColor(0xFF26364A);
            card.addView(image,new LinearLayout.LayoutParams(dp(76),dp(112)));
            LinearLayout details=new LinearLayout(this);details.setOrientation(LinearLayout.VERTICAL);details.setPadding(dp(12),0,dp(8),0);
            TextView titleView=text(name,15,TEXT,true);titleView.setPadding(0,0,0,dp(4));
            TextView info=text((year.isEmpty()?"":year+" · ")+shortAddonName(e.name),12,MUTED,false);info.setPadding(0,0,0,0);
            details.addView(titleView);details.addView(info);card.addView(details,new LinearLayout.LayoutParams(0,-2,1));
            list.addView(card,cp);
            if(!poster.isEmpty())loadAddonPoster(image,poster);
            card.setFocusable(true);card.setOnClickListener(v->openTitle(e,type,id,name,m));
        }
    }

    /** Poster thumbnails are fetched off the UI thread; failed images leave a neutral placeholder. */
    void loadAddonPoster(ImageView target,String address){
        target.setTag(address);
        App.io.execute(()->{
            Bitmap bitmap=null;
            try(java.io.InputStream in=Warp.openPublic(address,7000,9000);
                java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream()){
                byte[] buffer=new byte[8192];int n,total=0;
                while((n=in.read(buffer))!=-1){total+=n;if(total>8*1024*1024)throw new java.io.IOException("Poster exceeds 8 MB");out.write(buffer,0,n);}
                byte[] bytes=out.toByteArray();
                BitmapFactory.Options options=new BitmapFactory.Options();options.inPreferredConfig=Bitmap.Config.RGB_565;
                bitmap=BitmapFactory.decodeByteArray(bytes,0,bytes.length,options);
            }catch(Exception ignored){}
            final Bitmap result=bitmap;
            runOnUiThread(()->{if(!isFinishing()&&result!=null&&address.equals(target.getTag()))target.setImageBitmap(result);});
        });
    }
    void openTitle(Addons.Entry e,String type,String id,String name,JSONObject preview){
        saveCurrentPage();
        loading("Mengambil detail: "+name);
        App.io.execute(()->{
            JSONObject meta=null; String error=null;
            try{meta=Addons.meta(e,type,id);}catch(Exception x){error=x.getMessage();}
            final JSONObject detail=meta;final String err=error;
            runOnUiThread(()->{
                if(err!=null)toast("Detail gagal: "+err);
                list.removeAllViews();header(name);action("← KEMBALI",()->restorePreviousPage());
                JSONArray videos=detail==null?null:detail.optJSONArray("videos");
                if(videos!=null&&videos.length()>0){
                    list.addView(text("PILIH EPISODE",14,MUTED,true));
                    for(int i=0;i<videos.length();i++){
                        JSONObject ep=videos.optJSONObject(i);if(ep==null)continue;
                        String epId=ep.optString("id","");String epName=ep.optString("title",ep.optString("name","Episode "+(i+1)));
                        String epType=ep.optString("type",type);
                        action(epName,()->fetchStreams(e,epType,epId,epName));
                    }
                }else fetchStreams(e,type,id,name,false);
            });
        });
    }
    boolean addonSupportsResource(Addons.Entry addon,String type,String id,String resourceName){
        try{
            JSONObject manifest=Addons.manifest(addon.url);
            JSONArray resources=manifest.optJSONArray("resources");
            JSONObject selectedResource=null;
            boolean declared=false;
            if(resources!=null){
                for(int i=0;i<resources.length();i++){
                    Object item=resources.opt(i);
                    if(item instanceof String){
                        if(resourceName.equalsIgnoreCase((String)item)){declared=true;break;}
                    }else if(item instanceof JSONObject){
                        JSONObject resource=(JSONObject)item;
                        if(resourceName.equalsIgnoreCase(resource.optString("name",""))){declared=true;selectedResource=resource;break;}
                    }
                }
                if(!declared)return false;
            }
            JSONArray types=selectedResource==null?null:selectedResource.optJSONArray("types");
            if(types==null)types=manifest.optJSONArray("types");
            String singleType=selectedResource==null?"":selectedResource.optString("type","");
            if(types!=null&&types.length()>0){
                boolean match=false;
                for(int i=0;i<types.length();i++)if(type.equalsIgnoreCase(types.optString(i))){match=true;break;}
                if(!match)return false;
            }else if(!singleType.isEmpty()&&!type.equalsIgnoreCase(singleType))return false;
            JSONArray prefixes=selectedResource==null?null:selectedResource.optJSONArray("idPrefixes");
            if(prefixes==null)prefixes=manifest.optJSONArray("idPrefixes");
            if(prefixes!=null&&prefixes.length()>0){
                boolean match=false;
                for(int i=0;i<prefixes.length();i++){String prefix=prefixes.optString(i,"");if(!prefix.isEmpty()&&id.startsWith(prefix)){match=true;break;}}
                if(!match)return false;
            }
            return true;
        }catch(Exception ignored){return false;}
    }
    boolean addonDeclaresResource(Addons.Entry addon,String resourceName){
        try{
            JSONArray resources=Addons.manifest(addon.url).optJSONArray("resources");
            if(resources==null)return false;
            for(int i=0;i<resources.length();i++){
                Object item=resources.opt(i);
                if(item instanceof String&&resourceName.equalsIgnoreCase((String)item))return true;
                if(item instanceof JSONObject&&resourceName.equalsIgnoreCase(((JSONObject)item).optString("name","")))return true;
            }
        }catch(Exception ignored){}
        return false;
    }
    boolean addonSupportsStream(Addons.Entry addon,String type,String id){
        return addonSupportsResource(addon,type,id,"stream");
    }

    void fetchStreams(Addons.Entry selectedAddon,String type,String id,String name){
        fetchStreams(selectedAddon,type,id,name,true);
    }
    void fetchStreams(Addons.Entry selectedAddon,String type,String id,String name,boolean preserveCurrentPage){
        if(preserveCurrentPage)saveCurrentPage();
        loading("Mencari sumber streaming: "+name);
        App.io.execute(()->{
            List<JSONObject> results=new ArrayList<>();
            List<JSONObject> subtitleResults=new ArrayList<>();
            List<String> failures=new ArrayList<>();
            List<String> skippedProviders=new ArrayList<>();
            List<String> subtitleFailures=new ArrayList<>();
            java.util.HashSet<String> subtitleSeen=new java.util.HashSet<>();
            java.util.LinkedHashMap<String,Integer> providerCounts=new java.util.LinkedHashMap<>();
            int checked=0, subtitleProvidersChecked=0;
            for(Addons.Entry provider:Addons.list(this)){
                if(!provider.enabled)continue;                try{
                    if(!addonSupportsStream(provider,type,id)){
                        if(addonDeclaresResource(provider,"stream"))
                            skippedProviders.add(provider.name+" tidak mendukung tipe/ID "+type+"/"+id);
                        continue;
                    }
                    checked++;
                    JSONArray response=Addons.streams(provider,type,id);
                    providerCounts.put(provider.name,response.length());
                    for(int i=0;i<response.length();i++){
                        JSONObject raw=response.optJSONObject(i);
                        if(raw==null)continue;
                        JSONObject item=new JSONObject(raw.toString());
                        item.put("_streamHubProvider",provider.name);
                        results.add(item);
                    }
                }catch(Exception error){failures.add(provider.name+": "+(error.getMessage()==null?error.getClass().getSimpleName():error.getMessage()));}
            }
            // Subtitle providers are independent of stream providers in the Stremio protocol.
            for(Addons.Entry provider:Addons.list(this)){
                if(!provider.enabled)continue;
                try{
                    if(!addonSupportsResource(provider,type,id,"subtitles"))continue;
                    subtitleProvidersChecked++;
                    JSONArray response=Addons.subtitles(provider,type,id);
                    for(int i=0;i<response.length();i++){
                        JSONObject raw=response.optJSONObject(i);
                        if(raw==null)continue;
                        String subUrl=raw.optString("url","").trim();
                        if(!subUrl.startsWith("http://")&&!subUrl.startsWith("https://"))continue;
                        if(!subtitleSeen.add(subUrl))continue;
                        JSONObject item=new JSONObject(raw.toString());
                        item.put("_streamHubProvider",provider.name);
                        subtitleResults.add(item);
                    }
                }catch(Exception error){subtitleFailures.add(provider.name+": "+(error.getMessage()==null?error.getClass().getSimpleName():error.getMessage()));}
            }
            // Probe direct URLs before showing them. Keep torrent/external links as optional entries.
            int inaccessible=0;
            for(JSONObject stream:results){
                String candidate=stream.optString("url","").trim();
                // A probe is only advisory: protected hosts may reject Range, require cookies,
                // respond slowly, or block datacenter requests even when the device can play them.
                // Never discard a candidate solely because this background check failed.
                if(!candidate.isEmpty()&&!candidate.startsWith("magnet:")&&!streamAccessible(stream))inaccessible++;
            }
            final int inaccessibleCount=inaccessible;
            // Prefer playable HTTP/HLS/DASH URLs; keep P2P results available as an explicit fallback.
            java.util.Collections.sort(results, (a,b) -> Integer.compare(streamPriority(a), streamPriority(b)));
            final int providersChecked=checked;
            final int subtitleProviderCount=subtitleProvidersChecked;
            runOnUiThread(()->{
                if(isFinishing())return;
                list.removeAllViews();header(name);
                action("← KEMBALI",()->restorePreviousPage());
                int direct=0,p2p=0,external=0;
                for(JSONObject st:results){
                    String url=st.optString("url","").trim(), ext=st.optString("externalUrl","").trim(), hash=st.optString("infoHash","").trim();
                    if(!url.isEmpty()&&!url.startsWith("magnet:"))direct++;
                    else if(!hash.isEmpty())p2p++;
                    else if(!ext.isEmpty())external++;
                }
                list.addView(text("HASIL: "+results.size()+" · URL langsung: "+direct+" · Torrent P2P: "+p2p+" · Tautan eksternal: "+external,12,ACCENT,true));
                list.addView(text("Provider stream: "+providersChecked+" · Provider subtitle: "+subtitleProviderCount+" · Subtitle ditemukan: "+subtitleResults.size(),11,MUTED,false));
                for(java.util.Map.Entry<String,Integer> count:providerCounts.entrySet())
                    list.addView(text("• "+shortAddonName(count.getKey())+": "+count.getValue()+" sumber",11,MUTED,false));
                list.addView(text("Tipe: "+type+" · ID: "+id,11,MUTED,false));
                if(inaccessibleCount>0)list.addView(text("Belum terverifikasi: "+inaccessibleCount+" link. Tetap ditampilkan karena server tertentu menolak pemeriksaan otomatis tetapi masih bisa diputar di perangkat.",11,MUTED,false));
                list.addView(text("Urutan sumber: HTTP/HLS/DASH terlebih dahulu · Torrent hanya pilihan opsional. Add-on lain tetap dapat ditambahkan melalui + TAMBAH ADD-ON.",12,MUTED,false));
                if(results.isEmpty())list.addView(text("Belum ada hasil stream dari add-on aktif. Pastikan Torrentio aktif, koneksi dapat mengakses add-on, dan ID judul didukung.",14,MUTED,false));
                for(JSONObject st:results){
                    String url=st.optString("url","").trim(), ext=st.optString("externalUrl","").trim(), hash=st.optString("infoHash","").trim(), yt=st.optString("ytId","").trim();
                    String label=st.optString("description",st.optString("title",st.optString("name","Sumber streaming"))).trim();
                    String provider=st.optString("_streamHubProvider","").trim();
                    if(label.isEmpty())label="Sumber streaming";
                    if(!provider.isEmpty()&&!label.equalsIgnoreCase(provider)&&!label.toLowerCase(java.util.Locale.ROOT).contains(provider.toLowerCase(java.util.Locale.ROOT)))
                        label=shortAddonName(provider)+" · "+label;
                    if(!url.isEmpty()&&!url.startsWith("magnet:")){
                        final String playUrl=url,playLabel=label;final JSONObject selected=st;
                        action("▶ "+playLabel,()->{
                            android.content.Intent in=new android.content.Intent(this,PlayerActivity.class);
                            in.putExtra("url",playUrl);in.putExtra("title",name);
                            // Give the player the Stremio identity too, so subtitle search/remembered tracks work.
                            in.putExtra("pageTitle",name);
                            String imdbId=id.split(":",2)[0];
                            if(imdbId.startsWith("tt"))in.putExtra("imdb",imdbId);
                            if("series".equalsIgnoreCase(type)){
                                in.putExtra("series",true);
                                String[] episodeParts=id.split(":");
                                if(episodeParts.length>=3){
                                    try{in.putExtra("season",Integer.parseInt(episodeParts[1]));in.putExtra("episode",Integer.parseInt(episodeParts[2]));}catch(Exception ignored){}
                                }
                            }
                            String path=playUrl.toLowerCase(java.util.Locale.ROOT).split("\\?",2)[0];
                            if(path.endsWith(".mpd"))in.putExtra("contentMime","application/dash+xml");
                            else if(path.endsWith(".m3u8"))in.putExtra("contentMime","application/x-mpegURL");
                            else if(path.endsWith(".mp4"))in.putExtra("contentMime","video/mp4");
                            else if(path.endsWith(".m4v"))in.putExtra("contentMime","video/x-m4v");
                            else if(path.endsWith(".webm"))in.putExtra("contentMime","video/webm");
                            else if(path.endsWith(".mkv"))in.putExtra("contentMime","video/x-matroska");
                            else if(path.endsWith(".flv"))in.putExtra("contentMime","video/x-flv");
                            in.putExtra("addon_stream",true);
                            JSONObject hints=selected.optJSONObject("behaviorHints"),proxy=hints==null?null:hints.optJSONObject("proxyHeaders"),request=proxy==null?null:proxy.optJSONObject("request");
                            if(request!=null)in.putExtra("headers",request.toString());
                            ArrayList<String> subtitleUrls=new ArrayList<>();
                            JSONObject subtitleLabels=new JSONObject(), subtitleFormats=new JSONObject(), subtitleLanguages=new JSONObject(), subtitleHeaders=new JSONObject();
                            JSONArray inlineSubs=selected.optJSONArray("subtitles");
                            if(inlineSubs!=null){
                                for(int i=0;i<inlineSubs.length();i++){
                                    JSONObject sub=inlineSubs.optJSONObject(i);
                                    if(sub==null)continue;
                                    String subUrl=sub.optString("url","").trim();
                                    if(!subUrl.startsWith("http://")&&!subUrl.startsWith("https://"))continue;
                                    if(subtitleUrls.contains(subUrl))continue;
                                    subtitleUrls.add(subUrl);
                                    String subLabel=sub.optString("label",sub.optString("lang",""));
                                    String subLang=sub.optString("lang","");
                                    String subtitleProvider=selected.optString("_streamHubProvider","");
                                    if(!subtitleProvider.isEmpty()&&!subLabel.toLowerCase(java.util.Locale.ROOT).contains(subtitleProvider.toLowerCase(java.util.Locale.ROOT)))
                                        subLabel=(subLabel.isEmpty()?"Subtitle":subLabel)+" · "+shortAddonName(subtitleProvider);
                                    if(!subLabel.isEmpty())try{subtitleLabels.put(subUrl,subLabel);}catch(Exception ignored){}
                                    if(!subLang.isEmpty())try{subtitleLanguages.put(subUrl,subLang);}catch(Exception ignored){}
                                    String subFormat=sub.optString("format",sub.optString("mimeType",sub.optString("contentType","")));
                                    if(!subFormat.isEmpty())try{subtitleFormats.put(subUrl,subFormat);}catch(Exception ignored){}
                                    JSONObject subHeaders=sub.optJSONObject("headers");
                                    JSONObject subHints=sub.optJSONObject("behaviorHints");
                                    JSONObject subProxy=subHints==null?null:subHints.optJSONObject("proxyHeaders");
                                    JSONObject subRequest=subProxy==null?null:subProxy.optJSONObject("request");
                                    if(subRequest!=null)subHeaders=subRequest;
                                    if(subHeaders!=null)try{subtitleHeaders.put(subUrl,subHeaders);}catch(Exception ignored){}
                                }
                            }
                            for(JSONObject sub:subtitleResults){
                                String subUrl=sub.optString("url","").trim();
                                if(!subUrl.startsWith("http://")&&!subUrl.startsWith("https://"))continue;
                                if(subtitleUrls.contains(subUrl))continue;
                                subtitleUrls.add(subUrl);
                                String subLabel=sub.optString("label",sub.optString("lang",""));
                                String subLang=sub.optString("lang","");
                                String subProvider=sub.optString("_streamHubProvider","");
                                if(!subLabel.isEmpty()&&!subProvider.isEmpty())subLabel+=" · "+shortAddonName(subProvider);
                                else if(subLabel.isEmpty())subLabel=shortAddonName(subProvider);
                                if(!subLabel.isEmpty())try{subtitleLabels.put(subUrl,subLabel);}catch(Exception ignored){}
                                if(!subLang.isEmpty())try{subtitleLanguages.put(subUrl,subLang);}catch(Exception ignored){}
                                String subFormat=sub.optString("format",sub.optString("mimeType",sub.optString("contentType","")));
                                if(!subFormat.isEmpty())try{subtitleFormats.put(subUrl,subFormat);}catch(Exception ignored){}
                                JSONObject subHeaders=sub.optJSONObject("headers");
                                JSONObject subHints=sub.optJSONObject("behaviorHints");
                                JSONObject subProxy=subHints==null?null:subHints.optJSONObject("proxyHeaders");
                                JSONObject subRequest=subProxy==null?null:subProxy.optJSONObject("request");                                if(subRequest!=null)subHeaders=subRequest;
                                if(subHeaders!=null)try{subtitleHeaders.put(subUrl,subHeaders);}catch(Exception ignored){}
                            }
                            if(!subtitleUrls.isEmpty()){
                                in.putStringArrayListExtra("subs",subtitleUrls);
                                in.putExtra("subLabels",subtitleLabels.toString());
                                in.putExtra("subFormats",subtitleFormats.toString());
                                in.putExtra("subLanguages",subtitleLanguages.toString());
                                in.putExtra("subHeaders",subtitleHeaders.toString());
                            }
                            startActivity(in);
                        });
                    }else if(!hash.isEmpty()){
                        String fileIndex=st.has("fileIdx")?st.optString("fileIdx","-1"):"-1";
                        final String torrentHash=hash, torrentIndex=fileIndex, torrentTitle=name;
                        final JSONArray torrentSources=st.optJSONArray("sources");
                        String torrentLabel=label;
                        if(torrentLabel.equalsIgnoreCase(provider)||torrentLabel.equalsIgnoreCase("Sumber streaming"))
                            torrentLabel=(provider.isEmpty()?"Torrent":provider)+" · "+hash.substring(0,Math.min(7,hash.length()));
                        final String shownTorrentLabel=torrentLabel;
                        action("▶ TORRENT P2P · "+shownTorrentLabel,()->playTorrent(torrentHash,torrentIndex,torrentTitle,torrentSources));
                    }else if(!ext.isEmpty()){final String target=ext;action("BUKA TAUTAN · "+label,()->openExternal(target));}
                    else if(!yt.isEmpty()){final String target="https://www.youtube.com/watch?v="+yt;action("YOUTUBE · "+label,()->openExternal(target));}
                }
                if(!skippedProviders.isEmpty()){
                    list.addView(text("PROVIDER YANG TIDAK COCOK DENGAN ID JUDUL",13,MUTED,true));
                    for(String skipped:skippedProviders)list.addView(text(skipped,11,MUTED,false));
                }
                if(!failures.isEmpty()){
                    list.addView(text("PROVIDER STREAM YANG GAGAL DIAKSES",13,0xFFFFC078,true));
                    for(String failure:failures)list.addView(text(failure,11,MUTED,false));
                }
                if(!subtitleFailures.isEmpty()){
                    list.addView(text("PROVIDER SUBTITLE YANG GAGAL DIAKSES",13,0xFFFFC078,true));
                    for(String failure:subtitleFailures)list.addView(text(failure,11,MUTED,false));
                }
                if(direct==0&&p2p>0)list.addView(text("Torrentio berhasil menemukan sumber, tetapi hasilnya berupa torrent P2P. Untuk memutarnya langsung di StreamHub Player, diperlukan mesin torrent atau layanan debrid yang menghasilkan URL HTTP.",13,0xFFFFC078,false));
            });
        });
    }

    /** Small GET/range probe (not HEAD, which many streaming hosts reject). */
    boolean streamAccessible(JSONObject stream){
        String address=stream.optString("url","").trim();
        HttpURLConnection connection=null;
        try{
            connection=openStreamProbe(stream);
            int code=connection.getResponseCode();
            if(code<200||code>=300)return false;
            String lowerAddress=address.toLowerCase(java.util.Locale.ROOT);int queryAt=lowerAddress.indexOf('?');String path=queryAt<0?lowerAddress:lowerAddress.substring(0,queryAt);
            if(path.endsWith(".m3u8")||path.endsWith(".mpd")){
                try(java.io.InputStream in=connection.getInputStream()){
                    byte[] data=new byte[4096];int n=in.read(data);if(n<=0)return false;
                    String body=new String(data,0,n,java.nio.charset.StandardCharsets.UTF_8).toLowerCase(java.util.Locale.ROOT);
                    return path.endsWith(".m3u8")?body.contains("#extm3u"):body.contains("<mpd")||body.contains(":mpd");
                }
            }
            try(java.io.InputStream in=connection.getInputStream()){return in.read()>=0;}
        }catch(Exception ignored){return false;}
        finally{if(connection!=null)connection.disconnect();}
    }

    /** Probe only public HTTP media; validate every redirect before opening it. */
    private HttpURLConnection openStreamProbe(JSONObject stream) throws Exception {
        String address=stream.optString("url","").trim();
        if(address.length()>8192)throw new java.io.IOException("Stream URL too long");
        java.net.URL current=new java.net.URL(address);
        java.net.URL original=current;
        JSONObject hints=stream.optJSONObject("behaviorHints"),proxy=hints==null?null:hints.optJSONObject("proxyHeaders"),request=proxy==null?null:proxy.optJSONObject("request");
        for(int hop=0;hop<=5;hop++){
            NuvioNetworkGuard.validate(current);
            HttpURLConnection connection=Warp.connect(current.toString(),Warp.proxyFor(current.getHost()),3500,3500);
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(3500);connection.setReadTimeout(3500);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 StreamHub/1.0");
            connection.setRequestProperty("Accept","*/*");
            connection.setRequestProperty("Range","bytes=0-4095");
            boolean same=current.getProtocol().equalsIgnoreCase(original.getProtocol())
                && current.getHost().equalsIgnoreCase(original.getHost())
                && (current.getPort()<0?current.getDefaultPort():current.getPort())==(original.getPort()<0?original.getDefaultPort():original.getPort());
            if(request!=null){java.util.Iterator<String> keys=request.keys();while(keys.hasNext()){
                String key=keys.next(),value=request.optString(key,""),lower=key.toLowerCase(java.util.Locale.ROOT);
                if(key.isEmpty()||value.isEmpty()||lower.equals("host")||lower.equals("connection")
                    ||lower.equals("content-length")||lower.equals("proxy-authorization"))continue;
                boolean safe=lower.equals("user-agent")||lower.equals("accept")||lower.equals("accept-language");
                if(same||safe)connection.setRequestProperty(key,value);
            }}
            int status;
            try{status=connection.getResponseCode();}catch(Exception error){connection.disconnect();throw error;}
            if(status==301||status==302||status==303||status==307||status==308){
                String location=connection.getHeaderField("Location");connection.disconnect();
                if(location==null||location.trim().isEmpty()||hop==5)throw new java.io.IOException("Invalid or excessive stream redirect");
                java.net.URL next=new java.net.URL(current,location);
                if("https".equalsIgnoreCase(current.getProtocol())&&!"https".equalsIgnoreCase(next.getProtocol()))
                    throw new SecurityException("Stream redirect from HTTPS to HTTP is blocked");
                current=next;continue;
            }
            return connection;
        }
        throw new java.io.IOException("Too many stream redirects");
    }

    int streamPriority(JSONObject stream) {
        String url = stream.optString("url", "").trim();
        if (!url.isEmpty() && !url.startsWith("magnet:")) return 0;
        if (!stream.optString("externalUrl", "").trim().isEmpty()
                || !stream.optString("ytId", "").trim().isEmpty()) return 1;
        if (!stream.optString("infoHash", "").trim().isEmpty()) return 2;
        return 3;
    }

    /** Starts the in-process libtorrent engine and hands its loopback HTTP Range URL to Media3. */
    void playTorrent(String hash,String fileIndex,String title,JSONArray trackers){
        if(hash==null||!hash.matches("(?i)[0-9a-f]{40}")){
            toast("InfoHash torrent tidak valid.");return;
        }
        int selected=-1;
        try{selected=Integer.parseInt(fileIndex);}catch(Exception ignored){}
        final int index=selected;
        final JSONArray sources=trackers;
        loading("Mencari peer torrent dan mengambil metadata...");
        final String[] stages = new String[]{
            "Mencari peer melalui tracker dan DHT...",
            "Mengambil metadata torrent dari peer...",
            "Memeriksa daftar file dan menyiapkan penyimpanan...",
            "Menghubungkan torrent ke mesin pemutar...",
            "Masih menunggu peer. Torrent tanpa peer aktif tidak dapat diputar."
        };
        final int[] stage = {0};
        torrentProgressRunnable = new Runnable() {
            @Override public void run() {
                if (isFinishing()) return;
                if (list != null && list.getChildCount() > 1 && list.getChildAt(1) instanceof TextView) {
                    ((TextView) list.getChildAt(1)).setText(stages[Math.min(stage[0], stages.length - 1)]);
                }
                stage[0]++;
                torrentProgressHandler.postDelayed(this, 8000L);
            }
        };
        torrentProgressHandler.postDelayed(torrentProgressRunnable, 8000L);
        App.io.execute(()->{
            String error=null, streamUrl=null;
            try{
                streamUrl=TorrentEngine.startStream(getApplicationContext(),hash,index,sources);
            }catch(Throwable e){
                error=e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();
            }
            final String failure=error, target=streamUrl;
            runOnUiThread(()->{
                if (torrentProgressRunnable != null) {
                    torrentProgressHandler.removeCallbacks(torrentProgressRunnable);
                    torrentProgressRunnable = null;
                }
                if(isFinishing())return;
                if(failure!=null){
                    toast("Torrent gagal dimulai: "+failure);
                    load();
                    return;
                }
                startActivity(PlayerActivity.open(this,target,false,
                    new java.util.HashMap<String,String>(),new java.util.ArrayList<String>(),title));
            });
        });
    }

    private void openExternal(String url) {
        try {
            android.content.Intent intent = new android.content.Intent(
                android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse(url)
            );
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this, "Tidak dapat membuka tautan: " + e.getMessage(),
                Toast.LENGTH_LONG).show();
        }
    }

}