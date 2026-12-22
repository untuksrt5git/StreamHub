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
import android.widget.Spinner;
import android.widget.ArrayAdapter;
import android.widget.Switch;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;

/** Separate Nuvio repository and local-scraper management screen. */
public final class NuvioActivity extends Activity {
    private final int BG=0xFF08111F,CARD=0xFF111E31,TEXT=0xFFF2F7FF,MUTED=0xFF9AAAC0,ACCENT=0xFF42C77A;
    private LinearLayout list;
    private EditText filter;
    private boolean busy=false;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);getWindow().setNavigationBarColor(BG);
        ScrollView scroll=new ScrollView(this);scroll.setBackgroundColor(BG);
        list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);
        int pad=dp(14);list.setPadding(pad,pad,pad,pad);scroll.addView(list);setContentView(scroll);
        NuvioRepos.ensureDefault(this);render();
    }
    private int dp(float v){return Math.round(v*getResources().getDisplayMetrics().density);}
    private TextView text(String s,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(size);t.setTextColor(color);
        if(bold)t.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD);
        t.setPadding(dp(12),dp(10),dp(12),dp(10));return t;
    }
    private void header(String s){list.addView(text(s,21,TEXT,true));}
    private void action(String s,Runnable r){
        TextView t=text(s,14,Color.WHITE,true);t.setGravity(Gravity.CENTER);t.setBackgroundColor(0xFF18553B);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.bottomMargin=dp(8);list.addView(t,p);
        t.setFocusable(true);t.setOnClickListener(v->r.run());
    }
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private void render(){
        list.removeAllViews();header("NUVIO · LOCAL SCRAPERS");
        list.addView(text("Repository dan plugin Nuvio disimpan terpisah dari Stremio. Banyak repository dapat ditambahkan; format manifest scrapers/providers didukung.",13,MUTED,false));
        list.addView(text("AUDIT TANPA KREDENSIAL MANUAL: XPass (All-in-One) dan YFlix (Yoru) tidak meminta API key atau login pengguna. ShowBox, MovieBox, dan provider torrent dinonaktifkan otomatis karena memerlukan token, API key, atau debrid. Provider lain dapat memakai fallback key bawaan atau layanan eksternal; statusnya tidak disamakan dengan benar-benar keyless.",12,0xFFB7D8C5,false));
        filter=new EditText(this);filter.setSingleLine(true);filter.setTextColor(TEXT);filter.setHintTextColor(MUTED);
        filter.setHint("Filter nama scraper");list.addView(filter,new LinearLayout.LayoutParams(-1,-2));
        filter.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int st,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){renderProviders(s.toString());}
            public void afterTextChanged(android.text.Editable e){}
        });
        action("↻ SINKRONKAN REPOSITORY",this::sync);
        action("+ TAMBAH REPOSITORY",this::addRepository);
        list.addView(text("REPOSITORY TERPASANG",14,ACCENT,true));
        for(NuvioRepos.Repository r:NuvioRepos.repositories())
            list.addView(text(r.name+" · "+r.providerCount+" scraper\n"+r.manifestUrl,11,MUTED,false));
        list.addView(text("DAFTAR SCRAPER",14,ACCENT,true));
        renderProviders("");
        list.addView(text("CARA MENGGUNAKAN",14,ACCENT,true));
        list.addView(text("Buka tab Add-ons lalu pilih Nuvio · Katalog & Streaming untuk menjelajah film/serial, kategori, dan pencarian tanpa bergantung pada katalog StreamHub. Pilih judul lalu jalankan Cari sumber Nuvio pada halaman detail. Aktifkan scraper yang ingin dipakai di daftar ini; maksimal 12 scraper dijalankan per kelompok secara berurutan agar perangkat tidak macet. XPass dan YFlix yang sudah diaudit tanpa key/login dicoba lebih dahulu. Jika kelompok selesai tanpa link, tekan Lanjutkan untuk mencoba kelompok berikutnya; pencarian tidak berjalan otomatis tanpa batas. Link HTTP/HTTPS yang ditemukan diteruskan ke StreamHub Player. Runtime mendukung fetch HTTP terbatas, Promise, parser HTML dasar, dan getStreams() menuju StreamHub Player. Plugin yang memerlukan Node.js, modul khusus, browser challenge, atau server pendamping mungkin belum kompatibel. Hasil P2P/magnet tidak ditampilkan sebagai link langsung.",12,MUTED,false));
        list.addView(text("KEAMANAN",14,ACCENT,true));
        list.addView(text("Kode scraper pihak ketiga dijalankan dalam konteks JavaScript terpisah dengan akses native dibatasi pada permintaan HTTP dan pengembalian hasil. Tambahkan repository hanya dari sumber yang dipercaya.",12,MUTED,false));
    }
    private void renderProviders(String query){
        // Remove only provider rows; keep the repository controls and compatibility note.
        int start=-1;
        for(int i=0;i<list.getChildCount();i++){
            View v=list.getChildAt(i);
            if(v instanceof TextView && "DAFTAR SCRAPER".contentEquals(((TextView)v).getText())){start=i+1;break;}
        }
        if(start<0)return;
        while(list.getChildCount()>start){
            View v=list.getChildAt(start);
            if(v instanceof TextView && "CARA MENGGUNAKAN".contentEquals(((TextView)v).getText()))break;
            list.removeViewAt(start);
        }
        String q=query==null?"":query.trim().toLowerCase(java.util.Locale.ROOT);
        List<NuvioRepos.Provider> providers=NuvioRepos.providers();
        int shown=0;
        for(NuvioRepos.Provider p:providers){
            String hint=p.setupHint==null?"":p.setupHint;
            if(!q.isEmpty()&&!p.name.toLowerCase(java.util.Locale.ROOT).contains(q)&&!p.description.toLowerCase(java.util.Locale.ROOT).contains(q)&&!hint.toLowerCase(java.util.Locale.ROOT).contains(q))continue;
            String types=p.types.length==0?"":android.text.TextUtils.join(", ",p.types);
            boolean keyless="xpass".equalsIgnoreCase(p.id)||"yflix".equalsIgnoreCase(p.id);
            String status=p.requiresSetup?"⚠ "+(hint.isEmpty()?"Memerlukan konfigurasi tambahan":hint):(keyless?"✓ Tidak meminta API key/login pengguna":"");
            LinearLayout rowBox=new LinearLayout(this);
            rowBox.setOrientation(LinearLayout.HORIZONTAL);
            rowBox.setBackgroundColor(CARD);
            TextView row=text((p.enabled?"● ":"○ ")+p.name+"  ·  v"+p.version+"\n"+p.description+"\n"+types+" · "+p.repository+(status.isEmpty()?"":"\n"+status),12,p.enabled?0xFF8DE0B0:MUTED,false);
            row.setFocusable(true);
            row.setOnClickListener(v->{
                if(p.requiresSetup){toast(p.setupHint==null||p.setupHint.isEmpty()?"Provider ini memerlukan kredensial tambahan dan tidak diaktifkan.":p.setupHint);return;}
                NuvioRepos.setEnabled(p.id,findRepositoryUrl(p),!p.enabled);
                toast(p.name+(p.enabled?" dinonaktifkan":" diaktifkan"));
                render();
            });
            rowBox.addView(row,new LinearLayout.LayoutParams(0,-2,1f));
            if(p.hasSettings){
                TextView settingsButton=text("⚙",18,ACCENT,true);
                settingsButton.setGravity(Gravity.CENTER);
                settingsButton.setBackgroundColor(0xFF1A2B40);
                settingsButton.setContentDescription("Pengaturan "+p.name);
                settingsButton.setOnClickListener(v->openProviderSettings(p));
                rowBox.addView(settingsButton,new LinearLayout.LayoutParams(dp(52),-1));
            }
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(6);list.addView(rowBox,start++,lp);shown++;
        }
        if(shown==0)list.addView(text(providers.isEmpty()?"Belum ada scraper. Tekan Sinkronkan Repository.":"Tidak ada scraper yang cocok.",12,MUTED,false));
    }
    private void openProviderSettings(NuvioRepos.Provider provider){
        if(provider==null||!provider.hasSettings){toast("Provider ini tidak menyediakan pengaturan.");return;}
        toast("Memuat pengaturan "+provider.name+"…");
        NuvioRuntime.loadSettings(this,provider,(layout,error)->{
            if(isFinishing())return;
            if(error!=null&&!error.trim().isEmpty()){
                toast("Pengaturan gagal dimuat: "+error);
                return;
            }
            if(layout==null||layout.length()==0){
                toast("Provider menandai hasSettings, tetapi tidak menyediakan fungsi onSettings() atau tidak memiliki pengaturan yang dapat ditampilkan.");
                return;
            }
            showProviderSettings(provider,layout);
        });
    }

    private void showProviderSettings(NuvioRepos.Provider provider,JSONArray layout){
        LinearLayout fields=new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(16),dp(8),dp(16),dp(8));
        Map<String,View> controls=new HashMap<>();
        Map<String,JSONObject> definitions=new HashMap<>();
        for(int i=0;i<layout.length();i++){
            JSONObject field=layout.optJSONObject(i);if(field==null)continue;
            String type=field.optString("type","info");
            String key=field.optString("key","").trim();
            String label=field.optString("label","");
            String description=field.optString("description","");
            if("header".equals(type)||"info".equals(type)){
                TextView heading=text(label,"header".equals(type)?15:12,"header".equals(type)?ACCENT:MUTED,"header".equals(type));
                fields.addView(heading);
                continue;
            }
            if(key.isEmpty()||key.length()>96)continue;
            definitions.put(key,field);
            Object current=provider.settings==null?null:provider.settings.opt(key);
            if(current==null||current==JSONObject.NULL)current=field.opt("defaultValue");
            TextView labelView=text(label,13,TEXT,true);
            fields.addView(labelView);
            if("text".equals(type)){
                EditText input=new EditText(this);
                input.setSingleLine(true);
                input.setTextColor(TEXT);
                input.setHintTextColor(MUTED);
                input.setHint(field.optString("placeholder",""));
                input.setText(current==null||current==JSONObject.NULL?"":String.valueOf(current));
                if(field.optBoolean("isPassword",false))
                    input.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
                fields.addView(input);
                controls.put(key,input);
            }else if("select".equals(type)){
                JSONArray options=field.optJSONArray("options");
                List<String> labels=new ArrayList<>();
                int selected=0;
                String currentValue=current==null?"":String.valueOf(current);
                if(options!=null)for(int j=0;j<options.length();j++){
                    JSONObject option=options.optJSONObject(j);if(option==null)continue;
                    String optionLabel=option.optString("label",option.optString("value",""));
                    String optionValue=option.optString("value","");
                    labels.add(optionLabel);
                    if(optionValue.equals(currentValue))selected=labels.size()-1;
                }
                Spinner spinner=new Spinner(this);
                ArrayAdapter<String> adapter=new ArrayAdapter<>(this,android.R.layout.simple_spinner_item,labels);
                adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
                spinner.setAdapter(adapter);
                if(!labels.isEmpty())spinner.setSelection(selected);
                fields.addView(spinner);
                controls.put(key,spinner);
            }else if("toggle".equals(type)){
                Switch toggle=new Switch(this);
                boolean checked=current instanceof Boolean?(Boolean)current:field.optBoolean("defaultValue",false);
                toggle.setChecked(checked);
                fields.addView(toggle);
                controls.put(key,toggle);
            }else{
                continue;
            }
            if(!description.isEmpty())fields.addView(text(description,11,MUTED,false));
        }
        ScrollView scroll=new ScrollView(this);scroll.addView(fields);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(provider.name+" · Pengaturan")
                .setView(scroll).setNegativeButton("Batal",null)
                .setPositiveButton("Simpan",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            JSONObject saved;
            try{
                saved=provider.settings==null?new JSONObject():new JSONObject(provider.settings.toString());
                for(Map.Entry<String,View> entry:controls.entrySet()){
                    String key=entry.getKey();View control=entry.getValue();JSONObject field=definitions.get(key);
                    if(control instanceof EditText)saved.put(key,((EditText)control).getText().toString());
                    else if(control instanceof Switch)saved.put(key,((Switch)control).isChecked());
                    else if(control instanceof Spinner){
                        Spinner spinner=(Spinner)control;
                        JSONArray options=field.optJSONArray("options");
                        int position=spinner.getSelectedItemPosition();
                        if(options!=null&&position>=0&&position<options.length()){
                            JSONObject selected=options.optJSONObject(position);
                            if(selected!=null)saved.put(key,selected.opt("value"));
                        }
                    }
                }
                NuvioRepos.saveProviderSettings(provider.id,findRepositoryUrl(provider),saved);
                toast("Pengaturan "+provider.name+" disimpan.");
                dialog.dismiss();
            }catch(Exception e){toast("Gagal menyimpan pengaturan: "+e.getMessage());}
        }));
        dialog.show();
    }

    private String findRepositoryUrl(NuvioRepos.Provider p){
        if(p!=null && p.repositoryUrl!=null && !p.repositoryUrl.isEmpty())return p.repositoryUrl;
        for(NuvioRepos.Repository r:NuvioRepos.repositories())if(r.name.equals(p.repository))return r.manifestUrl;
        return NuvioRepos.DEFAULT_MANIFEST;
    }
    private void sync(){
        if(busy)return;busy=true;toast("Mengunduh manifest repository...");
        App.io.execute(()->{
            String result=NuvioRepos.syncAll();
            runOnUiThread(()->{busy=false;if(isFinishing())return;toast(result);render();});
        });
    }
    private void addRepository(){
        EditText input=new EditText(this);input.setSingleLine(true);input.setTextColor(TEXT);
        input.setText(NuvioRepos.DEFAULT_MANIFEST);input.setHint("URL manifest.json Nuvio");
        new AlertDialog.Builder(this).setTitle("Tambah Nuvio Repository").setView(input)
            .setNegativeButton("Batal",null).setPositiveButton("Tambah",(d,w)->{
                String url=input.getText().toString().trim();if(url.isEmpty())return;
                toast("Memeriksa repository...");
                App.io.execute(()->{
                    String error=NuvioRepos.addRepository(url);
                    runOnUiThread(()->{if(isFinishing())return;if(error!=null)toast("Gagal: "+error);else{toast("Repository ditambahkan");sync();}});
                });
            }).show();
    }
}
