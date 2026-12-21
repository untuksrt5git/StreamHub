(function(){
  if(window.__STREAMHUB_GEMINI_PROBE__) return;
  window.__STREAMHUB_GEMINI_PROBE__=true;
  var busy=false, finished=false, previousNode=null, previousText="";
  function report(s){try{StreamHubGeminiProbe.onStatus(String(s||""));}catch(e){}}
  function visible(e){
    if(!e||e.hidden||e.getAttribute("aria-hidden")==="true")return false;
    var s=getComputedStyle(e);
    return s.display!=="none"&&s.visibility!=="hidden"&&Number(s.opacity)!==0&&e.getClientRects().length>0;
  }
  function editor(){
    return document.querySelector('rich-textarea [contenteditable="true"]')||
      document.querySelector('[contenteditable="true"][role="textbox"]')||
      document.querySelector('textarea');
  }
  function ready(e){
    return !!e&&visible(e)&&!e.disabled&&!e.readOnly&&e.getAttribute("aria-disabled")!=="true"&&
      e.getAttribute("aria-readonly")!=="true"&&!(e.hasAttribute("contenteditable")&&e.getAttribute("contenteditable")==="false");
  }
  function sendButton(){
    var a=[].slice.call(document.querySelectorAll("button"));
    return a.find(function(b){return visible(b)&&!b.disabled&&/send|kirim/i.test((b.getAttribute("aria-label")||"")+" "+(b.getAttribute("data-tooltip")||""));})||null;
  }
  function answerSnapshot(){
    var selectors=["model-response","message-content","[data-test-id*='model-response']",".model-response-text",".response-container",".markdown-main-panel","structured-content"];
    var nodes=[];
    selectors.forEach(function(sel){[].slice.call(document.querySelectorAll(sel)).forEach(function(n){
      if(visible(n)&&String(n.innerText||n.textContent||"").trim()&&nodes.indexOf(n)<0)nodes.push(n);
    });});
    nodes.sort(function(a,b){if(a===b)return 0;var p=a.compareDocumentPosition(b);return p&Node.DOCUMENT_POSITION_FOLLOWING?-1:p&Node.DOCUMENT_POSITION_PRECEDING?1:0;});
    var n=nodes[nodes.length-1]||null;
    return {node:n,text:n?String(n.innerText||n.textContent||"").trim():""};
  }
  function guestDialog(){
    var re=/sign in to keep chatting|sign in to continue chatting|masuk untuk melanjutkan chat|masuk untuk terus mengobrol/i;
    var dialogs=[].slice.call(document.querySelectorAll('dialog,[role="dialog"],[aria-modal="true"],.modal,.dialog,sign-in-nudge-dialog'));
    return dialogs.find(function(d){return visible(d)&&re.test(String(d.innerText||d.textContent||""));})||null;
  }
  function checkGuest(){
    var d=guestDialog();
    if(d){
      var buttons=[].slice.call(d.querySelectorAll('button,[role="button"],a'));
      var b=buttons.find(function(x){return visible(x)&&!x.disabled&&/^(not now|nanti saja|lain kali|tidak sekarang)$/i.test(String(x.innerText||x.textContent||x.getAttribute("aria-label")||"").trim());});
      if(b&&!d.__streamHubNotNowClicked){d.__streamHubNotNowClicked=true;b.click();report("Dialog pembatasan tamu ditemukan; tombol Not now dicoba satu kali.");return "checking";}
      return "blocked";
    }
    var e=editor();
    var body=String(document.body&&document.body.innerText||"");
    if((!ready(e))&&/sign in to keep chatting|sign in to continue chatting|masuk untuk melanjutkan chat/i.test(body))return "blocked";
    return ready(e)?"ready":"waiting";
  }
  function setEditor(e,value){
    e.focus();
    if(e.tagName==="TEXTAREA"){
      var setter=Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype,"value").set;
      setter.call(e,value);
      e.dispatchEvent(new InputEvent("input",{bubbles:true,inputType:"insertText",data:value}));
    }else{
      e.textContent=value;
      e.dispatchEvent(new InputEvent("input",{bubbles:true,inputType:"insertText",data:value}));
    }
  }
  async function run(prompt){
    if(busy){report("Masih ada pengujian yang berjalan.");return;}
    if(!prompt||!String(prompt).trim()){report("Prompt kosong.");return;}
    busy=true;finished=false;
    try{
      report("Memeriksa akses tamu Gemini…");
      var deadline=Date.now()+20000, e=null, state="waiting";
      while(Date.now()<deadline){
        state=checkGuest();e=editor();
        if(state==="blocked")throw new Error("Gemini meminta login atau akses tamu dibatasi. Tidak ada proses login yang dilakukan.");
        if(state==="ready"&&ready(e))break;
        await new Promise(function(r){setTimeout(r,500);});
      }
      if(!ready(e))throw new Error("Kolom pesan Gemini tidak siap dalam 20 detik.");
      var before=answerSnapshot();previousNode=before.node;previousText=before.text;
      setEditor(e,String(prompt).trim());
      await new Promise(function(r){setTimeout(r,700);});
      var b=sendButton();if(!b)throw new Error("Tombol Kirim Gemini tidak ditemukan.");
      b.click();report("Prompt terkirim. Menunggu jawaban Gemini…");
      var start=Date.now(),last="",stable=0;
      while(Date.now()-start<45000){
        await new Promise(function(r){setTimeout(r,800);});
        state=checkGuest();
        if(state==="blocked")throw new Error("Gemini meminta login saat memproses jawaban.");
        var snap=answerSnapshot();
        var isNew=!!snap.text&&(snap.text!==previousText||(!!snap.node&&snap.node!==previousNode));
        if(isNew){
          if(snap.text===last)stable++;else stable=0;
          last=snap.text;
          var generating=[].slice.call(document.querySelectorAll("button")).some(function(x){
            return visible(x)&&/stop generating|stop response|stop generation|berhenti membuat|hentikan respons/i.test((x.getAttribute("aria-label")||"")+" "+(x.getAttribute("data-tooltip")||"")+" "+(x.innerText||""));
          });
          if(stable>=2&&!generating){finished=true;report("Jawaban Gemini diterima.");try{StreamHubGeminiProbe.onAnswer(snap.text);}catch(x){}return;}
        }
      }
      throw new Error("Timeout 45 detik: jawaban Gemini belum dapat dibaca dengan stabil.");
    }catch(err){report("Uji gagal: "+(err&&err.message||String(err)));}
    finally{busy=false;}
  }
  window.__streamHubGeminiProbe={run:run,inspect:function(){var s=checkGuest();report(s==="ready"?"Akses tamu siap; kolom pesan aktif.":s==="blocked"?"Akses tamu dibatasi atau login diminta.":"Menunggu halaman Gemini siap.");}};
  report("Bridge uji aktif. Tunggu halaman Gemini selesai dimuat.");
})();