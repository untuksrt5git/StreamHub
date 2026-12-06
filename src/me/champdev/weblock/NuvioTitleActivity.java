package me.champdev.weblock;

/** Nuvio catalog detail: keeps the shared metadata/episode UI but hides website-source shortcuts. */
public final class NuvioTitleActivity extends TitleActivity {
    @Override boolean tabs() { return false; }
}
