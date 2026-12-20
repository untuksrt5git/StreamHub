package me.champdev.weblock;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Uses the user's Gemini Chat session in a dedicated WebView; no API key or scripted sign-in. */
public final class GeminiSubtitleActivity extends Activity {
    static final String EXTRA_INPUT = "subtitle_input_path";
    static final String EXTRA_OUTPUT = "subtitle_output_path";
    private static final int MAX_BYTES = 30 * 1024 * 1024;
    private static final int BATCH_SIZE = 24;
    private static final long ANSWER_TIMEOUT_MS = 150000L;
    private static final String DEFAULT_PROMPT =
        "Terjemahkan teks subtitle berikut ke Bahasa Indonesia yang alami dan ringkas. " +
        "Pertahankan makna, nama tokoh, istilah penting, dan gaya dialog. Jangan terjemahkan ID. " +
        "Kembalikan HANYA JSON array dengan struktur yang sama: setiap objek wajib memiliki id dan text. " +
        "Jumlah objek, urutan id, dan seluruh id harus identik dengan input. Jangan sertakan markdown atau penjelasan.";

    private WebView web;
    private EditText promptEditor;
    private TextView status;
    private ProgressBar progress;
    private Button startButton;
    private final List<Cue> cues = new ArrayList<>();
    private final List<String> translated = new ArrayList<>();
    private int batchAt;
    private boolean started, waiting, finished;
    private int invalidAttempts;
    private File inputFile;

    private static final class Cue {
        final String time;
        final String text;
        Cue(String time, String text) { this.time = time; this.text = text; }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        inputFile = new File(getIntent().getStringExtra(EXTRA_INPUT) == null ? "" : getIntent().getStringExtra(EXTRA_INPUT));
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(8), dp(12), dp(8));
        root.setBackgroundColor(Color.rgb(18, 20, 25));

        TextView heading = new TextView(this);
        heading.setText("Terjemahkan subtitle dengan Gemini");
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(18);
        root.addView(heading, new LinearLayout.LayoutParams(-1, -2));

        promptEditor = new EditText(this);
        promptEditor.setText(DEFAULT_PROMPT);
        promptEditor.setTextColor(Color.WHITE);
        promptEditor.setHintTextColor(0xffaaaaaa);
        promptEditor.setHint("Prompt terjemahan (bisa diedit)");
        promptEditor.setTextSize(14);
        promptEditor.setMinLines(3);
        promptEditor.setMaxLines(6);
        promptEditor.setGravity(android.view.Gravity.TOP);
        promptEditor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        root.addView(promptEditor, new LinearLayout.LayoutParams(-1, dp(126)));

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(android.view.Gravity.CENTER_VERTICAL);
        startButton = new Button(this);
        startButton.setText("Mulai terjemahkan otomatis");
        actions.addView(startButton, new LinearLayout.LayoutParams(0, -2, 1));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        actions.addView(progress, new LinearLayout.LayoutParams(dp(90), dp(5)));
        root.addView(actions);

