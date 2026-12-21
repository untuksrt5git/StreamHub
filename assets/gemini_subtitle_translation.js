(() => {
  // Mode uji manual: hanya menyiapkan prompt pertama. Tidak mengirim,
  // membaca jawaban, menekan tombol, atau mengubah elemen UI Gemini lainnya.
  if (window.__SRT_GEMINI_BRIDGE_READY__) return;
  window.__SRT_GEMINI_BRIDGE_READY__ = true;

  function status(message) {
    try {
      window.StreamHubGeminiBridge.postMessage(JSON.stringify({
        type: "status",
        message: String(message || "")
      }));
    } catch (_) {}
  }

  function visible(element) {
    if (!element || element.hidden || element.getAttribute("aria-hidden") === "true") return false;
    const style = getComputedStyle(element);
    return style.display !== "none" && style.visibility !== "hidden" &&
      Number(style.opacity) !== 0 && element.getClientRects().length > 0;
  }

  function findEditor() {
    const selectors = [
      'rich-textarea [contenteditable="true"]',
      '[contenteditable="true"][role="textbox"]',
      'textarea'
    ];
    for (const selector of selectors) {
      const element = document.querySelector(selector);
      if (visible(element)) return element;
    }
    return null;
  }

  function editorReady(element) {
    return !!element && visible(element) && !element.disabled && !element.readOnly &&
      element.getAttribute("aria-disabled") !== "true" &&
      element.getAttribute("aria-readonly") !== "true" &&
      element.getAttribute("contenteditable") !== "false";
  }

  function fillEditor(element, value) {
    element.focus();
    if (element.tagName === "TEXTAREA") {
      const descriptor = Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value");
      if (!descriptor || !descriptor.set) throw new Error("Setter kolom pesan tidak tersedia.");
      descriptor.set.call(element, value);
    } else {
      element.textContent = value;
    }
    element.dispatchEvent(new InputEvent("input", {
      bubbles: true,
      inputType: "insertText",
      data: value
    }));
    element.dispatchEvent(new Event("change", { bubbles: true }));
  }

  let responseWatch = null;

  function readLastAnswer() {
    const selectors = [
      "model-response",
      "message-content",
      "[data-test-id*='model-response']",
      ".model-response-text",
      ".response-container",
      ".markdown-main-panel",
      "structured-content"
    ];
    const candidates = new Set();
    for (const selector of selectors) {
      for (const node of document.querySelectorAll(selector)) {
        if (!visible(node)) continue;
        const text = (node.innerText || node.textContent || "").trim();
        if (text) candidates.add(node);
      }
    }
    const ordered = [...candidates].sort((a, b) => {
      if (a === b) return 0;
      const relation = a.compareDocumentPosition(b);
      if (relation & Node.DOCUMENT_POSITION_FOLLOWING) return -1;
      if (relation & Node.DOCUMENT_POSITION_PRECEDING) return 1;
      return 0;
    });
    const last = ordered[ordered.length - 1];
    return last ? (last.innerText || last.textContent || "").trim() : "";
  }

  function isGenerating() {
    return [...document.querySelectorAll("button")].some(button => {
      if (!visible(button)) return false;
      const label = [
        button.getAttribute("aria-label") || "",
        button.getAttribute("data-tooltip") || "",
        button.getAttribute("title") || "",
        button.innerText || ""
      ].join(" ");
      return /(stop generating|stop response|stop generation|berhenti membuat|hentikan pembuatan|hentikan respons|menghentikan respons)/i.test(label);
    });
  }

  function extractCompleteJsonArray(text) {
    if (typeof text !== "string" || !text) return null;
    for (let start = 0; start < text.length; start++) {
      if (text[start] !== "[") continue;
      let depth = 0, inString = false, escaped = false;
      for (let i = start; i < text.length; i++) {
        const ch = text[i];
        if (inString) {
          if (escaped) escaped = false;
          else if (ch === "\\\\") escaped = true;
          else if (ch === '"') inString = false;
          continue;
        }
        if (ch === '"') inString = true;
        else if (ch === "[") depth++;
        else if (ch === "]") {
          depth--;
          if (depth === 0) {
            const candidate = text.slice(start, i + 1);
            try {
              if (Array.isArray(JSON.parse(candidate))) return candidate;
            } catch (_) { break; }
          }
        }
      }
    }
    return null;
  }

  function editorText(element) {
    if (!element) return "";
    return String(element.value != null ? element.value : (element.innerText || element.textContent || "")).trim();
  }

  function sendBridgeMessage(payload) {
    try {
      window.StreamHubGeminiBridge.postMessage(JSON.stringify(payload));
      return true;
    } catch (_) {
      return false;
    }
  }

  function stopResponseWatch(watch) {
    if (!watch || responseWatch !== watch) return;
    if (watch.timer) clearInterval(watch.timer);
    document.removeEventListener("click", watch.onClick, true);
    document.removeEventListener("keydown", watch.onKeyDown, true);
    responseWatch = null;
  }

  function armResponseWatch(task, editor, promptText, previousAnswer) {
    if (responseWatch) stopResponseWatch(responseWatch);
    const watch = {
      taskId: String(task.taskId || ""),
      promptText,
      previousAnswer,
      submitted: false,
      submittedAt: 0,
      lastAnswer: "",
      stableCount: 0,
      timer: null,
      onClick: null,
      onKeyDown: null
    };
    responseWatch = watch;

    const markSubmitted = reason => {
      if (watch.submitted || responseWatch !== watch) return;
      watch.submitted = true;
      watch.submittedAt = Date.now();
      status("Kirim manual terdeteksi. Menunggu jawaban Gemini…");
      sendBridgeMessage({ type: "status", taskId: watch.taskId, message: "Gemini sedang menyusun jawaban. StreamHub menunggu hasil tanpa menekan tombol apa pun." });
      console.info("[StreamHubGemini] manual_submit_detected", reason);
    };

    watch.onClick = event => {
      if (watch.submitted || responseWatch !== watch) return;
      const target = event.target instanceof Element ? event.target : event.target && event.target.parentElement;
      const button = target && target.closest("button,[role='button']");
      if (!button || !visible(button)) return;
      const label = [
        button.innerText || "",
        button.textContent || "",
        button.getAttribute("aria-label") || "",
        button.getAttribute("data-tooltip") || "",
        button.getAttribute("title") || ""
      ].join(" ");
      if (/send|kirim/i.test(label)) markSubmitted("send_button_click");
    };

    watch.onKeyDown = event => {
      if (watch.submitted || responseWatch !== watch || event.key !== "Enter" ||
          event.shiftKey || event.isComposing) return;
      const target = event.target instanceof Element ? event.target : event.target && event.target.parentElement;
      const currentEditor = findEditor();
      if (currentEditor && target && (target === currentEditor || currentEditor.contains(target)))
        markSubmitted("enter_key");
    };

    document.addEventListener("click", watch.onClick, true);
    document.addEventListener("keydown", watch.onKeyDown, true);

    watch.timer = setInterval(() => {
      if (responseWatch !== watch) return;
      if (!watch.submitted) {
        const currentText = editorText(findEditor());
        if (isGenerating()) markSubmitted("generation_indicator");
        else if (watch.promptText && !currentText) markSubmitted("composer_cleared");
      }

      if (!watch.submitted) return;
      const answer = readLastAnswer();
      if (answer && answer !== watch.previousAnswer) {
        if (answer === watch.lastAnswer) watch.stableCount++;
        else {
          watch.lastAnswer = answer;
          watch.stableCount = 0;
        }
        const json = extractCompleteJsonArray(answer);
        if (watch.stableCount >= 2 && (!isGenerating() || json)) {
          stopResponseWatch(watch);
          const resultText = json || answer;
          status("Jawaban Gemini selesai. Mengirim hasil ke StreamHub untuk validasi…");
          sendBridgeMessage({ type: "answer", taskId: watch.taskId, text: resultText });
          return;
        }
      }

      if (Date.now() - watch.submittedAt > 300000) {
        stopResponseWatch(watch);
        status("Waktu tunggu jawaban Gemini habis. Periksa jawaban di halaman ini; StreamHub tidak mengirim ulang prompt.");
        sendBridgeMessage({ type: "status", taskId: watch.taskId, message: "Waktu tunggu jawaban Gemini habis. Tidak ada pengiriman ulang otomatis." });
      }
    }, 900);
  }

  async function prepare(task) {
    if (!task || !Array.isArray(task.items) || !task.items.length) {
      status("Data prompt pertama kosong atau tidak valid.");
      return;
    }

    status("Menunggu kolom pesan Gemini siap. Tidak ada prompt yang dikirim otomatis.");
    const deadline = Date.now() + 30000;
    let editor = null;
    while (Date.now() < deadline) {
      editor = findEditor();
      if (editorReady(editor)) break;
      await new Promise(resolve => setTimeout(resolve, 500));
    }

    if (!editorReady(editor)) {
      status("Kolom pesan Gemini belum siap. Tidak ada prompt yang dikirim.");
      return;
    }

    const prompt = String(task.prompt || "") +
      "\n\nDATA JSON (" + task.items.length + " dialog):\n" +
      JSON.stringify(task.items, null, 2);
    const previousAnswer = readLastAnswer();

    try {
      fillEditor(editor, prompt);
      armResponseWatch(task, editor, prompt, previousAnswer);
      status("Prompt batch siap. Tekan Kirim secara manual. Setelah Gemini menjawab, StreamHub akan membaca dan memvalidasi JSON; tidak ada klik Kirim otomatis.");
      sendBridgeMessage({ type: "status", taskId: String(task.taskId || ""), message: "Prompt siap. Silakan tekan Kirim secara manual; StreamHub menunggu jawaban." });
    } catch (error) {
      status("Gagal mengisi kolom pesan: " + (error && error.message || String(error)));
    }
  }

  window.StreamHubGeminiTranslation = { prepare };
  window.__STREAMHUB_GEMINI_TRANSLATION_READY__ = true;
  status("Mode manual aktif: hanya persiapan prompt pertama.");
})();
