package com.ola1de.novaprofiles;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * On-device binary AndroidManifest.xml / resources.arsc package
 * renamer for same-profile clones (v0.8). Written from the AXML/ARSC
 * format spec for NovaProfiles — no third-party code.
 *
 * Rewrites every string-pool entry that is the old package name or
 * starts with it (provider authorities, defined permissions, intent
 * actions, meta-data values), renames the arsc package chunk, sets
 * the application label, and drops sharedUserId (a clone can never
 * share the original's uid). Class names in dex are untouched: the
 * clone keeps the original's code identity, only its package
 * identity changes — which is exactly why signature/Play Integrity
 * apps may refuse to run (labelled in the compatibility scan).
 */
final class AxmlRewriter {

    private AxmlRewriter() {
    }

    static String transform(String s, String oldPkg, String newPkg) {
        if (s == null) return null;
        if (s.equals(oldPkg)) return newPkg;
        if (s.startsWith(oldPkg + ".")) {
            return newPkg + s.substring(oldPkg.length());
        }
        if (s.startsWith(oldPkg + ":")) {
            return newPkg + s.substring(oldPkg.length());
        }
        if (s.contains(oldPkg + ".")) {
            return s.replace(oldPkg + ".", newPkg + ".");
        }
        return s;
    }

    // ---------- little-endian helpers ----------

    static int u16(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8);
    }

    static int u32(byte[] b, int o) {
        return (b[o] & 0xff) | ((b[o + 1] & 0xff) << 8)
                | ((b[o + 2] & 0xff) << 16) | ((b[o + 3] & 0xff) << 24);
    }

    static void p16(byte[] b, int o, int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >> 8);
    }

    static void p32(byte[] b, int o, int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >> 8);
        b[o + 2] = (byte) (v >> 16);
        b[o + 3] = (byte) (v >> 24);
    }

    static void w16(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write((v >> 8) & 0xff);
    }

    static void w32(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write((v >> 8) & 0xff);
        o.write((v >> 16) & 0xff);
        o.write((v >> 24) & 0xff);
    }

    // ---------- string pool ----------

    static final class Pool {
        List<String> strings = new ArrayList<>();
        boolean utf8;
        int styleCount;
        byte[] styles; // raw style data, kept verbatim (rare in manifests)

        int indexOf(String s) {
            return strings.indexOf(s);
        }

        int ensure(String s) {
            int i = strings.indexOf(s);
            if (i >= 0) return i;
            strings.add(s);
            return strings.size() - 1;
        }
    }

    static Pool readPool(byte[] b, int off) {
        Pool p = new Pool();
        int headerSize = u16(b, off + 2);
        int size = u32(b, off + 4);
        int stringCount = u32(b, off + 8);
        p.styleCount = u32(b, off + 12);
        int flags = u32(b, off + 16);
        int stringsStart = u32(b, off + 20);
        int stylesStart = u32(b, off + 24);
        p.utf8 = (flags & 0x100) != 0;
        int offsetsAt = off + headerSize;
        for (int i = 0; i < stringCount; i++) {
            int so = off + stringsStart + u32(b, offsetsAt + i * 4);
            p.strings.add(p.utf8 ? readUtf8(b, so) : readUtf16(b, so));
        }
        if (p.styleCount > 0 && stylesStart > 0) {
            int styleOff = off + stylesStart;
            int styleLen = off + size - styleOff;
            if (styleLen > 0) {
                p.styles = new byte[styleLen];
                System.arraycopy(b, styleOff, p.styles, 0, styleLen);
            }
        }
        return p;
    }

    private static String readUtf8(byte[] b, int o) {
        int[] pos = {o};
        readLen8(b, pos); // utf16 length
        int byteLen = readLen8(b, pos);
        return new String(b, pos[0], byteLen, StandardCharsets.UTF_8);
    }

    private static int readLen8(byte[] b, int[] pos) {
        int v = b[pos[0]++] & 0xff;
        if ((v & 0x80) != 0) {
            v = ((v & 0x7f) << 8) | (b[pos[0]++] & 0xff);
        }
        return v;
    }

    private static String readUtf16(byte[] b, int o) {
        int len = u16(b, o);
        o += 2;
        if ((len & 0x8000) != 0) {
            len = ((len & 0x7fff) << 16) | u16(b, o);
            o += 2;
        }
        return new String(b, o, len * 2, StandardCharsets.UTF_16LE);
    }

    private static void writeLen8(ByteArrayOutputStream o, int v) {
        if (v > 0x7f) o.write(0x80 | (v >> 8));
        o.write(v & 0xff);
    }

    static byte[] writePool(Pool p) {
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int[] offsets = new int[p.strings.size()];
        for (int i = 0; i < p.strings.size(); i++) {
            offsets[i] = data.size();
            String s = p.strings.get(i);
            if (p.utf8) {
                byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
                writeLen8(data, s.length());
                writeLen8(data, bytes.length);
                data.write(bytes, 0, bytes.length);
                data.write(0);
            } else {
                byte[] bytes = s.getBytes(StandardCharsets.UTF_16LE);
                int len = s.length();
                if (len > 0x7fff) {
                    w16(data, 0x8000 | (len >> 16));
                    w16(data, len & 0xffff);
                } else {
                    w16(data, len);
                }
                data.write(bytes, 0, bytes.length);
                w16(data, 0);
            }
        }
        while ((data.size() & 3) != 0) data.write(0);
        int headerSize = 28;
        int stringsStart = headerSize
                + (p.strings.size() + p.styleCount) * 4;
        int stylesStart = p.styles != null
                ? stringsStart + data.size() : 0;
        int size = stringsStart + data.size()
                + (p.styles != null ? p.styles.length : 0);
        while ((size & 3) != 0) size++;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        w16(out, 0x0001);
        w16(out, headerSize);
        w32(out, size);
        w32(out, p.strings.size());
        w32(out, p.styleCount);
        w32(out, p.utf8 ? 0x100 : 0);
        w32(out, stringsStart);
        w32(out, stylesStart);
        for (int off : offsets) w32(out, off);
        for (int i = 0; i < p.styleCount; i++) w32(out, 0);
        byte[] d = data.toByteArray();
        out.write(d, 0, d.length);
        if (p.styles != null) out.write(p.styles, 0, p.styles.length);
        while ((out.size() & 3) != 0) out.write(0);
        return out.toByteArray();
    }

    // ---------- binary XML (manifest) ----------

    /**
     * Rewrite a binary XML file. When newLabel is non-null the
     * <application android:label> is set to it (split manifests have
     * no application label — pass null). Returns rewritten bytes.
     */
    static byte[] rewriteXml(byte[] in, String oldPkg, String newPkg,
                             String newLabel, StringBuilder log) {
        if (in.length < 8 || u32(in, 0) != 0x00080003) {
            throw new IllegalArgumentException(
                    "not a binary XML file (magic "
                            + Integer.toHexString(u32(in, 0)) + ")");
        }
        // First pass: locate string pool.
        int poolOff = -1;
        int off = 8;
        while (off + 8 <= in.length) {
            int type = u16(in, off);
            int size = u32(in, off + 4);
            if (size < 8 || off + size > in.length) break;
            if (type == 0x0001) {
                poolOff = off;
                break;
            }
            off += size;
        }
        if (poolOff < 0) {
            throw new IllegalArgumentException("no string pool in XML");
        }
        Pool pool = readPool(in, poolOff);
        // Contextual rename ONLY: class names (activity/service/
        // application android:name) must keep the original package
        // prefix or the clone cannot load its own code. Authorities,
        // defined/used permissions, package, process and taskAffinity
        // are renamed by pointing those attributes at new strings.
        java.util.Map<String, Integer> renamed =
                new java.util.HashMap<>();
        int labelIdx = newLabel != null ? pool.ensure(newLabel) : -1;
        int labelNameIdx = pool.ensure("label");
        int androidNsIdx = pool.ensure(
                "http://schemas.android.com/apk/res/android");
        int appIdx = pool.indexOf("application");
        int sharedUidIdx = pool.indexOf("sharedUserId");
        int sharedLabelIdx = pool.indexOf("sharedUserLabel");
        // Pool is written after element walk decides appended strings;
        // walk first into memory chunks, then assemble.
        java.util.List<byte[]> chunks = new java.util.ArrayList<>();
        int[] changedBox = {0};
        boolean[] labelDoneBox = {newLabel == null};
        int walk = 8;
        while (walk + 8 <= in.length) {
            int type = u16(in, walk);
            int size = u32(in, walk + 4);
            if (size < 8 || walk + size > in.length) {
                throw new IllegalArgumentException(
                        "corrupt XML chunk at " + walk);
            }
            if (type == 0x0001) {
                chunks.add(null); // pool placeholder
            } else if (type == 0x0102) {
                chunks.add(rewriteElement(in, walk, size, pool,
                        renamed, oldPkg, newPkg, labelIdx,
                        labelNameIdx, androidNsIdx, appIdx,
                        sharedUidIdx, sharedLabelIdx, newLabel,
                        changedBox, labelDoneBox, log));
            } else {
                byte[] chunk = new byte[size];
                System.arraycopy(in, walk, chunk, 0, size);
                chunks.add(chunk);
            }
            walk += size;
        }
        log.append("  manifest attributes renamed: ")
                .append(changedBox[0]).append("\n");
        byte[] newPool = writePool(pool);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(in, 0, 8);
        for (byte[] chunk : chunks) {
            if (chunk == null) out.write(newPool, 0, newPool.length);
            else out.write(chunk, 0, chunk.length);
        }
        byte[] result = out.toByteArray();
        p32(result, 4, result.length);
        return result;
    }

    private static byte[] rewriteElement(byte[] in, int off, int size,
            Pool pool, java.util.Map<String, Integer> renamed,
            String oldPkg, String newPkg, int labelIdx,
            int labelNameIdx, int androidNsIdx, int appIdx,
            int sharedUidIdx, int sharedLabelIdx, String newLabel,
            int[] changedBox, boolean[] labelDoneBox,
            StringBuilder log) {
        byte[] chunk = new byte[size];
        System.arraycopy(in, off, chunk, 0, size);
        int nameIdx = u32(chunk, 20);
        String element = nameIdx >= 0 && nameIdx < pool.strings.size()
                ? pool.strings.get(nameIdx) : "";
        int attrStart = u16(chunk, 24);
        int attrSize = u16(chunk, 26);
        int attrCount = u16(chunk, 28);
        java.util.List<Integer> drop = new java.util.ArrayList<>();
        for (int i = 0; i < attrCount; i++) {
            int ao = 16 + attrStart + i * attrSize;
            int an = u32(chunk, ao + 4);
            if (an == sharedUidIdx || an == sharedLabelIdx) {
                drop.add(i);
                continue;
            }
            String attr = an >= 0 && an < pool.strings.size()
                    ? pool.strings.get(an) : "";
            boolean rename = false;
            if (attr.equals("package") && element.equals("manifest")) {
                rename = true;
            } else if (attr.equals("authorities")
                    || attr.equals("permission")
                    || attr.equals("readPermission")
                    || attr.equals("writePermission")
                    || attr.equals("permissionGroup")
                    || attr.equals("process")
                    || attr.equals("taskAffinity")
                    || attr.equals("targetPackage")) {
                rename = true;
            } else if (attr.equals("name") && (element.equals("permission")
                    || element.equals("permission-group")
                    || element.equals("uses-permission")
                    || element.equals("uses-permission-sdk-23")
                    || element.equals("uses-permission-sdk-m"))) {
                rename = true;
            } else if (attr.equals("value")
                    && element.equals("meta-data")) {
                rename = true;
            }
            // Expand relative class names to absolute ORIGINAL
            // class names, else Android resolves ".MainActivity"
            // against the clone package and the clone won't load.
            if (attr.equals("name") && (element.equals("application")
                    || element.equals("activity")
                    || element.equals("activity-alias")
                    || element.equals("service")
                    || element.equals("receiver")
                    || element.equals("provider")
                    || element.equals("instrumentation"))) {
                int raw0 = u32(chunk, ao + 8);
                int type0 = chunk[ao + 15] & 0xff;
                int data0 = u32(chunk, ao + 16);
                int si0 = raw0 != -1 ? raw0
                        : (type0 == 0x03 ? data0 : -1);
                if (si0 >= 0 && si0 < pool.strings.size()) {
                    String v0 = pool.strings.get(si0);
                    String abs = null;
                    if (v0.startsWith(".")) abs = oldPkg + v0;
                    else if (!v0.contains(".")) abs = oldPkg + "." + v0;
                    if (abs != null) {
                        int ni0 = pool.ensure(abs);
                        p32(chunk, ao + 8, ni0);
                        p16(chunk, ao + 12, 8);
                        chunk[ao + 14] = 0;
                        chunk[ao + 15] = 0x03;
                        p32(chunk, ao + 16, ni0);
                    }
                }
                continue;
            }
            if (!rename) continue;
            int raw = u32(chunk, ao + 8);
            int type = chunk[ao + 15] & 0xff;
            int data = u32(chunk, ao + 16);
            int strIdx = raw != -1 ? raw
                    : (type == 0x03 ? data : -1);
            if (strIdx < 0 || strIdx >= pool.strings.size()) continue;
            String val = pool.strings.get(strIdx);
            String nv;
            if (attr.equals("authorities") && val.contains(";")) {
                String[] parts = val.split(";");
                StringBuilder sb = new StringBuilder();
                for (int j = 0; j < parts.length; j++) {
                    if (j > 0) sb.append(';');
                    sb.append(transform(parts[j], oldPkg, newPkg));
                }
                nv = sb.toString();
            } else {
                nv = transform(val, oldPkg, newPkg);
            }
            if (nv.equals(val)) continue;
            Integer ni = renamed.get(nv);
            if (ni == null) {
                ni = pool.ensure(nv);
                renamed.put(nv, ni);
            }
            p32(chunk, ao + 8, ni);
            p16(chunk, ao + 12, 8);
            chunk[ao + 14] = 0;
            chunk[ao + 15] = 0x03;
            p32(chunk, ao + 16, ni);
            changedBox[0]++;
        }
        if (!drop.isEmpty()) {
            ByteArrayOutputStream nc = new ByteArrayOutputStream();
            int headLen = 16 + attrStart;
            nc.write(chunk, 0, headLen);
            int kept = 0;
            for (int i = 0; i < attrCount; i++) {
                if (drop.contains(i)) continue;
                nc.write(chunk, headLen + i * attrSize, attrSize);
                kept++;
            }
            nc.write(chunk, headLen + attrCount * attrSize,
                    size - headLen - attrCount * attrSize);
            chunk = nc.toByteArray();
            p16(chunk, 28, kept);
            p32(chunk, 4, chunk.length);
            attrCount = kept;
            log.append("  dropped sharedUserId attribute\n");
        }
        if (!labelDoneBox[0] && nameIdx == appIdx) {
            int found = -1;
            for (int i = 0; i < attrCount; i++) {
                int ao = 16 + attrStart + i * attrSize;
                if (u32(chunk, ao + 4) == labelNameIdx) {
                    found = ao;
                    break;
                }
            }
            if (found >= 0) {
                p32(chunk, found + 8, labelIdx);
                p16(chunk, found + 12, 8);
                chunk[found + 14] = 0;
                chunk[found + 15] = 0x03;
                p32(chunk, found + 16, labelIdx);
            } else {
                ByteArrayOutputStream nc = new ByteArrayOutputStream();
                int insertAt = 16 + attrStart + attrCount * attrSize;
                nc.write(chunk, 0, insertAt);
                w32(nc, androidNsIdx);
                w32(nc, labelNameIdx);
                w32(nc, labelIdx);
                w16(nc, 8);
                nc.write(0);
                nc.write(0x03);
                w32(nc, labelIdx);
                nc.write(chunk, insertAt, chunk.length - insertAt);
                chunk = nc.toByteArray();
                p16(chunk, 28, attrCount + 1);
                p32(chunk, 4, chunk.length);
            }
            labelDoneBox[0] = true;
            log.append("  application label set to \"")
                    .append(newLabel).append("\"\n");
        }
        return chunk;
    }

    // ---------- resources.arsc ----------

    /** Rename package chunk + string pools inside resources.arsc. */
    static byte[] rewriteArsc(byte[] in, String oldPkg, String newPkg,
                              StringBuilder log) {
        if (in.length < 12 || u16(in, 0) != 0x0002) return in;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int headerSize = u16(in, 2);
        out.write(in, 0, headerSize);
        int off = headerSize;
        int pools = 0;
        while (off + 8 <= in.length) {
            int type = u16(in, off);
            int size = u32(in, off + 4);
            if (size < 8 || off + size > in.length) break;
            if (type == 0x0001) { // global string pool
                Pool pool = readPool(in, off);
                for (int i = 0; i < pool.strings.size(); i++) {
                    pool.strings.set(i, transform(
                            pool.strings.get(i), oldPkg, newPkg));
                }
                byte[] np = writePool(pool);
                out.write(np, 0, np.length);
                pools++;
            } else if (type == 0x0200) { // package chunk
                byte[] chunk = rewriteArscPackage(in, off, size,
                        oldPkg, newPkg, log);
                out.write(chunk, 0, chunk.length);
            } else {
                out.write(in, off, size);
            }
            off += size;
        }
        if (off < in.length) out.write(in, off, in.length - off);
        byte[] result = out.toByteArray();
        p32(result, 4, result.length);
        log.append("  resources.arsc pools rewritten: ")
                .append(pools).append("\n");
        return result;
    }

    private static byte[] rewriteArscPackage(byte[] in, int off,
                                             int size, String oldPkg,
                                             String newPkg,
                                             StringBuilder log) {
        int headerSize = u16(in, off + 2);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] head = new byte[headerSize];
        System.arraycopy(in, off, head, 0, headerSize);
        // Package name: 128 UTF-16 chars at offset 12.
        String name = new String(head, 12, 256,
                StandardCharsets.UTF_16LE).split("\0")[0];
        if (name.equals(oldPkg)) {
            for (int i = 0; i < 256; i++) head[12 + i] = 0;
            byte[] nb = newPkg.getBytes(StandardCharsets.UTF_16LE);
            System.arraycopy(nb, 0, head, 12,
                    Math.min(nb.length, 254));
            log.append("  arsc package name renamed\n");
        }
        out.write(head, 0, head.length);
        int pos = off + headerSize;
        int end = off + size;
        while (pos + 8 <= end) {
            int type = u16(in, pos);
            int csize = u32(in, pos + 4);
            if (csize < 8 || pos + csize > end) break;
            if (type == 0x0001) {
                Pool pool = readPool(in, pos);
                for (int i = 0; i < pool.strings.size(); i++) {
                    pool.strings.set(i, transform(
                            pool.strings.get(i), oldPkg, newPkg));
                }
                byte[] np = writePool(pool);
                out.write(np, 0, np.length);
            } else {
                out.write(in, pos, csize);
            }
            pos += csize;
        }
        if (pos < end) out.write(in, pos, end - pos);
        byte[] result = out.toByteArray();
        p32(result, 4, result.length);
        // typeStrings/keyStrings offsets in header may shift if pool
        // sizes changed: recompute from chunk walk.
        fixArscPackageOffsets(result);
        return result;
    }

    private static void fixArscPackageOffsets(byte[] pkg) {
        int headerSize = u16(pkg, 2);
        if (headerSize < 288) return;
        int typeStrings = u32(pkg, 268);
        int keyStrings = u32(pkg, 276);
        // Walk sub-chunks; first pool = type strings, second = keys.
        int pos = headerSize;
        int seen = 0;
        while (pos + 8 <= pkg.length) {
            int type = u16(pkg, pos);
            int csize = u32(pkg, pos + 4);
            if (csize < 8 || pos + csize > pkg.length) break;
            if (type == 0x0001) {
                if (seen == 0 && typeStrings != 0) p32(pkg, 268, pos);
                if (seen == 1 && keyStrings != 0) p32(pkg, 276, pos);
                seen++;
            }
            pos += csize;
        }
    }
}
