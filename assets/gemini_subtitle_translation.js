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

    try {
      fillEditor(editor, prompt);
      status("Prompt batch pertama sudah diisi. Silakan periksa, lalu tekan tombol Kirim Gemini secara manual. StreamHub tidak akan menekan tombol atau memproses jawaban.");
    } catch (error) {
      status("Gagal mengisi kolom pesan: " + (error && error.message || String(error)));
    }
  }

  window.StreamHubGeminiTranslation = { prepare, readiness, isEditorReady };
  window.__STREAMHUB_GEMINI_TRANSLATION_READY__ = true;
  status("Mode manual aktif: hanya persiapan prompt pertama.");
})();
