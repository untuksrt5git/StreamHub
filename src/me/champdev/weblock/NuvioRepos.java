package me.champdev.weblock;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Isolated repository and scraper registry for Nuvio-style local scraper manifests. */
final class NuvioRepos {
    static final String DEFAULT_MANIFEST = "https://raw.githubusercontent.com/NuvioPlugin/All-in-One-Nuvio/refs/heads/main/manifest.json";
    static final String YORU_MANIFEST = "https://raw.githubusercontent.com/yoruix/nuvio-providers/refs/heads/main/manifest.json";
    static final String DIRECT_STREAMS_MANIFEST = "https://raw.githubusercontent.com/phuanh004/direct-streams-providers/refs/heads/main/manifest.json";
    static final String COMMUNITY_SCRAPERS_MANIFEST = "https://raw.githubusercontent.com/b0dr7/nuvio-scrapers/refs/heads/main/manifest.json";
    static final String KASSRA_PROVIDERS_MANIFEST = "https://raw.githubusercontent.com/ahmedelkassrawy/nuvio-providers/refs/heads/main/manifest.json";
    private static final String PREF_REPOS = "nuvio_repositories_v1";
    private static final String PREF_PROVIDERS = "nuvio_providers_v1";
    private static final String PREF_PROVIDER_SETTINGS = "nuvio_provider_settings_v1";
    private static final int MAX_BYTES = 1024 * 1024;
    private static final int MAX_REPOSITORIES = 20;
    private static final int MAX_PROVIDERS_PER_REPOSITORY = 300;
    private static final int MAX_TOTAL_PROVIDERS = 1000;
    private static final int MAX_PROVIDER_RECORD_BYTES = 16 * 1024;

    static final class Repository {
        String name, manifestUrl;
        int providerCount;
    }
    static final class Provider {
        String id, name, description, version, author, filename, scriptUrl, repository, repositoryUrl;
        String idType;
        boolean enabled, requiresSetup, hasSettings;
        String setupHint;
        JSONObject settings;
        String[] types;
    }
    private NuvioRepos() {}

    static void ensureDefault(Context c) {
        JSONArray repos = readArray(PREF_REPOS);
        boolean hasDefault = false, hasYoru = false, hasDirectStreams = false, hasCommunityScrapers = false, hasKassraProviders = false;
        for (int i=0;i<repos.length();i++) {
            JSONObject o=repos.optJSONObject(i);
            if(o==null)continue;
            String url=o.optString("manifestUrl","");
            if(DEFAULT_MANIFEST.equals(url))hasDefault=true;
            if(YORU_MANIFEST.equals(url))hasYoru=true;
            if(DIRECT_STREAMS_MANIFEST.equals(url))hasDirectStreams=true;
            if(COMMUNITY_SCRAPERS_MANIFEST.equals(url))hasCommunityScrapers=true;
            if(KASSRA_PROVIDERS_MANIFEST.equals(url))hasKassraProviders=true;
        }
        boolean changed=false;
        try {
            if(!hasDefault){
                JSONObject o=new JSONObject();
                o.put("name","All-in-One-Nuvio");
                o.put("manifestUrl",DEFAULT_MANIFEST);
                repos.put(o);
                changed=true;
            }
            if(!hasYoru){
                JSONObject o=new JSONObject();
                o.put("name","Yoru Nuvio Providers · YFlix");
                o.put("manifestUrl",YORU_MANIFEST);
                repos.put(o);
                changed=true;
            }
            if(!hasDirectStreams){
                JSONObject o=new JSONObject();
                o.put("name","Direct Streams Providers (opsional)");
                o.put("manifestUrl",DIRECT_STREAMS_MANIFEST);
                repos.put(o);
                changed=true;
            }
            if(!hasCommunityScrapers){
                JSONObject o=new JSONObject();
                o.put("name","Community Scrapers (opsional)");
                o.put("manifestUrl",COMMUNITY_SCRAPERS_MANIFEST);
                repos.put(o);
                changed=true;
            }
            if(!hasKassraProviders){
                JSONObject o=new JSONObject();
                o.put("name","Kassra VOD Providers (eksperimental)");
                o.put("manifestUrl",KASSRA_PROVIDERS_MANIFEST);
                repos.put(o);
                changed=true;
            }
            if(changed)App.prefs.edit().putString(PREF_REPOS,repos.toString()).commit();
        } catch(Exception ignored) {}
    }

