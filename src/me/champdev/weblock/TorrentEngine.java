package me.champdev.weblock;

import android.content.Context;
import com.frostwire.jlibtorrent.*;
import com.frostwire.jlibtorrent.swig.torrent_flags_t;

import org.json.JSONArray;

import java.io.*;
import java.net.*;
import java.util.Locale;
import java.util.HashSet;
import java.util.Set;

/**
 * On-device BitTorrent engine and small HTTP Range bridge for the existing Media3 player.
 * A single active torrent is kept in the app process; data is served only on loopback.
 */
public final class TorrentEngine {
    private static final Object LOCK = new Object();
    private static SessionManager session;
    private static TorrentHandle active;
    private static TorrentInfo activeInfo;
    private static File activeDir;
    private static int activeFile = -1;
    private static ServerSocket server;
    private static volatile boolean serving;

    private TorrentEngine() {}

    public static String startStream(Context context, String infoHash, int fileIndex, JSONArray trackers) throws Exception {
        if (infoHash == null || !infoHash.matches("(?i)[0-9a-f]{40}")) throw new IllegalArgumentException("InfoHash tidak valid");
        synchronized (LOCK) {
            ensureSession();
            if (active == null || !active.isValid() || !infoHash.equalsIgnoreCase(activeInfo.infoHashV1().toHex())) {
                if (!session.isDhtRunning()) {
                    try { session.startDht(); } catch (Throwable ignored) {}
                }
                String magnet = buildMagnet(infoHash, trackers);
                int trackerCount = countTrackers(magnet);
                File temp = new File(context.getCacheDir(), "torrent-metadata");
                if (!temp.exists() && !temp.mkdirs()) throw new IOException("Folder metadata torrent tidak dapat dibuat");
                // First attempt uses Torrentio's trackers plus public fallbacks. If the
                // swarm is slow to announce, give DHT another bootstrap interval and retry.
                byte[] metadata = session.fetchMagnet(magnet, 60, temp);
                if (metadata == null) {
                    try { session.startDht(); } catch (Throwable ignored) {}
                    Thread.sleep(8000L);
                    metadata = session.fetchMagnet(magnet, 60, temp);
                }
                if (metadata == null) {
                    long nodes = 0L;
                    try { nodes = session.dhtNodes(); } catch (Throwable ignored) {}
                    throw new IOException("Metadata torrent tidak diterima setelah 120 detik. Tracker dicoba: "
                        + trackerCount + ", node DHT: " + nodes
                        + (nodes == 0 ? ". DHT belum menemukan node; jaringan/UDP mungkin diblokir."
                                      : ". DHT aktif, tetapi swarm belum mengirim metadata (peer tidak aktif atau tidak terjangkau)."));
                }
                TorrentInfo ti = TorrentInfo.bdecode(metadata);
                if (ti == null || !ti.isValid()) throw new IOException("Metadata torrent tidak valid");
                File dir = new File(context.getFilesDir(), "torrent-data");
                if (!dir.exists() && !dir.mkdirs()) throw new IOException("Tidak dapat membuat folder torrent");
                Priority[] priorities = Priority.array(Priority.IGNORE, ti.numFiles());
                int chosen = fileIndex;
                if (chosen < 0 || chosen >= ti.numFiles()) chosen = findVideo(ti.files());
                if (chosen < 0 || chosen >= ti.numFiles()) throw new IOException("Torrent tidak memiliki file video yang dapat dipilih");
                priorities[chosen] = Priority.NORMAL;
                session.download(ti, dir, null, priorities, null, new torrent_flags_t());
                // download() queues async_add_torrent; the handle is not guaranteed to
                // exist on the very next line. Wait briefly for the ADD_TORRENT alert
                // to be processed instead of treating this normal race as a failure.
                TorrentHandle added = null;
                long addDeadline = System.currentTimeMillis() + 15000L;
                while (added == null && System.currentTimeMillis() < addDeadline) {
                    added = session.find(ti.infoHashV1());
                    if (added == null) Thread.sleep(200L);
                }
                if (added == null || !added.isValid()) {
                    throw new IOException("Torrent metadata ditemukan, tetapi libtorrent belum menambahkan torrent ke session (timeout 15 detik)");
                }
                activeInfo = ti;
                active = added;
                activeDir = dir;
                activeFile = chosen;
            } else if (fileIndex >= 0 && fileIndex < activeInfo.numFiles() && fileIndex != activeFile) {
                Priority[] priorities = Priority.array(Priority.IGNORE, activeInfo.numFiles());
                priorities[fileIndex] = Priority.NORMAL;
                active.prioritizeFiles(priorities);
                activeFile = fileIndex;
            }
            if (active == null || !active.isValid()) throw new IOException("Torrent gagal ditambahkan ke session");
            FileStorage fs = activeInfo.files();
            File video = new File(fs.filePath(activeFile, activeDir.getAbsolutePath()));
            File parent = video.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            ensureHttpServer();
            return "http://127.0.0.1:" + server.getLocalPort() + "/video";
        }
    }

