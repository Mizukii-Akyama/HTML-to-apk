package com.h2a.builder;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** Copies the template APK into a new unsigned APK, swapping and adding entries. Pure Java. */
public final class TemplateRewriter {

    public interface EntryReplacer {
        /** @return new content for this entry, or null to keep the original. */
        byte[] replace(String name, byte[] original) throws IOException;
    }

    private TemplateRewriter() {}

    public static void rewrite(File template, File out, EntryReplacer replacer,
                               Map<String, File> addFiles, Map<String, byte[]> addBytes) throws IOException {
        try (ZipFile zf = new ZipFile(template);
             ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)))) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (e.isDirectory() || isOldSignature(name) || isReplacedAsset(name)) continue;
                byte[] data;
                try (InputStream in = zf.getInputStream(e)) {
                    data = readAll(in);
                }
                byte[] repl = replacer.replace(name, data);
                if (repl != null) data = repl;
                write(zos, name, data, e.getMethod() == ZipEntry.STORED);
            }
            for (Map.Entry<String, byte[]> a : addBytes.entrySet()) {
                write(zos, a.getKey(), a.getValue(), false);
            }
            for (Map.Entry<String, File> a : addFiles.entrySet()) {
                byte[] data;
                try (InputStream in = new FileInputStream(a.getValue())) {
                    data = readAll(in);
                }
                write(zos, a.getKey(), data, false);
            }
        }
    }

    static boolean isOldSignature(String name) {
        if (!name.startsWith("META-INF/")) return false;
        String n = name.toUpperCase();
        return n.equals("META-INF/MANIFEST.MF") || n.endsWith(".SF") || n.endsWith(".RSA")
                || n.endsWith(".DSA") || n.endsWith(".EC");
    }

    static boolean isReplacedAsset(String name) {
        return name.startsWith("assets/www/") || name.equals("assets/h2a.json");
    }

    private static void write(ZipOutputStream zos, String name, byte[] data, boolean stored) throws IOException {
        ZipEntry ne = new ZipEntry(name);
        if (stored) {
            CRC32 crc = new CRC32();
            crc.update(data);
            ne.setMethod(ZipEntry.STORED);
            ne.setSize(data.length);
            ne.setCompressedSize(data.length);
            ne.setCrc(crc.getValue());
        } else {
            ne.setMethod(ZipEntry.DEFLATED);
        }
        ne.setTime(315532800000L + 86400000L); // fixed date: reproducible output
        zos.putNextEntry(ne);
        zos.write(data);
        zos.closeEntry();
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
