package com.github.warren_bank.webmonkey.reading;

import android.content.Context;
import android.util.Xml;

import com.github.warren_bank.webmonkey.spider.SpiderLog;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * ReadLocalEpub：本地 EPUB 导入（epub-fix1，fix2 容忍 BOM 与重复 zip 条目）。
 *
 * EPUB 本质是 zip：META-INF/container.xml 指到 OPF，OPF 的 manifest 列文件、
 * spine 定章节顺序，nav（EPUB3）/ NCX（EPUB2）给章节名，dc:title/creator/
 * description 给书名作者简介，meta cover / properties=cover-image 给封面。
 *
 * 落盘复用本地 TXT 那条已验证链，不另起一套：章节 XHTML 转纯文本后拼成
 * reading/&lt;时间戳&gt;-epub/book.txt，章节 url 仍是
 * local:&lt;目录&gt;/book.txt#start-end，ReadLocalTxt.readChapter 原样能读；
 * 书架/目录/正文/TTS/高亮全走原路。图片按引用顺序解包到同目录 img/，
 * 正文里留一行标记 [[EPUBIMG:&lt;相对路径&gt;]]，NovelUiManager 渲染时换成
 * 内嵌图片，朗读分段跳过标记行。封面解包后 coverUrl 存 file:// 本地路径，
 * ReadCover 认本地文件进书架。
 *
 * 安全：zip 条目名永不直接当文件系统路径（防路径穿越），图片/封面文件名
 * 全是生成的序号名；href 归一化后逃出包根的引用一律丢弃；条目数、单文件、
 * 图片总量、整包大小都有上限，超限明确失败不静默吞。
 */
public class ReadLocalEpub {
    public static final String MARKER_PREFIX = "[[EPUBIMG:";
    public static final String MARKER_SUFFIX = "]]";

    private static final long MAX_EPUB_BYTES = 300L * 1024 * 1024;
    private static final long MAX_TOTAL_UNCOMPRESSED = 600L * 1024 * 1024;
    private static final int MAX_ENTRIES = 10000;
    private static final int MAX_TEXT_ENTRY = 12 * 1024 * 1024;
    private static final long MAX_IMAGE_BYTES = 30L * 1024 * 1024;
    private static final long MAX_IMAGES_TOTAL = 300L * 1024 * 1024;

    private static final Pattern IMG_TAG = Pattern.compile(
            "(?is)<(?:img|image)\\b[^>]*?\\b(?:src|xlink:href|href)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')[^>]*?/?>");
    private static final Pattern HEADING = Pattern.compile(
            "(?is)<h[1-3]\\b[^>]*>(.*?)</h[1-3]>");
    private static final Pattern TITLE_TAG = Pattern.compile(
            "(?is)<title\\b[^>]*>(.*?)</title>");

    /** 正文标记行判定：整行就是一张图。NovelUiManager 渲染/TTS 共用。 */
    public static boolean isImageMarker(String line) {
        return line != null && line.startsWith(MARKER_PREFIX) && line.endsWith(MARKER_SUFFIX)
                && line.length() > MARKER_PREFIX.length() + MARKER_SUFFIX.length();
    }

    public static String markerPath(String line) {
        return line.substring(MARKER_PREFIX.length(), line.length() - MARKER_SUFFIX.length());
    }

    /** 是否 EPUB 本地书（bookUrl 带 -epub 目录）：重新分章对它不适用。 */
    public static boolean isEpubBook(ReadBook book) {
        return book != null && book.bookUrl != null && book.bookUrl.indexOf("-epub/") >= 0;
    }

    // fix2 诊断计数：BOM 剥除次数、重复条目数，导入成功日志里报内容证据。
    private static int bomStrippedCount = 0;
    private static int duplicateEntryCount = 0;

    /** 顺序解包后的条目：内容落在生成名的临时文件，条目名永不当路径。 */
    private static class EntryData {
        String name = "";
        File file;
        long size = 0;
    }

    private static class ManifestItem {
        String id = "";
        String href = "";      // 已归一化的包内路径
        String mediaType = "";
        String properties = "";
    }