    static List<Repository> repositories() {
        List<Repository> out=new ArrayList<>();
        JSONArray a=readArray(PREF_REPOS);
        for(int i=0;i<a.length();i++){
            JSONObject o=a.optJSONObject(i); if(o==null)continue;
            Repository r=new Repository();
            r.name=o.optString("name","Nuvio Repository");
            r.manifestUrl=o.optString("manifestUrl","");
            r.providerCount=o.optInt("providerCount",0);
            if(!r.manifestUrl.isEmpty())out.add(r);
        }
        return out;
    }

    static String addRepository(String address) {
        try {
            URL u=new URL(address);
            if(!"https".equalsIgnoreCase(u.getProtocol()) && !"http".equalsIgnoreCase(u.getProtocol()))
                return "URL repository harus HTTP atau HTTPS.";
            JSONArray existingRepos = readArray(PREF_REPOS);
            boolean alreadyAdded = false;
            for (int i = 0; i < existingRepos.length(); i++) {
                JSONObject existing = existingRepos.optJSONObject(i);
                if (existing != null && address.equalsIgnoreCase(existing.optString("manifestUrl", ""))) {
                    alreadyAdded = true;
                    break;
                }
            }
            if (!alreadyAdded && existingRepos.length() >= MAX_REPOSITORIES)
                return "Maksimal " + MAX_REPOSITORIES + " repository Nuvio.";
            JSONObject manifest=fetchManifest(address);
            String name=manifestName(manifest,address);
            if(name.isEmpty())return "Manifest Nuvio tidak memiliki nama repository.";
            JSONArray repos=readArray(PREF_REPOS), next=new JSONArray();
            boolean replaced=false;
            for(int i=0;i<repos.length();i++){
                JSONObject old=repos.optJSONObject(i); if(old==null)continue;
                if(address.equalsIgnoreCase(old.optString("manifestUrl"))){
                    JSONObject n=new JSONObject(old.toString());n.put("name",name);next.put(n);replaced=true;
                }else next.put(old);
            }
            if(!replaced){JSONObject n=new JSONObject();n.put("name",name);n.put("manifestUrl",address);next.put(n);}
            App.prefs.edit().putString(PREF_REPOS,next.toString()).commit();
            return null;
        }catch(Exception e){return message(e);}
    }