    private static void ensureSession() {
        if (session != null && session.isRunning()) return;
        session = new SessionManager();
        session.start();
    }

    private static String buildMagnet(String hash, JSONArray trackers) {
        StringBuilder b = new StringBuilder("magnet:?xt=urn:btih:").append(hash);
        Set<String> added = new HashSet<>();
        if (trackers != null) for (int i=0;i<trackers.length();i++) {
            String source = trackers.optString(i, "").trim();
            if (source.startsWith("tracker:")) source = source.substring(8);
            appendTracker(b, added, source);
        }
        // Torrentio can return no usable trackers for some streams. Add several
        // public announce endpoints so discovery does not depend on a single source.
        String[] fallback = new String[]{
            "udp://tracker.opentrackr.org:1337/announce",
            "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce",
            "udp://exodus.desync.com:6969/announce",
            "udp://tracker1.bt.moack.co.kr:80/announce",
            "https://tracker.tamersunion.org:443/announce"
        };
        for (String tracker : fallback) appendTracker(b, added, tracker);
        return b.toString();
    }

    private static void appendTracker(StringBuilder b, Set<String> added, String source) {
        if (source == null || source.isEmpty()) return;
        if (!(source.startsWith("udp://") || source.startsWith("http://") || source.startsWith("https://"))) return;
        if (!added.add(source)) return;
        try { b.append("&tr=").append(java.net.URLEncoder.encode(source, "UTF-8")); }
        catch (Exception ignored) {}
    }

    private static int countTrackers(String magnet) {
        int count = 0, pos = 0;
        while ((pos = magnet.indexOf("&tr=", pos)) >= 0) { count++; pos += 4; }
        return count;
    }