    /**
     * 导入一本 EPUB：流先落临时文件再顺序解包（不用 ZipFile：Android 的
     * ZipFile 构造时遇重复条目名直接抛 Duplicate entry，坏包常见的重复
     * mimetype 会整本导不进；ZipInputStream 顺序读天然容忍，后者覆盖）。
     * 成功返回 ReadBook（local=true，章节已填），失败抛异常且清掉半成品目录。
     */
    public static ReadBook importEpub(Context ctx, String fallbackName, InputStream in) throws Exception {
        File readingDir = new File(ctx.getFilesDir(), "reading");
        if (!readingDir.exists()) readingDir.mkdirs();
        String id = System.currentTimeMillis() + "-epub";
        File bookDir = new File(readingDir, id);
        File imgDir = new File(bookDir, "img");
        if (!imgDir.mkdirs() && !imgDir.exists()) throw new Exception("建目录失败");
        File tmp = new File(bookDir, "source.epub");
        try {
            copyWithCap(in, tmp, MAX_EPUB_BYTES);
            ReadBook book = parse(ctx, fallbackName, tmp, bookDir, imgDir, id);
            // 解析完源包不再需要，删掉省空间；正文和图片都已解包。
            tmp.delete();
            return book;
        } catch (Throwable t) {
            deleteRecursive(bookDir);
            if (t instanceof Exception) throw (Exception) t;
            throw new Exception(String.valueOf(t));
        }
    }

    private static ReadBook parse(Context ctx, String fallbackName, File epubFile,
                                  File bookDir, File imgDir, String id) throws Exception {
        bomStrippedCount = 0;
        duplicateEntryCount = 0;
        File entriesDir = new File(bookDir, "entries-tmp");
        if (!entriesDir.mkdirs() && !entriesDir.exists()) throw new Exception("建目录失败");
        try {
            Map<String, EntryData> entries = loadEntries(epubFile, entriesDir);
            boolean encrypted = entries.containsKey("META-INF/encryption.xml");

            String opfPath = findOpfPath(entries);
            if (opfPath == null) throw new Exception("找不到 OPF 清单，不是标准 EPUB");
            String opfDir = dirOf(opfPath);
            byte[] opfBytes = readEntry(entries.get(opfPath), MAX_TEXT_ENTRY);
            if (opfBytes == null) throw new Exception("OPF 读取失败");

            Opf opf = parseOpf(opfBytes, opfDir);
            if (opf.spine.isEmpty()) throw new Exception("OPF spine 为空，没有章节");

            Map<String, String> tocTitles = new HashMap<String, String>();
            String tocKind = "none";
            if (opf.navHref != null && entries.containsKey(opf.navHref)) {
                parseNav(readEntry(entries.get(opf.navHref), MAX_TEXT_ENTRY), dirOf(opf.navHref), tocTitles);
                tocKind = "nav";
            }
            if (tocTitles.isEmpty() && opf.ncxHref != null && entries.containsKey(opf.ncxHref)) {
                parseNcx(readEntry(entries.get(opf.ncxHref), MAX_TEXT_ENTRY), dirOf(opf.ncxHref), tocTitles);
                tocKind = "ncx";
            }

            ImageExtractor images = new ImageExtractor(entries, imgDir, id);

            // 封面：meta cover / cover-image 属性优先，其次 guide 封面页首图，
            // 再其次文件名带 cover 的图片。封面也进 img 序号体系外单独存。
            String coverRel = extractCover(entries, opf, bookDir, id);

            StringBuilder bookText = new StringBuilder();
            List<ReadBook.ReadChapter> chapters = new ArrayList<ReadBook.ReadChapter>();
            int skipped = 0;
            String firstTitle = "";
            String firstHead = "";
            for (int i = 0; i < opf.spine.size(); i++) {
                ManifestItem item = opf.spine.get(i);
                EntryData entry = entries.get(item.href);
                if (entry == null) { skipped++; continue; }
                byte[] bytes = readEntry(entry, MAX_TEXT_ENTRY);
                if (bytes == null) { skipped++; continue; }
                String html = decodeText(bytes);
                String body = xhtmlToText(html, dirOf(item.href), images);
                String title = tocTitles.get(item.href);
                if (title == null || title.length() == 0) title = headingOf(html);
                if (title == null || title.length() == 0) title = "第" + (chapters.size() + 1) + "章";
                title = title.trim();
                if (body.trim().length() == 0) { skipped++; continue; }
                int start = bookText.length();
                bookText.append(title).append("\n\n").append(body).append("\n\n");
                int end = bookText.length();
                ReadBook.ReadChapter c = new ReadBook.ReadChapter();
                c.name = title;
                c.url = "local:" + id + "/book.txt#" + start + "-" + end;
                c.index = chapters.size();
                chapters.add(c);
                if (firstTitle.length() == 0) {
                    firstTitle = title;
                    String flat = body.replace('\n', ' ').trim();
                    firstHead = flat.length() > 60 ? flat.substring(0, 60) : flat;
                }
            }
            if (chapters.isEmpty()) throw new Exception("EPUB 没有可读章节" + (encrypted ? "（可能带 DRM 加密）" : ""));

            File bookTxt = new File(bookDir, "book.txt");
            FileOutputStream os = new FileOutputStream(bookTxt);
            try {
                os.write(bookText.toString().getBytes("UTF-8"));
            } finally {
                os.close();
            }

            ReadBook book = new ReadBook();
            book.name = opf.title.length() > 0 ? opf.title
                    : (fallbackName != null && fallbackName.length() > 0 ? fallbackName : "本地小说");
            book.author = opf.creator;
            book.intro = opf.description;
            book.bookUrl = "local:" + id + "/book.txt";
            book.local = true;
            book.sourceName = "本地 EPUB";
            book.chapters = chapters;
            book.totalChapterNum = chapters.size();
            if (coverRel != null) {
                File coverFile = new File(new File(ctx.getFilesDir(), "reading"), coverRel);
                book.coverUrl = "file://" + coverFile.getAbsolutePath();
            }
            SpiderLog.log("epub-fix1 import ok name=" + book.name + " author=" + book.author
                    + " chapters=" + chapters.size() + " images=" + images.count
                    + " imageBytes=" + images.totalBytes + " cover=" + (coverRel != null ? coverRel : "none")
                    + " toc=" + tocKind + " tocTitles=" + tocTitles.size()
                    + " spine=" + opf.spine.size() + " skipped=" + skipped
                    + " encrypted=" + encrypted
                    + " bomStripped=" + bomStrippedCount + " dupEntries=" + duplicateEntryCount
                    + " firstTitle=" + firstTitle + " firstHead=" + firstHead);
            return book;
        } finally {
            // 顺序解包的临时条目用完即删，失败时上层还会清整个 bookDir。
            deleteRecursive(entriesDir);
        }
    }