    static String syncAll() {
        ensureDefault(App.app);
        List<Repository> repos=repositories();
        int total=0, successful=0;
        List<String> errors=new ArrayList<>();
        for(Repository repo:repos){
            try{
                JSONObject manifest=fetchManifest(repo.manifestUrl);
                JSONArray scrapers=manifestProviders(manifest);
                if(scrapers==null)throw new Exception("Manifest tidak memiliki daftar scrapers/providers yang dikenali.");
                JSONArray current=readArray(PREF_PROVIDERS), next=new JSONArray();
                int retained = 0;
                for (int k = 0; k < current.length(); k++) {
                    JSONObject old = current.optJSONObject(k);
                    if (old != null && !repo.manifestUrl.equals(old.optString("repositoryUrl"))) retained++;
                }
                int importLimit = Math.min(MAX_PROVIDERS_PER_REPOSITORY,
                    Math.max(0, MAX_TOTAL_PROVIDERS - retained));
                if (importLimit == 0 && scrapers.length() > 0)
                    throw new Exception("Batas total provider tercapai; provider repository yang sudah tersimpan dipertahankan.");
                int imported=0;
                for(int i=0;i<scrapers.length() && imported<importLimit;i++){
                    JSONObject raw=scrapers.optJSONObject(i);if(raw==null)continue;
                    if (raw.toString().length() > MAX_PROVIDER_RECORD_BYTES) continue;
                    String filename=scriptPath(raw);
                    String id=providerId(raw,filename);
                    if(id.isEmpty()||filename.isEmpty())continue;
                    boolean requiresSetup=requiresManualSetup(raw,id);
                    boolean enabled=raw.optBoolean("enabled",true) && !requiresSetup;
                    // Preserve the user's explicit toggle for this provider in this repository.
                    for(int k=0;k<current.length();k++){
                        JSONObject old=current.optJSONObject(k);
                        if(old!=null && id.equals(old.optString("id")) && repo.manifestUrl.equals(old.optString("repositoryUrl"))){
                            if(!requiresSetup)enabled=old.optBoolean("enabled",enabled);break;
                        }
                    }
                    JSONObject item=new JSONObject(raw.toString());
                    item.put("id",id);
                    item.put("filename",filename);
                    item.put("enabled",enabled);
                    item.put("requiresSetup",requiresSetup);
                    item.put("setupHint",setupHint(raw,id));
                    item.put("repositoryUrl",repo.manifestUrl);
                    item.put("repositoryName",manifestName(manifest,repo.manifestUrl));
                    item.put("scriptUrl",resolveScript(repo.manifestUrl,filename));
                    next.put(item); imported++;
                }
                // Keep providers from other repositories; each repository is refreshed independently.
                for(int k=0;k<current.length();k++){
                    JSONObject old=current.optJSONObject(k);
                    if(old==null||!repo.manifestUrl.equals(old.optString("repositoryUrl")))next.put(old);
                }
                App.prefs.edit().putString(PREF_PROVIDERS,next.toString()).commit();
                updateRepoCount(repo.manifestUrl, imported, manifestName(manifest,repo.manifestUrl));
                total+=imported; successful++;
            }catch(Exception e){
                errors.add(repo.name+": "+message(e));
            }
        }
        String summary="Sinkronisasi selesai. "+successful+"/"+repos.size()+" repository berhasil; "+total+" provider terdaftar.";
        if(!errors.isEmpty())summary+=" Repository yang gagal: "+android.text.TextUtils.join(" | ",errors);
        return summary;
    }

    private static JSONArray manifestProviders(JSONObject manifest) throws Exception {
        JSONArray out=new JSONArray();
        List<String> seen=new ArrayList<>();
        String[] keys={"scrapers","providers","plugins","extensions"};
        // Some repositories publish both "scrapers" and "providers" and the arrays are not identical.
        // Merge every supported array instead of silently dropping entries from the second one.
        for(String key:keys){
            JSONArray array=manifest.optJSONArray(key);
            if(array==null)continue;
            for(int i=0;i<array.length();i++){
                JSONObject item=array.optJSONObject(i);
                if(item==null)continue;
                String id=item.optString("id","").trim();
                String path=scriptPath(item);
                String fingerprint=id+"|"+path;
                if(!seen.contains(fingerprint)){seen.add(fingerprint);out.put(item);}
            }
        }
        // Also accept map-shaped provider registries keyed by provider ID.
        for(String key:keys){
            JSONObject map=manifest.optJSONObject(key);
            if(map==null)continue;
            Iterator<String> names=map.keys();
            while(names.hasNext()){
                String id=names.next();
                JSONObject original=map.optJSONObject(id);
                if(original==null)continue;
                JSONObject item=new JSONObject(original.toString());
                if(item.optString("id","").trim().isEmpty())item.put("id",id);
                String path=scriptPath(item);
                String fingerprint=item.optString("id","")+"|"+path;
                if(!seen.contains(fingerprint)){seen.add(fingerprint);out.put(item);}
            }
        }
        return out.length()==0?null:out;
    }