    private static int findVideo(FileStorage fs) {
        int best = -1; long size = 0;
        for (int i=0;i<fs.numFiles();i++) {
            String n = fs.fileName(i).toLowerCase(Locale.ROOT);
            if (n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".webm") || n.endsWith(".avi") || n.endsWith(".mov") || n.endsWith(".m4v")) {
                if (fs.fileSize(i) > size) { best=i; size=fs.fileSize(i); }
            }
        }
        return best;
    }

    private static void ensureHttpServer() throws IOException {
        if (server != null && !server.isClosed()) return;
        server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        serving = true;
        Thread t = new Thread(() -> {
            while (serving && server != null && !server.isClosed()) {
                try {
                    final Socket socket = server.accept();
                    Thread worker = new Thread(() -> serve(socket), "StreamHub-Torrent-HTTP");
                    worker.setDaemon(true); worker.start();
                } catch (IOException e) { if (serving) android.util.Log.e("StreamHubTorrent", "HTTP accept", e); }
            }
        }, "StreamHub-Torrent-Server");
        t.setDaemon(true); t.start();
    }

    private static void serve(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(15000);
            BufferedReader reader = new BufferedReader(new InputStreamReader(s.getInputStream(), "ISO-8859-1"));
            String line = reader.readLine();
            if (line == null) return;
            boolean head = line.startsWith("HEAD ");
            long start=0, end=-1;
            boolean rangeRequested=false;
            String h;
            while ((h=reader.readLine()) != null && !h.isEmpty()) {
                if (h.toLowerCase(Locale.ROOT).startsWith("range:")) {
                    rangeRequested=true;
                    String v=h.substring(h.indexOf(':')+1).trim();
                    if (v.startsWith("bytes=")) {
                        String[] p=v.substring(6).split("-",2);
                        try { start=Long.parseLong(p[0]); if(p.length>1&&!p[1].isEmpty())end=Long.parseLong(p[1]); } catch(Exception ignored) {}
                    }
                }
            }
            TorrentInfo ti; TorrentHandle th; File dir; int index;
            synchronized (LOCK) { ti=activeInfo; th=active; dir=activeDir; index=activeFile; }
            if (ti==null || th==null || !th.isValid()) { writeError(s,503,"Torrent belum siap"); return; }
            FileStorage fs=ti.files();
            long size=fs.fileSize(index);
            if (start<0 || start>=size) { writeError(s,416,"Range tidak valid"); return; }
            if (end<start || end>=size) end=size-1;
            long length=end-start+1;
            OutputStream out=s.getOutputStream();
            String status=rangeRequested?"206 Partial Content":"200 OK";
            String mime=contentType(fs.fileName(index));
            String headers="HTTP/1.1 "+status+"\r\nAccept-Ranges: bytes\r\nContent-Type: "+mime+"\r\nContent-Length: "+length+"\r\n";
            if(rangeRequested) headers+="Content-Range: bytes "+start+"-"+end+"/"+size+"\r\n";
            headers+="Connection: close\r\n\r\n";
            out.write(headers.getBytes("ISO-8859-1")); out.flush();
            if(head) return;
            String path=fs.filePath(index,dir.getAbsolutePath());
            File dataFile=new File(path);
            long fileDeadline=System.currentTimeMillis()+15000L;
            while(!dataFile.exists() && System.currentTimeMillis()<fileDeadline && !s.isClosed()) Thread.sleep(100L);
            if(!dataFile.exists()) throw new FileNotFoundException("File torrent belum dibuat oleh libtorrent: "+dataFile.getName());
            RandomAccessFile file=new RandomAccessFile(dataFile,"r");
            long torrentOffset=fs.fileOffset(index);
            int pieceLength=fs.pieceLength();
            byte[] buffer=new byte[64*1024];
            long pos=start, remaining=length;
            while(remaining>0 && !s.isClosed()) {
                int piece=(int)((torrentOffset+pos)/pieceLength);
                if(!th.havePiece(piece)) {
                    th.setPieceDeadline(piece, 0);
                    long until=System.currentTimeMillis()+120000;
                    while(!th.havePiece(piece) && System.currentTimeMillis()<until && !s.isClosed()) Thread.sleep(250);
                    if(!th.havePiece(piece)) throw new IOException("Menunggu potongan torrent terlalu lama");
                }
                long pieceRemaining=pieceLength-((torrentOffset+pos)%pieceLength);
                int count=(int)Math.min(Math.min(buffer.length,remaining),pieceRemaining);
                file.seek(pos);
                int n=file.read(buffer,0,count);
                if(n<0) throw new EOFException("Data video belum tersedia");
                out.write(buffer,0,n); out.flush();
                pos+=n; remaining-=n;
            }
            file.close();
        } catch (Exception e) { android.util.Log.w("StreamHubTorrent","HTTP stream ended: "+e.getMessage()); }
    }

    private static String contentType(String name) {
        String n=name==null?"":name.toLowerCase(Locale.ROOT);
        if(n.endsWith(".mkv")) return "video/x-matroska";
        if(n.endsWith(".webm")) return "video/webm";
        if(n.endsWith(".avi")) return "video/x-msvideo";
        if(n.endsWith(".mov")) return "video/quicktime";
        if(n.endsWith(".m4v")) return "video/x-m4v";
        if(n.endsWith(".mp4")) return "video/mp4";
        return "application/octet-stream";
    }

    private static void writeError(Socket s,int code,String message) throws IOException {
        byte[] b=message.getBytes("UTF-8");
        OutputStream o=s.getOutputStream();
        o.write(("HTTP/1.1 "+code+" Error\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "+b.length+"\r\nConnection: close\r\n\r\n").getBytes("ISO-8859-1"));
        o.write(b); o.flush();
    }
}
