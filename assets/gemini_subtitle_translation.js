(() => {
  // StreamHub owns batching/validation; this page bridge submits Gemini prompts,
  // observes the resulting answer, and returns it to native code.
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
    if (!element || typeof value !== "string" || !value.length)
      throw new Error("Kolom pesan atau prompt kosong.");
    element.focus();
    if (element.tagName === "TEXTAREA" || element.tagName === "INPUT") {
      const proto = element.tagName === "TEXTAREA" ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      const descriptor = Object.getOwnPropertyDescriptor(proto, "value");
      if (!descriptor || !descriptor.set) throw new Error("Setter kolom pesan tidak tersedia.");
      descriptor.set.call(element, value);
      element.dispatchEvent(new InputEvent("input", { bubbles: true, inputType: "insertText", data: value }));
      element.dispatchEvent(new Event("change", { bubbles: true }));
    } else {
      // Gemini uses a framework-controlled contenteditable. Use the browser editing
      // command first so its editor receives a real editing transaction.
      let inserted = false;
      try {
        document.execCommand("selectAll", false, null);
        inserted = document.execCommand("insertText", false, value);
      } catch (_) { inserted = false; }
      if (!inserted) {
        element.textContent = value;
        element.dispatchEvent(new InputEvent("input", {
          bubbles: true, inputType: "insertText", data: value
        }));
      }
      element.dispatchEvent(new Event("change", { bubbles: true }));
    }
    // Gemini may replace the contenteditable node during its framework update.
    // Verify the live editor, not a detached element reference captured before insertion.
    const liveEditor = findEditor() || (element.isConnected ? element : null);
    const actual = editorText(liveEditor);
    const expected = value.trim();
    const canonical = text => String(text || "").replace(/\u00a0/g, " ").replace(/\s+/g, " ").trim();
    // Gemini may serialize line breaks as extra contenteditable block separators.
    // This verifies every non-whitespace character in order without accepting truncation.
    if (!liveEditor || canonical(actual) !== canonical(expected)) {
      const a = canonical(actual), e = canonical(expected);
      let mismatch = 0;
      while (mismatch < a.length && mismatch < e.length && a[mismatch] === e[mismatch]) mismatch++;
      throw new Error("Prompt gagal diverifikasi pada kolom Gemini (terbaca " +
        actual.length + "/" + expected.length + " karakter; mismatch=" + mismatch + ").");
    }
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
          else if (ch === "\\") escaped = true;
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
      status("Prompt terkirim. Menunggu jawaban Gemini…");
      sendBridgeMessage({ type: "status", taskId: watch.taskId, message: "Gemini sedang menyusun jawaban. StreamHub menunggu hasil." });
      console.info("[StreamHubGemini] prompt_submitted", reason);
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
        if (isGenerating()) markSubmitted("generation_indicator");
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
        status("Waktu tunggu jawaban Gemini habis. Batch ditahan; gunakan tombol coba ulang jika Gemini sudah berhenti.");
        sendBridgeMessage({ type: "timeout", taskId: watch.taskId, message: "Gemini tidak mengembalikan jawaban dalam 5 menit. Batch tidak dilewati dan tidak dikirim ulang diam-diam." });
      }
    }, 900);
    watch.markSubmitted = markSubmitted;
    return watch;
  }

  function findSendButton() {
    const candidates = [...document.querySelectorAll("button,[role='button']")];
    return candidates.find(button => {
      if (!visible(button) || button.disabled || button.getAttribute("aria-disabled") === "true") return false;
      const label = [
        button.innerText || "",
        button.textContent || "",
        button.getAttribute("aria-label") || "",
        button.getAttribute("data-tooltip") || "",
        button.getAttribute("title") || ""
      ].join(" ");
      return /send|kirim/i.test(label);
    }) || null;
  }

  async function prepare(task, editablePrompt) {
    if (!task || !task.taskId || !Array.isArray(task.items) || !task.items.length) {
      status("Data batch kosong atau tidak valid.");
      return false;
    }

    status("Menunggu kolom pesan Gemini siap untuk pengiriman otomatis…");
    const deadline = Date.now() + 30000;
    let editor = null;
    while (Date.now() < deadline) {
      editor = findEditor();
      if (editorReady(editor)) break;
      await new Promise(resolve => setTimeout(resolve, 500));
    }

    if (!editorReady(editor)) {
      status("Kolom pesan Gemini belum siap. Batch tidak dikirim.");
      sendBridgeMessage({ type: "status", taskId: String(task.taskId), message: "Editor Gemini belum siap; batch belum dikirim." });
      return false;
    }

    const prompt = typeof editablePrompt === "string" && editablePrompt.length
      ? editablePrompt
      : String(task.prompt || "") +
        "\n\nDATA JSON (" + task.items.length + " dialog):\n" +
        JSON.stringify(task.items, null, 2);
    const previousAnswer = readLastAnswer();

    try {
      fillEditor(editor, prompt);
      const watch = armResponseWatch(task, editor, prompt, previousAnswer);
      const sendDeadline = Date.now() + 20000;
      let send = null;
      while (Date.now() < sendDeadline) {
        send = findSendButton();
        if (send) break;
        await new Promise(resolve => setTimeout(resolve, 200));
      }
      if (send) {
        send.click();
        watch.markSubmitted("streamhub_automatic_batch_send");
        console.info("[StreamHubGemini] automatic_batch_sent", task.taskId);
        status("Batch dikirim otomatis. Menunggu jawaban Gemini…");
        sendBridgeMessage({ type: "status", taskId: String(task.taskId), message: "Batch dikirim otomatis. Menunggu jawaban Gemini." });
        return true;
      }

      stopResponseWatch(watch);
      const reason = "Tombol Kirim Gemini tidak muncul setelah menunggu otomatis.";
      status("Gemini belum menampilkan tombol Kirim. Batch akan dicoba kembali otomatis; tidak perlu menekan tombol manual.");
      sendBridgeMessage({ type: "send_failed", taskId: String(task.taskId), message: reason });
      return false;
    } catch (error) {
      const reason = error && error.message || String(error);
      status("Persiapan batch gagal. StreamHub akan mencoba kembali otomatis.");
      sendBridgeMessage({ type: "send_failed", taskId: String(task.taskId), message: reason });
      return false;
    }
  }

  async function prepareCorrection(correction, editablePrompt) {
    if (!correction || !correction.taskId || !Array.isArray(correction.items) || !correction.items.length)
      return false;
    const editor = findEditor();
    if (!editorReady(editor)) {
      status("Kolom Gemini belum siap untuk perbaikan otomatis.");
      return false;
    }

    const previousAnswer = readLastAnswer();
    const prompt = typeof editablePrompt === "string" && editablePrompt.length
      ? editablePrompt
      : "PERBAIKI JAWABAN TERJEMAHAN SEBELUMNYA. Jawaban sebelumnya gagal validasi di StreamHub. " +
        "Kembalikan hanya JSON array yang benar.\\n\\n" +
        "KESALAHAN VALIDASI: " + String(correction.validationError || "Format jawaban tidak sesuai.") + "\\n\\n" +
        "ATURAN WAJIB: keluarkan HANYA satu JSON array valid, tanpa Markdown, code fence, pembuka atau penjelasan. " +
        "Array harus berisi tepat " + correction.items.length + " objek. Setiap objek mempunyai dua kunci: id dan text. " +
        "Nilai id harus sama persis dengan setiap ID sumber, tanpa hilang, ganda, ditambah, atau diubah. " +
        "Nilai text harus berisi terjemahan Indonesia yang tidak kosong. Pertahankan urutan, makna, dan nama tokoh.\\n\\n" +
        "JAWABAN SEBELUMNYA:\\n" + String(correction.previousAnswer || "").slice(0, 60000) +
        "\\n\\nDATA SUMBER:\\n" + JSON.stringify(correction.items, null, 2) +
        "\\n\\nKeluarkan JSON array lengkap yang benar sekarang.";
    try {
      fillEditor(editor, prompt);
      const watch = armResponseWatch(
        { taskId: String(correction.taskId) }, editor, prompt, previousAnswer
      );
      const sendDeadline = Date.now() + 20000;
      let send = null;
      while (Date.now() < sendDeadline) {
        send = findSendButton();
        if (send) break;
        await new Promise(resolve => setTimeout(resolve, 200));
      }
      if (send) {
        send.click();
        watch.markSubmitted("streamhub_automatic_correction_send");
        console.info("[StreamHubGemini] automatic_correction_sent", correction.taskId);
        status("Permintaan perbaikan dikirim otomatis. Menunggu jawaban Gemini…");
        return true;
      }
      stopResponseWatch(watch);
      sendBridgeMessage({ type: "send_failed", taskId: String(correction.taskId), message: "Tombol Kirim Gemini belum tersedia untuk prompt perbaikan." });
      status("Gemini belum siap mengirim perbaikan. StreamHub akan mencoba kembali otomatis.");
      return false;
    } catch (error) {
      const reason = error && error.message || String(error);
      sendBridgeMessage({ type: "send_failed", taskId: String(correction.taskId), message: reason });
      status("Persiapan perbaikan gagal. StreamHub akan mencoba kembali otomatis.");
      console.error("[StreamHubGemini] correction_send_failed", error);
      return false;
    }
  }

  window.StreamHubGeminiTranslation = { prepare, prepareCorrection };
  window.__STREAMHUB_GEMINI_TRANSLATION_READY__ = true;
  status("Mode otomatis aktif: batch dan perbaikan JSON akan dikirim otomatis.");
})();