    private static String scriptPath(JSONObject raw) {
        String[] keys={"filename","file","scriptUrl","script","src","path","entrypoint","url"};
        for(String key:keys){
            String value=raw.optString(key,"").trim();
            if(!value.isEmpty()&&!value.equals("null"))return value;
        }
        return "";
    }

    private static String providerId(JSONObject raw,String filename) {
        String[] keys={"id","internalName","name","title","displayName"};
        for(String key:keys){
            String value=raw.optString(key,"").trim();
            if(!value.isEmpty()&&!value.equals("null"))return value;
        }
        if(filename!=null&&!filename.isEmpty()){
            String name=filename.substring(filename.lastIndexOf('/')+1);
            int query=name.indexOf('?');if(query>=0)name=name.substring(0,query);
            int dot=name.lastIndexOf('.');if(dot>0)name=name.substring(0,dot);
            return name;
        }
        return "";
    }

    private static String manifestName(JSONObject manifest,String address) {
        String[] keys={"name","title","repository","repoName","id"};
        for(String key:keys){
            String value=manifest.optString(key,"").trim();
            if(!value.isEmpty()&&!value.equals("null"))return value;
        }
        try{return new URL(address).getHost();}catch(Exception ignored){return "Nuvio Repository";}
    }

    private static boolean requiresManualSetup(JSONObject raw,String id) {
        if(raw.optBoolean("requiresLogin",false)||raw.optBoolean("loginRequired",false)
                ||raw.optBoolean("requiresAuth",false)||raw.optBoolean("requiresApiKey",false)
                ||raw.optBoolean("requiresToken",false)||raw.optBoolean("requiresSetup",false))return true;
        String key=(id+" "+raw.optString("name","")+" "+raw.optString("title","")).toLowerCase(java.util.Locale.ROOT);
        if (key.contains("showbox") || key.contains("moviebox") || key.contains("torrent")
                || key.contains("debrid") || key.contains("torbox") || key.contains("premiumize")) return true;
        // A provider with an onSettings() UI can collect ordinary required fields itself.
        // Keep the conservative manual-setup gate only when no settings UI is declared.
        boolean hasSettingsUi=raw.optBoolean("hasSettings",false);
        JSONArray required=raw.optJSONArray("requiredSettings");
        if(!hasSettingsUi&&required!=null&&required.length()>0)return true;
        JSONArray settingsList=raw.optJSONArray("settings");
        if(!hasSettingsUi&&settingsList!=null){
            for(int i=0;i<settingsList.length();i++){
                JSONObject setting=settingsList.optJSONObject(i);
                if(setting!=null&&(setting.optBoolean("required",false)||setting.optBoolean("requiresUserInput",false)))return true;
            }
        }
        JSONObject settings=raw.optJSONObject("settings");
        if(!hasSettingsUi&&settings!=null){
            Iterator<String> keys=settings.keys();
            while(keys.hasNext()){
                JSONObject setting=settings.optJSONObject(keys.next());
                if(setting!=null&&(setting.optBoolean("required",false)||setting.optBoolean("requiresUserInput",false)))return true;
            }
        }
        return false;
    }

    private static String setupHint(JSONObject raw,String id) {
        String hint=raw.optString("setupHint","").trim();
        if(!hint.isEmpty())return hint;
        String key=id.toLowerCase(java.util.Locale.ROOT);
        if (key.contains("showbox")) return "Memerlukan token akun/layanan.";
        if (key.contains("moviebox")) return "Memerlukan konfigurasi/token layanan; aktifkan setelah pengaturan selesai.";
        if (key.contains("torrent") || key.contains("debrid") || key.contains("torbox") || key.contains("premiumize"))
            return "Provider torrent/debrid; memerlukan layanan debrid atau kredensial terkait untuk pemutaran.";
        if(requiresManualSetup(raw,id))return "Memerlukan pengaturan, token, atau kredensial tambahan.";
        return "";
    }