    // ---------- OPF / container ----------

    private static class Opf {
        String title = "";
        String creator = "";
        String description = "";
        String coverId = "";
        String navHref;
        String ncxHref;
        String guideCoverHref;
        List<ManifestItem> spine = new ArrayList<ManifestItem>();
        Map<String, ManifestItem> byId = new HashMap<String, ManifestItem>();
    }

    private static String findOpfPath(Map<String, EntryData> entries) {
        EntryData container = entries.get("META-INF/container.xml");
        if (container != null) {
            try {
                byte[] bytes = readEntry(container, MAX_TEXT_ENTRY);
                if (bytes != null) {
                    XmlPullParser p = newParser(bytes);
                    int ev;
                    while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                        if (ev == XmlPullParser.START_TAG && "rootfile".equals(localName(p.getName()))) {
                            String full = attr(p, "full-path");
                            if (full != null && full.length() > 0) {
                                String norm = normalizePath(urlDecode(full));
                                if (entries.containsKey(norm)) return norm;
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                SpiderLog.log("epub-fix1 container parse fail err=" + t);
            }
        }
        for (String name : entries.keySet()) {
            if (name.toLowerCase().endsWith(".opf")) return name;
        }
        return null;
    }

    private static Opf parseOpf(byte[] bytes, String opfDir) throws Exception {
        Opf opf = new Opf();
        Map<String, ManifestItem> manifest = new HashMap<String, ManifestItem>();
        List<String> spineIds = new ArrayList<String>();
        List<Boolean> spineLinear = new ArrayList<Boolean>();
        String spineTocId = null;
        XmlPullParser p = newParser(bytes);
        int ev;
        String currentMeta = null;
        while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                String tag = p.getName() == null ? "" : p.getName();
                String local = localName(tag);
                if ("item".equals(local)) {
                    ManifestItem item = new ManifestItem();
                    item.id = str(attr(p, "id"));
                    item.href = resolve(opfDir, str(attr(p, "href")));
                    item.mediaType = str(attr(p, "media-type"));
                    item.properties = str(attr(p, "properties"));
                    if (item.id.length() > 0 && item.href != null) {
                        manifest.put(item.id, item);
                        if (item.properties.indexOf("nav") >= 0) opf.navHref = item.href;
                        if ("application/x-dtbncx+xml".equals(item.mediaType)) opf.ncxHref = item.href;
                    }
                } else if ("itemref".equals(local)) {
                    String idref = attr(p, "idref");
                    if (idref != null) {
                        spineIds.add(idref);
                        spineLinear.add(!"no".equals(attr(p, "linear")));
                    }
                } else if ("spine".equals(local)) {
                    spineTocId = attr(p, "toc");
                } else if ("meta".equals(local)) {
                    if ("cover".equals(attr(p, "name"))) opf.coverId = str(attr(p, "content"));
                } else if ("reference".equals(local)) {
                    if ("cover".equals(attr(p, "type"))) {
                        opf.guideCoverHref = resolve(opfDir, stripFragment(str(attr(p, "href"))));
                    }
                } else if (tag.endsWith(":title") || "title".equals(local)) {
                    currentMeta = "title";
                } else if (tag.endsWith(":creator") || "creator".equals(local)) {
                    currentMeta = "creator";
                } else if (tag.endsWith(":description") || "description".equals(local)) {
                    currentMeta = "description";
                }
            } else if (ev == XmlPullParser.TEXT && currentMeta != null) {
                String text = p.getText() == null ? "" : p.getText().trim();
                if (text.length() > 0) {
                    if ("title".equals(currentMeta) && opf.title.length() == 0) opf.title = text;
                    else if ("creator".equals(currentMeta) && opf.creator.length() == 0) opf.creator = text;
                    else if ("description".equals(currentMeta) && opf.description.length() == 0) {
                        opf.description = stripTags(text);
                    }
                }
            } else if (ev == XmlPullParser.END_TAG) {
                currentMeta = null;
            }
        }
        opf.byId = manifest;
        if (opf.ncxHref == null && spineTocId != null && manifest.containsKey(spineTocId)) {
            opf.ncxHref = manifest.get(spineTocId).href;
        }
        // spine 顺序即阅读顺序；linear=no 是封面/广告等非线性页，跳过。
        // 若全被跳过（不规范的包），退回全部 spine 项，别导成空书。
        for (int pass = 0; pass < 2 && opf.spine.isEmpty(); pass++) {
            for (int i = 0; i < spineIds.size(); i++) {
                if (pass == 0 && !spineLinear.get(i)) continue;
                ManifestItem item = manifest.get(spineIds.get(i));
                if (item == null) continue;
                if (item.mediaType.indexOf("html") < 0 && !item.href.toLowerCase().endsWith(".xhtml")
                        && !item.href.toLowerCase().endsWith(".html") && !item.href.toLowerCase().endsWith(".htm")) {
                    continue;
                }
                opf.spine.add(item);
            }
        }
        return opf;
    }

    // ---------- nav / NCX 章节名 ----------

    private static void parseNav(byte[] bytes, String navDir, Map<String, String> out) {
        if (bytes == null) return;
        try {
            XmlPullParser p = newParser(bytes);
            int ev;
            String pendingHref = null;
            StringBuilder text = new StringBuilder();
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "a".equals(localName(p.getName()))) {
                    pendingHref = resolve(navDir, stripFragment(str(attr(p, "href"))));
                    text.setLength(0);
                } else if (ev == XmlPullParser.TEXT && pendingHref != null) {
                    text.append(p.getText());
                } else if (ev == XmlPullParser.END_TAG && "a".equals(localName(p.getName()))
                        && pendingHref != null) {
                    String title = text.toString().trim();
                    if (title.length() > 0 && !out.containsKey(pendingHref)) out.put(pendingHref, title);
                    pendingHref = null;
                }
            }
        } catch (Throwable t) {
            SpiderLog.log("epub-fix1 nav parse fail err=" + t);
        }
    }

    private static void parseNcx(byte[] bytes, String ncxDir, Map<String, String> out) {
        if (bytes == null) return;
        try {
            XmlPullParser p = newParser(bytes);
            int ev;
            String pendingTitle = null;
            boolean inLabel = false;
            boolean inText = false;
            while ((ev = p.next()) != XmlPullParser.END_DOCUMENT) {
                String local = p.getName() == null ? "" : localName(p.getName());
                if (ev == XmlPullParser.START_TAG) {
                    if ("navLabel".equals(local)) inLabel = true;
                    else if ("text".equals(local) && inLabel) inText = true;
                    else if ("content".equals(local)) {
                        String href = resolve(ncxDir, stripFragment(str(attr(p, "src"))));
                        if (href != null && pendingTitle != null && pendingTitle.length() > 0
                                && !out.containsKey(href)) {
                            out.put(href, pendingTitle);
                        }
                        pendingTitle = null;
                    }
                } else if (ev == XmlPullParser.TEXT && inText) {
                    pendingTitle = p.getText() == null ? null : p.getText().trim();
                } else if (ev == XmlPullParser.END_TAG) {
                    if ("navLabel".equals(local)) inLabel = false;
                    else if ("text".equals(local)) inText = false;
                }
            }
        } catch (Throwable t) {
            SpiderLog.log("epub-fix1 ncx parse fail err=" + t);
        }
    }

    // ---------- 封面与图片解包 ----------

    private static String extractCover(Map<String, EntryData> entries, Opf opf,
                                       File bookDir, String id) {
        String coverPath = null;
        if (opf.coverId.length() > 0 && opf.byId.containsKey(opf.coverId)) {
            coverPath = opf.byId.get(opf.coverId).href;
        }
        if (coverPath == null) {
            for (ManifestItem item : opf.byId.values()) {
                if (item.properties.indexOf("cover-image") >= 0) { coverPath = item.href; break; }
            }
        }
        if (coverPath == null && opf.guideCoverHref != null && entries.containsKey(opf.guideCoverHref)) {
            // guide 封面指向的是 xhtml 页，取页里第一张图。
            try {
                byte[] bytes = readEntry(entries.get(opf.guideCoverHref), MAX_TEXT_ENTRY);
                if (bytes != null) {
                    Matcher m = IMG_TAG.matcher(decodeText(bytes));
                    if (m.find()) {
                        String src = m.group(1) != null ? m.group(1) : m.group(2);
                        coverPath = resolve(dirOf(opf.guideCoverHref), stripFragment(src));
                    }
                }
            } catch (Throwable ignored) {}
        }
        if (coverPath == null) {
            for (String name : entries.keySet()) {
                String lower = name.toLowerCase();
                if (lower.indexOf("cover") >= 0 && isImagePath(lower)) { coverPath = name; break; }
            }
        }
        if (coverPath == null || !entries.containsKey(coverPath) || !isImagePath(coverPath.toLowerCase())) {
            return null;
        }
        String ext = extOf(coverPath);
        File coverFile = new File(bookDir, "cover" + ext);
        try {
            if (!copyEntry(entries.get(coverPath), coverFile, MAX_IMAGE_BYTES)) return null;
            return id + "/cover" + ext;
        } catch (Throwable t) {
            SpiderLog.log("epub-fix1 cover extract fail path=" + coverPath + " err=" + t);
            return null;
        }
    }

    private static class ImageExtractor {
        private final Map<String, EntryData> entries;
        private final File imgDir;
        private final String bookId;
        private final Map<String, String> done = new HashMap<String, String>();
        int count = 0;
        long totalBytes = 0;

        ImageExtractor(Map<String, EntryData> entries, File imgDir, String bookId) {
            this.entries = entries;
            this.imgDir = imgDir;
            this.bookId = bookId;
        }

        /** 包内图片路径 -> 正文标记行；不支持/超限/找不到返回 null（调用方丢弃该图）。 */
        String markerFor(String zipPath) {
            if (zipPath == null) return null;
            String rel = done.get(zipPath);
            if (rel != null) return MARKER_PREFIX + rel + MARKER_SUFFIX;
            EntryData entry = entries.get(zipPath);
            if (entry == null || !isImagePath(zipPath.toLowerCase())) {
                SpiderLog.log("epub-fix1 image skip path=" + zipPath + " found=" + (entry != null));
                return null;
            }
            if (entry.size > MAX_IMAGE_BYTES || totalBytes + Math.max(0, entry.size) > MAX_IMAGES_TOTAL) {
                SpiderLog.log("epub-fix1 image skip too big path=" + zipPath + " size=" + entry.size);
                return null;
            }
            String name = String.format(Locale.US, "%04d", count + 1) + extOf(zipPath);
            File out = new File(imgDir, name);
            try {
                if (!copyEntry(entry, out, MAX_IMAGE_BYTES)) return null;
            } catch (Throwable t) {
                SpiderLog.log("epub-fix1 image extract fail path=" + zipPath + " err=" + t);
                return null;
            }
            count++;
            totalBytes += out.length();
            rel = bookId + "/img/" + name;
            done.put(zipPath, rel);
            return MARKER_PREFIX + rel + MARKER_SUFFIX;
        }
    }

    // ---------- XHTML 转文本（保图片顺序） ----------

    private static String xhtmlToText(String html, String baseDir, ImageExtractor images) {
        String s = html;
        // 只取 body，head 里的 title/style 不进正文。
        Matcher body = Pattern.compile("(?is)<body\\b[^>]*>(.*)</body>").matcher(s);
        if (body.find()) s = body.group(1);
        s = s.replaceAll("(?is)<script\\b[^>]*>.*?</script>", "");
        s = s.replaceAll("(?is)<style\\b[^>]*>.*?</style>", "");
        // 图片先换成标记行（独占一行），顺序与原文一致。
        Matcher img = IMG_TAG.matcher(s);
        StringBuffer sb = new StringBuffer();
        while (img.find()) {
            String src = img.group(1) != null ? img.group(1) : img.group(2);
            String marker = null;
            if (src != null && !src.startsWith("data:")) {
                marker = images.markerFor(resolve(baseDir, stripFragment(src.trim())));
            }
            img.appendReplacement(sb, Matcher.quoteReplacement(marker == null ? "" : "\n" + marker + "\n"));
        }
        img.appendTail(sb);
        s = sb.toString();
        // 块级标签断行，行内标签直接去。
        s = s.replaceAll("(?i)<br\\s*/?>", "\n");
        s = s.replaceAll("(?i)</(p|div|h[1-6]|li|tr|blockquote|section|article|header|footer|table|ul|ol)>", "\n");
        s = s.replaceAll("(?i)<(p|div|h[1-6]|li|blockquote|section|article)\\b[^>]*>", "\n");
        s = stripTags(s);
        s = decodeEntities(s);
        // 清理：行首尾空白、连续空行压成一段空行，标记行原样保留。
        String[] lines = s.split("\n");
        StringBuilder out = new StringBuilder();
        boolean lastBlank = true;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].replaceAll("^[\\s\\u3000]+|[\\s\\u3000]+$", "");
            if (line.length() == 0) {
                if (!lastBlank) out.append("\n");
                lastBlank = true;
            } else {
                out.append(line).append("\n");
                lastBlank = false;
            }
        }
        return out.toString().trim();
    }

    private static String headingOf(String html) {
        Matcher h = HEADING.matcher(html);
        if (h.find()) {
            String t = decodeEntities(stripTags(h.group(1))).trim();
            if (t.length() > 0 && t.length() <= 80) return t;
        }
        Matcher t = TITLE_TAG.matcher(html);
        if (t.find()) {
            String title = decodeEntities(stripTags(t.group(1))).trim();
            if (title.length() > 0 && title.length() <= 80) return title;
        }
        return null;
    }

    private static String stripTags(String s) {
        return s == null ? "" : s.replaceAll("(?s)<[^>]+>", "");
    }

    private static String decodeEntities(String s) {
        if (s == null) return "";
        String out = s.replace("&nbsp;", " ").replace("&#160;", " ")
                .replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'");
        Matcher m = Pattern.compile("&#(x[0-9a-fA-F]+|\\d+);").matcher(out);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String code = m.group(1);
            int cp;
            try {
                cp = code.startsWith("x") ? Integer.parseInt(code.substring(1), 16)
                        : Integer.parseInt(code, 10);
            } catch (Throwable t) {
                cp = -1;
            }
            String rep = (cp > 0 && cp < 0x110000) ? new String(Character.toChars(cp)) : "";
            m.appendReplacement(sb, Matcher.quoteReplacement(rep));
        }
        m.appendTail(sb);
        return sb.toString().replace("&amp;", "&");
    }

    // ---------- 路径与 IO 工具 ----------

    /** 包内路径归一化：统一斜杠、消 . 和 ..；逃出包根返回带 ../ 的原样供上层拒绝。 */
    static String normalizePath(String path) {
        if (path == null) return "";
        String[] parts = path.replace('\\', '/').split("/");
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.length() == 0 || ".".equals(part)) continue;
            if ("..".equals(part)) {
                if (!out.isEmpty() && !"..".equals(out.get(out.size() - 1))) {
                    out.remove(out.size() - 1);
                } else {
                    out.add("..");
                }
            } else {
                out.add(part);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < out.size(); i++) {
            if (i > 0) sb.append('/');
            sb.append(out.get(i));
        }
        return sb.toString();
    }

    /** 相对 href 解析到包内路径；外链/逃出包根返回 null。 */
    private static String resolve(String baseDir, String href) {
        if (href == null) return null;
        String h = href.trim();
        if (h.length() == 0 || h.startsWith("http:") || h.startsWith("https:")
                || h.startsWith("data:") || h.startsWith("mailto:")) return null;
        h = urlDecode(h);
        String joined = h.startsWith("/") ? h.substring(1)
                : (baseDir == null || baseDir.length() == 0 ? h : baseDir + "/" + h);
        String norm = normalizePath(joined);
        if (norm.length() == 0 || norm.startsWith("../") || "..".equals(norm)) return null;
        return norm;
    }

    private static String dirOf(String path) {
        if (path == null) return "";
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(0, slash) : "";
    }

    private static String stripFragment(String href) {
        if (href == null) return null;
        int hash = href.indexOf('#');
        return hash >= 0 ? href.substring(0, hash) : href;
    }

    private static String urlDecode(String s) {
        try {
            return java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8");
        } catch (Throwable t) {
            return s;
        }
    }

    private static boolean isImagePath(String lowerPath) {
        return lowerPath.endsWith(".jpg") || lowerPath.endsWith(".jpeg")
                || lowerPath.endsWith(".png") || lowerPath.endsWith(".gif")
                || lowerPath.endsWith(".webp") || lowerPath.endsWith(".bmp");
    }

    private static String extOf(String path) {
        String lower = path.toLowerCase();
        int dot = lower.lastIndexOf('.');
        if (dot < 0) return ".jpg";
        String ext = lower.substring(dot);
        return ext.equals(".jpeg") ? ".jpg" : ext;
    }

    private static XmlPullParser newParser(byte[] bytes) throws Exception {
        XmlPullParser p = Xml.newPullParser();
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false);
        p.setInput(new StringReader(decodeText(bytes)));
        return p;
    }

    /**
     * 按 XML 声明的 encoding 解码，缺省 UTF-8；中文旧包常见 GBK 也认。
     * fix2：先剥 BOM 再解码——UTF-8 BOM 解出来是 U+FEFF 贴在 <?xml 前，
     * XmlPullParser 直接报 Unexpected token @1:2（茶经实测）；UTF-16 的
     * BOM 同时决定字节序。container/OPF/nav/NCX/XHTML 全走这里，一处兼容。
     */
    private static String decodeText(byte[] bytes) {
        if (bytes == null) return "";
        int off = 0;
        String bomCharset = null;
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            off = 3;
            bomCharset = "UTF-8";
        } else if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            off = 2;
            bomCharset = "UTF-16LE";
        } else if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            off = 2;
            bomCharset = "UTF-16BE";
        }
        if (off > 0) bomStrippedCount++;
        String head = new String(bytes, off, Math.min(bytes.length - off, 200),
                java.nio.charset.Charset.forName("ISO-8859-1"));
        String charset = bomCharset != null ? bomCharset : "UTF-8";
        if (bomCharset == null) {
            Matcher m = Pattern.compile("(?i)encoding\\s*=\\s*[\"']([^\"']+)[\"']").matcher(head);
            if (m.find()) charset = m.group(1);
        }
        String text;
        try {
            text = new String(bytes, off, bytes.length - off, charset);
        } catch (Throwable t) {
            try {
                text = new String(bytes, off, bytes.length - off, "UTF-8");
            } catch (Throwable t2) {
                text = new String(bytes, off, bytes.length - off);
            }
        }
        // 双保险：声明编码与实际不符时解出的 U+FEFF 也剥掉，别喂给 parser。
        int start = 0;
        while (start < text.length() && text.charAt(start) == '\uFEFF') start++;
        if (start > 0) {
            if (off == 0) bomStrippedCount++;
            text = text.substring(start);
        }
        return text;
    }

    private static String localName(String name) {
        if (name == null) return "";
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    private static String attr(XmlPullParser p, String name) {
        for (int i = 0; i < p.getAttributeCount(); i++) {
            String an = p.getAttributeName(i);
            if (name.equals(an) || name.equals(localName(an))) return p.getAttributeValue(i);
        }
        return null;
    }

    private static String str(String s) {
        return s == null ? "" : s;
    }

    /**
     * 顺序解包全部条目到生成名临时文件。重复条目名容忍：后者覆盖前者
     * （删旧临时文件），计数并打日志；mimetype 重复不再整本失败。
     * 条目数/解压总量上限与 fix1 一致，超限明确失败。
     */
    private static Map<String, EntryData> loadEntries(File epubFile, File entriesDir) throws Exception {
        Map<String, EntryData> entries = new HashMap<String, EntryData>();
        ZipInputStream zin = new ZipInputStream(new FileInputStream(epubFile));
        try {
            long totalUncompressed = 0;
            int entryCount = 0;
            int seq = 0;
            byte[] buf = new byte[16384];
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ENTRIES) throw new Exception("EPUB 条目过多");
                if (e.isDirectory()) continue;
                String name = normalizePath(e.getName());
                File out = new File(entriesDir, String.format(Locale.US, "%05d", seq++));
                long size = 0;
                FileOutputStream os = new FileOutputStream(out);
                try {
                    int n;
                    while ((n = zin.read(buf)) != -1) {
                        size += n;
                        totalUncompressed += n;
                        if (totalUncompressed > MAX_TOTAL_UNCOMPRESSED) {
                            throw new Exception("EPUB 解压后过大");
                        }
                        os.write(buf, 0, n);
                    }
                } finally {
                    try { os.close(); } catch (Throwable ignored) {}
                }
                EntryData data = new EntryData();
                data.name = name;
                data.file = out;
                data.size = size;
                EntryData old = entries.put(name, data);
                if (old != null) {
                    duplicateEntryCount++;
                    if (old.file != null) old.file.delete();
                    SpiderLog.log("epub-fix2 duplicate entry tolerated name=" + name
                            + " dupCount=" + duplicateEntryCount + " keptSize=" + size);
                }
            }
        } finally {
            try { zin.close(); } catch (Throwable ignored) {}
        }
        SpiderLog.log("epub-fix2 entries loaded count=" + entries.size()
                + " dupEntries=" + duplicateEntryCount);
        return entries;
    }

    private static byte[] readEntry(EntryData entry, int cap) throws Exception {
        if (entry == null) return null;
        if (entry.size > cap) throw new Exception("EPUB 内文件过大：" + entry.name);
        InputStream in = new FileInputStream(entry.file);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            long total = 0;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > cap) throw new Exception("EPUB 内文件过大：" + entry.name);
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static boolean copyEntry(EntryData entry, File out, long cap) throws Exception {
        InputStream in = new FileInputStream(entry.file);
        FileOutputStream os = new FileOutputStream(out);
        try {
            byte[] buf = new byte[16384];
            int n;
            long total = 0;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > cap) {
                    os.close();
                    out.delete();
                    return false;
                }
                os.write(buf, 0, n);
            }
            return true;
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
            try { os.close(); } catch (Throwable ignored) {}
        }
    }

    private static void copyWithCap(InputStream in, File out, long cap) throws Exception {
        FileOutputStream os = new FileOutputStream(out);
        try {
            byte[] buf = new byte[16384];
            int n;
            long total = 0;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > cap) throw new Exception("EPUB 文件过大（上限 300MB）");
                os.write(buf, 0, n);
            }
            if (total == 0) throw new Exception("文件为空");
        } finally {
            try { os.close(); } catch (Throwable ignored) {}
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (int i = 0; i < kids.length; i++) deleteRecursive(kids[i]);
        }
        f.delete();
    }
}
