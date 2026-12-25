import java.io.*;
import java.util.*;
import java.util.zip.*;

/**
 * Normalizes Windows backslashes to forward slashes in APK zip entry names,
 * keeps resources.arsc truly STORED (Android 11+ requirement), and optionally
 * packs native libraries from a jniLibs directory (args[2]) into lib/<abi>/*.so.
 */
public class fix_apk_zip {
    public static void main(String[] args) throws Exception {
        File inFile = new File(args[0]);
        File outFile = new File(args[1]);
        File jniLibsDir = (args.length >= 3) ? new File(args[2]) : null;
        Set<String> written = new HashSet<>();

        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(inFile));
             ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(outFile))) {
            byte[] buf = new byte[16384];
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = entry.getName().replace('\\', '/');
                if (!written.add(name)) continue;

                if ("resources.arsc".equals(name)) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    int n;
                    while ((n = zis.read(buf)) != -1) baos.write(buf, 0, n);
                    byte[] data = baos.toByteArray();
                    ZipEntry out = new ZipEntry(name);
                    CRC32 crc = new CRC32();
                    crc.update(data);
                    out.setMethod(ZipEntry.STORED);
                    out.setSize(data.length);
                    out.setCompressedSize(data.length);
                    out.setCrc(crc.getValue());
                    zos.putNextEntry(out);
                    zos.write(data);
                    zos.closeEntry();
                } else {
                    ZipEntry out = new ZipEntry(name);
                    out.setMethod(ZipEntry.DEFLATED);
                    zos.putNextEntry(out);
                    int n;
                    while ((n = zis.read(buf)) != -1) zos.write(buf, 0, n);
                    zos.closeEntry();
                }
            }

            if (jniLibsDir != null && jniLibsDir.isDirectory()) {
                addNativeLibs(zos, jniLibsDir, jniLibsDir, buf, written);
            }
        }
    }

    private static void addNativeLibs(ZipOutputStream zos, File root, File cur, byte[] buf, Set<String> written) throws Exception {
        File[] files = cur.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                addNativeLibs(zos, root, f, buf, written);
            } else if (f.getName().endsWith(".so")) {
                String rel = root.toURI().relativize(f.toURI()).getPath().replace('\\', '/');
                String entryName = "lib/" + rel;
                if (!written.add(entryName)) continue;
                ZipEntry out = new ZipEntry(entryName);
                out.setMethod(ZipEntry.DEFLATED);
                zos.putNextEntry(out);
                try (FileInputStream fis = new FileInputStream(f)) {
                    int n;
                    while ((n = fis.read(buf)) != -1) zos.write(buf, 0, n);
                }
                zos.closeEntry();
            }
        }
    }
}