        status = new TextView(this);
        status.setTextColor(0xffdddddd);
        status.setTextSize(13);
        status.setText("Periksa prompt, lalu mulai. Gemini akan dibuka di bawah.");
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));

        web = new WebView(this);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        web.addJavascriptInterface(new GeminiBridge(), "StreamHubGemini");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (url == null || !(url.startsWith("https://gemini.google.com/") || url.startsWith("https://accounts.google.com/"))) {
                    fail("Navigasi di luar Gemini dihentikan demi keamanan.");
                    return;
                }
                if (url.startsWith("https://accounts.google.com/")) {
                    fail("Gemini meminta login Google. Proses dihentikan tanpa mencoba login otomatis.");
                    return;
                }
                if (url.startsWith("https://gemini.google.com/")) {
                    view.evaluateJavascript(AUTOMATION_JS, null);
                    setStatus("Gemini terbuka. Menunggu kolom chat siap…");
                }
            }
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return !(url != null && (url.startsWith("https://gemini.google.com/") || url.startsWith("https://accounts.google.com/")));
            }
        });
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        startButton.setOnClickListener(v -> begin());
        try {
            if (!inputFile.isFile() || inputFile.length() <= 0 || inputFile.length() > MAX_BYTES)
                throw new IllegalArgumentException("File subtitle tidak ditemukan atau melebihi 30 MB.");
            String ext = inputFile.getName().toLowerCase(Locale.ROOT);
            if (!(ext.endsWith(".srt") || ext.endsWith(".vtt")))
                throw new IllegalArgumentException("Terjemahan otomatis saat ini menerima SRT dan VTT. ASS/SSA belum didukung.");
            String allowed = new File(getCacheDir(), "external-subs").getCanonicalPath() + File.separator;
            String allowedZ = new File(getCacheDir(), "zimubaba-subs").getCanonicalPath() + File.separator;
            String actual = inputFile.getCanonicalPath();
            if (!actual.startsWith(allowed) && !actual.startsWith(allowedZ))
                throw new IllegalArgumentException("Lokasi file subtitle tidak diizinkan.");
            parseSrt(inputFile);
            if (cues.isEmpty()) throw new IllegalArgumentException("Tidak ditemukan cue subtitle SRT/VTT yang valid.");
            translated.clear();
            for (int i = 0; i < cues.size(); i++) translated.add(null);
            progress.setMax(cues.size());
            progress.setProgress(0);
        } catch (Exception e) {
            fail(e.getMessage() == null ? "Subtitle tidak dapat dibaca." : e.getMessage());
            startButton.setEnabled(false);
        }
    }

    private int dp(float n) { return (int)(n * getResources().getDisplayMetrics().density + .5f); }

    private void begin() {
        if (started || finished || cues.isEmpty()) return;
        String prompt = promptEditor.getText().toString().trim();
        if (prompt.isEmpty()) { setStatus("Prompt tidak boleh kosong."); return; }
        started = true;
        startButton.setEnabled(false);
        promptEditor.setEnabled(false);
        progress.setVisibility(View.VISIBLE);
        setStatus("Membuka Chat Gemini…");
        web.loadUrl("https://gemini.google.com/app");
    }

    private void parseSrt(File file) throws Exception {
        StringBuilder all = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            char[] buf = new char[8192]; int n;
            while ((n = reader.read(buf)) != -1) all.append(buf, 0, n);
        }
        String raw = all.toString().replace("\ufeff", "").replace("\r\n", "\n").replace('\r', '\n');
        String[] blocks = raw.split("\n\\s*\n");
        Pattern time = Pattern.compile("(?m)^\\s*(\\d{2}:\\d{2}:\\d{2}[,.]\\d{3})\\s*-->\\s*(\\d{2}:\\d{2}:\\d{2}[,.]\\d{3})(?:.*)?$");
        for (String block : blocks) {
            String[] lines = block.trim().split("\n");
            int at = -1; Matcher m = time.matcher(block);
            if (m.find()) {
                String stamp = m.group(1).replace('.', ',') + " --> " + m.group(2).replace('.', ',');
                String[] bLines = block.split("\n");
                int timeLine = -1;
                for (int i = 0; i < bLines.length; i++) if (bLines[i].matches("(?s).*\\d{2}:\\d{2}:\\d{2}[,.]\\d{3}\\s*-->.*")) { timeLine = i; break; }
                if (timeLine < 0) continue;
                StringBuilder text = new StringBuilder();
                for (int i = timeLine + 1; i < bLines.length; i++) {
                    if (text.length() > 0) text.append('\n');
                    text.append(bLines[i]);
                }
                String body = text.toString().trim();
                if (!body.isEmpty()) cues.add(new Cue(stamp, body));
            }
        }
    }

    private void sendBatch() {
        if (finished || waiting) return;
        if (batchAt >= cues.size()) { complete(); return; }
        int end = Math.min(cues.size(), batchAt + BATCH_SIZE);
        JSONArray payload = new JSONArray();
        try {
            for (int i = batchAt; i < end; i++) {
                JSONObject item = new JSONObject();
                item.put("id", i + 1);
                item.put("text", cues.get(i).text);
                payload.put(item);
            }
            String instruction = promptEditor.getText().toString().trim()
                + "\n\nBatch " + (batchAt / BATCH_SIZE + 1) + ". Terjemahkan semua objek berikut.\n"
                + payload.toString();
            waiting = true;
            invalidAttempts = 0;
            setStatus("Mengirim bagian " + (batchAt + 1) + "–" + end + " dari " + cues.size() + "…");
            web.evaluateJavascript("window.__shGeminiSend(" + JSONObject.quote(instruction) + "," + ANSWER_TIMEOUT_MS + ")", null);
        } catch (Exception e) { fail("Gagal menyiapkan batch: " + e.getMessage()); }
    }

    private void acceptAnswer(String answer) {
        if (finished || !waiting) return;
        try {
            JSONArray arr = extractArray(answer);
            int count = Math.min(BATCH_SIZE, cues.size() - batchAt);
            if (arr.length() != count) throw new IllegalArgumentException("Jumlah baris jawaban tidak sama dengan input.");
            List<String> values = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                JSONObject obj = arr.getJSONObject(i);
                if (obj.getInt("id") != batchAt + i + 1) throw new IllegalArgumentException("ID atau urutan subtitle berubah.");
                String text = obj.getString("text").trim();
                if (text.isEmpty() || text.length() > 5000) throw new IllegalArgumentException("Teks terjemahan kosong/tidak valid.");
                values.add(text);
            }
            for (int i = 0; i < count; i++) translated.set(batchAt + i, values.get(i));
            batchAt += count;
            waiting = false;
            progress.setProgress(batchAt);
            setStatus("Tersimpan sementara: " + batchAt + "/" + cues.size() + " baris.");
            sendBatch();
        } catch (Exception e) {
            if (invalidAttempts++ == 0) {
                waiting = true;
                String retry = "Jawaban sebelumnya tidak valid: " + e.getMessage()
                    + ". Ulangi batch yang sama. Kembalikan hanya JSON array valid dengan id dan text yang persis sama.";
                web.evaluateJavascript("window.__shGeminiSend(" + JSONObject.quote(retry + "\n\n" + currentPayload()) + "," + ANSWER_TIMEOUT_MS + ")", null);
                setStatus("Format jawaban tidak cocok. Meminta Gemini mengulang sekali…");
            } else fail("Terjemahan dihentikan karena jawaban Gemini tidak valid: " + e.getMessage());
        }
    }

    private String currentPayload() {
        JSONArray arr = new JSONArray();
        try {
            int end = Math.min(cues.size(), batchAt + BATCH_SIZE);
            for (int i = batchAt; i < end; i++) {
                JSONObject o = new JSONObject(); o.put("id", i + 1); o.put("text", cues.get(i).text); arr.put(o);
            }
        } catch (Exception ignored) {}
        return arr.toString();
    }

    private JSONArray extractArray(String raw) throws Exception {
        if (raw == null) throw new IllegalArgumentException("Jawaban kosong.");
        String s = raw.trim();
        int start = s.indexOf('[');
        while (start >= 0) {
            int depth = 0; boolean quoted = false, escaped = false;
            for (int i = start; i < s.length(); i++) {
                char c = s.charAt(i);
                if (quoted) { if (escaped) escaped = false; else if (c == '\\') escaped = true; else if (c == '"') quoted = false; }
                else if (c == '"') quoted = true;
                else if (c == '[') depth++;
                else if (c == ']' && --depth == 0) {
                    try { return new JSONArray(s.substring(start, i + 1)); } catch (Exception ignored) { break; }
                }
            }
            start = s.indexOf('[', start + 1);
        }
        throw new IllegalArgumentException("JSON array tidak ditemukan.");
    }

    private void complete() {
        if (finished) return;
        try {
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < cues.size(); i++) {
                if (translated.get(i) == null) throw new IllegalStateException("Ada baris subtitle yang belum diterjemahkan.");
                out.append(i + 1).append('\n').append(cues.get(i).time).append('\n').append(translated.get(i)).append("\n\n");
            }
            File dir = new File(getCacheDir(), "translated-subs");
            if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("Folder hasil tidak dapat dibuat.");
            File result = new File(dir, "subtitle_id_" + System.currentTimeMillis() + ".srt");
            try (java.io.FileOutputStream stream = new java.io.FileOutputStream(result)) {
                stream.write(out.toString().getBytes(StandardCharsets.UTF_8));
                stream.getFD().sync();
            }
            finished = true;
            setStatus("Selesai. Memasang subtitle Indonesia…");
            getIntent().putExtra(EXTRA_OUTPUT, result.getAbsolutePath());
            setResult(RESULT_OK, getIntent());
            finish();
        } catch (Exception e) { fail("Gagal menyimpan hasil: " + e.getMessage()); }
    }

    private void fail(String message) {
        if (finished) return;
        finished = true;
        runOnUiThread(() -> {
            setStatus(message == null ? "Proses gagal." : message);
            new AlertDialog.Builder(this).setTitle("Terjemahan Gemini")
                .setMessage(message == null ? "Proses gagal." : message)
                .setPositiveButton("Tutup", (d, w) -> { setResult(RESULT_CANCELED); finish(); }).show();
        });
    }

    private void setStatus(String message) { runOnUiThread(() -> { if (status != null) status.setText(message); }); }

    private final class GeminiBridge {
        @JavascriptInterface public void onReady() {
            runOnUiThread(() -> { if (started && !waiting && !finished) sendBatch(); });
        }
        @JavascriptInterface public void onAnswer(String value) {
            runOnUiThread(() -> acceptAnswer(value));
        }
        @JavascriptInterface public void onBlocked(String reason) {
            runOnUiThread(() -> fail("Gemini tidak menyediakan chat tamu: " + reason + " Silakan gunakan akun secara manual atau hentikan proses. StreamHub tidak akan melakukan login otomatis."));
        }
        @JavascriptInterface public void onError(String reason) {
            runOnUiThread(() -> fail("Gemini: " + reason));
        }
        @JavascriptInterface public void onProgress(String message) { setStatus(message); }
    }

    private static final String AUTOMATION_JS =
        "(function(){if(window.__shGeminiInstalled)return;window.__shGeminiInstalled=true;"
      + "const sleep=ms=>new Promise(r=>setTimeout(r,ms));"
      + "const visible=e=>!!e&&!e.hidden&&e.getClientRects().length>0&&getComputedStyle(e).visibility!=='hidden';"
      + "const editor=()=>{const a=[...document.querySelectorAll('rich-textarea [contenteditable=true],[contenteditable=true][role=textbox],[contenteditable=true][aria-label],[contenteditable=true][data-placeholder],textarea,[role=textbox][contenteditable=true]')];return a.find(e=>visible(e)&&(e.isContentEditable||e.tagName==='TEXTAREA')&&!e.disabled&&e.getAttribute('aria-disabled')!=='true')||null};"
      + "const answer=()=>{const sels=['model-response','message-content',\"[data-test-id*='model-response']\",'.model-response-text','.response-container','.markdown-main-panel'];let a=[];"
      + "for(const s of sels)for(const e of document.querySelectorAll(s))if(visible(e)&&(e.innerText||'').trim())a.push(e);"
      + "a.sort((x,y)=>x.compareDocumentPosition(y)&Node.DOCUMENT_POSITION_FOLLOWING?-1:1);return a.length?(a[a.length-1].innerText||'').trim():''};"
      + "const generating=()=>[...document.querySelectorAll('button')].some(b=>visible(b)&&/stop generating|stop response|berhenti membuat|hentikan respons/i.test((b.getAttribute('aria-label')||'')+' '+(b.innerText||'')));"
      + "window.__shGeminiSend=async function(text,timeout){const ed=editor();if(!ed){StreamHubGemini.onBlocked('Kolom pesan tidak tersedia.');return;}"
      + "const before=answer();ed.focus();if(ed.tagName==='TEXTAREA'){const p=Object.getPrototypeOf(ed);const d=Object.getOwnPropertyDescriptor(p,'value');if(d&&d.set)d.set.call(ed,text);else ed.value=text;}"
      + "else{ed.focus();try{document.execCommand('selectAll',false,null);document.execCommand('insertText',false,text);}catch(x){ed.textContent=text;}"
      + "if((ed.innerText||'').trim()!==text.trim())ed.textContent=text;ed.dispatchEvent(new InputEvent('input',{bubbles:true,inputType:'insertText',data:text}));}"
      + "ed.dispatchEvent(new Event('change',{bubbles:true}));await sleep(300);"
      + "const btn=[...document.querySelectorAll('button')].find(b=>visible(b)&&!b.disabled&&/send|kirim/i.test((b.getAttribute('aria-label')||'')+' '+(b.getAttribute('data-tooltip')||'')));"
      + "if(btn)btn.click();else{ed.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',code:'Enter',bubbles:true}));}"
      + "const start=Date.now();let last='',stable=0;while(Date.now()-start<timeout){await sleep(900);"
      + "const now=answer(),busy=generating();if(now&&now!==before){if(now===last)stable++;else{last=now;stable=0;}"
      + "if(stable>=3&&!busy){StreamHubGemini.onAnswer(now);return;}}"
      + "if(!busy&&Date.now()-start>12000&&(!now||now===before)){/* keep waiting for slow first token */}}"
      + "StreamHubGemini.onError('Waktu tunggu jawaban habis.');};"
      + "let announced=false,blocked=false,waited=0;setInterval(()=>{const ed=editor();if(!announced&&ed){announced=true;StreamHubGemini.onReady();}"
      + "const body=(document.body?.innerText||'').toLowerCase(),login=/(sign in to keep chatting|sign in to continue chatting|masuk untuk melanjutkan chat)/i;"
      + "const dialog=[...document.querySelectorAll('dialog,[role=dialog],[aria-modal=true]')].some(d=>visible(d)&&login.test(d.innerText||''));"
      + "if(!blocked&&(dialog||(!ed&&login.test(body)))){blocked=true;StreamHubGemini.onBlocked('Sesi Gemini meminta login atau membatasi chat tamu.');}"
      + "if(!announced&&!blocked){waited++;if(waited%10===0)StreamHubGemini.onProgress('Gemini terbuka; mencari kolom chat ('+waited+' detik)…');if(waited>=60){blocked=true;StreamHubGemini.onError('Kolom chat Gemini tidak terdeteksi setelah 60 detik. Coba muat ulang halaman Gemini lalu mulai lagi.');}}},1000);})();";

    @Override protected void onDestroy() {
        if (web != null) { web.stopLoading(); web.removeJavascriptInterface("StreamHubGemini"); web.destroy(); web = null; }
        super.onDestroy();
    }
}