    static List<Provider> providers() {
        List<Provider> out=new ArrayList<>();
        JSONArray a=readArray(PREF_PROVIDERS);
        for(int i=0;i<a.length();i++){
            JSONObject o=a.optJSONObject(i);if(o==null)continue;
            Provider p=new Provider();
            p.id=o.optString("id","");p.idType=o.optString("idType",o.optString("contentIdType",o.optString("idField",""))).trim().toLowerCase(java.util.Locale.ROOT);p.name=o.optString("name",o.optString("title",o.optString("displayName",p.id)));
            p.description=o.optString("description",o.optString("desc",""));
            p.version=o.optString("version","");
            p.author=o.optString("author","");
            p.filename=o.optString("filename","");
            p.scriptUrl=o.optString("scriptUrl","");
            p.repository=o.optString("repositoryName","Nuvio Repository");
            p.repositoryUrl=o.optString("repositoryUrl","");
            p.enabled=o.optBoolean("enabled",true);
            p.requiresSetup=o.optBoolean("requiresSetup",false);
            p.setupHint=o.optString("setupHint","");
            p.hasSettings=o.optBoolean("hasSettings",false);
            p.settings=providerSettings(o.opt("settings"));
            JSONObject saved=readProviderSettings(p.id,p.repositoryUrl);
            if(saved!=null){
                Iterator<String> savedKeys=saved.keys();
                while(savedKeys.hasNext()){
                    String key=savedKeys.next();
                    try{p.settings.put(key,saved.opt(key));}catch(Exception ignored){}
                }
            }
            JSONArray types=o.optJSONArray("supportedTypes");
            if(types==null)types=o.optJSONArray("types");
            if(types==null)types=o.optJSONArray("mediaTypes");
            p.types=new String[types==null?0:types.length()];
            for(int k=0;k<p.types.length;k++)p.types[k]=types.optString(k);
            out.add(p);
        }
        return out;
    }

