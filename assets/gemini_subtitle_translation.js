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
      for (const element of document.querySelectorAll(selector)) {
        if (editorReady(element)) return element;
      }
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
      // Use the editing command so Gemini's contenteditable framework receives
      // a real editing transaction instead of only a DOM textContent mutation.
      const selection = window.getSelection();
      const range = document.createRange();
      range.selectNodeContents(element);
      selection.removeAllRanges();
      selection.addRange(range);
      let inserted = false;
      try { inserted = document.execCommand("insertText", false, value); } catch (_) {}
      if (!inserted || editorText(element).trim() !== value.trim()) {
        element.textContent = value;
      }
    }
    element.dispatchEvent(new InputEvent("beforeinput", {
      bubbles: true, cancelable: true, inputType: "insertText", data: value
    }));
    element.dispatchEvent(new InputEvent("input", {
      bubbles: true, inputType: "insertText", data: value
    }));
    element.dispatchEvent(new Event("change", { bubbles: true }));
  }

  let responseWatch = null;

  function readLastAnswer() {
    // Prefer the complete latest model-response over nested fragments.
    const modelResponses = [...document.querySelectorAll("model-response")].filter(visible);
    if (modelResponses.length) {
      const latest = modelResponses[modelResponses.length - 1];
      const value = (latest.innerText || latest.textContent || "").trim();
      if (value) return value;
    }
    const selectors = [
      "message-content",
      "[data-test-id*='model-response']",
      ".model-response-text",
      ".response-container",
      ".markdown-main-panel",
      "structured-content"
    ];
    for (const selector of selectors) {
      const nodes = [...document.querySelectorAll(selector)].filter(visible);
      if (nodes.length) {
        const latest = nodes[nodes.length - 1];
        const value = (latest.innerText || latest.textContent || "").trim();
        if (value) return value;
      }
    }
    return "";
  }

  function isGenerating() {
    return [...document.querySelectorAll("button,[role='button']")].some(button => {
      if (!visible(button)) return false;
      const label = [
        button.getAttribute("aria-label") || "",
        button.getAttribute("data-tooltip") || "",
        button.getAttribute("title") || "",
        button.getAttribute("data-testid") || "",
        button.getAttribute("data-test-id") || "",
        button.innerText || ""
      ].join(" ");
      return /(stop generating|stop response|stop generation|berhenti membuat|hentikan pembuatan|hentikan respons|menghentikan respons)/i.test(label);
    });
  }

  // Never replace the composer while Gemini is generating. Require a sustained
  // idle window so transient UI gaps do not trigger duplicate submissions.
  async function waitForGeminiIdle(maxWaitMs = 120000, stableMs = 5000) {
    const deadline = Date.now() + maxWaitMs;
    let idleSince = 0;
    while (Date.now() < deadline) {
      if (!isGenerating()) {
        if (!idleSince) idleSince = Date.now();
        if (Date.now() - idleSince >= stableMs) return true;
      } else {
        idleSince = 0;
      }
      await new Promise(resolve => setTimeout(resolve, 500));
    }
    return false;
  }

  function escapeRawJsonStringControls(value) {
    let output = "", inString = false, escaped = false;
    for (let i = 0; i < value.length; i++) {
      const ch = value[i];
      if (inString) {
        if (escaped) { output += ch; escaped = false; continue; }
        if (ch === "\\") { output += ch; escaped = true; continue; }
        if (ch === '"') { output += ch; inString = false; continue; }
        if (ch === "\n") { output += "\\n"; continue; }
        if (ch === "\r") { output += "\\r"; continue; }
        if (ch === "\t") { output += "\\t"; continue; }
      } else if (ch === '"') {
        inString = true;
      }
      output += ch;
    }
    return output;
  }

  // Prefer the JSON array that exactly matches this batch. Gemini may include
  // examples, quoted prior output, or other arrays before its final answer.
  function extractCompleteJsonArray(text, expectedItems) {
    if (typeof text !== "string" || !text) return null;
    const expected = Array.isArray(expectedItems) ? expectedItems : [];
    let fallback = null;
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
            const candidate = escapeRawJsonStringControls(text.slice(start, i + 1));
            try {
              const parsed = JSON.parse(candidate);
              if (!Array.isArray(parsed)) break;
              if (fallback === null) fallback = candidate;
              if (expected.length && parsed.length !== expected.length) break;
              if (expected.length) {
                const wanted = new Set(expected.map(item => String(item.i)));
                const seen = new Set();
                let valid = true;
                for (const item of parsed) {
                  if (!item || typeof item !== "object" || Array.isArray(item) ||
                      item.i == null || typeof item.t !== "string" || !item.t.trim()) {
                    valid = false; break;
                  }
                  const id = String(item.i);
                  if (!wanted.has(id) || seen.has(id)) { valid = false; break; }
                  seen.add(id);
                }
                if (!valid || seen.size !== wanted.size) break;
              }
              return candidate;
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
    if (watch.editorForm && watch.onSubmit) watch.editorForm.removeEventListener("submit", watch.onSubmit, true);
    responseWatch = null;
  }

  function armResponseWatch(task, editor, promptText, previousAnswer) {
    if (responseWatch) stopResponseWatch(responseWatch);
    const watch = {
      taskId: String(task.taskId || ""),
      phase: task.phase || "initial",
      items: Array.isArray(task.items) ? task.items : [],
      promptText,
      previousAnswer,
      submitted: false,
      submittedAt: 0,
      lastAnswer: "",
      stableCount: 0,
      idleCount: 0,
      timer: null,
      onClick: null,
      onKeyDown: null,
      editorForm: editor && editor.closest ? editor.closest("form") : null,
      onSubmit: null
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
    watch.onSubmit = () => markSubmitted("composer_form_submit");
    if (watch.editorForm) watch.editorForm.addEventListener("submit", watch.onSubmit, true);

    watch.timer = setInterval(() => {
      if (responseWatch !== watch) return;
      if (!watch.submitted) {
        const currentText = editorText(findEditor());
        if (isGenerating()) markSubmitted("generation_indicator");
        // Composer clearing alone is not proof of a user submission; never infer
        // a send from a DOM mutation that may be caused by Gemini rerendering.
      }

      if (!watch.submitted) return;
      const generating = isGenerating();
      if (generating) watch.idleCount = 0;
      else watch.idleCount++;

      const answer = readLastAnswer();
      if (answer && answer !== watch.previousAnswer) {
        if (answer === watch.lastAnswer) watch.stableCount++;
        else {
          watch.lastAnswer = answer;
          watch.stableCount = 0;
        }
        const json = extractCompleteJsonArray(answer, watch.items);
        // A structurally complete response can be forwarded after a short quiet
        // window. An invalid/incomplete snapshot is not a final answer yet:
        // Gemini can pause briefly while continuing to stream. Keep observing it
        // for at least ~27 seconds of unchanged content and ~11 seconds of idle
        // UI before allowing Java validation/correction to run.
        const validReady = !!json && watch.stableCount >= 8 && watch.idleCount >= 8;
        const invalidReady = !json && watch.stableCount >= 30 && watch.idleCount >= 12;
        if (validReady || invalidReady) {
          console.info("[StreamHubGemini] response_candidate_ready", JSON.stringify({
            phase: watch.phase,
            answerLength: answer.length,
            jsonValid: !!json,
            stableMs: watch.stableCount * 900,
            idleMs: watch.idleCount * 900,
            generating
          }));
          stopResponseWatch(watch);
          const resultText = json || answer;
          status(json
            ? "Jawaban Gemini selesai. Mengirim hasil ke StreamHub untuk validasi…"
            : "Jawaban Gemini berhenti berubah. Memeriksa hasil sebelum meminta perbaikan…");
          sendBridgeMessage({ type: "answer", phase: watch.phase, taskId: watch.taskId, text: resultText });
          return;
        }
      }

      // Do not time out or resend while Gemini is visibly generating. The timer
      // is an inactivity limit, not a hard wall-clock limit for long responses.
      if (Date.now() - watch.submittedAt > 300000 && !isGenerating()) {
        stopResponseWatch(watch);
        status("Gemini belum memberikan jawaban setelah 5 menit tanpa proses generasi aktif.");
        sendBridgeMessage({ type: "timeout", phase: watch.phase || "initial", taskId: watch.taskId,
          message: "Tidak ada jawaban Gemini selama 5 menit dan indikator generasi tidak aktif. Batch tetap dipertahankan." });
      }
    }, 900);
    watch.markSubmitted = markSubmitted;
    return watch;
  }

  function findSendButton(editor) {
    const form = editor && editor.closest ? editor.closest("form") : null;
    const roots = form ? [form, document] : [document];
    for (const root of roots) {
      const candidates = [...root.querySelectorAll("button,[role='button'],[data-testid*='send'],[data-test-id*='send']")];
      const found = candidates.find(button => {
        if (!visible(button) || button.disabled || button.getAttribute("aria-disabled") === "true") return false;
        const label = [
          button.innerText || "", button.textContent || "",
          button.getAttribute("aria-label") || "", button.getAttribute("data-tooltip") || "",
          button.getAttribute("title") || "", button.getAttribute("data-testid") || "",
          button.getAttribute("data-test-id") || "",
          button.querySelector("mat-icon")?.textContent || "",
          button.querySelector("svg")?.getAttribute("aria-label") || ""
        ].join(" ").toLowerCase();
        return /send|kirim|submit/.test(label) ||
          button.matches("[data-testid*='send'],[data-test-id*='send']");
      });
      if (found) return found;
      if (form) break;
    }
    return null;
  }

  async function clickSendWhenReady(editor, maxWaitMs = 30000) {
    const deadline = Date.now() + maxWaitMs;
    let attemptedFallback = false;
    while (Date.now() < deadline) {
      if (isGenerating()) return true;
      const currentEditor = findEditor();
      if (currentEditor && editorReady(currentEditor) && editorText(currentEditor).trim()) {
        const button = findSendButton(currentEditor);
        if (button) {
          button.click();
          // Do not report success solely because a click was dispatched.
          const sentDeadline = Date.now() + 10000;
          while (Date.now() < sentDeadline) {
            if (isGenerating()) return true;
            if (!editorReady(findEditor()) || !editorText(findEditor()).trim()) return true;
            await new Promise(resolve => setTimeout(resolve, 250));
          }
        }
        if (!attemptedFallback) {
          attemptedFallback = true;
          const form = currentEditor.closest ? currentEditor.closest("form") : null;
          if (form && typeof form.requestSubmit === "function") {
            try { form.requestSubmit(); } catch (_) {}
          } else {
            currentEditor.dispatchEvent(new KeyboardEvent("keydown", {
              key: "Enter", code: "Enter", keyCode: 13, which: 13,
              bubbles: true, cancelable: true
            }));
            currentEditor.dispatchEvent(new KeyboardEvent("keyup", {
              key: "Enter", code: "Enter", keyCode: 13, which: 13,
              bubbles: true, cancelable: true
            }));
          }
          const sentDeadline = Date.now() + 10000;
          while (Date.now() < sentDeadline) {
            if (isGenerating()) return true;
            const fresh = findEditor();
            if (!editorReady(fresh) || !editorText(fresh).trim()) return true;
            await new Promise(resolve => setTimeout(resolve, 250));
          }
        }
      }
      await new Promise(resolve => setTimeout(resolve, 350));
    }
    return false;
  }

  async function prepare(task) {
    if (!task || !task.taskId || !Array.isArray(task.items) || !task.items.length) {
      sendBridgeMessage({ type: "send_failed", phase: "initial", taskId: String(task && task.taskId || ""),
        message: "Data batch kosong atau tidak valid." });
      return false;
    }

    status("Menunggu Gemini benar-benar selesai dan siap menerima batch…");
    const idle = await waitForGeminiIdle(120000, 5000);
    if (!idle) {
      sendBridgeMessage({ type: "send_failed", phase: "initial", taskId: String(task.taskId),
        message: "Gemini masih aktif atau belum stabil setelah menunggu. Tidak ada prompt baru yang dikirim." });
      return false;
    }
    const deadline = Date.now() + 30000;
    let editor = null;
    while (Date.now() < deadline) {
      editor = findEditor();
      if (editorReady(editor)) break;
      await new Promise(resolve => setTimeout(resolve, 500));
    }

    if (!editorReady(editor)) {
      sendBridgeMessage({ type: "send_failed", phase: "initial", taskId: String(task.taskId),
        message: "Editor Gemini belum siap setelah menunggu 30 detik." });
      return false;
    }

    const prompt = String(task.prompt || "") +
      "\n\nDATA JSON (" + task.items.length + " dialog):\n" +
      JSON.stringify(task.items, null, 2);
    const previousAnswer = readLastAnswer();

    try {
      fillEditor(editor, prompt);
      const watch = armResponseWatch(task, editor, prompt, previousAnswer);
      status("Prompt batch siap. Mengirim otomatis ke Gemini…");
      const sent = await clickSendWhenReady(editor);
      if (!sent) {
        stopResponseWatch(watch);
        sendBridgeMessage({ type: "send_failed", phase: "initial", taskId: String(task.taskId),
          message: "Tombol Kirim Gemini tidak tersedia atau belum aktif setelah 30 detik." });
        return false;
      }
      if (!watch.submitted) watch.markSubmitted("programmatic_send");
      status("Batch terkirim otomatis. Menunggu jawaban Gemini…");
      sendBridgeMessage({ type: "status", taskId: String(task.taskId),
        message: "Batch terkirim otomatis. StreamHub menunggu jawaban, memvalidasi, lalu mengirim batch berikutnya." });
      console.info("[StreamHubGemini] prompt_sent_automatically", task.taskId);
      return true;
    } catch (error) {
      if (responseWatch) stopResponseWatch(responseWatch);
      sendBridgeMessage({ type: "send_failed", phase: "initial", taskId: String(task.taskId),
        message: "Gagal menyiapkan batch: " + (error && error.message || String(error)) });
      return false;
    }
  }

  function prepareCorrection(correction) {
    if (!correction || !correction.taskId || !Array.isArray(correction.items) || !correction.items.length)
      return false;

    // Gemini can replace its composer after each response. Wait for the fresh,
    // enabled composer and send button instead of failing on the first DOM snapshot.
    (async () => {
      const taskId = String(correction.taskId);
      status("Menunggu Gemini berhenti sebelum mengirim koreksi…");
      const idle = await waitForGeminiIdle(120000, 5000);
      if (!idle) {
        sendBridgeMessage({ type: "send_failed", phase: "correction", taskId,
          message: "Gemini belum berhenti setelah menunggu. Instruksi koreksi tidak dikirim agar tidak bertumpuk." });
        return;
      }
      const deadline = Date.now() + 30000;
      let editor = null;
      while (Date.now() < deadline) {
        editor = findEditor();
        if (editorReady(editor)) break;
        await new Promise(resolve => setTimeout(resolve, 400));
      }
      if (!editorReady(editor)) {
        sendBridgeMessage({ type: "send_failed", phase: "correction", taskId,
          message: "Kolom pesan Gemini belum siap setelah jawaban sebelumnya." });
        return;
      }

      const source = JSON.stringify(correction.items, null, 2);
      const previousAnswer = readLastAnswer();
      const prompt =
        "PERBAIKI JAWABAN TERJEMAHAN SEBELUMNYA. Jawaban sebelumnya gagal validasi di StreamHub. " +
        "Kembalikan hanya JSON array yang benar.\n\n" +
        "KESALAHAN VALIDASI: " + String(correction.validationError || "Format jawaban tidak sesuai.") + "\n\n" +
        "ATURAN WAJIB: keluarkan HANYA satu JSON array valid, tanpa Markdown, tanpa code fence, tanpa pembuka atau penjelasan. " +
        "Array harus berisi tepat " + correction.items.length + " objek. Setiap objek mempunyai dua kunci: i dan t. " +
        "Nilai i harus sama persis dengan setiap ID sumber, tidak boleh hilang, ganda, ditambah, atau diubah. " +
        "Nilai t harus berisi terjemahan Bahasa Indonesia yang tidak kosong. Pertahankan urutan, makna, dan nama tokoh.\n\n" +
        "JAWABAN SEBELUMNYA YANG GAGAL (jangan salin format yang salah):\n" +
        String(correction.previousAnswer || "").slice(0, 60000) + "\n\n" +
        "DATA SUMBER YANG BENAR (" + correction.items.length + " dialog):\n" + source + "\n\n" +
        "Keluarkan JSON array lengkap yang benar sekarang.";

      try {
        fillEditor(editor, prompt);
        const watch = armResponseWatch({ taskId, phase: "correction", items: correction.items }, editor, prompt, previousAnswer);
        status("Instruksi koreksi siap. Mengirim otomatis ke Gemini…");
        const sent = await clickSendWhenReady(editor);
        if (!sent) {
          stopResponseWatch(watch);
          sendBridgeMessage({ type: "send_failed", phase: "correction", taskId,
            message: "Tombol Kirim Gemini tidak tersedia atau belum aktif setelah 30 detik." });
          return;
        }
        if (!watch.submitted) watch.markSubmitted("programmatic_correction_send");
        status("Koreksi terkirim otomatis. Menunggu jawaban Gemini…");
        sendBridgeMessage({ type: "status", taskId, message: "Koreksi terkirim otomatis. StreamHub menunggu dan memvalidasi hasilnya." });
        console.info("[StreamHubGemini] correction_prompt_sent_automatically", taskId);
      } catch (error) {
        sendBridgeMessage({ type: "send_failed", phase: "correction", taskId,
          message: "Gagal mengirim perbaikan otomatis: " + (error && error.message || String(error)) });
      }
    })();
    return true;
  }
  window.StreamHubGeminiTranslation = { prepare, prepareCorrection };
  window.__STREAMHUB_GEMINI_TRANSLATION_READY__ = true;
  status("Mode otomatis aktif: batch, koreksi, validasi, dan pengiriman berikutnya berjalan otomatis.");
})();