    /** Build the Nuvio SCRAPER_SETTINGS object from manifest defaults and persisted overrides. */
    private static JSONObject providerSettings(Object raw) {
        JSONObject values = new JSONObject();
        try {
            if (raw instanceof JSONObject) {
                JSONObject source = (JSONObject) raw;
                Iterator<String> keys = source.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    Object value = source.opt(key);
                    if (value instanceof JSONObject) {
                        JSONObject field = (JSONObject) value;
                        if (field.has("value")) value = field.opt("value");
                        else if (field.has("defaultValue")) value = field.opt("defaultValue");
                        else if (field.has("default")) value = field.opt("default");
                    }
                    if (value != null && value != JSONObject.NULL) values.put(key, value);
                }
            } else if (raw instanceof JSONArray) {
                JSONArray fields = (JSONArray) raw;
                for (int i = 0; i < fields.length(); i++) {
                    JSONObject field = fields.optJSONObject(i);
                    if (field == null) continue;
                    String key = field.optString("key", field.optString("id", field.optString("name", ""))).trim();
                    if (key.isEmpty()) continue;
                    Object value = field.has("value") ? field.opt("value")
                            : field.has("defaultValue") ? field.opt("defaultValue") : field.opt("default");
                    if (value != null && value != JSONObject.NULL) values.put(key, value);
                }
            }
        } catch (Exception ignored) {}
        return values;
    }

    private static String providerSettingsKey(String id,String repositoryUrl) {
        return (repositoryUrl==null?"":repositoryUrl) + "\n" + (id==null?"":id);
    }

    private static JSONObject readProviderSettings(String id,String repositoryUrl) {
        try {
            JSONObject all=new JSONObject(App.prefs.getString(PREF_PROVIDER_SETTINGS,"{}"));
            JSONObject value=all.optJSONObject(providerSettingsKey(id,repositoryUrl));
            return value==null?null:new JSONObject(value.toString());
        } catch(Exception ignored) { return null; }
    }

    static void saveProviderSettings(String id,String repositoryUrl,JSONObject values) {
        if(id==null||id.trim().isEmpty()||repositoryUrl==null||repositoryUrl.trim().isEmpty()||values==null)return;
        try {
            JSONObject all=new JSONObject(App.prefs.getString(PREF_PROVIDER_SETTINGS,"{}"));
            all.put(providerSettingsKey(id,repositoryUrl),new JSONObject(values.toString()));
            App.prefs.edit().putString(PREF_PROVIDER_SETTINGS,all.toString()).apply();
        } catch(Exception ignored) {}
    }

    static void setEnabled(String id,String repositoryUrl,boolean enabled) {
        JSONArray a=readArray(PREF_PROVIDERS), next=new JSONArray();
        for(int i=0;i<a.length();i++){
            JSONObject o=a.optJSONObject(i);if(o==null)continue;
            if(id.equals(o.optString("id"))&&repositoryUrl.equals(o.optString("repositoryUrl")))
                try{o.put("enabled",enabled);}catch(Exception ignored){}
            next.put(o);
        }
        App.prefs.edit().putString(PREF_PROVIDERS,next.toString()).apply();
    }

    static JSONObject fetchManifest(String address) throws Exception {
        HttpURLConnection c=null;
        try{
            c=openSafeGetWithWarpFallback(new URL(address),"StreamHub/1.0 NuvioRepository","application/json");
            // openSafeGet has already connected to verify the final redirect response;
            // changing request headers/timeouts after that point throws on HttpURLConnection.
            int code=c.getResponseCode();
            if(code<200||code>=300)throw new Exception("HTTP "+code);
            long declared=c.getContentLengthLong();
            if(declared>MAX_BYTES)throw new Exception("Manifest melebihi 1 MB.");
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] b=new byte[8192];int n,total=0;
                while((n=in.read(b))!=-1){total+=n;if(total>MAX_BYTES)throw new Exception("Manifest melebihi 1 MB.");out.write(b,0,n);}
                String json=new String(out.toByteArray(),StandardCharsets.UTF_8);
                try{return new JSONObject(json);}
                catch(org.json.JSONException notObject){
                    JSONArray root=new JSONArray(json);
                    JSONObject wrapped=new JSONObject();
                    wrapped.put("name",new URL(address).getHost());
                    wrapped.put("scrapers",root);
                    return wrapped;
                }
            }
        }finally{if(c!=null)c.disconnect();}
    }

    private static String resolveScript(String manifestUrl,String filename) throws Exception {
        if(filename.matches("(?i)^https?://.+"))return filename;
        URL m=new URL(manifestUrl);
        return new URL(m,filename).toString();
    }

    /** Download one provider bundle with strict URL, timeout and size limits. */
    static String downloadScript(String address,int maxBytes) throws Exception {
        if (maxBytes <= 0 || maxBytes > 5 * 1024 * 1024) maxBytes = 5 * 1024 * 1024;
        URL u=new URL(address);
        if(!"http".equalsIgnoreCase(u.getProtocol()) && !"https".equalsIgnoreCase(u.getProtocol()))
            throw new Exception("URL scraper harus HTTP atau HTTPS.");
        HttpURLConnection c=null;
        try{
            c=openSafeGetWithWarpFallback(u,"StreamHub/1.0 NuvioPluginRuntime","application/javascript,text/javascript,*/*");
            int code=c.getResponseCode();
            if(code<200||code>=300)throw new Exception("HTTP "+code+" saat mengunduh scraper ("+u.getHost()+").");
            long declared=c.getContentLengthLong();
            if(declared>maxBytes)throw new Exception("File scraper melebihi batas ukuran.");
            try(InputStream in=c.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] b=new byte[8192];int n,total=0;
                while((n=in.read(b))!=-1){total+=n;if(total>maxBytes)throw new Exception("File scraper melebihi batas ukuran.");out.write(b,0,n);}
                return new String(out.toByteArray(),StandardCharsets.UTF_8);
            }
        }finally{if(c!=null)c.disconnect();}
    }

    private static HttpURLConnection openScriptConnection(URL u,java.net.Proxy proxy) throws Exception {
        return openSafeGet(u,proxy,"StreamHub/1.0 NuvioPluginRuntime","application/javascript,text/javascript,*/*");
    }

    /** Direct-first fetch with a route-aware WARP retry for DNS failures and HTTP 403 responses. */
    private static HttpURLConnection openSafeGetWithWarpFallback(URL start,String userAgent,String accept) throws Exception {
        java.net.Proxy warpProxy=Warp.providerProxyFor(start.getHost());
        HttpURLConnection connection=null;
        try {
            connection=openSafeGet(start,java.net.Proxy.NO_PROXY,userAgent,accept);
            if(connection.getResponseCode()==403 && warpProxy!=null
                    && warpProxy.type()!=java.net.Proxy.Type.DIRECT) {
                connection.disconnect();
                connection=null;
                NuvioNetworkGuard.validateForProxy(start,warpProxy);
                connection=openSafeGet(start,warpProxy,userAgent,accept);
            }
            return connection;
        } catch(Exception directFailure) {
            if(connection!=null)connection.disconnect();
            if(warpProxy==null || warpProxy.type()==java.net.Proxy.Type.DIRECT)throw directFailure;
            try {
                NuvioNetworkGuard.validateForProxy(start,warpProxy);
                return openSafeGet(start,warpProxy,userAgent,accept);
            } catch(Exception warpFailure) {
                warpFailure.addSuppressed(directFailure);
                throw warpFailure;
            }
        }
    }

    /** Follow only a small number of redirects, validating every destination before connecting. */
    private static HttpURLConnection openSafeGet(URL start,java.net.Proxy proxy,String userAgent,String accept) throws Exception {
        URL current=start;
        for(int hop=0;hop<=5;hop++){
            NuvioNetworkGuard.validateForProxy(current,proxy);
            HttpURLConnection c=(HttpURLConnection)current.openConnection(proxy);
            c.setConnectTimeout(7000);c.setReadTimeout(10000);c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent",userAgent);
            c.setRequestProperty("Accept",accept);
            int code=c.getResponseCode();
            if(code==301||code==302||code==303||code==307||code==308){
                String location=c.getHeaderField("Location");
                if(location==null||location.trim().isEmpty())return c;
                if(hop==5){c.disconnect();throw new java.io.IOException("Too many scraper redirects");}
                URL next=new URL(current,location);
                if ("https".equalsIgnoreCase(current.getProtocol())
                        && !"https".equalsIgnoreCase(next.getProtocol())) {
                    c.disconnect();
                    throw new SecurityException("Repository or scraper redirect from HTTPS to HTTP is blocked");
                }
                c.disconnect();
                current=next;
                continue;
            }
            return c;
        }
        throw new java.io.IOException("Too many scraper redirects");
    }
    private static void updateRepoCount(String url,int count,String name) {
        JSONArray a=readArray(PREF_REPOS),next=new JSONArray();
        for(int i=0;i<a.length();i++){
            JSONObject o=a.optJSONObject(i);if(o==null)continue;
            if(url.equals(o.optString("manifestUrl")))try{o.put("providerCount",count);o.put("name",name);}catch(Exception ignored){}
            next.put(o);
        }
        App.prefs.edit().putString(PREF_REPOS,next.toString()).apply();
    }
    private static JSONArray readArray(String key) {
        try{return new JSONArray(App.prefs.getString(key,"[]"));}catch(Exception e){return new JSONArray();}
    }
    private static String message(Exception e) {
        String m=e.getMessage();return m==null||m.trim().isEmpty()?e.getClass().getSimpleName():m;
    }
}
